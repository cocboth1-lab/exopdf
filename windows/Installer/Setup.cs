using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Reflection;
using Microsoft.Win32;

namespace ExoPdf.Setup;

/// Everything the installer does to the PC. All of it is per-user (HKCU, %LOCALAPPDATA%), so no admin rights.
internal static class Setup
{
    public const string AppExe = "ExoPdf.exe";
    public const string UninstallExe = "Uninstall ExoPdf.exe";
    public const string FileList = "installed-files.txt";
    const string UninstallKey = @"Software\Microsoft\Windows\CurrentVersion\Uninstall\ExoPdf";
    const string ProgId = "ExoPdf.Document";
    const string CapabilitiesKey = @"Software\ExoPdf\Capabilities";

    public static string Version =>
        typeof(Setup).Assembly.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion?.Split('+')[0] ?? "";

    public static string DefaultFolder =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Programs", "ExoPdf");

    public static string DataFolder =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "ExoPdf");

    public static bool HasPayload => typeof(Setup).Assembly.GetManifestResourceNames().Contains("payload.zip");

    public sealed class Existing
    {
        public string Folder, Version;
    }

    /// The install this PC already has, if any.
    public static Existing Installed()
    {
        using var k = Registry.CurrentUser.OpenSubKey(UninstallKey);
        var folder = k?.GetValue("InstallLocation") as string;
        if (string.IsNullOrEmpty(folder) || !File.Exists(Path.Combine(folder, AppExe))) return null;
        return new Existing { Folder = folder, Version = k.GetValue("DisplayVersion") as string ?? "" };
    }

    /// Where files actually go: always a folder of ExoPdf's own, so picking e.g. Documents can never mix ExoPdf
    /// into (or later delete from) a folder that holds other things.
    public static string Normalize(string picked)
    {
        picked = Path.GetFullPath(picked.Trim().TrimEnd('\\', '/'));
        return string.Equals(Path.GetFileName(picked), "ExoPdf", StringComparison.OrdinalIgnoreCase)
            ? picked : Path.Combine(picked, "ExoPdf");
    }

    /// Why a folder can't be used, or null when it's fine.
    public static string CheckFolder(string folder)
    {
        if (!Directory.Exists(folder)) return null;
        bool ours = File.Exists(Path.Combine(folder, AppExe)) || File.Exists(Path.Combine(folder, FileList));
        if (!ours && Directory.EnumerateFileSystemEntries(folder).Any())
            return "That folder already has other files in it. Pick an empty folder, or one with an earlier ExoPdf in it.";
        return null;
    }

    /// ExoPdf windows running from this folder (they hold files open, so install and removal wait for them).
    public static List<Process> Running(string folder)
    {
        var list = new List<Process>();
        foreach (var p in Process.GetProcessesByName("ExoPdf"))
        {
            try
            {
                var path = p.MainModule?.FileName;
                if (path != null && path.StartsWith(folder.TrimEnd('\\') + "\\", StringComparison.OrdinalIgnoreCase)) list.Add(p);
                else p.Dispose();
            }
            catch { list.Add(p); } // can't read its path: treat it as ours to be safe
        }
        return list;
    }

    public sealed class Options
    {
        public string Folder;
        public bool DesktopShortcut = true;
        public bool OpenWith = true;
    }

    public static void Install(Options o, IProgress<(double Fraction, string Text)> progress)
    {
        var folder = o.Folder;
        Directory.CreateDirectory(folder);

        // An earlier version: take away exactly the files it put there, then lay down the new ones.
        progress.Report((0, "Removing the earlier version"));
        RemoveListed(folder, keepUninstaller: false);

        using var zipStream = typeof(Setup).Assembly.GetManifestResourceStream("payload.zip")
            ?? throw new InvalidOperationException("This setup file is incomplete. Download it again.");
        using var zip = new ZipArchive(zipStream, ZipArchiveMode.Read);
        var entries = zip.Entries.Where(e => !string.IsNullOrEmpty(e.Name)).ToList();
        long total = entries.Sum(e => e.Length), done = 0;
        var written = new List<string>();
        string root = Path.GetFullPath(folder).TrimEnd('\\') + "\\";
        int n = 0;
        foreach (var e in entries)
        {
            var target = Path.GetFullPath(Path.Combine(folder, e.FullName));
            if (!target.StartsWith(root, StringComparison.OrdinalIgnoreCase)) continue; // never write outside the folder
            Directory.CreateDirectory(Path.GetDirectoryName(target));
            e.ExtractToFile(target, overwrite: true);
            written.Add(target.Substring(root.Length));
            done += e.Length;
            if (++n % 8 == 0 || n == entries.Count)
                progress.Report((total == 0 ? 1 : 0.95 * done / total, $"Copying files ({n} of {entries.Count})"));
        }
        written.Add(FileList);
        File.WriteAllLines(Path.Combine(folder, FileList), written);

        progress.Report((0.97, "Adding shortcuts"));
        string exe = Path.Combine(folder, AppExe);
        Shell.CreateShortcut(StartMenuLink, exe, "Edit, sign and organise PDFs");
        if (o.DesktopShortcut) Shell.CreateShortcut(DesktopLink, exe, "Edit, sign and organise PDFs");
        else TryDelete(DesktopLink);

        progress.Report((0.99, "Registering with Windows"));
        RegisterUninstall(folder, written.Sum(f => SizeOf(Path.Combine(folder, f))));
        if (o.OpenWith) RegisterOpenWith(exe);
        else UnregisterOpenWith();
        Shell.NotifyAssociationsChanged();
        progress.Report((1, "Done"));
    }

    public static void Uninstall(string folder, bool removeData, IProgress<(double Fraction, string Text)> progress)
    {
        progress.Report((0.05, "Removing shortcuts"));
        TryDelete(StartMenuLink);
        TryDelete(DesktopLink);

        progress.Report((0.15, "Removing files"));
        RemoveListed(folder, keepUninstaller: false, progress);

        progress.Report((0.9, "Cleaning up Windows settings"));
        UnregisterOpenWith();
        Registry.CurrentUser.DeleteSubKeyTree(UninstallKey, throwOnMissingSubKey: false);
        Shell.NotifyAssociationsChanged();

        if (removeData && Directory.Exists(DataFolder))
        {
            progress.Report((0.95, "Deleting your ExoPdf data"));
            try { Directory.Delete(DataFolder, recursive: true); } catch { }
        }
        progress.Report((1, "Done"));
    }

    /// Deletes only the files listed in installed-files.txt, then any folders left empty, then the folder itself if
    /// nothing else is in it. Folders from a build without a list are cleared only when they hold ExoPdf.exe.
    static void RemoveListed(string folder, bool keepUninstaller, IProgress<(double, string)> progress = null)
    {
        if (!Directory.Exists(folder)) return;
        var listPath = Path.Combine(folder, FileList);
        string root = Path.GetFullPath(folder).TrimEnd('\\') + "\\";
        List<string> files;
        if (File.Exists(listPath)) files = File.ReadAllLines(listPath).Where(l => l.Length > 0).ToList();
        else if (File.Exists(Path.Combine(folder, AppExe)))
            files = Directory.EnumerateFiles(folder, "*", SearchOption.AllDirectories).Select(f => f.Substring(root.Length)).ToList();
        else return;

        int i = 0;
        foreach (var rel in files)
        {
            i++;
            if (keepUninstaller && rel.Equals(UninstallExe, StringComparison.OrdinalIgnoreCase)) continue;
            var full = Path.GetFullPath(Path.Combine(folder, rel));
            if (!full.StartsWith(root, StringComparison.OrdinalIgnoreCase)) continue;
            TryDelete(full);
            if (progress != null && i % 10 == 0) progress.Report((0.15 + 0.75 * i / files.Count, $"Removing files ({i} of {files.Count})"));
        }
        foreach (var dir in Directory.EnumerateDirectories(folder, "*", SearchOption.AllDirectories).OrderByDescending(d => d.Length))
            try { if (!Directory.EnumerateFileSystemEntries(dir).Any()) Directory.Delete(dir); } catch { }
        try { if (!Directory.EnumerateFileSystemEntries(folder).Any()) Directory.Delete(folder); } catch { }
    }

    static string StartMenuLink => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), "ExoPdf.lnk");
    static string DesktopLink => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), "ExoPdf.lnk");

    static void RegisterUninstall(string folder, long bytes)
    {
        using var k = Registry.CurrentUser.CreateSubKey(UninstallKey);
        string un = Path.Combine(folder, UninstallExe);
        k.SetValue("DisplayName", "ExoPdf");
        k.SetValue("DisplayVersion", Version);
        k.SetValue("Publisher", "Shanif");
        k.SetValue("DisplayIcon", Path.Combine(folder, AppExe) + ",0");
        k.SetValue("InstallLocation", folder);
        k.SetValue("UninstallString", $"\"{un}\" /uninstall");
        k.SetValue("QuietUninstallString", $"\"{un}\" /uninstall /quiet");
        k.SetValue("InstallDate", DateTime.Now.ToString("yyyyMMdd"));
        k.SetValue("EstimatedSize", (int)(bytes / 1024), RegistryValueKind.DWord);
        k.SetValue("NoModify", 1, RegistryValueKind.DWord);
        k.SetValue("NoRepair", 1, RegistryValueKind.DWord);
    }

    /// Lists ExoPdf under "Open with" and in Settings > Default apps. Windows doesn't let apps make themselves the
    /// default; the person picks it there.
    const string BookProgId = "ExoPdf.Book";
    static readonly string[] BookExtensions = [".epub", ".cbz", ".cbr", ".cb7", ".cbt"];

    static void RegisterOpenWith(string exe)
    {
        string open = $"\"{exe}\" \"%1\"";
        using (var k = Registry.CurrentUser.CreateSubKey(@"Software\Classes\" + ProgId))
        {
            k.SetValue("", "PDF document");
            k.SetValue("FriendlyTypeName", "PDF document");
            using (var i = k.CreateSubKey("DefaultIcon")) i.SetValue("", exe + ",0");
            using (var c = k.CreateSubKey(@"shell\open\command")) c.SetValue("", open);
        }
        using (var k = Registry.CurrentUser.CreateSubKey(@"Software\Classes\.pdf\OpenWithProgids"))
            k.SetValue(ProgId, Array.Empty<byte>(), RegistryValueKind.None);
        // eBooks and comics open in ExoPdf's reader.
        using (var k = Registry.CurrentUser.CreateSubKey(@"Software\Classes\" + BookProgId))
        {
            k.SetValue("", "eBook or comic");
            k.SetValue("FriendlyTypeName", "eBook or comic");
            using (var i = k.CreateSubKey("DefaultIcon")) i.SetValue("", exe + ",0");
            using (var c = k.CreateSubKey(@"shell\open\command")) c.SetValue("", open);
        }
        foreach (var ext in BookExtensions)
            using (var k = Registry.CurrentUser.CreateSubKey(@"Software\Classes\" + ext + @"\OpenWithProgids"))
                k.SetValue(BookProgId, Array.Empty<byte>(), RegistryValueKind.None);
        using (var k = Registry.CurrentUser.CreateSubKey(@"Software\Classes\Applications\" + AppExe))
        {
            k.SetValue("FriendlyAppName", "ExoPdf");
            using (var s = k.CreateSubKey("SupportedTypes")) { s.SetValue(".pdf", ""); foreach (var ext in BookExtensions) s.SetValue(ext, ""); }
            using (var c = k.CreateSubKey(@"shell\open\command")) c.SetValue("", open);
        }
        using (var k = Registry.CurrentUser.CreateSubKey(CapabilitiesKey))
        {
            k.SetValue("ApplicationName", "ExoPdf");
            k.SetValue("ApplicationDescription", "Edit, sign and organise PDFs.");
            k.SetValue("ApplicationIcon", exe + ",0");
            using (var f = k.CreateSubKey("FileAssociations")) { f.SetValue(".pdf", ProgId); foreach (var ext in BookExtensions) f.SetValue(ext, BookProgId); }
        }
        using (var k = Registry.CurrentUser.CreateSubKey(@"Software\RegisteredApplications"))
            k.SetValue("ExoPdf", CapabilitiesKey);
    }

    static void UnregisterOpenWith()
    {
        var cu = Registry.CurrentUser;
        cu.DeleteSubKeyTree(@"Software\Classes\" + ProgId, false);
        cu.DeleteSubKeyTree(@"Software\Classes\" + BookProgId, false);
        foreach (var ext in BookExtensions)
            using (var k = cu.OpenSubKey(@"Software\Classes\" + ext + @"\OpenWithProgids", writable: true)) k?.DeleteValue(BookProgId, false);
        cu.DeleteSubKeyTree(@"Software\Classes\Applications\" + AppExe, false);
        cu.DeleteSubKeyTree(@"Software\ExoPdf", false);
        using (var k = cu.OpenSubKey(@"Software\Classes\.pdf\OpenWithProgids", writable: true)) k?.DeleteValue(ProgId, false);
        using (var k = cu.OpenSubKey(@"Software\RegisteredApplications", writable: true)) k?.DeleteValue("ExoPdf", false);
    }

    static long SizeOf(string f) { try { return new FileInfo(f).Length; } catch { return 0; } }

    static void TryDelete(string f)
    {
        try { if (File.Exists(f)) { File.SetAttributes(f, FileAttributes.Normal); File.Delete(f); } } catch { }
    }
}

using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Windows;

namespace ExoPdf.Setup;

/// Arguments:
///   (none)                       install, or remove when this exe carries no payload (the copy in the app folder)
///   /uninstall [/quiet]          remove; run from the app folder it first copies itself to %TEMP% and restarts there
///   /dir="folder"                the folder to remove (set by that restart)
///   /cleanup                     this is the %TEMP% copy: delete it after exiting
public partial class App : Application
{
    string _self;
    bool _cleanup;

    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);
        var args = e.Args;
        bool Has(string a) => args.Any(x => x.Equals(a, StringComparison.OrdinalIgnoreCase));
        _self = Process.GetCurrentProcess().MainModule.FileName;
        _cleanup = Has("/cleanup");
        bool quiet = Has("/quiet");
        bool remove = Has("/uninstall") || !Setup.HasPayload;

        if (!remove)
        {
            MainWindow = new MainWindow(false, null);
            MainWindow.Show();
            return;
        }

        var dirArg = args.FirstOrDefault(a => a.StartsWith("/dir=", StringComparison.OrdinalIgnoreCase));
        string folder = dirArg != null ? dirArg.Substring(5).Trim('"')
            : File.Exists(Path.Combine(Path.GetDirectoryName(_self), Setup.AppExe)) ? Path.GetDirectoryName(_self)
            : Setup.Installed()?.Folder;

        if (string.IsNullOrEmpty(folder) || !Directory.Exists(folder))
        {
            if (!quiet) MessageBox.Show("ExoPdf isn't installed on this PC, so there's nothing to remove.", "ExoPdf", MessageBoxButton.OK, MessageBoxImage.Information);
            Shutdown();
            return;
        }

        // Running from inside the folder being removed: continue from a temporary copy so every file can go.
        if (_self.StartsWith(folder.TrimEnd('\\') + "\\", StringComparison.OrdinalIgnoreCase))
        {
            var temp = Path.Combine(Path.GetTempPath(), $"ExoPdf-remove-{Guid.NewGuid():N}.exe");
            File.Copy(_self, temp);
            Process.Start(new ProcessStartInfo(temp, $"/uninstall /cleanup \"/dir={folder}\"" + (quiet ? " /quiet" : "")) { UseShellExecute = false });
            Shutdown();
            return;
        }

        if (quiet)
        {
            try
            {
                if (Setup.Running(folder).Count == 0) Setup.Uninstall(folder, false, new Progress<(double, string)>());
            }
            catch { }
            Shutdown();
            return;
        }

        MainWindow = new MainWindow(true, folder);
        MainWindow.Show();
    }

    protected override void OnExit(ExitEventArgs e)
    {
        if (_cleanup)
        {
            // A running exe can't delete itself; a hidden shell waits a moment, then does it.
            try
            {
                Process.Start(new ProcessStartInfo("cmd.exe", $"/c ping 127.0.0.1 -n 3 > nul & del /f /q \"{_self}\"")
                { CreateNoWindow = true, UseShellExecute = false, WindowStyle = ProcessWindowStyle.Hidden });
            }
            catch { }
        }
        base.OnExit(e);
    }
}

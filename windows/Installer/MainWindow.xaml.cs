using System;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media.Imaging;

namespace ExoPdf.Setup;

public partial class MainWindow : Window
{
    readonly bool _remove;
    readonly string _removeFolder;
    readonly Setup.Existing _existing;
    bool _busy, _finished;
    string _installedFolder;

    public MainWindow(bool remove, string removeFolder)
    {
        InitializeComponent();
        _remove = remove;
        _removeFolder = removeFolder;
        Logo.Source = LargestIcon();
        VersionText.Text = $"Public beta, version {Setup.Version}";

        if (remove)
        {
            var v = Setup.Installed()?.Version;
            RemoveBody.Text = $"This takes ExoPdf{(string.IsNullOrEmpty(v) ? "" : " " + v)} and its shortcuts off this PC. Your PDF files stay where they are.";
            Show(PageRemove);
            Loaded += (_, _) => RemoveBtn.Focus();
            return;
        }

        _existing = Setup.Installed();
        FolderBox.Text = _existing?.Folder ?? Setup.DefaultFolder;
        if (_existing != null)
        {
            bool same = _existing.Version == Setup.Version;
            InstallTitle.Text = same ? "Reinstall ExoPdf" : "Update ExoPdf";
            InstallBody.Text = same
                ? $"Version {_existing.Version} is already on this PC. Reinstalling puts fresh copies of its files in place. Your recent files, starred list and signatures are kept."
                : $"Version {_existing.Version} is on this PC. Updating to {Setup.Version} keeps your recent files, starred list and signatures.";
            InstallBtn.Content = same ? "Reinstall" : "Update";
            FolderBlock.Visibility = Visibility.Collapsed;
        }
        InstallNote.Text = $"Installs for your account only, so no admin rights are needed. Uses about {PayloadMegabytes()} MB.";
        Show(PageInstall);
        Loaded += (_, _) => { InstallBtn.Focus(); ShowFolderEnd(); };
    }

    void ShowFolderEnd()
    {
        FolderBox.CaretIndex = FolderBox.Text.Length;
        FolderBox.ScrollToHorizontalOffset(double.MaxValue);
    }

    void Show(FrameworkElement page)
    {
        foreach (var p in new FrameworkElement[] { PageInstall, PageRemove, PageWork, PageDone })
            p.Visibility = p == page ? Visibility.Visible : Visibility.Collapsed;
    }

    static BitmapSource LargestIcon()
    {
        var s = Application.GetResourceStream(new Uri("pack://application:,,,/ExoPdf.ico")).Stream;
        var dec = new IconBitmapDecoder(s, BitmapCreateOptions.PreservePixelFormat, BitmapCacheOption.OnLoad);
        return dec.Frames.OrderByDescending(f => f.PixelWidth).First();
    }

    static int PayloadMegabytes()
    {
        try
        {
            using var s = typeof(Setup).Assembly.GetManifestResourceStream("payload.zip");
            if (s == null) return 0;
            using var z = new ZipArchive(s, ZipArchiveMode.Read);
            return (int)Math.Round(z.Entries.Sum(e => e.Length) / 1048576.0 / 10) * 10;
        }
        catch { return 0; }
    }

    void OnDrag(object sender, MouseButtonEventArgs e)
    {
        if (e.ButtonState == MouseButtonState.Pressed && e.OriginalSource is not System.Windows.Controls.Button) DragMove();
    }

    void OnClose(object sender, RoutedEventArgs e) => Close();

    protected override void OnClosing(System.ComponentModel.CancelEventArgs e)
    {
        if (_busy) { e.Cancel = true; return; } // never leave a half-copied install behind
        base.OnClosing(e);
    }

    void OnPickFolder(object sender, RoutedEventArgs e)
    {
        var start = Directory.Exists(FolderBox.Text) ? FolderBox.Text : Path.GetDirectoryName(Setup.DefaultFolder);
        var picked = FolderPicker.Pick(new WindowInteropHelper(this).Handle, start);
        if (picked != null) { FolderBox.Text = Setup.Normalize(picked); ShowFolderEnd(); }
    }

    async void OnInstall(object sender, RoutedEventArgs e)
    {
        InstallError.Visibility = Visibility.Collapsed;
        string folder;
        try { folder = _existing?.Folder ?? Setup.Normalize(FolderBox.Text); }
        catch { Fail(InstallError, "That isn't a folder path. Pick a folder with Change."); return; }
        FolderBox.Text = folder;

        var why = Setup.CheckFolder(folder);
        if (why != null) { Fail(InstallError, why); return; }
        if (Setup.Running(folder).Count > 0) { Fail(InstallError, "ExoPdf is open. Close it (save your work first), then try again."); return; }

        var o = new Setup.Options { Folder = folder, DesktopShortcut = DesktopCheck.IsChecked == true, OpenWith = OpenWithCheck.IsChecked == true };
        WorkTitle.Text = _existing == null ? "Installing ExoPdf" : _existing.Version == Setup.Version ? "Reinstalling ExoPdf" : "Updating ExoPdf";
        var error = await Run(p => Setup.Install(o, p));
        if (error != null)
        {
            Show(PageInstall);
            Fail(InstallError, "Setup couldn't finish: " + error + " Nothing you made in ExoPdf was changed. Try again, or pick another folder.");
            return;
        }
        _installedFolder = folder;
        DoneTitle.Text = _existing == null ? "ExoPdf is installed" : "ExoPdf is up to date";
        DoneBody.Text = o.DesktopShortcut
            ? "Find it in the Start menu and on your desktop. To remove it later, use Settings > Apps > Installed apps."
            : "Find it in the Start menu. To remove it later, use Settings > Apps > Installed apps.";
        DefaultBlock.Visibility = o.OpenWith ? Visibility.Visible : Visibility.Collapsed;
        Show(PageDone);
        LaunchBtn.Focus();
    }

    async void OnRemove(object sender, RoutedEventArgs e)
    {
        RemoveError.Visibility = Visibility.Collapsed;
        if (Setup.Running(_removeFolder).Count > 0) { Fail(RemoveError, "ExoPdf is open. Close it (save your work first), then try again."); return; }
        bool data = RemoveDataCheck.IsChecked == true;
        WorkTitle.Text = "Removing ExoPdf";
        var error = await Run(p => Setup.Uninstall(_removeFolder, data, p));
        if (error != null)
        {
            Show(PageRemove);
            Fail(RemoveError, "Some of ExoPdf couldn't be removed: " + error);
            return;
        }
        DoneTitle.Text = "ExoPdf was removed";
        DoneBody.Text = data
            ? "ExoPdf, its shortcuts and its data are gone from this PC. Your PDF files weren't touched."
            : "ExoPdf and its shortcuts are gone from this PC. Your PDF files weren't touched, and your ExoPdf data is kept in case you install it again.";
        DefaultBlock.Visibility = Visibility.Collapsed;
        LaunchBtn.Visibility = Visibility.Collapsed;
        DoneClose.Style = (Style)FindResource("Primary");
        DoneClose.Margin = new Thickness(0);
        Show(PageDone);
        DoneClose.Focus();
    }

    async Task<string> Run(Action<IProgress<(double Fraction, string Text)>> work)
    {
        Show(PageWork);
        Bar.Value = 0;
        WorkStatus.Text = "Getting ready";
        WorkPercent.Text = "0%";
        CloseBtn.IsEnabled = false;
        _busy = true;
        var progress = new Progress<(double Fraction, string Text)>(p =>
        {
            Bar.Value = p.Fraction;
            WorkStatus.Text = p.Text;
            WorkPercent.Text = $"{(int)(p.Fraction * 100)}%";
        });
        try
        {
            await Task.Run(() => work(progress));
            _finished = true;
            return null;
        }
        catch (UnauthorizedAccessException) { return "Windows didn't allow writing to that folder."; }
        catch (IOException ex) { return ex.Message; }
        catch (Exception ex) { return ex.Message; }
        finally
        {
            _busy = false;
            CloseBtn.IsEnabled = true;
        }
    }

    static void Fail(System.Windows.Controls.TextBlock where, string message)
    {
        where.Text = message;
        where.Visibility = Visibility.Visible;
    }

    void OnLaunch(object sender, RoutedEventArgs e)
    {
        try
        {
            var exe = Path.Combine(_installedFolder, Setup.AppExe);
            Process.Start(new ProcessStartInfo(exe) { UseShellExecute = true, WorkingDirectory = _installedFolder });
        }
        catch { }
        Close();
    }

    void OnDefaultApps(object sender, RoutedEventArgs e)
    {
        try { Process.Start(new ProcessStartInfo("ms-settings:defaultapps?registeredAppUser=ExoPdf") { UseShellExecute = true }); }
        catch { }
    }

    public bool Finished => _finished;
}

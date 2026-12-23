using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using ExoPdf.Data;
using ExoPdf.Pdf;
using ExoPdf.UI;
using ExoPdf.Views;
using Microsoft.UI;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Input;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Windows.ApplicationModel.DataTransfer;
using Windows.Foundation;
using Windows.Graphics;
using Windows.Storage;
using Windows.Storage.Pickers;
using Windows.System;
using DispatcherQueueTimer = Microsoft.UI.Dispatching.DispatcherQueueTimer;
using Windows.UI;

namespace ExoPdf;

public sealed class DocTab
{
    public required PdfDoc Doc { get; init; }
    public required EditorView View { get; init; }
    public required Recent Recent { get; init; }
    public Button Header { get; set; } = null!;
    public string Name => Path.GetFileNameWithoutExtension(Doc.Path);
}

public sealed partial class MainWindow : Window
{
    private readonly List<DocTab> _tabs = [];
    private DocTab? _active;
    private readonly DispatcherQueueTimer _snackTimer;

    public IntPtr Hwnd { get; }
    public ToolRunner Tools { get; }
    /// Element used to theme and parent dialogs.
    public FrameworkElement Scope => Root;
    private bool _closeConfirmed;

    public MainWindow(IReadOnlyList<string> files)
    {
        InitializeComponent();
        Hwnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
        Tools = new ToolRunner(this);

        ExtendsContentIntoTitleBar = true;
        AppWindow.TitleBar.PreferredHeightOption = TitleBarHeightOption.Tall;
        AppWindow.SetIcon(Path.Combine(AppContext.BaseDirectory, "Assets", "ExoPdf.ico"));
        SetTitleBar(TitleBar);
        if (AppWindow.Presenter is OverlappedPresenter op)
        {
            op.PreferredMinimumWidth = 900;
            op.PreferredMinimumHeight = 600;
        }
        PlaceWindow();

        _snackTimer = DispatcherQueue.CreateTimer();
        _snackTimer.Interval = TimeSpan.FromSeconds(4);
        _snackTimer.Tick += (_, _) => { Snack.Visibility = Visibility.Collapsed; _snackTimer.Stop(); };

        Home.Host = this;
        ApplyAppearance();
        Root.ActualThemeChanged += (_, _) => { UpdateCaptionColors(); RefreshTabs(); };
        TitleBar.SizeChanged += (_, _) => UpdateDragRegions();
        TabsRow.SizeChanged += (_, _) => UpdateDragRegions();
        Search.SizeChanged += (_, _) => UpdateDragRegions();
        Root.Loaded += (_, _) => UpdateDragRegions();

        Shell.DragOver += OnDragOver;
        Shell.DragLeave += (_, _) => DropHint.Visibility = Visibility.Collapsed;
        Shell.Drop += OnDrop;
        AddShortcuts();
        Closed += (_, _) => { foreach (var t in _tabs) t.View.Remember(); };
        AppWindow.Closing += OnClosing;

        ShowHome();
        if (files.Count > 0) DispatcherQueue.TryEnqueue(async () => { foreach (var f in files) await OpenPath(f); });
    }

    private void PlaceWindow()
    {
        var area = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Primary).WorkArea;
        int w = Math.Min((int)(area.Width * 0.82), 1680), h = Math.Min((int)(area.Height * 0.86), 1080);
        AppWindow.MoveAndResize(new RectInt32(area.X + (area.Width - w) / 2, area.Y + (area.Height - h) / 2, w, h));
    }

    // ---------- Appearance ----------

    public void ApplyAppearance()
    {
        Shell.RequestedTheme = Store.State.Appearance switch
        {
            "light" => ElementTheme.Light,
            "dark" => ElementTheme.Dark,
            _ => ElementTheme.Default,
        };
        UpdateCaptionColors();
    }

    private void UpdateCaptionColors()
    {
        bool dark = Root.ActualTheme == ElementTheme.Dark;
        var tb = AppWindow.TitleBar;
        var fg = dark ? Color.FromArgb(255, 230, 233, 242) : Color.FromArgb(255, 27, 34, 54);
        tb.ButtonBackgroundColor = Colors.Transparent;
        tb.ButtonInactiveBackgroundColor = Colors.Transparent;
        tb.ButtonForegroundColor = fg;
        tb.ButtonInactiveForegroundColor = dark ? Color.FromArgb(255, 135, 144, 171) : Color.FromArgb(255, 138, 147, 171);
        tb.ButtonHoverBackgroundColor = dark ? Color.FromArgb(30, 255, 255, 255) : Color.FromArgb(20, 27, 34, 54);
        tb.ButtonHoverForegroundColor = fg;
        tb.ButtonPressedBackgroundColor = dark ? Color.FromArgb(50, 255, 255, 255) : Color.FromArgb(36, 27, 34, 54);
        tb.ButtonPressedForegroundColor = fg;
    }

    private void UpdateDragRegions()
    {
        if (Root.XamlRoot == null) return;
        double s = Root.XamlRoot.RasterizationScale;
        CaptionSpace.Width = new GridLength(AppWindow.TitleBar.RightInset / s);
        var rects = new List<RectInt32>();
        void Add(FrameworkElement e)
        {
            if (e.Visibility != Visibility.Visible || e.ActualWidth <= 0) return;
            var r = e.TransformToVisual(null).TransformBounds(new Rect(0, 0, e.ActualWidth, e.ActualHeight));
            rects.Add(new RectInt32((int)(r.X * s), (int)(r.Y * s), (int)(r.Width * s), (int)(r.Height * s)));
        }
        Add(TabsRow);
        Add(Search);
        InputNonClientPointerSource.GetForWindowId(AppWindow.Id).SetRegionRects(NonClientRegionKind.Passthrough, rects.ToArray());
    }

    // ---------- Navigation ----------

    public void ShowHome()
    {
        _active = null;
        Home.Visibility = Visibility.Visible;
        Editors.Visibility = Visibility.Collapsed;
        Search.Visibility = Visibility.Visible;
        TitleFill.Visibility = Visibility.Collapsed;
        Home.Refresh();
        Title = "ExoPdf";
        RefreshTabs();
    }

    private void Activate(DocTab t)
    {
        _active = t;
        Home.Visibility = Visibility.Collapsed;
        Editors.Visibility = Visibility.Visible;
        foreach (var o in _tabs) o.View.Visibility = o == t ? Visibility.Visible : Visibility.Collapsed;
        Search.Visibility = Visibility.Collapsed;
        TitleFill.Visibility = Visibility.Visible;
        Title = $"{t.Name} - ExoPdf";
        RefreshTabs();
        t.View.Focus(FocusState.Programmatic);
    }

    private void RefreshTabs()
    {
        AppName.Visibility = _tabs.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        NewTab.Visibility = _tabs.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
        foreach (var t in _tabs) TabVisual.Style(t.Header, t == _active, Root);
        UpdateDragRegions();
    }

    private async void OnClosing(AppWindow sender, AppWindowClosingEventArgs args)
    {
        if (_closeConfirmed) return;
        var dirty = _tabs.Where(t => t.Doc.Dirty).ToList();
        if (dirty.Count == 0) return;
        args.Cancel = true;
        foreach (var t in dirty)
        {
            Activate(t);
            var choice = await Dialogs.SaveChanges(Root, t.Name);
            if (choice == null) return;
            if (choice == true && !await t.View.Save()) return;
        }
        _closeConfirmed = true;
        Close();
    }

    /// Closes a tab, asking about unsaved changes first. Returns false if the person cancels.
    public async Task<bool> CloseTab(DocTab t)
    {
        int i = _tabs.IndexOf(t);
        if (i < 0) return true;
        if (t.Doc.Dirty)
        {
            Activate(t);
            var choice = await Dialogs.SaveChanges(Root, t.Name);
            if (choice == null) return false;
            if (choice == true && !await t.View.Save()) return false;
            i = _tabs.IndexOf(t);
            if (i < 0) return true;
        }
        t.View.Remember();
        _tabs.RemoveAt(i);
        Tabs.Children.Remove(t.Header);
        Editors.Children.Remove(t.View);
        t.View.Close();
        t.Doc.Dispose();
        if (_active == t)
        {
            if (_tabs.Count == 0) ShowHome();
            else Activate(_tabs[Math.Min(i, _tabs.Count - 1)]);
        }
        else RefreshTabs();
        return true;
    }

    private void CycleTab(int dir)
    {
        if (_tabs.Count == 0) return;
        int i = _active == null ? (dir > 0 ? 0 : _tabs.Count - 1) : (_tabs.IndexOf(_active) + dir + _tabs.Count) % _tabs.Count;
        Activate(_tabs[i]);
    }

    // ---------- Opening files ----------

    private void OnOpenClick(object sender, RoutedEventArgs e) => _ = PickAndOpen();

    public async Task PickAndOpen()
    {
        var picker = new FileOpenPicker { SuggestedStartLocation = PickerLocationId.DocumentsLibrary, ViewMode = PickerViewMode.List };
        picker.FileTypeFilter.Add(".pdf");
        foreach (var e in Books.Extensions) picker.FileTypeFilter.Add(e);
        WinRT.Interop.InitializeWithWindow.Initialize(picker, Hwnd);
        var files = await picker.PickMultipleFilesAsync();
        foreach (var f in files) await OpenPath(f.Path);
    }

    public async Task<EditorView?> OpenPath(string path, int page = -1)
    {
        try { path = Path.GetFullPath(path); } catch { }
        var existing = _tabs.FirstOrDefault(t => string.Equals(t.Doc.Path, path, StringComparison.OrdinalIgnoreCase));
        if (existing != null)
        {
            Activate(existing);
            if (page >= 0) existing.View.GoToPage(page);
            return existing.View;
        }
        if (!File.Exists(path))
        {
            Toast($"{Path.GetFileName(path)} isn't there any more. It may have been moved or deleted.");
            return null;
        }
        // eBooks and comics open in a reader window of their own.
        if (Books.IsBookFile(path) || Books.Detect(path) is BookFormat.Epub or BookFormat.Comic)
        {
            new BookWindow(this, path).Activate();
            return null;
        }

        PdfDoc? doc = null;
        string? password = null;
        while (doc == null)
        {
            try { doc = await PdfDoc.OpenAsync(path, password); }
            catch (PasswordNeededException ex)
            {
                password = await AskPassword(Path.GetFileName(path), ex.Wrong);
                if (password == null) return null;
            }
            catch (Exception ex) when (ex is InvalidDataException or IOException or UnauthorizedAccessException)
            {
                Toast(ex is InvalidDataException ? $"{Path.GetFileName(path)}: {ex.Message}" : $"Couldn't read {Path.GetFileName(path)}: {ex.Message}");
                return null;
            }
        }

        var recent = Store.Touch(path, doc.PageCount, doc.FileSize);
        var view = new EditorView(doc, recent, this);
        var tab = new DocTab { Doc = doc, View = view, Recent = recent };
        view.Attach(tab);
        tab.Header = TabVisual.Create(tab.Name, () => Activate(tab), () => _ = CloseTab(tab));
        _tabs.Add(tab);
        Tabs.Children.Add(tab.Header);
        Editors.Children.Add(view);
        Activate(tab);
        view.GoToPage(page >= 0 ? page : Math.Clamp(recent.LastPage, 0, doc.PageCount - 1));
        // Protected files stay out of the search index and preview cache.
        if (!doc.Encrypted) _ = Library.Index(doc);
        return view;
    }

    public async Task<string?> AskPassword(string name, bool wrong)
    {
        var box = new PasswordBox { PlaceholderText = "Password", HorizontalAlignment = HorizontalAlignment.Stretch };
        var panel = new StackPanel { Spacing = 10 };
        panel.Children.Add(new TextBlock
        {
            Text = wrong ? "That password didn't work. Try again." : $"{name} is protected. Enter its password to open it.",
            TextWrapping = TextWrapping.Wrap,
        });
        panel.Children.Add(box);
        var dlg = new ContentDialog
        {
            XamlRoot = Root.XamlRoot,
            Title = "Password needed",
            Content = panel,
            PrimaryButtonText = "Open",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Primary,
            RequestedTheme = Root.ActualTheme,
            FontFamily = Theme.Font("Ui"),
        };
        return await dlg.ShowAsync() == ContentDialogResult.Primary ? box.Password : null;
    }

    // ---------- Drag and drop ----------

    private void OnDragOver(object sender, DragEventArgs e)
    {
        if (!e.DataView.Contains(StandardDataFormats.StorageItems)) return;
        e.AcceptedOperation = DataPackageOperation.Copy;
        e.DragUIOverride.Caption = "Open in ExoPdf";
        e.DragUIOverride.IsGlyphVisible = false;
        DropHint.Visibility = Visibility.Visible;
    }

    private async void OnDrop(object sender, DragEventArgs e)
    {
        DropHint.Visibility = Visibility.Collapsed;
        if (!e.DataView.Contains(StandardDataFormats.StorageItems)) return;
        var items = await e.DataView.GetStorageItemsAsync();
        var files = items.OfType<StorageFile>().ToList();
        var pdfs = files.Where(f => f.FileType.Equals(".pdf", StringComparison.OrdinalIgnoreCase) || Books.IsBookFile(f.Path)).ToList();
        var images = files.Where(f => Imaging.IsImageFile(f.Path)).Select(f => f.Path).ToList();
        var office = files.Where(f => Office.AppFor(f.Path) != null).Select(f => f.Path).ToList();
        foreach (var f in pdfs) await OpenPath(f.Path);
        if (images.Count > 0) await Tools.ImagesToPdf(images);
        if (office.Count > 0) await Tools.OfficeToPdf(office);
        if (pdfs.Count + images.Count + office.Count < items.Count) Toast("Some of those files aren't PDFs, eBooks, comics, images or Office documents, so they were left out.");
    }

    // ---------- Search (Ctrl K) ----------

    private void OnSearchChanged(AutoSuggestBox sender, AutoSuggestBoxTextChangedEventArgs args)
    {
        if (args.Reason == AutoSuggestionBoxTextChangeReason.SuggestionChosen) return;
        var hits = Library.Search(sender.Text);
        sender.ItemsSource = hits.Count > 0 ? hits : string.IsNullOrWhiteSpace(sender.Text) ? null
            : new List<SearchHit> { new("No matches", "Searches the names and text of files you've opened", "", -1) };
    }

    private void OnSearchChosen(AutoSuggestBox sender, AutoSuggestBoxSuggestionChosenEventArgs args) { }

    private void OnSearchSubmitted(AutoSuggestBox sender, AutoSuggestBoxQuerySubmittedEventArgs args)
    {
        var hit = args.ChosenSuggestion as SearchHit ?? Library.Search(args.QueryText).FirstOrDefault();
        if (hit == null || hit.Path.Length == 0) return;
        sender.Text = "";
        sender.ItemsSource = null;
        _ = OpenPath(hit.Path, hit.Page);
    }

    // ---------- Keyboard ----------

    private void AddShortcuts()
    {
        void Key(VirtualKey k, VirtualKeyModifiers m, Action a)
        {
            var acc = new KeyboardAccelerator { Key = k, Modifiers = m };
            acc.Invoked += (_, e) => { e.Handled = true; a(); };
            Shell.KeyboardAccelerators.Add(acc);
        }
        var ctrl = VirtualKeyModifiers.Control;
        Key(VirtualKey.O, ctrl, () => _ = PickAndOpen());
        Key(VirtualKey.W, ctrl, () => { if (_active != null) _ = CloseTab(_active); });
        Key(VirtualKey.F4, ctrl, () => { if (_active != null) _ = CloseTab(_active); });
        Key(VirtualKey.N, ctrl, () => _ = Tools.NewBlank());
        Key(VirtualKey.Tab, ctrl, () => CycleTab(1));
        Key(VirtualKey.Tab, ctrl | VirtualKeyModifiers.Shift, () => CycleTab(-1));
        Key(VirtualKey.K, ctrl, () => { if (_active != null) ShowHome(); Search.Focus(FocusState.Keyboard); });
        Key(VirtualKey.H, ctrl | VirtualKeyModifiers.Shift, ShowHome);
        Shell.KeyboardAcceleratorPlacementMode = KeyboardAcceleratorPlacementMode.Hidden;
    }

    // ---------- Messages ----------

    private Grid? _busy;
    private TextBlock? _busyText;

    /// Shows a working overlay with a message, or hides it when <paramref name="text"/> is null.
    /// Read mode: the window fills the screen and the title bar with its tabs steps aside.
    public void SetFullScreen(bool on)
    {
        AppWindow.SetPresenter(on ? AppWindowPresenterKind.FullScreen : AppWindowPresenterKind.Overlapped);
        Root.RowDefinitions[0].Height = new GridLength(on ? 0 : 48);
        TitleBar.Visibility = on ? Visibility.Collapsed : Visibility.Visible;
    }

    public void SetBusy(string? text)
    {
        if (text == null) { if (_busy != null) _busy.Visibility = Visibility.Collapsed; return; }
        if (_busy == null)
        {
            _busyText = new TextBlock { FontSize = 14, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, VerticalAlignment = VerticalAlignment.Center, Foreground = new SolidColorBrush(Colors.White) };
            var card = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 14 };
            card.Children.Add(new ProgressRing { IsActive = true, Width = 22, Height = 22, Foreground = new SolidColorBrush(Colors.White) });
            card.Children.Add(_busyText);
            _busy = new Grid { Background = new SolidColorBrush(Color.FromArgb(90, 0, 0, 0)) };
            _busy.Children.Add(new Border
            {
                Background = (Brush)Application.Current.Resources["Chrome"], CornerRadius = new CornerRadius(12), Padding = new Thickness(22, 16, 22, 16),
                HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center, Child = card,
            });
            Grid.SetRowSpan(_busy, 2);
            Root.Children.Add(_busy);
        }
        _busyText!.Text = text;
        _busy.Visibility = Visibility.Visible;
    }

    public void Toast(string text)
    {
        SnackText.Text = text;
        Snack.Visibility = Visibility.Visible;
        _snackTimer.Stop();
        _snackTimer.Start();
    }
}

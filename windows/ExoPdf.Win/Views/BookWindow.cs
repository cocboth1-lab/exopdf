using System;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices.WindowsRuntime;
using System.Threading.Tasks;
using ExoPdf.Data;
using ExoPdf.Pdf;
using ExoPdf.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.Web.WebView2.Core;
using Windows.Storage.Pickers;
using Windows.Storage.Streams;

namespace ExoPdf.Views;

/// Reads an EPUB or a comic book archive in its own window, and turns it into a PDF.
public sealed class BookWindow : Window
{
    private readonly MainWindow _host;
    private readonly string _path;
    private readonly Grid _root = new();
    private readonly TextBlock _status = new() { VerticalAlignment = VerticalAlignment.Center, Opacity = 0.75 };
    private readonly Button _toPdf = new();
    private ComicBook? _comic;
    private EpubBook? _epub;
    private WebView2? _web;
    private FlipView? _flip;
    private string? _unpacked;
    private string _title;
    private double _size = Store.State.BookTextSize;

    public BookWindow(MainWindow host, string path, bool convertNow = false)
    {
        _host = host;
        _path = path;
        _title = Path.GetFileNameWithoutExtension(path);
        Title = _title + " - ExoPdf";
        Content = _root;
        _root.Loaded += async (_, _) => { await Load(); if (convertNow) await ToPdf(); };
        Closed += (_, _) => Cleanup();
        Build();
    }

    private IntPtr Hwnd => WinRT.Interop.WindowNative.GetWindowHandle(this);

    private void Build()
    {
        _root.Background = Theme.Brush(_host.Scope, "Bg");
        _root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        _root.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
        var bar = new Grid { Padding = new Thickness(14, 10, 14, 10), ColumnSpacing = 8 };
        bar.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        for (int i = 0; i < 4; i++) bar.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var title = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 12, VerticalAlignment = VerticalAlignment.Center };
        title.Children.Add(Theme.Icon(Ph.BookOpen, 20));
        title.Children.Add(new TextBlock { Text = _title, FontFamily = Theme.Font("Ui"), FontSize = 15, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, VerticalAlignment = VerticalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis });
        title.Children.Add(_status);
        bar.Children.Add(title);
        Button Small(string glyph, string tip, Action a)
        {
            var b = new Button { Content = Theme.Icon(glyph, 16), Style = (Style)Application.Current.Resources["Plain"] };
            ToolTipService.SetToolTip(b, tip);
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(b, tip);
            b.Click += (_, _) => a();
            return b;
        }
        var smaller = Small(Ph.Minus, "Smaller text", () => SetSize(_size - 1));
        var bigger = Small(Ph.Plus, "Bigger text", () => SetSize(_size + 1));
        Grid.SetColumn(smaller, 1); Grid.SetColumn(bigger, 2);
        smaller.Visibility = bigger.Visibility = Visibility.Collapsed;
        smaller.Tag = bigger.Tag = "epub";
        bar.Children.Add(smaller); bar.Children.Add(bigger);
        var label = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        label.Children.Add(Theme.Icon(Ph.FilePdf, 16));
        label.Children.Add(new TextBlock { Text = "To PDF", FontFamily = Theme.Font("Ui") });
        _toPdf.Content = label;
        _toPdf.Style = (Style)Application.Current.Resources["Primary"];
        _toPdf.IsEnabled = false;
        _toPdf.Click += async (_, _) => await ToPdf();
        Grid.SetColumn(_toPdf, 4);
        bar.Children.Add(_toPdf);
        _root.Children.Add(bar);
    }

    private async Task Load()
    {
        _status.Text = "Opening…";
        try
        {
            var format = await Task.Run(() => Books.Detect(_path));
            if (format == BookFormat.Comic)
            {
                _comic = await Task.Run(() => ComicBook.Open(_path));
                ShowComic();
                Store.Touch(_path, _comic.Pages.Count, new FileInfo(_path).Length);
            }
            else if (format == BookFormat.Epub)
            {
                _epub = await Task.Run(() => EpubBook.Open(_path));
                if (_epub.Title != null) { _title = _epub.Title; Title = _title + " - ExoPdf"; }
                _unpacked = Path.Combine(Path.GetTempPath(), "ExoPdf-book-" + Guid.NewGuid().ToString("N"));
                string page = await Task.Run(() => _epub.WriteReadingPage(_unpacked));
                await ShowEpub(page);
                Store.Touch(_path, _epub.Chapters.Count, new FileInfo(_path).Length);
            }
            else throw new InvalidDataException("This file isn't an eBook or comic ExoPdf can read.");
            _toPdf.IsEnabled = true;
        }
        catch (Exception ex)
        {
            _status.Text = "";
            Show(new TextBlock { Text = ex.Message, Margin = new Thickness(24), TextWrapping = TextWrapping.Wrap, FontFamily = Theme.Font("Ui") });
        }
    }

    private void Show(UIElement e)
    {
        Grid.SetRow((FrameworkElement)e, 1);
        _root.Children.Add(e);
    }

    // ---------- Comics ----------

    private void ShowComic()
    {
        var c = _comic!;
        _flip = new FlipView { Background = new SolidColorBrush(Microsoft.UI.Colors.Black) };
        for (int i = 0; i < c.Pages.Count; i++)
        {
            var scroller = new ScrollViewer
            {
                ZoomMode = ZoomMode.Enabled, MinZoomFactor = 1, MaxZoomFactor = 5,
                HorizontalScrollBarVisibility = ScrollBarVisibility.Auto, VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
                HorizontalScrollMode = ScrollMode.Auto, VerticalScrollMode = ScrollMode.Auto,
            };
            scroller.HorizontalContentAlignment = HorizontalAlignment.Center;
            scroller.VerticalContentAlignment = VerticalAlignment.Center;
            var image = new Image { Stretch = Stretch.Uniform, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center };
            scroller.Content = image;
            // Fit the page to the window at zoom 1; pinch or Ctrl+wheel zooms in.
            scroller.SizeChanged += (_, e) => { image.MaxWidth = e.NewSize.Width; image.MaxHeight = e.NewSize.Height; };
            _flip.Items.Add(scroller);
        }
        _flip.SelectionChanged += async (_, _) => await Around(_flip.SelectedIndex);
        Show(_flip);
        int start = Math.Clamp(Store.Find(_path)?.LastPage ?? 0, 0, Math.Max(0, c.Pages.Count - 1));
        _flip.SelectedIndex = start;
        _ = Around(start);
    }

    private async Task Around(int index)
    {
        if (_comic == null || index < 0) return;
        _status.Text = $"Page {index + 1} of {_comic.Pages.Count}";
        if (Store.Find(_path) is { } rec && rec.LastPage != index) { rec.LastPage = index; Store.Save(); }
        for (int i = Math.Max(0, index - 1); i <= Math.Min(_comic.Pages.Count - 1, index + 1); i++)
        {
            if (_flip!.Items[i] is not ScrollViewer { Content: Image img } || img.Source != null) continue;
            byte[] bytes = await Task.Run(() => _comic.Read(i));
            var bmp = new BitmapImage();
            using var ras = new InMemoryRandomAccessStream();
            await ras.WriteAsync(bytes.AsBuffer());
            ras.Seek(0);
            try { await bmp.SetSourceAsync(ras); img.Source = bmp; } catch { /* a page Windows can't decode stays empty */ }
        }
    }

    // ---------- EPUB ----------

    private async Task ShowEpub(string page)
    {
        _web = new WebView2();
        Show(_web);
        var env = await CoreWebView2Environment.CreateWithOptionsAsync(null, Path.Combine(Store.Root, "WebView2"), new CoreWebView2EnvironmentOptions());
        await _web.EnsureCoreWebView2Async(env);
        _web.CoreWebView2.Settings.AreDevToolsEnabled = false;
        _web.CoreWebView2.Settings.IsStatusBarEnabled = false;
        // Links to the web open in the browser, not inside the book.
        _web.CoreWebView2.NewWindowRequested += (s, a) => { a.Handled = true; _ = Windows.System.Launcher.LaunchUriAsync(new Uri(a.Uri)); };
        _web.CoreWebView2.NavigationCompleted += (_, _) => SetSize(_size);
        _web.Source = new Uri(page);
        foreach (var b in ((Grid)_root.Children[0]).Children.OfType<Button>().Where(b => (string?)b.Tag == "epub")) b.Visibility = Visibility.Visible;
        _status.Text = $"{_epub!.Chapters.Count} chapters";
    }

    private void SetSize(double size)
    {
        _size = Math.Clamp(size, 12, 32);
        if (Store.State.BookTextSize != _size) { Store.State.BookTextSize = _size; Store.Save(); }
        _ = _web?.CoreWebView2?.ExecuteScriptAsync($"document.documentElement.style.setProperty('--exo-size','{_size:0}px')");
    }

    // ---------- To PDF ----------

    private async Task ToPdf()
    {
        if (_comic == null && _web?.CoreWebView2 == null) return;
        // The main window's save dialog: pickers owned by this second window don't appear.
        string? target = await _host.Tools.SaveAs(_title, ".pdf", "PDF");
        if (target == null) return;
        _toPdf.IsEnabled = false;
        string before = _status.Text;
        try
        {
            if (_comic != null)
            {
                var bytes = await Books.ComicToPdfAsync(_comic, s => DispatcherQueue.TryEnqueue(() => _status.Text = s));
                await File.WriteAllBytesAsync(target, bytes);
            }
            else
            {
                _status.Text = "Making the PDF…";
                var s = _web!.CoreWebView2.Environment.CreatePrintSettings();
                s.PageWidth = 5.83; s.PageHeight = 8.27;            // A5, inches
                s.MarginTop = s.MarginBottom = s.MarginLeft = s.MarginRight = 0;   // the page sets its own margins
                s.ShouldPrintHeaderAndFooter = false;
                s.ShouldPrintBackgrounds = true;
                if (!await _web.CoreWebView2.PrintToPdfAsync(target, s)) throw new IOException("The PDF couldn't be written.");
            }
            _status.Text = before;
            Activate();
            await _host.OpenPath(target);
        }
        catch (Exception ex)
        {
            _status.Text = "Couldn't make the PDF: " + ex.Message;
        }
        finally { _toPdf.IsEnabled = true; }
    }

    private void Cleanup()
    {
        _comic?.Dispose();
        _epub?.Dispose();
        try { _web?.Close(); } catch { }
        if (_unpacked != null) try { Directory.Delete(_unpacked, true); } catch { }
    }
}

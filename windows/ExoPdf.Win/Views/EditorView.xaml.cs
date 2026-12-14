using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Numerics;
using System.Threading.Tasks;
using ExoPdf.Data;
using ExoPdf.Pdf;
using ExoPdf.UI;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Windows.ApplicationModel.DataTransfer;
using Windows.Storage;
using Windows.Storage.Pickers;
using Windows.System;
using DispatcherQueueTimer = Microsoft.UI.Dispatching.DispatcherQueueTimer;

namespace ExoPdf.Views;

public sealed partial class EditorView : UserControl
{
    private sealed class PageSlot
    {
        public required int Index;
        public required Grid Frame;
        public required Image Image;
        public required Microsoft.UI.Xaml.Controls.Canvas Overlay;
        public double Rendered;   // pixels per point of the bitmap shown, 0 = none
        public bool Queued;
    }

    private sealed class ThumbSlot
    {
        public required Border Frame;
        public required Image Image;
        public bool Rendered;
    }

    private const double Dip = 96.0 / 72.0;
    private const double MinZoom = 0.1, MaxZoom = 8.0;
    private const double MaxPixels = 36_000_000;

    private readonly PdfDoc _doc;
    private readonly Recent _recent;
    private readonly MainWindow _host;
    private readonly List<PageSlot> _pages = [];
    private readonly List<ThumbSlot> _thumbs = [];
    private readonly DispatcherQueueTimer _renderTimer;
    private readonly DispatcherQueueTimer _thumbTimer;
    private double _zoom = 1;
    private bool _zoomSet;
    private int _current = -1;
    private int _pendingPage = -1;
    private bool _pumping;
    private bool _closed;
    private bool _sliderSync;
    private string _mode = "edit";
    private string _tool = "select";
    private double Z => _zoom * Dip;

    public EditorView(PdfDoc doc, Recent recent, MainWindow host)
    {
        _doc = doc;
        _recent = recent;
        _host = host;
        InitializeComponent();

        _renderTimer = DispatcherQueue.CreateTimer();
        _renderTimer.Interval = TimeSpan.FromMilliseconds(90);
        _renderTimer.IsRepeating = false;
        _renderTimer.Tick += (_, _) => Schedule();
        _thumbTimer = DispatcherQueue.CreateTimer();
        _thumbTimer.Interval = TimeSpan.FromMilliseconds(120);
        _thumbTimer.IsRepeating = false;
        _thumbTimer.Tick += (_, _) => _ = RenderThumbs();

        BuildPages();
        BuildThumbs();
        BuildModes();
        BuildRail();
        BuildDetails();
        BuildMenus();
        BuildSideTabs();
        BuildLayoutMenu();

        Scroller.ViewChanged += (_, _) => { UpdateCurrent(); _renderTimer.Stop(); _renderTimer.Start(); };
        Scroller.SizeChanged += (_, e) =>
        {
            if (!_zoomSet && e.NewSize.Width > 0) { _zoomSet = true; SetZoom(FitWidth(), null); }
            _renderTimer.Stop(); _renderTimer.Start();
        };
        Scroller.AddHandler(PointerWheelChangedEvent, new PointerEventHandler(OnWheel), true);
        ThumbScroller.ViewChanged += (_, _) => { _thumbTimer.Stop(); _thumbTimer.Start(); };
        ThumbScroller.SizeChanged += (_, _) => { _thumbTimer.Stop(); _thumbTimer.Start(); };
        ActualThemeChanged += (_, _) => { BuildModes(); BuildRail(); HighlightThumb(); ApplyEdges(); BuildSideTabs(); };
        Loaded += (_, _) => { ApplyEdges(); BuildModes(); BuildRail(); BuildDetails(); HighlightThumb(); BuildPanel(); UpdateState(); };
        AddShortcuts();
        InitEditing();
    }

    // ---------- Layout ----------

    private void BuildPages()
    {
        for (int i = 0; i < _doc.PageCount; i++)
        {
            var img = new Image { Stretch = Stretch.Fill };
            var frame = new Grid
            {
                Background = new SolidColorBrush(Microsoft.UI.Colors.White),
                HorizontalAlignment = HorizontalAlignment.Center,
            };
            var overlay = new Microsoft.UI.Xaml.Controls.Canvas { Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent) };
            frame.Children.Add(img);
            frame.Children.Add(overlay);
            frame.Shadow = new ThemeShadow();
            frame.Translation = new Vector3(0, 0, 18);
            _pages.Add(new PageSlot { Index = i, Frame = frame, Image = img, Overlay = overlay });
            HookOverlay(overlay, i);
        }
        ArrangeRows();
        ApplySizes();
    }

    // ---------- Page layout: one page per row, or two side by side ----------

    private string _layout = "single";   // single, two, cover
    private List<int[]> _rows = [];
    private const double RowGap = 18;

    /// Puts page frames in rows: one per row, pairs, or pairs after a cover page on its own.
    private void ArrangeRows()
    {
        foreach (var child in PagesPanel.Children.OfType<StackPanel>()) child.Children.Clear();
        PagesPanel.Children.Clear();
        _rows = [];
        int n = _pages.Count, i = 0;
        if (_layout == "cover" && n > 0) { _rows.Add([0]); i = 1; }
        while (i < n)
        {
            if (_layout == "single" || i + 1 >= n) { _rows.Add([i]); i++; }
            else { _rows.Add([i, i + 1]); i += 2; }
        }
        foreach (var r in _rows)
        {
            var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = RowGap, HorizontalAlignment = HorizontalAlignment.Center };
            foreach (var k in r) row.Children.Add(_pages[k].Frame);
            PagesPanel.Children.Add(row);
        }
    }

    private int RowOf(int page)
    {
        for (int r = 0; r < _rows.Count; r++) if (Array.IndexOf(_rows[r], page) >= 0) return r;
        return Math.Max(0, _rows.Count - 1);
    }

    private double RowHeight(int r) => _rows.Count == 0 ? 0 : _rows[r].Max(k => _pages[k].Frame.Height);

    private double RowTop(int r)
    {
        double y = PadTop;
        for (int k = 0; k < r; k++) y += RowHeight(k) + PagesPanel.Spacing;
        return y;
    }

    /// The row at a vertical position in the scroll content, and how far into it (0..1).
    private (int Row, double Into) RowAt(double y)
    {
        double top = PadTop;
        for (int r = 0; r < _rows.Count; r++)
        {
            double h = RowHeight(r);
            if (y < top + h + PagesPanel.Spacing || r == _rows.Count - 1) return (r, (y - top) / Math.Max(1, h));
            top += h + PagesPanel.Spacing;
        }
        return (0, 0);
    }

    public void SetLayout(string layout)
    {
        if (layout == _layout) return;
        int keep = Math.Max(0, _current);
        _layout = layout;
        ArrangeRows();
        PagesPanel.UpdateLayout();
        SetZoom(FitWidth(), null);
        GoToPage(keep);
        Schedule();
    }

    private void ApplySizes()
    {
        for (int i = 0; i < _pages.Count; i++)
        {
            var (w, h) = _doc.Sizes[i];
            _pages[i].Frame.Width = Math.Max(1, Math.Round(w * _zoom * Dip));
            _pages[i].Frame.Height = Math.Max(1, Math.Round(h * _zoom * Dip));
        }
    }

    /// A hairline round each page in Light, where the shadow alone is too faint.
    private void ApplyEdges()
    {
        var bench = new RadialGradientBrush
        {
            Center = new Windows.Foundation.Point(0.5, 0.35), GradientOrigin = new Windows.Foundation.Point(0.5, 0.35),
            RadiusX = 0.72, RadiusY = 0.72,
        };
        bench.GradientStops.Add(new GradientStop { Color = Theme.Color(this, "BenchGlowColor"), Offset = 0 });
        bench.GradientStops.Add(new GradientStop { Color = Theme.Color(this, "BenchColor"), Offset = 1 });
        Canvas.Background = bench;
        var edge = Theme.Brush(this, "PageEdge");
        var t = new Thickness(ActualTheme == ElementTheme.Dark ? 0 : 1);
        foreach (var p in _pages) { p.Frame.BorderBrush = edge; p.Frame.BorderThickness = t; }
    }

    private double PadTop => PagesPanel.Padding.Top;

    /// Top of page i (its row) inside the scroll content, in DIPs.
    private double TopOf(int i) => RowTop(RowOf(i));

    private double FitWidth()
    {
        // Fit the most common page width, so one landscape page doesn't shrink the rest.
        double maxW = _doc.Sizes.Count == 0 ? 595
            : _doc.Sizes.GroupBy(s => Math.Round(s.W)).OrderByDescending(g => g.Count()).First().Key;
        double avail = Scroller.ViewportWidth > 0 ? Scroller.ViewportWidth : Scroller.ActualWidth;
        int across = _layout == "single" ? 1 : 2;
        return Math.Clamp((avail - 120 - (across - 1) * RowGap) / (across * maxW * Dip), MinZoom, across == 1 ? 1.0 : 1.4);
    }

    private double FitPage()
    {
        var (w, h) = _doc.Sizes[Math.Max(0, _current)];
        int across = _layout == "single" ? 1 : 2;
        double fw = (Scroller.ViewportWidth - 80 - (across - 1) * RowGap) / (across * w * Dip), fh = (Scroller.ViewportHeight - 52) / (h * Dip);
        return Math.Clamp(Math.Min(fw, fh), MinZoom, MaxZoom);
    }

    // ---------- Zoom ----------

    /// Changes zoom keeping the document point under <paramref name="anchor"/> (viewport coords) still.
    private void SetZoom(double z, Windows.Foundation.Point? anchor)
    {
        z = Math.Clamp(z, MinZoom, MaxZoom);
        double old = _zoom;
        var a = anchor ?? new Windows.Foundation.Point(Scroller.ViewportWidth / 2, Scroller.ViewportHeight / 2);

        // Where the anchor sits now: row k, offset inside it.
        double cy = Scroller.VerticalOffset + a.Y;
        var (k, inPage) = RowAt(cy);
        double cx = Scroller.HorizontalOffset + a.X;
        double fracX = Scroller.ExtentWidth > 0 ? cx / Scroller.ExtentWidth : 0.5;

        _zoom = z;
        ApplySizes();
        PagesPanel.UpdateLayout();
        if (_pages.Count > 0)
        {
            double ny = RowTop(k) + inPage * RowHeight(k) - a.Y;
            double nx = fracX * Scroller.ExtentWidth - a.X;
            Scroller.ChangeView(Math.Max(0, nx), Math.Max(0, ny), null, true);
        }
        _ = old;
        _sliderSync = true;
        ZoomSlider.Value = Math.Log(z / MinZoom) / Math.Log(MaxZoom / MinZoom) * 100;
        _sliderSync = false;
        ZoomLabel.Text = $"{Math.Round(z * 100)}%";
        StatusZoom.Text = $"Zoom {Math.Round(z * 100)}%";
        UpdateOverlays();
        _renderTimer.Stop();
        _renderTimer.Start();
    }

    private void OnWheel(object sender, PointerRoutedEventArgs e)
    {
        if (!e.KeyModifiers.HasFlag(VirtualKeyModifiers.Control)) return;
        var p = e.GetCurrentPoint(Scroller);
        int delta = p.Properties.MouseWheelDelta;
        SetZoom(_zoom * Math.Pow(1.1, delta / 120.0), p.Position);
        e.Handled = true;
    }

    private void OnZoomIn(object sender, RoutedEventArgs e) => SetZoom(Step(+1), null);
    private void OnZoomOut(object sender, RoutedEventArgs e) => SetZoom(Step(-1), null);

    private static readonly double[] Stops = [0.1, 0.25, 0.33, 0.5, 0.67, 0.75, 0.9, 1, 1.1, 1.25, 1.5, 1.75, 2, 2.5, 3, 4, 5, 6, 8];
    private double Step(int dir) => dir > 0
        ? Stops.FirstOrDefault(s => s > _zoom + 0.005, MaxZoom)
        : Stops.LastOrDefault(s => s < _zoom - 0.005, MinZoom);

    private void OnZoomSlider(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
    {
        if (_sliderSync || !_zoomSet) return;
        SetZoom(MinZoom * Math.Pow(MaxZoom / MinZoom, e.NewValue / 100), null);
    }

    // ---------- Rendering ----------

    private (int First, int Last) VisibleRange()
    {
        double y0 = Scroller.VerticalOffset, y1 = y0 + Math.Max(1, Scroller.ViewportHeight);
        int first = -1, last = -1;
        double top = PadTop;
        for (int r = 0; r < _rows.Count; r++)
        {
            double bottom = top + RowHeight(r);
            if (bottom >= y0 && top <= y1) { if (first < 0) first = _rows[r][0]; last = _rows[r][^1]; }
            else if (top > y1) break;
            top = bottom + PagesPanel.Spacing;
        }
        if (first < 0) first = last = Math.Clamp(_current, 0, Math.Max(0, _pages.Count - 1));
        return (first, last);
    }

    private void Schedule()
    {
        if (_closed || _pages.Count == 0 || XamlRoot == null) return;
        var (first, last) = VisibleRange();
        double want = WantDensity();
        for (int i = 0; i < _pages.Count; i++)
        {
            var s = _pages[i];
            bool near = i >= first - 1 && i <= last + 1;
            bool keep = i >= first - 5 && i <= last + 5;
            if (!keep && s.Rendered > 0) { s.Image.Source = null; s.Rendered = 0; }
            s.Queued = near && Math.Abs(s.Rendered - want) > 0.01;
        }
        if (!_pumping) _ = Pump();
    }

    /// Pixels per PDF point that look sharp at the current zoom on this screen.
    private double WantDensity() => _zoom * Dip * (XamlRoot?.RasterizationScale ?? 1);

    private async Task Pump()
    {
        _pumping = true;
        try
        {
            while (!_closed)
            {
                var (first, last) = VisibleRange();
                int center = (first + last) / 2;
                var next = _pages.Where(p => p.Queued).OrderBy(p => (p.Index < first || p.Index > last) ? 1000 + Math.Abs(p.Index - center) : Math.Abs(p.Index - center)).FirstOrDefault();
                if (next == null) break;
                next.Queued = false;
                double d = WantDensity();
                var (w, h) = _doc.Sizes[next.Index];
                double dd = d;
                if (w * h * dd * dd > MaxPixels) dd = Math.Sqrt(MaxPixels / (w * h));
                int pw = (int)Math.Round(w * dd), ph = (int)Math.Round(h * dd);
                var img = await _doc.RenderAsync(next.Index, pw, ph);
                if (img == null || _closed) continue;
                next.Image.Source = Bitmaps.ToBitmap(img);
                next.Rendered = d;
            }
        }
        finally { _pumping = false; }
    }

    // ---------- Thumbnails ----------

    private void BuildThumbs()
    {
        for (int i = 0; i < _doc.PageCount; i++)
        {
            var (w, h) = _doc.Sizes[i];
            var img = new Image { Stretch = Stretch.Fill };
            var frame = new Border
            {
                Width = 94, Height = Math.Round(94 * h / Math.Max(1, w)),
                Background = new SolidColorBrush(Microsoft.UI.Colors.White),
                CornerRadius = new CornerRadius(2),
                BorderBrush = new SolidColorBrush(Windows.UI.Color.FromArgb(0x30, 0, 0, 0)),
                BorderThickness = new Thickness(1),
                Child = img,
            };
            var ring = new Border
            {
                CornerRadius = new CornerRadius(5), Padding = new Thickness(3), BorderThickness = new Thickness(2),
                BorderBrush = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
                Child = frame,
            };
            var label = new TextBlock { Text = (i + 1).ToString(), FontSize = 11, HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 2, 0, 6) };
            var stack = new StackPanel();
            stack.Children.Add(ring);
            stack.Children.Add(label);
            int index = i;
            var b = new Button { Style = (Style)Application.Current.Resources["Plain"], Content = stack, Padding = new Thickness(0), CornerRadius = new CornerRadius(6) };
            ToolTipService.SetToolTip(b, $"Page {i + 1}");
            b.Click += (_, _) => GoToPage(index);
            Thumbs.Children.Add(b);
            _thumbs.Add(new ThumbSlot { Frame = ring, Image = img });
        }
    }

    private bool _thumbBusy;

    private async Task RenderThumbs()
    {
        if (_thumbBusy || _closed || XamlRoot == null) return;
        _thumbBusy = true;
        try
        {
            double scale = XamlRoot.RasterizationScale;
            double y0 = ThumbScroller.VerticalOffset - 300, y1 = ThumbScroller.VerticalOffset + ThumbScroller.ViewportHeight + 300;
            for (int i = 0; i < _thumbs.Count && !_closed; i++)
            {
                var t = _thumbs[i];
                if (t.Rendered) continue;
                var pos = t.Frame.TransformToVisual(Thumbs).TransformPoint(default);
                if (pos.Y + t.Frame.ActualHeight < y0 || pos.Y > y1) continue;
                var (w, h) = _doc.Sizes[i];
                int pw = (int)(94 * scale), ph = (int)(94 * scale * h / Math.Max(1, w));
                var img = await _doc.RenderAsync(i, pw, Math.Clamp(ph, 8, 4000));
                if (img == null || _closed) continue;
                t.Image.Source = Bitmaps.ToBitmap(img);
                t.Rendered = true;
            }
        }
        finally { _thumbBusy = false; }
    }

    private void HighlightThumb()
    {
        for (int i = 0; i < _thumbs.Count; i++)
        {
            bool on = i == _current;
            _thumbs[i].Frame.BorderBrush = on ? (Brush)Application.Current.Resources["Cobalt"] : new SolidColorBrush(Microsoft.UI.Colors.Transparent);
            if (_thumbs[i].Frame.Parent is StackPanel sp && sp.Children[1] is TextBlock t)
            {
                t.Foreground = Theme.Brush(this, on ? "WbText" : "WbMuted");
                t.FontWeight = on ? FontWeights.SemiBold : FontWeights.Normal;
            }
        }
    }

    // ---------- Current page ----------

    private void UpdateCurrent()
    {
        if (_pages.Count == 0) return;
        double mid = Scroller.VerticalOffset + Scroller.ViewportHeight * 0.4;
        int cur = _rows.Count == 0 ? 0 : _rows[RowAt(mid).Row][0];
        if (cur == _current) return;
        _current = cur;
        StatusPage.Text = $"Page {cur + 1} of {_doc.PageCount}";
        var (w, h) = _doc.Sizes[cur];
        StatusPaper.Text = Fmt.Paper(w, h);
        HighlightThumb();
        BringThumbIntoView(cur);
    }

    private void BringThumbIntoView(int i)
    {
        if (i < 0 || i >= _thumbs.Count || ThumbScroller.ViewportHeight <= 0) return;
        var el = (FrameworkElement)Thumbs.Children[i];
        var pos = el.TransformToVisual(Thumbs).TransformPoint(default);
        double y0 = ThumbScroller.VerticalOffset, y1 = y0 + ThumbScroller.ViewportHeight;
        if (pos.Y < y0 || pos.Y + el.ActualHeight > y1)
            ThumbScroller.ChangeView(null, Math.Max(0, pos.Y - 14), null, false);
    }

    public void GoToPage(int i)
    {
        if (_pages.Count == 0) return;
        i = Math.Clamp(i, 0, _pages.Count - 1);
        if (!_zoomSet || Scroller.ViewportHeight <= 0)
        {
            _pendingPage = i;
            Scroller.SizeChanged -= ApplyPending;
            Scroller.SizeChanged += ApplyPending;
            return;
        }
        Scroller.ChangeView(null, Math.Max(0, TopOf(i) - 12), null, true);
    }

    private void ApplyPending(object sender, SizeChangedEventArgs e)
    {
        if (!_zoomSet || _pendingPage < 0) return;
        Scroller.SizeChanged -= ApplyPending;
        int p = _pendingPage;
        _pendingPage = -1;
        DispatcherQueue.TryEnqueue(() => { PagesPanel.UpdateLayout(); GoToPage(p); UpdateCurrent(); Schedule(); });
    }

    /// Remembers the page for "Pick up where you left off".
    public void Remember()
    {
        if (_current < 0) return;
        _recent.LastPage = _current;
        Store.Save();
    }

    public void Close()
    {
        _closed = true;
        CloseEditor(false);
        _renderTimer.Stop();
        _thumbTimer.Stop();
        foreach (var p in _pages) p.Image.Source = null;
        foreach (var t in _thumbs) t.Image.Source = null;
    }

    // ---------- Command bar ----------

    private void OnHome(object sender, RoutedEventArgs e) { Remember(); _host.ShowHome(); }

    private void BuildModes()
    {
        Modes.Children.Clear();
        (string Key, string Label)[] modes = [("edit", "Edit content"), ("annotate", "Annotate"), ("fill", "Fill & sign"), ("form", "Forms"), ("pages", "Pages")];
        foreach (var (key, label) in modes)
        {
            bool on = key == _mode;
            var b = new Button
            {
                Style = (Style)Application.Current.Resources["Plain"],
                Padding = new Thickness(13, 6, 13, 6), CornerRadius = new CornerRadius(8),
                Background = on ? Theme.Brush(this, "SegOn") : new SolidColorBrush(Microsoft.UI.Colors.Transparent),
                Foreground = Theme.Brush(this, on ? "SegOnText" : "WbMuted"),
                Content = new TextBlock { Text = label, FontSize = 13, FontWeight = FontWeights.SemiBold },
            };
            if (on && ActualTheme != ElementTheme.Dark)
            {
                b.Shadow = new ThemeShadow();
                b.Translation = new Vector3(0, 0, 2);
            }
            b.Click += (_, _) => SetMode(key);
            Modes.Children.Add(b);
        }
    }

    private void BuildRail()
    {
        Rail.Children.Clear();
        var tools = ToolsFor(_mode);
        foreach (var (key, label, glyph) in tools)
        {
            if (key == "")
            {
                Rail.Children.Add(new Border { Width = 30, Height = 1, Background = Theme.Brush(this, "WbLine"), Margin = new Thickness(0, 4, 0, 4) });
                continue;
            }
            bool on = key == _tool;
            var st = new StackPanel { Spacing = 3, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center };
            st.Children.Add(Theme.Icon(glyph, 20));
            st.Children.Add(new TextBlock { Text = label, FontSize = 10.5, HorizontalAlignment = HorizontalAlignment.Center });
            var b = new Button
            {
                Style = (Style)Application.Current.Resources["Plain"],
                Width = 48, Height = 50, CornerRadius = new CornerRadius(11),
                Background = on ? (Brush)Application.Current.Resources["Cobalt"] : new SolidColorBrush(Microsoft.UI.Colors.Transparent),
                Foreground = on ? new SolidColorBrush(Microsoft.UI.Colors.White) : Theme.Brush(this, "WbMuted"),
                Content = st,
            };
            ToolTipService.SetToolTip(b, label);
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(b, label);
            b.Click += (_, _) => SetTool(key);
            Rail.Children.Add(b);
        }
    }

    private void BuildDetails()
    {
        InspSub.Text = $"{Fmt.Pages(_doc.PageCount)}, {Fmt.Size(_doc.FileSize)}";
        void Row(string label, string value, bool wrap = false)
        {
            if (string.IsNullOrWhiteSpace(value)) return;
            var st = new StackPanel { Spacing = 3 };
            st.Children.Add(new TextBlock { Text = label, FontSize = 12, FontWeight = FontWeights.SemiBold, Foreground = Theme.Brush(this, "WbMuted") });
            st.Children.Add(new TextBlock
            {
                Text = value, FontSize = 13, Foreground = Theme.Brush(this, "WbText"),
                TextWrapping = wrap ? TextWrapping.Wrap : TextWrapping.NoWrap, TextTrimming = TextTrimming.CharacterEllipsis,
                IsTextSelectionEnabled = true,
            });
            Details.Children.Add(st);
        }
        Details.Children.Clear();
        Row("Title", _doc.Title, true);
        Row("Author", _doc.Author);
        var first = _doc.Sizes.FirstOrDefault();
        bool mixed = _doc.Sizes.Any(s => Math.Abs(s.W - first.W) > 1 || Math.Abs(s.H - first.H) > 1);
        Row("Page size", mixed ? "Mixed sizes" : Fmt.Paper(first.W, first.H));
        Row("Made with", _doc.Producer, true);
        Row("Protection", _doc.Restricted ? $"Limited by its owner: no {RestrictionText()}" : _doc.Encrypted ? "Opened with a password" : "None", true);
        Row("Location", Path.GetDirectoryName(_doc.Path) ?? "", true);
        var open = new HyperlinkButton { Content = "Show in folder", Padding = new Thickness(0), FontSize = 13 };
        open.Click += (_, _) => HomeView.ShowInFolder(_doc.Path);
        Details.Children.Add(open);
        // Themed rows need rebuilding when the theme flips.
        ActualThemeChanged -= RebuildDetails;
        ActualThemeChanged += RebuildDetails;
    }

    private void RebuildDetails(FrameworkElement sender, object args) => BuildDetails();

    private void BuildMenus()
    {
        var t = _host.Tools;
        var export = new MenuFlyout { Placement = Microsoft.UI.Xaml.Controls.Primitives.FlyoutPlacementMode.BottomEdgeAlignedRight };
        Add(export, "Save a copy as", Ph.FloppyDisk, () => _ = SaveCopy(), "Ctrl Shift S");
        export.Items.Add(new MenuFlyoutSeparator());
        Add(export, "Word document", Ph.FileDoc, () => _ = t.ToOffice(false, _doc));
        Add(export, "Excel workbook", Ph.FileXls, () => _ = t.ToOffice(true, _doc));
        Add(export, "Text file", Ph.FileText, () => _ = t.ToText(_doc));
        Add(export, "Page images (PNG)", Ph.Image, () => _ = t.ToImages(_doc));
        Add(export, "Copy this page's text", Ph.CopySimple, () => _ = CopyPageText());
        ExportBtn.Flyout = export;

        var more = new MenuFlyout { Placement = Microsoft.UI.Xaml.Controls.Primitives.FlyoutPlacementMode.BottomEdgeAlignedRight };
        Add(more, "Find and replace", Ph.MagnifyingGlass, () => StartTool("find"), "Ctrl F");
        Add(more, "Bookmarks", Ph.BookmarkSimple, () => StartTool("bookmarks"));
        Add(more, "Comments list", Ph.ChatCircleText, () => StartTool("comments"));
        more.Items.Add(new MenuFlyoutSeparator());
        Add(more, "Header and footer", Ph.Rows, () => StartTool("headerfooter"));
        Add(more, "Bates numbering", Ph.Hash, () => StartTool("bates"));
        Add(more, "Page numbers", Ph.ListNumbers, () => StartTool("numbers"));
        Add(more, "Watermark", Ph.Stamp, () => StartTool("watermark"));
        Add(more, "Background colour", Ph.PaintBucket, () => StartTool("background"));
        Add(more, "Resize pages", Ph.Resize, () => StartTool("resize"));
        Add(more, "Crop pages", Ph.Crop, () => StartTool("crop"));
        Add(more, "Read scanned text (OCR)", Ph.Scan, () => StartTool("ocr"));
        Add(more, "Flatten annotations and forms", Ph.Stack, () => StartTool("flatten"));
        more.Items.Add(new MenuFlyoutSeparator());
        Add(more, "Merge with other PDFs", Ph.ArrowsMerge, () => _ = t.Merge(_doc));
        Add(more, "Split", Ph.Scissors, () => _ = t.Split(_doc));
        Add(more, "Compress", Ph.ArrowsInSimple, () => _ = t.Compress(_doc));
        Add(more, _doc.Encrypted ? "Remove password" : "Password and limits", Ph.Lock, () => _ = t.Protect(_doc));
        Add(more, "Strip metadata", Ph.Info, () => _ = t.StripMetadata(_doc));
        more.Items.Add(new MenuFlyoutSeparator());
        Add(more, "Show in folder", Ph.ArrowSquareOut, () => HomeView.ShowInFolder(_doc.Path));
        Add(more, "Fit width", Ph.ArrowsOutLineHorizontal, () => SetZoom(FitWidth(), null), "Ctrl 0");
        Add(more, "Fit page", Ph.CornersOut, () => SetZoom(FitPage(), null));
        Add(more, "Actual size", Ph.FrameCorners, () => SetZoom(1, null), "Ctrl 1");
        Add(more, "Read mode", Ph.BookOpenText, () => SetReadMode(true), "F11");
        more.Items.Add(new MenuFlyoutSeparator());
        Add(more, "Close", Ph.X, () => _ = _host.CloseTab(_host_find()), "Ctrl W");
        MoreBtn.Flyout = more;

        var zoom = new MenuFlyout();
        Add(zoom, "Fit width", Ph.ArrowsOutLineHorizontal, () => SetZoom(FitWidth(), null), "Ctrl 0");
        Add(zoom, "Fit page", Ph.CornersOut, () => SetZoom(FitPage(), null));
        Add(zoom, "Actual size", Ph.FrameCorners, () => SetZoom(1, null), "Ctrl 1");
        foreach (var z in new[] { 0.5, 0.75, 1.5, 2.0 }) Add(zoom, $"{z * 100:0}%", "", () => SetZoom(z, null));
        ZoomLabelBtn.Flyout = zoom;
    }

    private DocTab _host_find() => _hostTab!;
    private DocTab? _hostTab;
    public void Attach(DocTab t) => _hostTab = t;

    private static void Add(MenuFlyout m, string text, string glyph, Action a, string? key = null)
    {
        var it = new MenuFlyoutItem { Text = text, KeyboardAcceleratorTextOverride = key ?? "" };
        if (glyph.Length > 0) it.Icon = Theme.Icon(glyph, 16);
        it.Click += (_, _) => a();
        m.Items.Add(it);
    }

    private async Task SaveCopy()
    {
        var picker = new FileSavePicker { SuggestedFileName = Path.GetFileNameWithoutExtension(_doc.Path) + " copy" };
        picker.FileTypeChoices.Add("PDF", [".pdf"]);
        WinRT.Interop.InitializeWithWindow.Initialize(picker, _host.Hwnd);
        var f = await picker.PickSaveFileAsync();
        if (f == null) return;
        try
        {
            await File.WriteAllBytesAsync(f.Path, await _doc.BytesAsync());
            _host.Toast($"Saved a copy as {f.Name}.");
        }
        catch (Exception ex) { _host.Toast($"Couldn't save the copy: {ex.Message}"); }
    }

    private async Task CopyPageText()
    {
        int p = Math.Max(0, _current);
        var text = await _doc.PageTextAsync(p);
        if (string.IsNullOrWhiteSpace(text))
        {
            _host.Toast($"Page {p + 1} has no text layer. Use Read scanned text (OCR) in the More menu first.");
            return;
        }
        var pkg = new DataPackage();
        pkg.SetText(text);
        Clipboard.SetContent(pkg);
        _host.Toast($"Copied the text of page {p + 1}.");
    }

    private async void OnShare(object sender, RoutedEventArgs e)
    {
        try
        {
            if (_doc.Dirty && !await Save()) return;
            var file = await StorageFile.GetFileFromPathAsync(_doc.Path);
            var dtm = DataTransferManagerInterop.GetForWindow(_host.Hwnd);
            void Handler(DataTransferManager s, DataRequestedEventArgs a)
            {
                a.Request.Data.Properties.Title = Path.GetFileName(_doc.Path);
                a.Request.Data.SetStorageItems([file]);
                s.DataRequested -= Handler;
            }
            dtm.DataRequested += Handler;
            DataTransferManagerInterop.ShowShareUIForWindow(_host.Hwnd);
        }
        catch (Exception ex) { _host.Toast($"Sharing isn't available: {ex.Message}"); }
    }

    // ---------- Keyboard ----------

    private void AddShortcuts()
    {
        void Key(VirtualKey k, VirtualKeyModifiers m, Action a)
        {
            var acc = new KeyboardAccelerator { Key = k, Modifiers = m };
            acc.Invoked += (_, e) => { if (Visibility != Visibility.Visible) return; e.Handled = true; a(); };
            KeyboardAccelerators.Add(acc);
        }
        var c = VirtualKeyModifiers.Control;
        Key((VirtualKey)187, c, () => SetZoom(Step(+1), null));   // =/+
        Key(VirtualKey.Add, c, () => SetZoom(Step(+1), null));
        Key((VirtualKey)189, c, () => SetZoom(Step(-1), null));   // -
        Key(VirtualKey.Subtract, c, () => SetZoom(Step(-1), null));
        Key(VirtualKey.Number0, c, () => SetZoom(FitWidth(), null));
        Key(VirtualKey.NumberPad0, c, () => SetZoom(FitWidth(), null));
        Key(VirtualKey.Number1, c, () => SetZoom(1, null));
        Key(VirtualKey.PageDown, VirtualKeyModifiers.None, () => GoToPage(_current + 1));
        Key(VirtualKey.PageUp, VirtualKeyModifiers.None, () => GoToPage(_current - 1));
        Key(VirtualKey.Home, c, () => GoToPage(0));
        Key(VirtualKey.End, c, () => GoToPage(_pages.Count - 1));
        Key(VirtualKey.Z, c, () => { if (!Typing()) _ = Undo(); });
        Key(VirtualKey.Y, c, () => { if (!Typing()) _ = Redo(); });
        Key(VirtualKey.Z, c | VirtualKeyModifiers.Shift, () => { if (!Typing()) _ = Redo(); });
        Key(VirtualKey.S, c, () => _ = Save());
        Key(VirtualKey.S, c | VirtualKeyModifiers.Shift, () => _ = SaveCopy());
        Key(VirtualKey.F, c, () => { StartTool("find"); _findBox?.Focus(FocusState.Programmatic); });
        Key(VirtualKey.H, c, () => { StartTool("find"); _findBox?.Focus(FocusState.Programmatic); });
        Key(VirtualKey.F11, VirtualKeyModifiers.None, () => SetReadMode(!_reading));
        Key(VirtualKey.F3, VirtualKeyModifiers.None, () => { if (_tool == "find") _ = RunFind(1); });
        KeyboardAcceleratorPlacementMode = KeyboardAcceleratorPlacementMode.Hidden;
    }
}

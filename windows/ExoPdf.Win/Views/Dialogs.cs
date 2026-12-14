using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using ExoPdf.Data;
using ExoPdf.Pdf;
using ExoPdf.UI;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;

namespace ExoPdf.Views;

/// Small dialogs used by the editor and the tools, built in code to match the app's look.
public static class Dialogs
{
    public static ContentDialog Make(FrameworkElement scope, string title, object content, string primary, string close = "Cancel", string? secondary = null) => new()
    {
        XamlRoot = scope.XamlRoot,
        Title = title,
        Content = content,
        PrimaryButtonText = primary,
        SecondaryButtonText = secondary ?? "",
        CloseButtonText = close,
        DefaultButton = ContentDialogButton.Primary,
        RequestedTheme = scope.ActualTheme,
        FontFamily = Theme.Font("Ui"),
    };

    public static TextBlock Note(string text, FrameworkElement scope) => new()
    {
        Text = text, TextWrapping = TextWrapping.Wrap, FontSize = 13, Foreground = Theme.Brush(scope, "Text2"),
    };

    public static TextBlock Label(string text) => new() { Text = text, FontSize = 13, FontWeight = FontWeights.SemiBold, Margin = new Thickness(0, 6, 0, 0) };

    public static async Task<string?> AskText(FrameworkElement scope, string title, string message, string initial = "", string primary = "OK", bool multiline = false, string placeholder = "")
    {
        var box = new TextBox
        {
            Text = initial, AcceptsReturn = multiline, TextWrapping = multiline ? TextWrapping.Wrap : TextWrapping.NoWrap,
            Height = multiline ? 120 : double.NaN, PlaceholderText = placeholder, HorizontalAlignment = HorizontalAlignment.Stretch,
        };
        var panel = new StackPanel { Spacing = 10, MinWidth = 360 };
        if (message.Length > 0) panel.Children.Add(Note(message, scope));
        panel.Children.Add(box);
        var dlg = Make(scope, title, panel, primary);
        box.Loaded += (_, _) => { box.Focus(FocusState.Programmatic); box.SelectAll(); };
        return await dlg.ShowAsync() == ContentDialogResult.Primary ? box.Text : null;
    }

    public static async Task<bool> Confirm(FrameworkElement scope, string title, string message, string primary)
    {
        var dlg = Make(scope, title, Note(message, scope), primary);
        return await dlg.ShowAsync() == ContentDialogResult.Primary;
    }

    /// Save / Don't save / Cancel. Returns true to save, false to discard, null to cancel.
    public static async Task<bool?> SaveChanges(FrameworkElement scope, string name)
    {
        var dlg = Make(scope, "Save your changes?", Note($"{name} has changes that aren't saved yet.", scope), "Save", "Cancel", "Don't save");
        return await dlg.ShowAsync() switch
        {
            ContentDialogResult.Primary => true,
            ContentDialogResult.Secondary => false,
            _ => null,
        };
    }

    public static async Task<string?> NewPassword(FrameworkElement scope)
    {
        var a = new PasswordBox { PlaceholderText = "Password", HorizontalAlignment = HorizontalAlignment.Stretch };
        var b = new PasswordBox { PlaceholderText = "Type it again", HorizontalAlignment = HorizontalAlignment.Stretch };
        var err = new TextBlock { Foreground = (Brush)Application.Current.Resources["Signal"], FontSize = 12.5, TextWrapping = TextWrapping.Wrap };
        var panel = new StackPanel { Spacing = 10, MinWidth = 360 };
        panel.Children.Add(Note("Anyone opening the new copy will need this password. ExoPdf can't recover it if it's lost.", scope));
        panel.Children.Add(a);
        panel.Children.Add(b);
        panel.Children.Add(err);
        var dlg = Make(scope, "Protect with a password", panel, "Protect and save");
        dlg.PrimaryButtonClick += (_, e) =>
        {
            if (a.Password.Length < 4) { err.Text = "Use at least 4 characters."; e.Cancel = true; }
            else if (a.Password != b.Password) { err.Text = "The two passwords don't match."; e.Cancel = true; }
        };
        return await dlg.ShowAsync() == ContentDialogResult.Primary ? a.Password : null;
    }

    // ---------- Colour swatches ----------

    public static readonly uint[] InkColors = [0x1B2236FF, 0x3346F0FF, 0xE5484DFF, 0x2F9E44FF, 0xF08C00FF, 0x7048E8FF, 0x868E96FF, 0xFFFFFFFF];
    public static readonly uint[] MarkColors = [0xFFD84AFF, 0x8CE99AFF, 0x74C0FCFF, 0xFCC2D7FF, 0xFFC078FF];

    public static Windows.UI.Color ToColor(uint rgba) => Windows.UI.Color.FromArgb(255, (byte)(rgba >> 24), (byte)(rgba >> 16), (byte)(rgba >> 8));

    public static StackPanel Swatches(FrameworkElement scope, uint[] colors, uint current, Action<uint> pick)
    {
        var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 7 };
        void Build()
        {
            row.Children.Clear();
            foreach (var c in colors)
            {
                bool on = (c | 0xFF) == (current | 0xFF);
                var dot = new Ellipse
                {
                    Width = 22, Height = 22, Fill = c == 0 ? new SolidColorBrush(Microsoft.UI.Colors.Transparent) : new SolidColorBrush(ToColor(c)),
                    Stroke = on ? (Brush)Application.Current.Resources["Cobalt"] : Theme.Brush(scope, "WbLine"),
                    StrokeThickness = on ? 2.5 : 1,
                };
                // 0 means "none": an empty ring with a slash through it.
                FrameworkElement face = dot;
                if (c == 0)
                {
                    var g = new Grid { Width = 22, Height = 22 };
                    g.Children.Add(dot);
                    g.Children.Add(new Line { X1 = 5, Y1 = 17, X2 = 17, Y2 = 5, Stroke = (Brush)Application.Current.Resources["Signal"], StrokeThickness = 1.6 });
                    face = g;
                }
                var b = new Button { Style = (Style)Application.Current.Resources["Plain"], Padding = new Thickness(2), CornerRadius = new CornerRadius(14), Content = face };
                Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(b, c == 0 ? "None" : $"Colour #{c >> 8:X6}");
                var cc = c;
                b.Click += (_, _) => { current = cc; pick(cc); Build(); };
                row.Children.Add(b);
            }
        }
        Build();
        return row;
    }

    // ---------- Signature pad ----------

    public static async Task<SavedSign?> SignaturePad(FrameworkElement scope, string kind)
    {
        bool initials = kind == "initials";
        var strokes = new List<List<Windows.Foundation.Point>>();
        var pad = new Canvas { Width = 460, Height = 170, Background = new SolidColorBrush(Microsoft.UI.Colors.White) };
        var padFrame = new Border
        {
            Child = pad, CornerRadius = new CornerRadius(10), BorderThickness = new Thickness(1),
            BorderBrush = Theme.Brush(scope, "WbLine"), HorizontalAlignment = HorizontalAlignment.Left,
        };
        var baseline = new Line { X1 = 30, X2 = 430, Y1 = 128, Y2 = 128, Stroke = new SolidColorBrush(Windows.UI.Color.FromArgb(60, 27, 34, 54)), StrokeThickness = 1, StrokeDashArray = [4, 4] };
        pad.Children.Add(baseline);
        Polyline? live = null;
        pad.PointerPressed += (_, e) =>
        {
            pad.CapturePointer(e.Pointer);
            var p = e.GetCurrentPoint(pad).Position;
            strokes.Add([p]);
            live = new Polyline { Stroke = new SolidColorBrush(Windows.UI.Color.FromArgb(255, 27, 34, 54)), StrokeThickness = 2.6, StrokeLineJoin = PenLineJoin.Round, StrokeStartLineCap = PenLineCap.Round, StrokeEndLineCap = PenLineCap.Round };
            live.Points.Add(p);
            pad.Children.Add(live);
            e.Handled = true;
        };
        pad.PointerMoved += (_, e) =>
        {
            if (live == null) return;
            foreach (var pp in e.GetIntermediatePoints(pad).Reverse())
            {
                var p = pp.Position;
                p = new Windows.Foundation.Point(Math.Clamp(p.X, 0, pad.Width), Math.Clamp(p.Y, 0, pad.Height));
                strokes[^1].Add(p);
                live.Points.Add(p);
            }
        };
        void End() { live = null; }
        pad.PointerReleased += (_, e) => { End(); pad.ReleasePointerCapture(e.Pointer); };
        pad.PointerCaptureLost += (_, _) => End();

        var typed = new TextBox { PlaceholderText = initials ? "Your initials" : "Type your name", HorizontalAlignment = HorizontalAlignment.Stretch };
        var preview = new TextBlock { FontFamily = new FontFamily("Segoe Script"), FontSize = 34, Foreground = new SolidColorBrush(Windows.UI.Color.FromArgb(255, 27, 34, 54)), VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(18, 0, 0, 0) };
        typed.TextChanged += (_, _) => preview.Text = typed.Text;
        var typedFrame = new Border
        {
            Width = 460, Height = 110, CornerRadius = new CornerRadius(10), BorderThickness = new Thickness(1), Background = new SolidColorBrush(Microsoft.UI.Colors.White),
            BorderBrush = Theme.Brush(scope, "WbLine"), Child = preview,
        };
        var typePanel = new StackPanel { Spacing = 10, Visibility = Visibility.Collapsed };
        typePanel.Children.Add(typed);
        typePanel.Children.Add(typedFrame);

        var clear = new HyperlinkButton { Content = "Clear", Padding = new Thickness(0) };
        clear.Click += (_, _) => { strokes.Clear(); pad.Children.Clear(); pad.Children.Add(baseline); };
        var drawPanel = new StackPanel { Spacing = 8 };
        drawPanel.Children.Add(padFrame);
        drawPanel.Children.Add(clear);

        var drawTab = new RadioButton { Content = "Draw", IsChecked = true, GroupName = "signkind" };
        var typeTab = new RadioButton { Content = "Type", GroupName = "signkind" };
        drawTab.Checked += (_, _) => { drawPanel.Visibility = Visibility.Visible; typePanel.Visibility = Visibility.Collapsed; };
        typeTab.Checked += (_, _) => { drawPanel.Visibility = Visibility.Collapsed; typePanel.Visibility = Visibility.Visible; };
        var tabs = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 4 };
        tabs.Children.Add(drawTab);
        tabs.Children.Add(typeTab);

        var panel = new StackPanel { Spacing = 12 };
        panel.Children.Add(Note(initials ? "Draw or type your initials. They're saved on this PC for next time." : "Sign with the mouse, a pen or your finger, or type your name. It's saved on this PC for next time.", scope));
        panel.Children.Add(tabs);
        panel.Children.Add(drawPanel);
        panel.Children.Add(typePanel);
        var err = new TextBlock { Foreground = (Brush)Application.Current.Resources["Signal"], FontSize = 12.5 };
        panel.Children.Add(err);

        var dlg = Make(scope, initials ? "Your initials" : "Your signature", panel, "Save and use");
        dlg.PrimaryButtonClick += (_, e) =>
        {
            if (typeTab.IsChecked == true ? typed.Text.Trim().Length == 0 : strokes.Sum(s => s.Count) < 4)
            { err.Text = typeTab.IsChecked == true ? "Type something first." : "Draw first, then save."; e.Cancel = true; }
        };
        if (await dlg.ShowAsync() != ContentDialogResult.Primary) return null;

        if (typeTab.IsChecked == true) return new SavedSign { Kind = kind, Typed = typed.Text.Trim() };
        var all = strokes.SelectMany(s => s).ToList();
        double x0 = all.Min(p => p.X), y0 = all.Min(p => p.Y), x1 = all.Max(p => p.X), y1 = all.Max(p => p.Y);
        double w = Math.Max(1, x1 - x0), h = Math.Max(1, y1 - y0);
        return new SavedSign
        {
            Kind = kind,
            Aspect = w / h,
            Strokes = [.. strokes.Select(s => s.Select(p => new[] { Math.Round((p.X - x0) / w, 4), Math.Round((p.Y - y0) / h, 4) }).ToList())],
        };
    }

    // ---------- Tool settings ----------

    public sealed record WatermarkOptions(string Text, double Size, uint Rgba, double Angle, bool Bold);

    public static async Task<WatermarkOptions?> Watermark(FrameworkElement scope)
    {
        var text = new TextBox { Text = "Draft", HorizontalAlignment = HorizontalAlignment.Stretch };
        var size = new Slider { Minimum = 18, Maximum = 160, Value = 72, StepFrequency = 2, Header = "Size" };
        var opacity = new Slider { Minimum = 5, Maximum = 80, Value = 18, StepFrequency = 1, Header = "Opacity (%)" };
        var angle = new ComboBox { ItemsSource = new[] { "Diagonal", "Straight", "Diagonal, other way" }, SelectedIndex = 0, Header = "Direction", HorizontalAlignment = HorizontalAlignment.Stretch };
        var bold = new CheckBox { Content = "Bold", IsChecked = true };
        uint color = 0x868E96FF;
        var panel = new StackPanel { Spacing = 8, MinWidth = 380 };
        panel.Children.Add(Note("Adds the text across the middle of every page. Undo takes it off again.", scope));
        panel.Children.Add(Label("Text"));
        panel.Children.Add(text);
        panel.Children.Add(size);
        panel.Children.Add(opacity);
        panel.Children.Add(angle);
        panel.Children.Add(bold);
        panel.Children.Add(Label("Colour"));
        panel.Children.Add(Swatches(scope, [0x868E96FF, 0x1B2236FF, 0xE5484DFF, 0x3346F0FF, 0x2F9E44FF], color, c => color = c));
        var dlg = Make(scope, "Watermark", panel, "Add watermark");
        if (await dlg.ShowAsync() != ContentDialogResult.Primary || text.Text.Trim().Length == 0) return null;
        uint alpha = (uint)Math.Round(opacity.Value / 100 * 255);
        return new WatermarkOptions(text.Text.Trim(), size.Value, (color & 0xFFFFFF00) | alpha,
            angle.SelectedIndex switch { 1 => 0, 2 => -45, _ => 45 }, bold.IsChecked == true);
    }

    public sealed record NumberOptions(string Format, NumberSpot Spot, double Size, int Start, bool SkipFirst);

    public static async Task<NumberOptions?> PageNumbers(FrameworkElement scope)
    {
        string[] formats = ["{n}", "Page {n}", "Page {n} of {total}", "{n} / {total}"];
        var format = new ComboBox { ItemsSource = new[] { "1", "Page 1", "Page 1 of 9", "1 / 9" }, SelectedIndex = 2, Header = "Style", HorizontalAlignment = HorizontalAlignment.Stretch };
        var spot = new ComboBox { ItemsSource = new[] { "Bottom centre", "Bottom right", "Bottom left", "Top right", "Top centre" }, SelectedIndex = 0, Header = "Position", HorizontalAlignment = HorizontalAlignment.Stretch };
        var start = new NumberBox { Header = "Start at", Value = 1, Minimum = 0, Maximum = 99999, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Inline };
        var size = new NumberBox { Header = "Text size (pt)", Value = 10, Minimum = 6, Maximum = 36, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Inline };
        var skip = new CheckBox { Content = "Leave the first page unnumbered (a cover)" };
        var panel = new StackPanel { Spacing = 10, MinWidth = 380 };
        panel.Children.Add(format);
        panel.Children.Add(spot);
        panel.Children.Add(start);
        panel.Children.Add(size);
        panel.Children.Add(skip);
        var dlg = Make(scope, "Page numbers", panel, "Add numbers");
        if (await dlg.ShowAsync() != ContentDialogResult.Primary) return null;
        return new NumberOptions(formats[Math.Max(0, format.SelectedIndex)], (NumberSpot)Math.Max(0, spot.SelectedIndex),
            double.IsNaN(size.Value) ? 10 : size.Value, double.IsNaN(start.Value) ? 1 : (int)start.Value, skip.IsChecked == true);
    }

    public static async Task<(double Quality, int MaxSide)?> Compress(FrameworkElement scope)
    {
        var options = new RadioButtons { SelectedIndex = 1 };
        options.Items.Add("Smallest file (photos get softer)");
        options.Items.Add("Balanced");
        options.Items.Add("High quality");
        var panel = new StackPanel { Spacing = 10, MinWidth = 380 };
        panel.Children.Add(Note("Shrinks large photos and scans inside the PDF. Text and drawings stay sharp. The original file isn't changed.", scope));
        panel.Children.Add(options);
        var dlg = Make(scope, "Compress", panel, "Compress and save");
        if (await dlg.ShowAsync() != ContentDialogResult.Primary) return null;
        return options.SelectedIndex switch { 0 => (0.5, 1300), 2 => (0.85, 2600), _ => (0.7, 1900) };
    }

    public static async Task<List<int[]>?> Split(FrameworkElement scope, int pageCount)
    {
        var options = new RadioButtons { SelectedIndex = 0 };
        options.Items.Add("Every page as its own file");
        options.Items.Add("Every few pages");
        options.Items.Add("Page ranges");
        var every = new NumberBox { Header = "Pages per file", Value = 2, Minimum = 1, Maximum = Math.Max(1, pageCount), SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Inline, Visibility = Visibility.Collapsed };
        var ranges = new TextBox { Header = "Ranges, one file each", PlaceholderText = $"1-3, 4-8, 9-{pageCount}", Visibility = Visibility.Collapsed };
        options.SelectionChanged += (_, _) =>
        {
            every.Visibility = options.SelectedIndex == 1 ? Visibility.Visible : Visibility.Collapsed;
            ranges.Visibility = options.SelectedIndex == 2 ? Visibility.Visible : Visibility.Collapsed;
        };
        var err = new TextBlock { Foreground = (Brush)Application.Current.Resources["Signal"], FontSize = 12.5, TextWrapping = TextWrapping.Wrap };
        var panel = new StackPanel { Spacing = 10, MinWidth = 380 };
        panel.Children.Add(Note($"This file has {Fmt.Pages(pageCount)}. The new files go into a folder you choose.", scope));
        panel.Children.Add(options);
        panel.Children.Add(every);
        panel.Children.Add(ranges);
        panel.Children.Add(err);
        List<int[]>? result = null;
        var dlg = Make(scope, "Split", panel, "Choose folder and split");
        dlg.PrimaryButtonClick += (_, e) =>
        {
            try
            {
                result = options.SelectedIndex switch
                {
                    0 => [.. Enumerable.Range(0, pageCount).Select(i => new[] { i })],
                    1 => [.. Enumerable.Range(0, pageCount).Chunk(Math.Max(1, double.IsNaN(every.Value) ? 1 : (int)every.Value))],
                    _ => PdfTools.ParseRanges(ranges.Text, pageCount),
                };
            }
            catch (FormatException ex) { err.Text = ex.Message; e.Cancel = true; }
        };
        return await dlg.ShowAsync() == ContentDialogResult.Primary ? result : null;
    }

    // ---------- Merge ----------

    public sealed class MergeItem
    {
        public required string Path { get; init; }
        public string? Password { get; init; }
        public required int Pages { get; init; }
        public required long Size { get; init; }
        public string Name => System.IO.Path.GetFileName(Path);
        public string Detail => $"{Fmt.Pages(Pages)}, {Fmt.Size(Size)}";
    }

    /// The merge list: add from any folder, drag to reorder, remove. Returns the files in order.
    public static async Task<List<MergeItem>?> Merge(FrameworkElement scope, List<MergeItem> start, Func<Task<List<MergeItem>>> addMore)
    {
        var items = new ObservableCollection<MergeItem>(start);
        var list = new ListView
        {
            ItemsSource = items, CanReorderItems = true, AllowDrop = true, CanDragItems = true, SelectionMode = ListViewSelectionMode.None,
            Height = 300, Width = 440,
        };
        var summary = new TextBlock { FontSize = 12.5, Foreground = Theme.Brush(scope, "Text2") };
        void Update() => summary.Text = items.Count < 2 ? "Add at least one more PDF." : $"{items.Count} files, {Fmt.Pages(items.Sum(i => i.Pages))} in all. Drag to change the order.";
        items.CollectionChanged += (_, _) => Update();
        Update();
        list.ContainerContentChanging += (_, args) =>
        {
            if (args.Item is not MergeItem it) return;
            var g = new Grid { ColumnSpacing = 10, Padding = new Thickness(0, 6, 0, 6) };
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            g.ColumnDefinitions.Add(new ColumnDefinition());
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            var grip = Theme.Icon(Ph.DotsSixVertical, 16);
            grip.Foreground = Theme.Brush(scope, "Text2");
            var icon = Theme.Icon(Ph.FilePdf, 20, "PhFill");
            icon.Foreground = (Brush)Application.Current.Resources["Signal"];
            var text = new StackPanel();
            text.Children.Add(new TextBlock { Text = it.Name, FontSize = 13.5, FontWeight = FontWeights.SemiBold, TextTrimming = TextTrimming.CharacterEllipsis });
            text.Children.Add(new TextBlock { Text = it.Detail, FontSize = 12, Foreground = Theme.Brush(scope, "Text2") });
            var remove = new Button { Style = (Style)Application.Current.Resources["Plain"], Width = 30, Height = 30, Content = Theme.Icon(Ph.X, 13) };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(remove, $"Remove {it.Name}");
            remove.Click += (_, _) => items.Remove(it);
            Grid.SetColumn(icon, 1); Grid.SetColumn(text, 2); Grid.SetColumn(remove, 3);
            g.Children.Add(grip); g.Children.Add(icon); g.Children.Add(text); g.Children.Add(remove);
            args.ItemContainer.Content = g;
            args.Handled = false;
        };
        var add = new Button { Style = (Style)Application.Current.Resources["Secondary"], Padding = new Thickness(12, 6, 12, 6) };
        var addContent = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 7 };
        addContent.Children.Add(Theme.Icon(Ph.Plus, 15));
        addContent.Children.Add(new TextBlock { Text = "Add PDFs" });
        add.Content = addContent;
        add.Click += async (_, _) => { foreach (var m in await addMore()) items.Add(m); };
        var panel = new StackPanel { Spacing = 10 };
        panel.Children.Add(summary);
        panel.Children.Add(new Border { Child = list, BorderThickness = new Thickness(1), BorderBrush = Theme.Brush(scope, "Line"), CornerRadius = new CornerRadius(10) });
        panel.Children.Add(add);
        var dlg = Make(scope, "Merge PDFs", panel, "Merge and save");
        dlg.PrimaryButtonClick += (_, e) => { if (items.Count < 2) e.Cancel = true; };
        return await dlg.ShowAsync() == ContentDialogResult.Primary ? [.. items] : null;
    }

    // ---------- v0.6 dialogs ----------

    private static TextBlock Error() => new() { Foreground = (Brush)Application.Current.Resources["Signal"], FontSize = 12.5, TextWrapping = TextWrapping.Wrap };

    /// "This page / All pages / Pages: 2-5". Returns the 0-based pages, or null if the range text is wrong.
    public sealed class PageScope
    {
        public readonly StackPanel View = new() { Spacing = 6 };
        private readonly RadioButtons _pick = new();
        private readonly TextBox _range = new() { PlaceholderText = "For example 1-3, 6", Visibility = Visibility.Collapsed };
        private readonly int _count, _current;
        public PageScope(int count, int current, bool allFirst = true, string label = "Pages")
        {
            _count = count; _current = current;
            _pick.Items.Add("All pages"); _pick.Items.Add("This page"); _pick.Items.Add("Some pages");
            _pick.SelectedIndex = allFirst ? 0 : 1;
            _pick.SelectionChanged += (_, _) => _range.Visibility = _pick.SelectedIndex == 2 ? Visibility.Visible : Visibility.Collapsed;
            View.Children.Add(Label(label));
            View.Children.Add(_pick);
            View.Children.Add(_range);
        }
        public List<int>? Pages() => _pick.SelectedIndex switch
        {
            0 => [.. Enumerable.Range(0, _count)],
            1 => [Math.Clamp(_current, 0, _count - 1)],
            _ => PdfTools.ParseRanges(_range.Text, _count) is { Count: > 0 } g ? [.. g.SelectMany(x => x).Distinct().OrderBy(i => i)] : null,
        };
    }

    public sealed record ProtectChoice(string? OpenPassword, string OwnerPassword, PdfTools.Permissions Permissions);

    /// Password to open, and what people may do without the owner password.
    public static async Task<ProtectChoice?> Protect(FrameworkElement scope)
    {
        var needOpen = new CheckBox { Content = "Ask for a password to open it", IsChecked = true };
        var open1 = new PasswordBox { PlaceholderText = "Password to open", HorizontalAlignment = HorizontalAlignment.Stretch };
        var open2 = new PasswordBox { PlaceholderText = "Type it again", HorizontalAlignment = HorizontalAlignment.Stretch };
        var print = new CheckBox { Content = "Printing", IsChecked = true };
        var copy = new CheckBox { Content = "Copying text and images", IsChecked = true };
        var edit = new CheckBox { Content = "Changing the pages and content", IsChecked = true };
        var comment = new CheckBox { Content = "Comments and filling in forms", IsChecked = true };
        var owner = new PasswordBox { PlaceholderText = "Owner password (lets you change these later)", HorizontalAlignment = HorizontalAlignment.Stretch, Visibility = Visibility.Collapsed };
        var err = Error();
        void Sync()
        {
            bool open = needOpen.IsChecked == true;
            open1.Visibility = open2.Visibility = open ? Visibility.Visible : Visibility.Collapsed;
            bool limited = !(print.IsChecked == true && copy.IsChecked == true && edit.IsChecked == true && comment.IsChecked == true);
            owner.Visibility = limited || !open ? Visibility.Visible : Visibility.Collapsed;
        }
        foreach (var c in new[] { needOpen, print, copy, edit, comment }) { c.Checked += (_, _) => Sync(); c.Unchecked += (_, _) => Sync(); }
        var panel = new StackPanel { Spacing = 8, MinWidth = 400 };
        panel.Children.Add(Note("Saves a protected copy (AES-256). The file you have open stays as it is. ExoPdf can't recover a lost password.", scope));
        panel.Children.Add(needOpen);
        panel.Children.Add(open1);
        panel.Children.Add(open2);
        panel.Children.Add(Label("Allow"));
        panel.Children.Add(print); panel.Children.Add(copy); panel.Children.Add(edit); panel.Children.Add(comment);
        panel.Children.Add(owner);
        panel.Children.Add(err);
        Sync();
        var dlg = Make(scope, "Protect", panel, "Protect and save");
        dlg.PrimaryButtonClick += (_, e) =>
        {
            bool open = needOpen.IsChecked == true;
            bool limited = !(print.IsChecked == true && copy.IsChecked == true && edit.IsChecked == true && comment.IsChecked == true);
            if (open && open1.Password.Length < 4) { err.Text = "Use at least 4 characters for the password."; e.Cancel = true; }
            else if (open && open1.Password != open2.Password) { err.Text = "The two passwords don't match."; e.Cancel = true; }
            else if (!open && !limited) { err.Text = "Choose a password, untick something under Allow, or both."; e.Cancel = true; }
            else if ((limited || !open) && owner.Password.Length < 4) { err.Text = "Set an owner password of at least 4 characters, so the limits can be lifted later."; e.Cancel = true; }
            else if (open && owner.Password.Length > 0 && owner.Password == open1.Password && limited) { err.Text = "Use a different owner password. With the same one, anyone who can open the file can lift the limits."; e.Cancel = true; }
        };
        if (await dlg.ShowAsync() != ContentDialogResult.Primary) return null;
        bool o = needOpen.IsChecked == true;
        var perms = new PdfTools.Permissions(print.IsChecked == true, copy.IsChecked == true, edit.IsChecked == true, comment.IsChecked == true, comment.IsChecked == true, edit.IsChecked == true);
        string ownerPw = owner.Visibility == Visibility.Visible && owner.Password.Length > 0 ? owner.Password : open1.Password;
        return new ProtectChoice(o ? open1.Password : null, ownerPw, perms);
    }

    public static async Task<string?> OwnerPassword(FrameworkElement scope, string what, bool wrong)
    {
        var box = new PasswordBox { PlaceholderText = "Owner password", HorizontalAlignment = HorizontalAlignment.Stretch };
        var panel = new StackPanel { Spacing = 10, MinWidth = 380 };
        panel.Children.Add(Note(wrong ? "That isn't the owner password. Try again." : $"Whoever made this PDF limited {what}. Enter the owner password to make changes. When you save, the limits are lifted in the saved file.", scope));
        panel.Children.Add(box);
        var dlg = Make(scope, "This PDF is restricted", panel, "Unlock");
        box.Loaded += (_, _) => box.Focus(FocusState.Programmatic);
        return await dlg.ShowAsync() == ContentDialogResult.Primary && box.Password.Length > 0 ? box.Password : null;
    }

    /// Header, footer and Bates numbering. Returns null when cancelled.
    public static async Task<HeaderFooter?> HeaderFooter(FrameworkElement scope, int pageCount, string fileName, bool bates)
    {
        var slots = new TextBox[6];
        string[] names = ["Top left", "Top centre", "Top right", "Bottom left", "Bottom centre", "Bottom right"];
        var grid = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
        for (int c = 0; c < 3; c++) grid.ColumnDefinitions.Add(new ColumnDefinition());
        grid.RowDefinitions.Add(new RowDefinition()); grid.RowDefinitions.Add(new RowDefinition());
        for (int i = 0; i < 6; i++)
        {
            slots[i] = new TextBox { Header = names[i], PlaceholderText = "—" };
            Grid.SetColumn(slots[i], i % 3); Grid.SetRow(slots[i], i / 3);
            grid.Children.Add(slots[i]);
        }
        var prefix = new TextBox { Header = "Before the number", Text = "", PlaceholderText = "e.g. ACME-" };
        var suffix = new TextBox { Header = "After the number", PlaceholderText = "optional" };
        var start = new NumberBox { Header = "Start at", Value = 1, Minimum = 0, Maximum = 99999999, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Inline };
        var digits = new NumberBox { Header = "Digits", Value = 6, Minimum = 1, Maximum = 12, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Inline };
        var spot = new ComboBox { Header = "Position", ItemsSource = names, SelectedIndex = 5, HorizontalAlignment = HorizontalAlignment.Stretch };
        var size = new NumberBox { Header = "Text size (pt)", Value = bates ? 9 : 9, Minimum = 5, Maximum = 36, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Inline };
        var margin = new NumberBox { Header = "Distance from the edge (mm)", Value = 10, Minimum = 3, Maximum = 60, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Inline };
        var pageStart = new NumberBox { Header = "First page number", Value = 1, Minimum = 0, Maximum = 99999, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Inline };
        var range = new PageScope(pageCount, 0);
        uint color = 0x343A40FF;
        var panel = new StackPanel { Spacing = 8, MinWidth = 460 };
        if (bates)
        {
            panel.Children.Add(Note("Stamps a running number on every page, the way legal and audit files are numbered. It continues across the pages you choose.", scope));
            var row = new Grid { ColumnSpacing = 8 };
            row.ColumnDefinitions.Add(new ColumnDefinition()); row.ColumnDefinitions.Add(new ColumnDefinition());
            Grid.SetColumn(suffix, 1);
            row.Children.Add(prefix); row.Children.Add(suffix);
            panel.Children.Add(row);
            var row2 = new Grid { ColumnSpacing = 8 };
            row2.ColumnDefinitions.Add(new ColumnDefinition()); row2.ColumnDefinitions.Add(new ColumnDefinition());
            Grid.SetColumn(digits, 1);
            row2.Children.Add(start); row2.Children.Add(digits);
            panel.Children.Add(row2);
            panel.Children.Add(spot);
        }
        else
        {
            panel.Children.Add(Note("Type into any of the six places. These words are swapped in: {page} page number, {pages} page count, {date} today, {file} file name.", scope));
            slots[1].Text = ""; slots[5].Text = "Page {page} of {pages}";
            panel.Children.Add(grid);
            panel.Children.Add(pageStart);
        }
        var row3 = new Grid { ColumnSpacing = 8 };
        row3.ColumnDefinitions.Add(new ColumnDefinition()); row3.ColumnDefinitions.Add(new ColumnDefinition());
        Grid.SetColumn(margin, 1);
        row3.Children.Add(size); row3.Children.Add(margin);
        panel.Children.Add(row3);
        panel.Children.Add(Label("Colour"));
        panel.Children.Add(Swatches(scope, [0x343A40FF, 0x1B2236FF, 0x868E96FF, 0x3346F0FF, 0xE5484DFF], color, c => color = c));
        panel.Children.Add(range.View);
        var err = Error();
        panel.Children.Add(err);
        var dlg = Make(scope, bates ? "Bates numbering" : "Header and footer", new ScrollViewer { Content = panel, MaxHeight = 560 }, bates ? "Add numbers" : "Add");
        List<int>? pages = null;
        dlg.PrimaryButtonClick += (_, e) =>
        {
            pages = range.Pages();
            if (pages == null) { err.Text = "Those page numbers aren't right. Use numbers and dashes, like 1-3, 6."; e.Cancel = true; }
            else if (!bates && slots.All(t => string.IsNullOrWhiteSpace(t.Text))) { err.Text = "Type something into at least one place."; e.Cancel = true; }
        };
        if (await dlg.ShowAsync() != ContentDialogResult.Primary || pages == null) return null;
        string[] texts = [.. slots.Select(t => t.Text)];
        if (bates) { texts = new string[6]; texts[Math.Max(0, spot.SelectedIndex)] = "{bates}"; }
        double V(NumberBox b, double d) => double.IsNaN(b.Value) ? d : b.Value;
        return new HeaderFooter(texts, V(size, 9), color, V(margin, 10) / 25.4 * 72, pages.Min(), pages.Max(), (int)V(pageStart, 1),
            prefix.Text, suffix.Text, (int)V(start, 1), (int)V(digits, 6), fileName);
    }

    public static async Task<(uint Rgba, List<int> Pages)?> Background(FrameworkElement scope, int pageCount, int current)
    {
        uint color = 0xFFF8E1FF;
        var strength = new Slider { Header = "Strength (%)", Minimum = 10, Maximum = 100, Value = 100, StepFrequency = 5 };
        var range = new PageScope(pageCount, current);
        var panel = new StackPanel { Spacing = 8, MinWidth = 400 };
        panel.Children.Add(Note("Colours the paper behind everything on the page. Undo takes it off.", scope));
        panel.Children.Add(Label("Colour"));
        panel.Children.Add(Swatches(scope, [0xFFF8E1FF, 0xFFF3BFFF, 0xE7F5FFFF, 0xEBFBEEFF, 0xFFF0F6FF, 0xF1F3F5FF, 0xE9ECEFFF], color, c => color = c));
        panel.Children.Add(strength);
        panel.Children.Add(range.View);
        var err = Error();
        panel.Children.Add(err);
        var dlg = Make(scope, "Background", panel, "Add background");
        List<int>? pages = null;
        dlg.PrimaryButtonClick += (_, e) => { pages = range.Pages(); if (pages == null) { err.Text = "Those page numbers aren't right."; e.Cancel = true; } };
        if (await dlg.ShowAsync() != ContentDialogResult.Primary || pages == null) return null;
        return ((color & 0xFFFFFF00) | (uint)Math.Round(strength.Value / 100 * 255), pages);
    }

    public static async Task<(double W, double H, bool Fit, List<int> Pages)?> Resize(FrameworkElement scope, int pageCount, int current, (double W, double H) now)
    {
        (string Name, double W, double H)[] papers = [("A4", 595.28, 841.89), ("A3", 841.89, 1190.55), ("A5", 419.53, 595.28), ("Letter", 612, 792), ("Legal", 612, 1008), ("Tabloid", 792, 1224), ("Custom", 0, 0)];
        var paper = new ComboBox { Header = "Paper", ItemsSource = papers.Select(p => p.Name).ToArray(), SelectedIndex = 0, HorizontalAlignment = HorizontalAlignment.Stretch };
        var orient = new RadioButtons { MaxColumns = 2 };
        orient.Items.Add("Portrait"); orient.Items.Add("Landscape");
        orient.SelectedIndex = now.W > now.H ? 1 : 0;
        var w = new NumberBox { Header = "Width (mm)", Value = Math.Round(now.W / 72 * 25.4), Minimum = 20, Maximum = 5000, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Inline, Visibility = Visibility.Collapsed };
        var h = new NumberBox { Header = "Height (mm)", Value = Math.Round(now.H / 72 * 25.4), Minimum = 20, Maximum = 5000, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Inline, Visibility = Visibility.Collapsed };
        paper.SelectionChanged += (_, _) => w.Visibility = h.Visibility = paper.SelectedIndex == papers.Length - 1 ? Visibility.Visible : Visibility.Collapsed;
        var fit = new RadioButtons();
        fit.Items.Add("Scale the content to fit the new size"); fit.Items.Add("Keep the content its size, centred");
        fit.SelectedIndex = 0;
        var range = new PageScope(pageCount, current);
        var panel = new StackPanel { Spacing = 8, MinWidth = 400 };
        panel.Children.Add(paper); panel.Children.Add(orient); panel.Children.Add(w); panel.Children.Add(h); panel.Children.Add(fit); panel.Children.Add(range.View);
        var err = Error();
        panel.Children.Add(err);
        var dlg = Make(scope, "Resize pages", panel, "Resize");
        List<int>? pages = null;
        dlg.PrimaryButtonClick += (_, e) => { pages = range.Pages(); if (pages == null) { err.Text = "Those page numbers aren't right."; e.Cancel = true; } };
        if (await dlg.ShowAsync() != ContentDialogResult.Primary || pages == null) return null;
        var pick = papers[Math.Max(0, paper.SelectedIndex)];
        double pw = pick.W, ph = pick.H;
        if (pick.W == 0) { pw = (double.IsNaN(w.Value) ? 210 : w.Value) / 25.4 * 72; ph = (double.IsNaN(h.Value) ? 297 : h.Value) / 25.4 * 72; }
        else if (orient.SelectedIndex == 1) (pw, ph) = (ph, pw);
        return (pw, ph, fit.SelectedIndex == 0, pages);
    }

    /// Which pages of the other file to use. Null means cancelled; an empty list means all of them.
    public static async Task<List<int>?> PagesOfOther(FrameworkElement scope, string title, string message, int otherCount, string primary)
    {
        var all = new RadioButtons();
        all.Items.Add($"All {otherCount} page{(otherCount == 1 ? "" : "s")}"); all.Items.Add("Some pages");
        all.SelectedIndex = 0;
        var range = new TextBox { PlaceholderText = $"For example 1-{Math.Min(otherCount, 3)}", Visibility = Visibility.Collapsed };
        all.SelectionChanged += (_, _) => range.Visibility = all.SelectedIndex == 1 ? Visibility.Visible : Visibility.Collapsed;
        var err = Error();
        var panel = new StackPanel { Spacing = 8, MinWidth = 380 };
        panel.Children.Add(Note(message, scope)); panel.Children.Add(all); panel.Children.Add(range); panel.Children.Add(err);
        var dlg = Make(scope, title, panel, primary);
        List<int>? pick = null;
        dlg.PrimaryButtonClick += (_, e) =>
        {
            if (all.SelectedIndex == 0) { pick = []; return; }
            var g = PdfTools.ParseRanges(range.Text, otherCount);
            if (g.Count == 0) { err.Text = "Those page numbers aren't right."; e.Cancel = true; }
            else pick = [.. g.SelectMany(x => x)];
        };
        return await dlg.ShowAsync() == ContentDialogResult.Primary ? pick : null;
    }

    public static async Task<bool?> Interleave(FrameworkElement scope, string otherName)
    {
        var rev = new CheckBox { Content = "The other file is back to front (the stack was turned over to scan the backs)", IsChecked = true };
        var panel = new StackPanel { Spacing = 10, MinWidth = 400 };
        panel.Children.Add(Note($"Puts a page of {otherName} after each page of this file: 1, A, 2, B and so on. Handy for scans of the fronts and backs of a stack.", scope));
        panel.Children.Add(rev);
        var dlg = Make(scope, "Interleave pages", panel, "Interleave");
        return await dlg.ShowAsync() == ContentDialogResult.Primary ? rev.IsChecked == true : null;
    }

    /// Where a new link goes: a web address, or a page (0-based) in this file.
    public static async Task<(string? Url, int Page)?> Link(FrameworkElement scope, int pageCount, int current)
    {
        var kind = new RadioButtons { MaxColumns = 2 };
        kind.Items.Add("A web address"); kind.Items.Add("A page in this file");
        kind.SelectedIndex = 0;
        var url = new TextBox { PlaceholderText = "https://", HorizontalAlignment = HorizontalAlignment.Stretch };
        var page = new NumberBox { Header = "Page", Value = Math.Min(pageCount, current + 2), Minimum = 1, Maximum = pageCount, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Inline, Visibility = Visibility.Collapsed };
        kind.SelectionChanged += (_, _) => { url.Visibility = kind.SelectedIndex == 0 ? Visibility.Visible : Visibility.Collapsed; page.Visibility = kind.SelectedIndex == 1 ? Visibility.Visible : Visibility.Collapsed; };
        var err = Error();
        var panel = new StackPanel { Spacing = 10, MinWidth = 380 };
        panel.Children.Add(Note("Clicking the area you marked opens this, in any PDF app.", scope));
        panel.Children.Add(kind); panel.Children.Add(url); panel.Children.Add(page); panel.Children.Add(err);
        var dlg = Make(scope, "Add a link", panel, "Add link");
        dlg.Opened += (_, _) => url.Focus(FocusState.Programmatic);
        dlg.PrimaryButtonClick += (_, e) =>
        {
            if (kind.SelectedIndex != 0) return;
            var u = url.Text.Trim();
            if (!u.Contains("://") && !u.StartsWith("mailto:")) u = u.Contains('@') && !u.Contains('/') ? "mailto:" + u : "https://" + u;
            if (!Uri.TryCreate(u, UriKind.Absolute, out Uri? _parsed) || url.Text.Trim().Length < 3) { err.Text = "That doesn't look like a web address."; e.Cancel = true; }
            else url.Text = u;
        };
        if (await dlg.ShowAsync() != ContentDialogResult.Primary) return null;
        return kind.SelectedIndex == 0 ? (url.Text.Trim(), -1) : (null, (int)(double.IsNaN(page.Value) ? 1 : page.Value) - 1);
    }

    public sealed record FieldSetup(string Name, string Value, string[] Options);

    /// Name (and for radio buttons the choice, for dropdowns the options) of a new field.
    public static async Task<FieldSetup?> NewFieldSetup(FrameworkElement scope, NewField kind, string suggested, IEnumerable<string> groups)
    {
        var name = new TextBox { Header = kind == NewField.Radio ? "Group (buttons in a group allow one choice)" : "Field name", Text = suggested, HorizontalAlignment = HorizontalAlignment.Stretch };
        var value = new TextBox { Header = "This button's choice", Text = "Option 1", HorizontalAlignment = HorizontalAlignment.Stretch };
        var opts = new TextBox { Header = "Choices, one per line", AcceptsReturn = true, Height = 120, TextWrapping = TextWrapping.Wrap, Text = "Option 1\rOption 2\rOption 3" };
        var panel = new StackPanel { Spacing = 10, MinWidth = 380 };
        panel.Children.Add(Note(kind switch
        {
            NewField.Text => "A box people can type into, in ExoPdf or any PDF app.",
            NewField.Check => "A tick box.",
            NewField.Radio => "Add several buttons with the same group name; only one of them can be picked.",
            NewField.Dropdown => "A list to pick one choice from.",
            NewField.Signature => "A place for a signature. People sign it in their PDF app.",
            _ => "A box for a date. Acrobat and other apps check the date's format.",
        }, scope));
        panel.Children.Add(name);
        if (kind == NewField.Radio)
        {
            var g = groups.Distinct().ToList();
            if (g.Count > 0) panel.Children.Add(Note("Groups on this form: " + string.Join(", ", g), scope));
            panel.Children.Add(value);
        }
        if (kind == NewField.Dropdown) panel.Children.Add(opts);
        var err = Error();
        panel.Children.Add(err);
        var dlg = Make(scope, kind switch { NewField.Text => "Text field", NewField.Check => "Tick box", NewField.Radio => "Radio button", NewField.Dropdown => "Dropdown", NewField.Signature => "Signature field", _ => "Date field" }, panel, "Add field");
        name.Loaded += (_, _) => { name.Focus(FocusState.Programmatic); name.SelectAll(); };
        dlg.PrimaryButtonClick += (_, e) =>
        {
            if (name.Text.Trim().Length == 0) { err.Text = "Give it a name, so its answers can be exported."; e.Cancel = true; }
            else if (name.Text.Contains('.')) { err.Text = "Names can't contain a full stop."; e.Cancel = true; }
        };
        if (await dlg.ShowAsync() != ContentDialogResult.Primary) return null;
        var list = opts.Text.Replace("\r\n", "\n").Replace('\r', '\n').Split('\n', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        return new FieldSetup(name.Text.Trim(), value.Text.Trim(), list);
    }

    public static async Task<SavedStamp?> CustomStamp(FrameworkElement scope)
    {
        var text = new TextBox { Header = "Words", PlaceholderText = "For example CHECKED", MaxLength = 40, HorizontalAlignment = HorizontalAlignment.Stretch };
        uint color = 0x3346F0FF;
        var panel = new StackPanel { Spacing = 10, MinWidth = 360 };
        panel.Children.Add(text);
        panel.Children.Add(Label("Colour"));
        panel.Children.Add(Swatches(scope, [0x3346F0FF, 0x2F9E44FF, 0xE5484DFF, 0xF08C00FF, 0x7048E8FF, 0x1B2236FF], color, c => color = c));
        var dlg = Make(scope, "New stamp", panel, "Save stamp");
        text.Loaded += (_, _) => text.Focus(FocusState.Programmatic);
        if (await dlg.ShowAsync() != ContentDialogResult.Primary || text.Text.Trim().Length == 0) return null;
        return new SavedStamp { Text = text.Text.Trim().ToUpperInvariant(), Rgba = color };
    }
}

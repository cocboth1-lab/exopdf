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
using Microsoft.UI.Xaml.Media;

namespace ExoPdf.Views;

/// The inspector on the right: settings for the current tool or selection, and the pages mode.
public sealed partial class EditorView
{
    private void Head(string title, string glyph, string sub)
    {
        InspTitle.Text = title;
        InspGlyph.Glyph = glyph;
        InspSub.Text = sub;
    }

    private TextBlock P(string text) => new()
    {
        Text = text, FontSize = 12.5, Foreground = Theme.Brush(this, "WbMuted"), TextWrapping = TextWrapping.Wrap, LineHeight = 18,
    };

    private TextBlock H(string text) => new()
    {
        Text = text, FontSize = 12, FontWeight = FontWeights.SemiBold, Foreground = Theme.Brush(this, "WbMuted"), Margin = new Thickness(0, 4, 0, -4),
    };

    private Button Btn(string text, string glyph, Action click, bool primary = false)
    {
        var st = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        if (glyph.Length > 0) st.Children.Add(Theme.Icon(glyph, 15));
        st.Children.Add(new TextBlock { Text = text, FontSize = 13 });
        var b = new Button
        {
            Style = (Style)Application.Current.Resources[primary ? "Primary" : "Secondary"],
            Content = st, HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Left,
            Padding = new Thickness(12, 7, 12, 7),
        };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(b, text);
        b.Click += (_, _) => click();
        return b;
    }

    /// A row of options where one is chosen.
    private StackPanel Segments<T>(IEnumerable<(T Value, string Label)> items, T current, Action<T> pick)
    {
        var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 4 };
        foreach (var (v, label) in items)
        {
            bool on = EqualityComparer<T>.Default.Equals(v, current);
            var b = new Button
            {
                Style = (Style)Application.Current.Resources["Plain"],
                Content = new TextBlock { Text = label, FontSize = 12.5, FontWeight = FontWeights.SemiBold },
                Padding = new Thickness(10, 5, 10, 5), CornerRadius = new CornerRadius(7),
                Background = on ? Cobalt : Theme.Brush(this, "WbField"),
                Foreground = on ? new SolidColorBrush(Microsoft.UI.Colors.White) : Theme.Brush(this, "WbText"),
            };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(b, label);
            b.Click += (_, _) => { pick(v); BuildPanel(); };
            row.Children.Add(b);
        }
        return row;
    }

    private Slider Slide(string header, double min, double max, double value, Action<double> set, double step = 0.5)
    {
        var s = new Slider { Header = header, Minimum = min, Maximum = max, Value = value, StepFrequency = step, Foreground = Cobalt };
        s.ValueChanged += (_, e) => set(e.NewValue);
        return s;
    }

    private void Add(params UIElement[] els) { foreach (var e in els) Panel.Children.Add(e); }

    private void TextStyleControls()
    {
        Add(H("Font"));
        Add(Segments([(Face.Sans, "Sans"), (Face.Serif, "Serif"), (Face.Mono, "Mono")], _face, f => _face = f));
        var size = new NumberBox { Header = "Size (pt)", Value = _textSize, Minimum = 4, Maximum = 300, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Inline, SmallChange = 1 };
        size.ValueChanged += (_, e) => { if (!double.IsNaN(e.NewValue)) _textSize = e.NewValue; };
        Add(size);
        Add(Segments([(0, "Regular"), (1, "Bold"), (2, "Italic"), (3, "Bold italic")], (_bold ? 1 : 0) + (_italic ? 2 : 0), v => { _bold = (v & 1) != 0; _italic = (v & 2) != 0; }));
        Add(H("Colour"));
        Add(Dialogs.Swatches(this, Dialogs.InkColors, _textColor, c => _textColor = c));
    }

    public void BuildPanel()
    {
        if (Panel == null) return;
        Panel.Children.Clear();
        DocInfo.Visibility = Visibility.Collapsed;
        string pageSub = _sel != null ? $"Page {_sel.Page + 1}" : $"Page {Math.Max(0, _current) + 1} of {_doc.PageCount}";

        if (_mode == "pages") { PagesPanelInfo(); return; }

        if (_sel != null) { SelectionPanel(pageSub); return; }
        if (FeaturePanel()) return;

        switch (_tool)
        {
            case "select" when _mode == "annotate":
                Head("Annotate", Ph.Highlighter, "Marks sit on top of the page");
                Add(P("Choose a tool on the left to highlight, underline, strike out, draw, add shapes or leave notes. Click a mark with Select to change or remove it."));
                break;
            case "select":
                Head("Document", Ph.FilePdf, $"{Fmt.Pages(_doc.PageCount)}, {Fmt.Size(_doc.FileSize)}");
                Add(P(_mode == "fill"
                    ? "Click anything you've added, such as a signature or text, to move it. Drag the corner to resize. Delete removes it."
                    : "Click text to select it, click again to change the words. Drag anything (text, images, drawings) to move it, drag the corner to resize, Delete removes it. Arrow keys nudge."));
                DocInfo.Visibility = Visibility.Visible;
                break;
            case "text":
                Head("Add text", Ph.TextT, "Click on the page to start typing");
                TextStyleControls();
                break;
            case "shape" or "ashape":
                Head("Shape", Ph.Shapes, _tool == "shape" ? "Drawn into the page" : "Added as a mark you can remove");
                Add(Segments([(ShapeKind.Rect, "Box"), (ShapeKind.Ellipse, "Oval"), (ShapeKind.Line, "Line"), (ShapeKind.Arrow, "Arrow")], _shape, s => _shape = s));
                Add(H("Outline"));
                Add(Dialogs.Swatches(this, Dialogs.InkColors, _stroke, c => _stroke = c));
                if (_tool == "shape" && _shape is ShapeKind.Rect or ShapeKind.Ellipse)
                {
                    Add(H("Fill"));
                    var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
                    var none = new CheckBox { Content = "No fill", IsChecked = (_fill & 0xFF) == 0 };
                    none.Checked += (_, _) => { _fill = 0; BuildPanel(); };
                    none.Unchecked += (_, _) => { _fill = 0xFFFFFFFF; BuildPanel(); };
                    Add(none);
                    if ((_fill & 0xFF) != 0) Add(Dialogs.Swatches(this, Dialogs.InkColors, _fill, c => _fill = c));
                }
                Add(Slide("Line width (pt)", 0.5, 12, _width, v => _width = v));
                break;
            case "redact":
            {
                Head("Redact", Ph.Rectangle, PendingRedactions == 0 ? "Nothing marked yet" : $"{PendingRedactions} area{(PendingRedactions == 1 ? "" : "s")} marked");
                Add(P("Drag boxes over anything that must go. Redact deletes what's underneath from the file itself (text, image pixels, drawings), not just covers it, then blacks the area out."));
                var find = new AutoSuggestBox { PlaceholderText = "Find text to mark, such as a name", QueryIcon = new SymbolIcon(Symbol.Find) };
                find.QuerySubmitted += (s2, e) => _ = MarkMatches(e.QueryText);
                Add(find);
                if (PendingRedactions > 0)
                {
                    Add(Btn($"Redact {PendingRedactions} area{(PendingRedactions == 1 ? "" : "s")}", Ph.Rectangle, () => _ = ApplyRedactions(), true));
                    Add(Btn("Clear marks", Ph.X, () => { _redacts.Clear(); UpdateOverlays(); BuildPanel(); }));
                }
                break;
            }
            case "ocr":
                Head("Read scanned text", Ph.Scan, Ocr.Engine == null ? "No recognition language installed" : $"Offline, in {Ocr.LanguageName}");
                Add(P("Reads scans and photos of text on this PC with Windows' own recogniser. The words are laid invisibly over the scan, so you can search, copy and select them, and click a line to change it."));
                Add(Btn("Read this page", Ph.Scan, () => _ = RunOcr(false), true));
                Add(Btn("Read every page without text", Ph.Stack, () => _ = RunOcr(true)));
                if (Ocr.Engine == null) Add(P("To add a language: Settings > Time & language > Language & region > a language > Language options > Optical character recognition."));
                break;
            case "highlight":
                Head("Highlight", Ph.Highlighter, "Drag across text");
                Add(Dialogs.Swatches(this, Dialogs.MarkColors, _markColor, c => _markColor = c));
                Add(P("On scanned pages without text, drag a box instead."));
                break;
            case "underline" or "strike":
                Head(_tool == "strike" ? "Strike out" : "Underline", _tool == "strike" ? Ph.TextStrikethrough : Ph.TextUnderline, "Drag across text");
                Add(Dialogs.Swatches(this, Dialogs.InkColors, _lineColor, c => _lineColor = c));
                break;
            case "pen":
                Head("Pen", Ph.Pen, "Draw freehand");
                Add(Dialogs.Swatches(this, Dialogs.InkColors, _penColor, c => _penColor = c));
                Add(Slide("Width (pt)", 0.5, 10, _penWidth, v => _penWidth = v));
                break;
            case "marker":
                Head("Marker", Ph.MarkerCircle, "See-through, for marking up");
                Add(Dialogs.Swatches(this, Dialogs.MarkColors, _markerColor, c => _markerColor = c));
                Add(Slide("Width (pt)", 4, 30, _markerWidth, v => _markerWidth = v));
                break;
            case "note":
                Head("Note", Ph.Note, "Click where it goes");
                Add(Dialogs.Swatches(this, Dialogs.MarkColors, _noteColor, c => _noteColor = c));
                Add(P("Notes show as a small icon. Other PDF apps open them as comments."));
                break;
            case "eraser":
                Head("Eraser", Ph.Eraser, "Removes marks");
                Add(P("Click a highlight, drawing, shape or note to remove it. Page content stays. To change the page itself, use Edit content."));
                break;
            case "fields":
            {
                var fields = _scans.Values.Sum(s => s.Fields.Count);
                Head("Fill in", Ph.Textbox, "Form fields are outlined in blue");
                Add(P(fields == 0
                    ? "No fillable fields found on the pages shown. If the form is just a printed page, use Text, Date and Tick to fill it in, or add real fields in Forms."
                    : "Type into the boxes, click tick boxes to tick them. Each change can be undone."));
                if (fields > 0)
                {
                    Add(Btn("Export the answers", Ph.Export, () => _ = ExportFormData()));
                    Add(Btn("Clear all answers", Ph.Eraser, () => _ = ResetForm()));
                }
                break;
            }
            case "sign" or "initials":
            {
                var sign = Store.State.Signs.FirstOrDefault(s => s.Kind == _tool);
                Head(_tool == "sign" ? "Signature" : "Initials", Ph.Signature, sign == null ? "Not set up yet" : "Click on the page to place it");
                if (sign != null) Add(SignPreview(sign));
                Add(Btn(sign == null ? "Create" : "Draw a new one", Ph.PencilSimple, () => _ = NewSignature(_tool), sign == null));
                if (sign != null) Add(Btn("Remove saved", Ph.Trash, () => { Store.State.Signs.Remove(sign); Store.Save(); BuildPanel(); }));
                Add(H("Ink"));
                Add(Dialogs.Swatches(this, [0x1B2236FF, 0x1C3FAAFF, 0x000000FF], _textColor, c => _textColor = c));
                Add(P("It's drawn into the page as vector lines, so it prints crisply. Drag it with Select to adjust."));
                break;
            }
            case "date":
                Head("Date", Ph.CalendarBlank, DateTime.Now.ToString(_dateFormat));
                Add(Segments([("d MMM yyyy", DateTime.Now.ToString("d MMM yyyy")), ("dd/MM/yyyy", DateTime.Now.ToString("dd/MM/yyyy")), ("MM/dd/yyyy", DateTime.Now.ToString("MM/dd/yyyy")), ("yyyy-MM-dd", DateTime.Now.ToString("yyyy-MM-dd"))], _dateFormat, f => _dateFormat = f));
                TextStyleControls();
                break;
            case "check" or "cross":
                Head(_tool == "check" ? "Tick" : "Cross", _tool == "check" ? Ph.Check : Ph.X, "Click where it goes");
                Add(Slide("Size (pt)", 6, 40, _checkSize, v => _checkSize = v, 1));
                Add(Dialogs.Swatches(this, Dialogs.InkColors, _textColor, c => _textColor = c));
                break;
        }
    }

    private FrameworkElement SignPreview(SavedSign s)
    {
        var frame = new Border { Height = 70, CornerRadius = new CornerRadius(10), Background = new SolidColorBrush(Microsoft.UI.Colors.White), BorderThickness = new Thickness(1), BorderBrush = Theme.Brush(this, "WbLine"), Padding = new Thickness(12) };
        if (s.Typed != null)
        {
            frame.Child = new TextBlock { Text = s.Typed, FontFamily = new FontFamily("Segoe Script"), FontSize = 24, Foreground = new SolidColorBrush(Dialogs.ToColor(0x1B2236FF)), VerticalAlignment = VerticalAlignment.Center };
            return frame;
        }
        var c = new Canvas { Width = 240, Height = 46 };
        double h = 46, w = Math.Min(240, h * s.Aspect);
        if (w / s.Aspect < h) h = w / s.Aspect;
        foreach (var st in s.Strokes)
        {
            var pl = new Microsoft.UI.Xaml.Shapes.Polyline { Stroke = new SolidColorBrush(Dialogs.ToColor(0x1B2236FF)), StrokeThickness = 1.8, StrokeLineJoin = PenLineJoin.Round };
            foreach (var q in st) pl.Points.Add(new Windows.Foundation.Point(q[0] * w, q[1] * h));
            c.Children.Add(pl);
        }
        frame.Child = c;
        return frame;
    }

    private void SelectionPanel(string pageSub)
    {
        var sel = _sel!;
        if (sel.Kind == "field" && sel.Field is { } fi) { FieldPanel(sel, fi); return; }
        if (sel.Kind == "annot" && sel.Annot is { } a)
        {
            string name = a.Subtype == Pdfium.AnnotLink ? "Link" : PdfDoc.CommentName(a.Subtype, a.Kind);
            Head(name, a.Subtype == Pdfium.AnnotLink ? Ph.Link : a.Kind.Contains("stamp") ? Ph.Stamp : Ph.Highlighter, pageSub);
            AnnotExtra(sel, a);
            bool ownWords = a.Subtype == Pdfium.AnnotLink || a.Kind is "textbox" or "callout" or "stamp" or "imagestamp";
            if (!ownWords && (a.Subtype == Pdfium.AnnotText || a.Contents.Length > 0))
            {
                var box = new TextBox { Text = a.Contents, AcceptsReturn = true, TextWrapping = TextWrapping.Wrap, Height = 110, Header = "Comment" };
                Add(box);
                Add(Btn("Save comment", Ph.Check, () => _ = Apply(() => _doc.SetAnnotTextAsync(sel.Page, a.Index, box.Text), sel.Page), true));
            }
            Add(Btn("Delete", Ph.Trash, () => _ = DeleteSelection()));
            return;
        }
        if (sel.Kind == "run" && sel.Run is { } run)
        {
            Head(run.Invisible ? "Scanned text" : "Text", Ph.TextT, $"{pageSub}, {run.Size:0.#} pt");
            var box = new TextBox { Text = run.Text, Header = "Words", TextWrapping = TextWrapping.Wrap };
            box.KeyDown += (_, e) => { if (e.Key == Windows.System.VirtualKey.Enter) { e.Handled = true; _ = ChangeRunText(sel, box.Text, null); } };
            Add(box);
            Add(Btn("Change text", Ph.Check, () => _ = ChangeRunText(sel, box.Text, null), true));
            if (run.Invisible) Add(P("This line came from OCR. Changing it covers the scanned words and writes your text in a matching colour."));
            Add(H("Font"));
            Add(P("Keeps the file's own font when it has every letter needed. Pick one below to switch."));
            Add(Segments([(Face.Sans, "Sans"), (Face.Serif, "Serif"), (Face.Mono, "Mono")], (Face)(-1), f => { _face = f; _ = ChangeRunText(sel, run.Text, new TextStyle(f, _bold, _italic, run.Size, run.Rgba)); }));
            Add(Segments([(0, "Regular"), (1, "Bold"), (2, "Italic")], -1, v => { _bold = v == 1; _italic = v == 2; _ = ChangeRunText(sel, run.Text, new TextStyle(_face, _bold, _italic, run.Size, run.Rgba)); }));
            var size = new NumberBox { Header = "Size (pt)", Value = Math.Round(run.Size, 1), Minimum = 2, Maximum = 400, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Inline, SmallChange = 1 };
            size.ValueChanged += (s2, e) =>
            {
                if (double.IsNaN(e.NewValue) || Math.Abs(e.NewValue - run.Size) < 0.05) return;
                double k = e.NewValue / run.Size;
                _ = Apply(() => _doc.ScaleAsync(sel.Page, sel.Objs, k, sel.Box.X, sel.Box.Bottom), sel.Page).ContinueWith(_ => DispatcherQueue.TryEnqueue(() => _ = SelectObjects(sel.Page, sel.Objs)));
            };
            Add(size);
            Add(H("Colour"));
            Add(Dialogs.Swatches(this, Dialogs.InkColors, run.Rgba, c => _ = RecolorSel(sel, c)));
            Add(Btn("Delete", Ph.Trash, () => _ = DeleteSelection()));
            return;
        }
        string kind = sel.Obj?.Type switch { Pdfium.ObjImage => "Image", Pdfium.ObjPath => "Drawing", Pdfium.ObjForm => "Group", _ => sel.Objs.Length > 1 ? "Selection" : "Object" };
        Head(kind, kind == "Image" ? Ph.Image : Ph.Shapes, $"{pageSub}, {sel.Box.W / 72 * 25.4:0} × {sel.Box.H / 72 * 25.4:0} mm");
        var row = new Grid { ColumnSpacing = 8 };
        row.ColumnDefinitions.Add(new ColumnDefinition());
        row.ColumnDefinitions.Add(new ColumnDefinition());
        var smaller = Btn("Smaller", Ph.Minus, () => _ = ScaleSel(sel, 0.9));
        var larger = Btn("Larger", Ph.Plus, () => _ = ScaleSel(sel, 1.1));
        Grid.SetColumn(larger, 1);
        row.Children.Add(smaller); row.Children.Add(larger);
        Add(row);
        if (sel.Obj?.Type == Pdfium.ObjPath || sel.Kind == "objs")
        {
            Add(H("Colour"));
            Add(Dialogs.Swatches(this, Dialogs.InkColors, 0, c => _ = RecolorSel(sel, c)));
        }
        Add(Btn("Delete", Ph.Trash, () => _ = DeleteSelection()));
        Add(P("Drag to move, or drag the corner handle to resize. Arrow keys nudge by 1 pt, with Shift by 10 pt."));
    }

    private async Task ChangeRunText(Sel sel, string text, TextStyle? style)
    {
        if (sel.Run == null) return;
        if (style == null && text == sel.Run.Text) return;
        uint paper = 0xFFFFFFFF, ink = 0x000000FF;
        if (sel.Run.Invisible) (paper, ink) = await _doc.SampleColorsAsync(sel.Page, sel.Run.Box);
        var objs = await Apply(() => _doc.SetTextAsync(sel.Page, sel.Objs, text, style, paper, ink), sel.Page);
        if (objs is { Length: > 0 }) await SelectObjects(sel.Page, objs);
        else ClearSelection();
    }

    private async Task RecolorSel(Sel sel, uint c)
    {
        await Apply(() => _doc.SetColorAsync(sel.Page, sel.Objs, c), sel.Page);
        await SelectObjects(sel.Page, sel.Objs);
    }

    private async Task ScaleSel(Sel sel, double k)
    {
        await Apply(() => _doc.ScaleAsync(sel.Page, sel.Objs, k, sel.Box.X, sel.Box.Y), sel.Page);
        await SelectObjects(sel.Page, sel.Objs);
    }

    // ---------- Pages mode ----------

    private ObservableCollection<FrameworkElement> _pageItems = [];

    /// Page tiles are the grid's items themselves; each carries its original page index in Tag.
    private void BuildPagesGrid()
    {
        int version = _doc.Version;
        double scale = XamlRoot?.RasterizationScale ?? 1;
        _pageItems = [];
        for (int i = 0; i < _doc.PageCount; i++)
        {
            var (w, h) = _doc.Sizes[i];
            double tw = 150, th = Math.Round(150 * h / Math.Max(1, w));
            if (th > 210) { th = 210; tw = Math.Round(210 * w / Math.Max(1, h)); }
            var img = new Image { Stretch = Stretch.Fill };
            var frame = new Border
            {
                Width = tw, Height = th, Background = new SolidColorBrush(Microsoft.UI.Colors.White), Child = img,
                BorderBrush = new SolidColorBrush(Windows.UI.Color.FromArgb(0x30, 0, 0, 0)), BorderThickness = new Thickness(1),
                VerticalAlignment = VerticalAlignment.Center, HorizontalAlignment = HorizontalAlignment.Center,
            };
            var holder = new Grid { Height = 214 };
            holder.Children.Add(frame);
            var st = new StackPanel { Spacing = 6, Padding = new Thickness(10), Width = 176, Tag = i };
            st.Children.Add(holder);
            st.Children.Add(new TextBlock { Text = (i + 1).ToString(), HorizontalAlignment = HorizontalAlignment.Center, FontSize = 12.5, Foreground = Theme.Brush(this, "WbText") });
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(st, $"Page {i + 1}");
            _pageItems.Add(st);
            _ = FillTile(img, i, (int)(tw * scale), (int)(th * scale), version);
        }
        PageGrid.ItemsSource = _pageItems;
        PagesBar.Children.Clear();
        void Bar(string label, string glyph, string action)
        {
            var sp = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 7 };
            sp.Children.Add(Theme.Icon(glyph, 16));
            sp.Children.Add(new TextBlock { Text = label, FontSize = 13 });
            var b = new Button { Style = (Style)Application.Current.Resources["Plain"], Content = sp, Padding = new Thickness(10, 6, 10, 6), CornerRadius = new CornerRadius(8), Foreground = Theme.Brush(this, "WbText") };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(b, label);
            b.Click += (_, _) => _ = PagesAction(action);
            PagesBar.Children.Add(b);
        }
        Bar("Rotate left", Ph.ArrowCounterClockwise, "left");
        Bar("Rotate right", Ph.ArrowClockwise, "right");
        Bar("Duplicate", Ph.Copy, "dup");
        Bar("Delete", Ph.Trash, "delete");
        Bar("Extract", Ph.FileArrowDown, "extract");
        Bar("Blank page", Ph.FilePlus, "blank");
        Bar("Insert PDF", Ph.Plus, "insert");
        Bar("Select all", Ph.SquaresFour, "all");
        var moreSp = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 7 };
        moreSp.Children.Add(Theme.Icon(Ph.DotsThree, 16));
        moreSp.Children.Add(new TextBlock { Text = "More", FontSize = 13 });
        var more = new Button { Style = (Style)Application.Current.Resources["Plain"], Content = moreSp, Padding = new Thickness(10, 6, 10, 6), CornerRadius = new CornerRadius(8), Foreground = Theme.Brush(this, "WbText") };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(more, "More page tools");
        var mf = new MenuFlyout();
        void M(string text, string glyph, string action)
        {
            var it = new MenuFlyoutItem { Text = text, Icon = Theme.Icon(glyph, 16) };
            it.Click += (_, _) => _ = PagesAction(action);
            mf.Items.Add(it);
        }
        M("Replace with pages from a PDF", Ph.Swap, "replace");
        M("Swap two pages", Ph.ArrowsDownUp, "swap");
        M("Reverse the order", Ph.ArrowCounterClockwise, "reverse");
        M("Interleave with a PDF", Ph.Shuffle, "interleave");
        mf.Items.Add(new MenuFlyoutSeparator());
        M("Resize pages", Ph.Resize, "resize");
        M("Crop pages", Ph.Crop, "crop");
        more.Flyout = mf;
        PagesBar.Children.Add(more);
        BuildPanel();
    }

    private async Task FillTile(Image img, int index, int pw, int ph, int version)
    {
        // Render tiles one by one so a long document stays responsive.
        await Task.Yield();
        if (version != _doc.Version || _mode != "pages") return;
        var r = await _doc.RenderAsync(index, pw, ph);
        if (r != null && version == _doc.Version) img.Source = Bitmaps.ToBitmap(r);
    }

    private List<int> SelectedPages() => [.. PageGrid.SelectedItems.OfType<FrameworkElement>().Select(p => _pageItems.IndexOf(p)).Where(i => i >= 0).OrderBy(i => i)];

    private async Task OnPagesReordered()
    {
        var order = _pageItems.Select(p => (int)p.Tag).ToList();
        if (order.SequenceEqual(Enumerable.Range(0, order.Count))) return;
        await Apply(() => _doc.ReorderAsync(order), -1);
    }

    private async Task PagesAction(string action)
    {
        var sel = SelectedPages();
        bool need = action is "left" or "right" or "dup" or "delete" or "extract";
        if (need && sel.Count == 0) { _host.Toast("Pick one or more pages first. Ctrl or Shift click to pick several."); return; }
        switch (action)
        {
            case "left": await Apply(() => _doc.RotatePagesAsync(sel, -1), -1); break;
            case "right": await Apply(() => _doc.RotatePagesAsync(sel, 1), -1); break;
            case "dup": await Apply(() => _doc.DuplicatePagesAsync(sel), -1); break;
            case "delete":
                if (sel.Count >= _doc.PageCount) { _host.Toast("A PDF needs at least one page."); return; }
                await Apply(() => _doc.DeletePagesAsync(sel), -1);
                _host.Toast($"Deleted {Fmt.Pages(sel.Count)}. Undo brings them back.");
                break;
            case "extract":
            {
                var bytes = await _doc.ExtractAsync(sel);
                var target = await _host.Tools.SaveAs($"{Path.GetFileNameWithoutExtension(_doc.Path)} pages", ".pdf", "PDF");
                if (target == null) return;
                await File.WriteAllBytesAsync(target, bytes);
                _host.Toast($"Saved {Fmt.Pages(sel.Count)} as {Path.GetFileName(target)}.");
                break;
            }
            case "blank":
            {
                int at = sel.Count > 0 ? sel[^1] + 1 : _doc.PageCount;
                var (w, h) = _doc.Sizes[Math.Max(0, at - 1)];
                await Apply(() => _doc.InsertBlankAsync(at, w, h), -1);
                break;
            }
            case "insert":
            {
                var files = await _host.Tools.PickPdfs(true);
                int at = sel.Count > 0 ? sel[^1] + 1 : _doc.PageCount;
                foreach (var f in files)
                {
                    using var other = await _host.Tools.Load(f);
                    if (other == null) continue;
                    var bytes = await other.BytesAsync();
                    int n = await Apply(() => _doc.InsertPdfAsync(bytes, other.Password, at), -1);
                    at += n;
                }
                break;
            }
            case "all": PageGrid.SelectAll(); break;
            case "replace": await ReplacePagesTool(sel); break;
            case "swap": await SwapTool(sel); break;
            case "reverse": await ReverseTool(sel); break;
            case "interleave": await InterleaveTool(); break;
            case "resize": await ResizeTool(sel.Count > 0 ? sel : null); break;
            case "crop": SetMode("edit"); if (sel.Count > 0) GoToPage(sel[0]); SetTool("crop"); break;
        }
    }

    private void PagesPanelInfo()
    {
        var sel = SelectedPages();
        Head("Pages", Ph.SquaresFour, sel.Count == 0 ? Fmt.Pages(_doc.PageCount) : $"{Fmt.Pages(sel.Count)} picked");
        Add(P("Drag pages to change the order. Ctrl or Shift click to pick several, then rotate, duplicate, delete or extract them. Blank page and Insert PDF go after the last picked page."));
        if (sel.Count > 0)
        {
            Add(Btn("Rotate right", Ph.ArrowClockwise, () => _ = PagesAction("right")));
            Add(Btn("Extract to a new PDF", Ph.FileArrowDown, () => _ = PagesAction("extract")));
            Add(Btn("Delete", Ph.Trash, () => _ = PagesAction("delete")));
            Add(Btn("Replace with pages from a PDF", Ph.Swap, () => _ = PagesAction("replace")));
            if (sel.Count == 2) Add(Btn("Swap these two", Ph.ArrowsDownUp, () => _ = PagesAction("swap")));
            if (sel.Count > 1) Add(Btn("Reverse their order", Ph.ArrowCounterClockwise, () => _ = PagesAction("reverse")));
        }
    }
}

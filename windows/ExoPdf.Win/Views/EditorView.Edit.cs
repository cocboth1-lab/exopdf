using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using ExoPdf.Data;
using ExoPdf.Pdf;
using ExoPdf.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Windows.Foundation;
using Windows.System;
using XCanvas = Microsoft.UI.Xaml.Controls.Canvas;
using Path = System.IO.Path;

namespace ExoPdf.Views;

/// Editing: tools, pointer handling, selection, text boxes and applying changes to the document.
public sealed partial class EditorView
{
    private sealed class Sel
    {
        public required int Page;
        public required string Kind;      // run, obj, objs, annot
        public int[] Objs = [];
        public DRect Box;
        public TextRun? Run;
        public PageObj? Obj;
        public AnnotInfo? Annot;
        public FieldInfo? Field;
    }

    private enum Drag { None, Move, Resize, Draw, Rubber, Markup, Pan, Box, Line }

    private readonly Dictionary<int, PageScan> _scans = [];
    private Sel? _sel;
    private Border? _selVis;
    private Border? _handle;
    private Drag _drag;
    private int _dragPage = -1;
    private Point _start, _last;
    private bool _moved;
    private bool _clickedSelected;
    private readonly List<(double X, double Y)> _ink = [];
    private Polyline? _inkLine;
    private Shape? _preview;
    private readonly List<Rectangle> _markVis = [];
    private List<DRect> _markRects = [];
    private int _markStart = -1;
    private TextBox? _editor;
    private (int Page, Sel? Target, double X, double Y)? _editing;
    private readonly Dictionary<int, List<DRect>> _redacts = [];
    private bool _working;
    private readonly System.Threading.SemaphoreSlim _gate = new(1, 1);

    // Tool settings, remembered while the tab is open.
    private Face _face = Face.Sans;
    private bool _bold, _italic;
    private double _textSize = 12;
    private uint _textColor = 0x1B2236FF;
    private ShapeKind _shape = ShapeKind.Rect;
    private uint _stroke = 0xE5484DFF;
    private uint _fill = 0;
    private double _width = 2;
    private uint _markColor = 0xFFD84AFF;
    private uint _lineColor = 0xE5484DFF;
    private uint _penColor = 0x3346F0FF;
    private uint _markerColor = 0xFFD84AFF;
    private double _penWidth = 2, _markerWidth = 12;
    private uint _noteColor = 0xFFD84AFF;
    private string _dateFormat = "d MMM yyyy";
    private double _checkSize = 12;

    private void InitEditing()
    {
        PageGrid.DragItemsCompleted += (_, _) => _ = OnPagesReordered();
        PageGrid.SelectionChanged += (_, _) => { if (_mode == "pages") BuildPanel(); };
    }

    private static readonly SolidColorBrush Clear = new(Microsoft.UI.Colors.Transparent);
    private static Brush Cobalt => (Brush)Application.Current.Resources["Cobalt"];

    private (string Key, string Label, string Glyph)[] ToolsFor(string mode) => mode switch
    {
        "annotate" =>
        [
            ("select", "Select", Ph.Cursor), ("highlight", "Highlight", Ph.Highlighter), ("underline", "Underline", Ph.TextUnderline),
            ("strike", "Strike", Ph.TextStrikethrough), ("squiggly", "Squiggly", Ph.WaveSine), ("pen", "Pen", Ph.Pen), ("marker", "Marker", Ph.MarkerCircle),
            ("ashape", "Shape", Ph.Shapes), ("textbox", "Text box", Ph.Textbox), ("callout", "Callout", Ph.ChatCenteredText),
            ("stamp", "Stamp", Ph.Stamp), ("note", "Note", Ph.Note), ("", "", ""), ("eraser", "Eraser", Ph.Eraser),
        ],
        "form" =>
        [
            ("fselect", "Select", Ph.Cursor), ("ftext", "Text", Ph.Textbox), ("fcheck", "Tick box", Ph.CheckSquare), ("fradio", "Radio", Ph.RadioButton),
            ("fdrop", "List", Ph.CaretCircleDown), ("fdate", "Date", Ph.CalendarBlank), ("fsign", "Signature", Ph.Signature),
        ],
        "fill" =>
        [
            ("select", "Select", Ph.Cursor), ("fields", "Fields", Ph.Textbox), ("text", "Text", Ph.TextT), ("sign", "Sign", Ph.Signature),
            ("initials", "Initials", Ph.PenNibStraight), ("date", "Date", Ph.CalendarBlank), ("check", "Tick", Ph.Check), ("cross", "Cross", Ph.X),
        ],
        "pages" => [],
        _ =>
        [
            ("select", "Select", Ph.Cursor), ("text", "Text", Ph.TextT), ("image", "Image", Ph.Image),
            ("shape", "Shape", Ph.Shapes), ("link", "Link", Ph.Link), ("find", "Find", Ph.MagnifyingGlass), ("redact", "Redact", Ph.Rectangle),
            ("", "", ""), ("crop", "Crop", Ph.Crop), ("ocr", "OCR", Ph.Scan),
        ],
    };

    // ---------- Modes and tools ----------

    private void SetMode(string mode)
    {
        if (mode == _mode && mode != "pages") return;
        _ = CommitEditor();
        ClearSelection();
        _mode = mode;
        _tool = mode switch { "fill" => "fields", "annotate" => "highlight", "form" => "fselect", _ => "select" };
        _cropBox = null; _cropPage = -1;
        bool pages = mode == "pages";
        Scroller.Visibility = pages ? Visibility.Collapsed : Visibility.Visible;
        PagesMode.Visibility = pages ? Visibility.Visible : Visibility.Collapsed;
        ZoomPillBox.Visibility = pages ? Visibility.Collapsed : Visibility.Visible;
        // The page grid is the page list in this mode, so the side panel steps aside.
        SideBox.Visibility = pages ? Visibility.Collapsed : Visibility.Visible;
        ThumbCol.Width = new GridLength(pages ? 0 : _side == "pages" ? 150 : 270);
        if (pages) BuildPagesGrid();
        BuildModes();
        BuildRail();
        AfterToolChange();
    }

    private void SetTool(string tool)
    {
        _ = CommitEditor();
        if (tool == "image") { _ = PlaceImage(); return; }
        ClearSelection();
        if (tool != "crop") { _cropBox = null; _cropPage = -1; }
        if (tool != "find" && _hits.Count > 0) { _hits = []; _hitIndex = -1; UpdateOverlays(); }
        _tool = tool;
        BuildRail();
        AfterToolChange();
        if ((tool == "sign" || tool == "initials") && !Store.State.Signs.Any(s => s.Kind == tool))
            _ = NewSignature(tool);
    }

    private void AfterToolChange()
    {
        BuildPanel();
        UpdateOverlays();
        if (_mode is "fill" or "form" || _tool is "highlight" or "underline" or "strike" or "squiggly" or "link") _ = ScanVisible();
        StatusHint.Text = (_mode, _tool) switch
        {
            ("pages", _) => "Drag pages to reorder. Ctrl or Shift click to pick several.",
            (_, "select") => _mode == "annotate" ? "Click a mark or note to select it" : "Click to select, click again to edit text, drag to move",
            (_, "text") => "Click where the text should start",
            (_, "shape" or "ashape") => "Drag on the page to draw",
            (_, "redact") => "Drag over what should be removed",
            (_, "ocr") => "Read scanned pages from the panel on the right",
            (_, "highlight" or "underline" or "strike" or "squiggly") => "Drag across text",
            (_, "link") => "Drag across the area to make clickable",
            (_, "find") => "Ctrl F finds, Ctrl H replaces",
            (_, "crop") => "Drag around the part of the page to keep",
            (_, "snapshot") => "Drag across the area to copy as a picture",
            (_, "textbox" or "stamp") => "Click where it goes",
            (_, "callout") => "Press on the thing to point at, drag to where the words go",
            (_, "fselect") => "Click a field to rename, move or delete it",
            (_, "ftext" or "fdrop" or "fdate" or "fsign") => "Drag the field's size on the page",
            (_, "fcheck" or "fradio") => "Click where it goes",
            (_, "pen" or "marker") => "Draw on the page",
            (_, "note") => "Click where the note goes",
            (_, "eraser") => "Click a mark to remove it",
            (_, "fields") => "Click a field to fill it",
            (_, "sign" or "initials" or "date" or "check" or "cross") => "Click where it goes",
            _ => "Ctrl and scroll to zoom",
        };
    }

    /// Starts a tool by name, from the Tools page or the menus.
    public void StartTool(string action)
    {
        switch (action)
        {
            case "ocr": SetMode("edit"); SetTool("ocr"); break;
            case "redact": SetMode("edit"); SetTool("redact"); break;
            case "edit": SetMode("edit"); break;
            case "fill": SetMode("fill"); break;
            case "sign": SetMode("fill"); SetTool("sign"); break;
            case "annotate": SetMode("annotate"); break;
            case "pages": SetMode("pages"); break;
            case "watermark": _ = Watermark(); break;
            case "numbers": _ = PageNumbers(); break;
            case "flatten": _ = Flatten(); break;
            case "find": SetMode("edit"); SetTool("find"); break;
            case "link": SetMode("edit"); SetTool("link"); break;
            case "crop": SetMode("edit"); SetTool("crop"); break;
            case "stamp": SetMode("annotate"); SetTool("stamp"); break;
            case "textbox": SetMode("annotate"); SetTool("textbox"); break;
            case "forms": SetMode("form"); break;
            case "bookmarks": _ = SetSide("bookmarks"); break;
            case "comments": _ = SetSide("comments"); break;
            case "headerfooter": _ = HeaderFooterTool(false); break;
            case "bates": _ = HeaderFooterTool(true); break;
            case "background": _ = BackgroundTool(); break;
            case "resize": _ = ResizeTool(); break;
            case "interleave": _ = InterleaveTool(); break;
            case "read": SetReadMode(true); break;
        }
    }

    // ---------- Applying changes ----------

    private bool Typing() => FocusManager.GetFocusedElement(XamlRoot) is TextBox or PasswordBox or NumberBox or AutoSuggestBox;

    /// Runs one change, then refreshes what it touched. page = -1 means it may touch any page.
    private async Task<T?> Apply<T>(Func<Task<T>> edit, int page)
    {
        // A file whose owner limited changes needs the owner password first.
        if (_doc.Restricted && !await Unrestrict()) return default;
        // Changes run one after another, in the order they were asked for.
        await _gate.WaitAsync();
        _working = true;
        Busy.Visibility = Visibility.Visible;
        try { return await edit(); }
        catch (Exception ex)
        {
            _host.Toast(ex is PasswordNeededException ? "That file needs a password." : ex.Message);
            return default;
        }
        finally
        {
            Busy.Visibility = Visibility.Collapsed;
            _working = false;
            AfterChange(page);
            _gate.Release();
        }
    }

    private Task Apply(Func<Task> edit, int page) => Apply(async () => { await edit(); return true; }, page);

    private void AfterChange(int page)
    {
        bool structural = _doc.PageCount != _pages.Count
            || Enumerable.Range(0, _pages.Count).Any(i => Math.Abs(_doc.Sizes[i].W * _zoom * Dip - _pages[i].Frame.Width) > 1.5
                || Math.Abs(_doc.Sizes[i].H * _zoom * Dip - _pages[i].Frame.Height) > 1.5);
        if (structural) RebuildPages();
        else if (page >= 0) Invalidate(page);
        else for (int i = 0; i < _pages.Count; i++) Invalidate(i);
        if (_mode == "pages") BuildPagesGrid();
        _hits = []; _hitIndex = -1;
        UpdateState();
        UpdateOverlays();
        if (_mode is "fill" or "form" || _tool == "link") _ = ScanVisible();
        _ = RefreshSide();
    }

    private void Invalidate(int i)
    {
        _scans.Remove(i);
        if (i < _pages.Count) _pages[i].Rendered = 0;
        if (i < _thumbs.Count) _thumbs[i].Rendered = false;
        Schedule();
        _ = RenderThumbs();
    }

    /// Page count or sizes changed: rebuild the page frames and thumbnails, keeping the place.
    private void RebuildPages()
    {
        int keep = Math.Max(0, _current);
        ClearSelection();
        _scans.Clear();
        _redacts.Clear();
        foreach (var p in _pages) p.Image.Source = null;
        _pages.Clear();
        PagesPanel.Children.Clear();
        _thumbs.Clear();
        Thumbs.Children.Clear();
        BuildPages();
        BuildThumbs();
        ApplyEdges();
        _current = -1;
        PagesPanel.UpdateLayout();
        GoToPage(Math.Min(keep, _doc.PageCount - 1));
        UpdateCurrent();
        BuildDetails();
        Schedule();
        _thumbTimer.Stop(); _thumbTimer.Start();
    }

    private void UpdateState()
    {
        UndoBtn.IsEnabled = _doc.CanUndo;
        RedoBtn.IsEnabled = _doc.CanRedo;
        SaveBtn.IsEnabled = _doc.Dirty;
        StateText.Text = _doc.Dirty ? "Unsaved changes" : "No changes";
        StateDot.Fill = _doc.Dirty ? (Brush)Application.Current.Resources["Marker"] : (Brush)Application.Current.Resources["Online"];
        if (_hostTab != null) _hostTab.Header.Opacity = 1;
    }

    private void OnUndo(object sender, RoutedEventArgs e) => _ = Undo();
    private void OnRedo(object sender, RoutedEventArgs e) => _ = Redo();
    private void OnSave(object sender, RoutedEventArgs e) => _ = Save();

    private async Task Undo()
    {
        await CommitEditor();
        ClearSelection();
        await Apply(async () => { await _doc.UndoAsync(); }, -1);
    }

    private async Task Redo()
    {
        await CommitEditor();
        ClearSelection();
        await Apply(async () => { await _doc.RedoAsync(); }, -1);
    }

    /// Saves to the file itself. Returns false if it couldn't.
    public async Task<bool> Save()
    {
        await CommitEditor();
        if (!_doc.Dirty) return true;
        try
        {
            Busy.Visibility = Visibility.Visible;
            await _doc.SaveAsync();
            _recent.Pages = _doc.PageCount;
            _recent.Size = _doc.FileSize;
            Store.Save();
            if (!_doc.Encrypted) _ = Library.Index(_doc);
            _host.Toast($"Saved {Path.GetFileName(_doc.Path)}.");
            return true;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            _host.Toast($"Couldn't save over {Path.GetFileName(_doc.Path)}. It may be open in another app or read-only. Use Save a copy as (Ctrl Shift S) instead.");
            return false;
        }
        finally
        {
            Busy.Visibility = Visibility.Collapsed;
            UpdateState();
        }
    }

    // ---------- Scans ----------

    private async Task<PageScan?> Scan(int page)
    {
        if (_scans.TryGetValue(page, out var s) && s.Version == _doc.Version) return s;
        var r = await _doc.ScanAsync(page);
        if (r != null) _scans[page] = r;
        return r;
    }

    private PageScan? Cached(int page) => _scans.TryGetValue(page, out var s) && s.Version == _doc.Version ? s : null;

    private async Task ScanVisible()
    {
        var (first, last) = VisibleRange();
        for (int i = Math.Max(0, first - 1); i <= Math.Min(_pages.Count - 1, last + 1); i++)
        {
            if (Cached(i) != null) continue;
            await Scan(i);
            UpdateOverlay(i);
        }
    }

    // ---------- Overlays ----------

    private void HookOverlay(XCanvas overlay, int page)
    {
        overlay.PointerPressed += (_, e) => OnPress(page, overlay, e);
        overlay.PointerMoved += (_, e) => OnMove(page, overlay, e);
        overlay.PointerReleased += (_, e) => OnRelease(page, overlay, e);
        overlay.PointerCaptureLost += (_, _) => { if (_drag != Drag.None) CancelDrag(); };
        overlay.DoubleTapped += (_, e) => OnDoubleTap(page, overlay, e);
    }

    private Point Dev(XCanvas overlay, PointerRoutedEventArgs e)
    {
        var p = e.GetCurrentPoint(overlay).Position;
        return new Point(p.X / Z, p.Y / Z);
    }

    private static void Place(FrameworkElement el, DRect r, double z)
    {
        XCanvas.SetLeft(el, r.X * z);
        XCanvas.SetTop(el, r.Y * z);
        el.Width = Math.Max(1, r.W * z);
        el.Height = Math.Max(1, r.H * z);
    }

    private void UpdateOverlays()
    {
        for (int i = 0; i < _pages.Count; i++) UpdateOverlay(i);
    }

    /// Redraws what sits on top of a page: selection, pending redactions, form fields.
    private void UpdateOverlay(int i)
    {
        if (i >= _pages.Count) return;
        var ov = _pages[i].Overlay;
        // Keep the live text editor; rebuild the rest.
        for (int k = ov.Children.Count - 1; k >= 0; k--)
            if (ov.Children[k] != _editor) ov.Children.RemoveAt(k);
        if (_sel != null && _sel.Page == i)
        {
            _selVis = new Border { BorderBrush = Cobalt, BorderThickness = new Thickness(1.5), CornerRadius = new CornerRadius(2), IsHitTestVisible = false, Background = new SolidColorBrush(Windows.UI.Color.FromArgb(18, 51, 70, 240)) };
            Place(_selVis, _sel.Box.Inflate(2 / Z), Z);
            ov.Children.Add(_selVis);
            if (_sel.Kind is not ("annot" or "field"))
            {
                _handle = new Border { Width = 10, Height = 10, Background = new SolidColorBrush(Microsoft.UI.Colors.White), BorderBrush = Cobalt, BorderThickness = new Thickness(1.5), CornerRadius = new CornerRadius(2), IsHitTestVisible = false };
                XCanvas.SetLeft(_handle, _sel.Box.Right * Z - 3);
                XCanvas.SetTop(_handle, _sel.Box.Bottom * Z - 3);
                ov.Children.Add(_handle);
            }
        }
        if (_redacts.TryGetValue(i, out var boxes))
            foreach (var b in boxes)
            {
                var r = new Rectangle { Stroke = (Brush)Application.Current.Resources["Signal"], StrokeThickness = 1.5, StrokeDashArray = [4, 2], Fill = new SolidColorBrush(Windows.UI.Color.FromArgb(70, 229, 72, 77)), IsHitTestVisible = false };
                Place(r, b, Z);
                ov.Children.Add(r);
            }
        if (_mode == "fill" && _tool == "fields" && Cached(i) is { } scan) AddFieldControls(i, ov, scan);
        OverlayExtra(i, ov);
        if (_editor != null && _editor.Parent == ov) { ov.Children.Remove(_editor); ov.Children.Add(_editor); PositionEditor(); }
    }

    // ---------- Selection ----------

    private void Select(Sel? s)
    {
        int old = _sel?.Page ?? -1;
        _sel = s;
        if (old >= 0) UpdateOverlay(old);
        if (s != null) UpdateOverlay(s.Page);
        BuildPanel();
    }

    private void ClearSelection() { if (_sel != null) Select(null); }

    private static Sel? HitObject(PageScan s, double x, double y)
    {
        var run = s.Runs.Where(r => r.Box.Inflate(1.5).Contains(x, y)).OrderBy(r => r.Box.W * r.Box.H).FirstOrDefault();
        if (run != null) return new Sel { Page = s.Page, Kind = "run", Objs = run.Objects, Box = run.Box, Run = run };
        double pageArea = s.Geo.W * s.Geo.H;
        var o = s.Objects.Where(o => o.Type != Pdfium.ObjText && o.Box.Inflate(3).Contains(x, y) && o.Box.W * o.Box.H < pageArea * 0.85)
            .OrderBy(o => o.Type == Pdfium.ObjPath ? 1 : 0).ThenBy(o => o.Box.W * o.Box.H).FirstOrDefault();
        if (o != null) return new Sel { Page = s.Page, Kind = "obj", Objs = [o.Index], Box = o.Box, Obj = o };
        return null;
    }

    private static AnnotInfo? HitAnnot(PageScan s, double x, double y) =>
        s.Annots.Where(a => a.Subtype is not (Pdfium.AnnotLink or Pdfium.AnnotPopup) && a.Box.Inflate(2).Contains(x, y))
            .OrderBy(a => a.Box.W * a.Box.H).FirstOrDefault();

    /// Selects the objects with these indices after a change (used for newly added content).
    private async Task SelectObjects(int page, int[] objs)
    {
        if (objs.Length == 0) return;
        var s = await Scan(page);
        if (s == null) return;
        var run = s.Runs.FirstOrDefault(r => objs.Length == r.Objects.Length && !objs.Except(r.Objects).Any());
        if (run != null) { Select(new Sel { Page = page, Kind = "run", Objs = run.Objects, Box = run.Box, Run = run }); return; }
        var list = s.Objects.Where(o => objs.Contains(o.Index)).ToList();
        if (list.Count == 0) return;
        var box = list.Select(o => o.Box).Aggregate((a, b) => a.Union(b));
        Select(new Sel { Page = page, Kind = list.Count == 1 ? "obj" : "objs", Objs = objs, Box = box, Obj = list.Count == 1 ? list[0] : null });
    }

    // ---------- Pointer ----------

    private async void OnPress(int page, XCanvas ov, PointerRoutedEventArgs e)
    {
        var props = e.GetCurrentPoint(ov).Properties;
        if (!props.IsLeftButtonPressed && e.Pointer.PointerDeviceType == Microsoft.UI.Input.PointerDeviceType.Mouse) return;
        if (_working) return;
        Focus(FocusState.Programmatic);
        var p = Dev(ov, e);
        if (_editor != null) { await CommitEditor(); e.Handled = true; return; }
        _start = _last = p;
        _moved = false;
        _dragPage = page;
        e.Handled = true;

        if (_mode == "pages") return;
        string tool = _tool;
        if (await PressExtra(page, ov, e, p, tool)) { UpdateCursor(); return; }
        switch (tool)
        {
            case "select" when _mode != "annotate":
            {
                var s = Cached(page) ?? await Scan(page);
                if (s == null) return;
                if (_sel != null && _sel.Page == page && _sel.Kind != "annot" && Math.Abs(p.X - _sel.Box.Right) < 7 / Z + 2 && Math.Abs(p.Y - _sel.Box.Bottom) < 7 / Z + 2)
                {
                    _drag = Drag.Resize;
                    ov.CapturePointer(e.Pointer);
                    return;
                }
                var hit = HitObject(s, p.X, p.Y);
                _clickedSelected = hit != null && _sel != null && _sel.Page == page && hit.Objs.SequenceEqual(_sel.Objs);
                if (hit == null) { ClearSelection(); return; }
                if (!_clickedSelected) Select(hit);
                _drag = Drag.Move;
                ov.CapturePointer(e.Pointer);
                return;
            }
            case "select":
            {
                var s = await Scan(page);
                var a = s == null ? null : HitAnnot(s, p.X, p.Y);
                Select(a == null ? null : new Sel { Page = page, Kind = "annot", Box = a.Box, Annot = a });
                return;
            }
            case "eraser":
            {
                var s = await Scan(page);
                var a = s == null ? null : HitAnnot(s, p.X, p.Y);
                if (a == null) { _host.Toast("There's no mark there. Click a highlight, drawing, shape or note."); return; }
                await Apply(() => _doc.RemoveAnnotAsync(page, a.Index), page);
                return;
            }
            case "text":
                OpenEditor(page, null, p.X, p.Y);
                return;
            case "note":
            {
                var text = await Dialogs.AskText(this, "Note", "", "", "Add note", true, "Write a comment");
                if (string.IsNullOrWhiteSpace(text)) return;
                await Apply(() => _doc.AddNoteAsync(page, p.X, p.Y, text.Trim(), _noteColor), page);
                return;
            }
            case "sign" or "initials":
                await PlaceSignature(page, p, tool);
                return;
            case "date":
            {
                var objs = await Apply(() => _doc.AddTextAsync(page, p.X, p.Y - _textSize * 0.5, DateTime.Now.ToString(_dateFormat), CurrentStyle()), page);
                if (objs != null) await SelectObjects(page, objs);
                return;
            }
            case "check" or "cross":
            {
                double s = _checkSize;
                IReadOnlyList<IReadOnlyList<(double, double)>> strokes = tool == "check"
                    ? [[(p.X - 0.45 * s, p.Y), (p.X - 0.12 * s, p.Y + 0.33 * s), (p.X + 0.5 * s, p.Y - 0.4 * s)]]
                    : [[(p.X - 0.4 * s, p.Y - 0.4 * s), (p.X + 0.4 * s, p.Y + 0.4 * s)], [(p.X + 0.4 * s, p.Y - 0.4 * s), (p.X - 0.4 * s, p.Y + 0.4 * s)]];
                var objs = await Apply(() => _doc.AddStrokesAsync(page, strokes, _textColor, Math.Max(1, s / 8)), page);
                if (objs != null) await SelectObjects(page, objs);
                return;
            }
            case "highlight" or "underline" or "strike" or "squiggly":
            {
                var s = Cached(page) ?? await Scan(page);
                _markStart = s == null ? -1 : NearestChar(s, p.X, p.Y);
                _drag = Drag.Markup;
                ov.CapturePointer(e.Pointer);
                return;
            }
            case "pen" or "marker":
                _ink.Clear();
                _ink.Add((p.X, p.Y));
                _inkLine = new Polyline
                {
                    Stroke = new SolidColorBrush(Dialogs.ToColor(tool == "pen" ? _penColor : _markerColor)) { Opacity = tool == "marker" ? 0.45 : 1 },
                    StrokeThickness = (tool == "pen" ? _penWidth : _markerWidth) * Z,
                    StrokeLineJoin = PenLineJoin.Round, StrokeStartLineCap = PenLineCap.Round, StrokeEndLineCap = PenLineCap.Round, IsHitTestVisible = false,
                };
                _inkLine.Points.Add(new Point(p.X * Z, p.Y * Z));
                ov.Children.Add(_inkLine);
                _drag = Drag.Draw;
                ov.CapturePointer(e.Pointer);
                return;
            case "shape" or "ashape" or "redact":
            {
                bool ellipse = _shape == ShapeKind.Ellipse && tool != "redact";
                bool line = _shape is ShapeKind.Line or ShapeKind.Arrow && tool != "redact";
                _preview = line ? new Line { Stroke = new SolidColorBrush(Dialogs.ToColor(_stroke)), StrokeThickness = Math.Max(1, _width * Z) }
                    : ellipse ? new Ellipse() : new Rectangle();
                if (!line)
                {
                    _preview.Stroke = tool == "redact" ? (Brush)Application.Current.Resources["Signal"] : new SolidColorBrush(Dialogs.ToColor(_stroke));
                    _preview.StrokeThickness = tool == "redact" ? 1.5 : Math.Max(1, _width * Z);
                    if (tool == "redact") _preview.Fill = new SolidColorBrush(Windows.UI.Color.FromArgb(70, 229, 72, 77));
                    else if ((_fill & 0xFF) != 0 && tool == "shape") _preview.Fill = new SolidColorBrush(Dialogs.ToColor(_fill));
                }
                _preview.IsHitTestVisible = false;
                ov.Children.Add(_preview);
                UpdatePreview();
                _drag = tool == "redact" ? Drag.Rubber : Drag.Draw;
                ov.CapturePointer(e.Pointer);
                return;
            }
        }
    }

    private void UpdatePreview()
    {
        if (_preview is Line l)
        {
            l.X1 = _start.X * Z; l.Y1 = _start.Y * Z; l.X2 = _last.X * Z; l.Y2 = _last.Y * Z;
        }
        else if (_preview != null) Place(_preview, DRect.FromPoints(_start.X, _start.Y, _last.X, _last.Y), Z);
    }

    private void OnMove(int page, XCanvas ov, PointerRoutedEventArgs e)
    {
        if (_drag == Drag.None || page != _dragPage) return;
        var p = Dev(ov, e);
        if (Math.Abs(p.X - _start.X) * Z > 3 || Math.Abs(p.Y - _start.Y) * Z > 3) _moved = true;
        _last = p;
        if (MoveExtra(e)) return;
        switch (_drag)
        {
            case Drag.Move when _moved && _sel != null:
                Place(_selVis!, new DRect(_sel.Box.X + p.X - _start.X, _sel.Box.Y + p.Y - _start.Y, _sel.Box.W, _sel.Box.H).Inflate(2 / Z), Z);
                if (_handle != null) _handle.Visibility = Visibility.Collapsed;
                break;
            case Drag.Resize when _sel != null:
            {
                double k = ResizeFactor();
                Place(_selVis!, new DRect(_sel.Box.X, _sel.Box.Y, _sel.Box.W * k, _sel.Box.H * k), Z);
                if (_handle != null) { XCanvas.SetLeft(_handle, (_sel.Box.X + _sel.Box.W * k) * Z - 3); XCanvas.SetTop(_handle, (_sel.Box.Y + _sel.Box.H * k) * Z - 3); }
                break;
            }
            case Drag.Draw when _inkLine != null:
                foreach (var pp in e.GetIntermediatePoints(ov).Reverse())
                {
                    var q = pp.Position;
                    _ink.Add((q.X / Z, q.Y / Z));
                    _inkLine.Points.Add(q);
                }
                break;
            case Drag.Draw or Drag.Rubber:
                UpdatePreview();
                break;
            case Drag.Markup:
                ShowMarkup(page, ov);
                break;
        }
    }

    private double ResizeFactor()
    {
        if (_sel == null) return 1;
        double kx = (_last.X - _sel.Box.X) / Math.Max(1, _sel.Box.W), ky = (_last.Y - _sel.Box.Y) / Math.Max(1, _sel.Box.H);
        return Math.Clamp(Math.Max(kx, ky), 0.1, 20);
    }

    private async void OnRelease(int page, XCanvas ov, PointerRoutedEventArgs e)
    {
        if (_drag == Drag.None || page != _dragPage) return;
        var drag = _drag;
        _drag = Drag.None;
        ov.ReleasePointerCapture(e.Pointer);
        var a = (_start.X, _start.Y); var b = (_last.X, _last.Y);
        if (await ReleaseExtra(page, ov, drag, a, b)) { UpdateCursor(); return; }
        switch (drag)
        {
            case Drag.Move when _sel != null:
                if (_moved)
                {
                    double dx = _last.X - _start.X, dy = _last.Y - _start.Y;
                    var sel = _sel;
                    if (sel.Kind == "annot" && sel.Annot != null)
                    {
                        await Apply(() => _doc.MoveAnnotAsync(page, sel.Annot.Index, dx, dy), page);
                        await SelectAnnot(page, sel.Annot.Index);
                    }
                    else if (sel.Kind == "field" && sel.Field != null)
                    {
                        ClearSelection();
                        await Apply(() => _doc.MoveFieldAsync(page, sel.Field.Annot, dx, dy), page);
                    }
                    else
                    {
                        await Apply(() => _doc.MoveAsync(page, sel.Objs, dx, dy), page);
                        await SelectObjects(page, sel.Objs);
                    }
                }
                else if (_clickedSelected && _sel.Kind == "run") OpenEditor(page, _sel, 0, 0);
                break;
            case Drag.Resize when _sel != null:
            {
                double k = ResizeFactor();
                var sel = _sel;
                if (Math.Abs(k - 1) > 0.02)
                {
                    await Apply(() => _doc.ScaleAsync(page, sel.Objs, k, sel.Box.X, sel.Box.Y), page);
                    await SelectObjects(page, sel.Objs);
                }
                else UpdateOverlay(page);
                break;
            }
            case Drag.Draw when _inkLine != null:
            {
                ov.Children.Remove(_inkLine);
                _inkLine = null;
                var pts = Simplify(_ink, 0.4);
                bool pen = _tool == "pen";
                await Apply(() => _doc.AddInkAsync(page, [pts], pen ? _penColor : (_markerColor & 0xFFFFFF00) | 0x73, pen ? _penWidth : _markerWidth), page);
                break;
            }
            case Drag.Draw:
            {
                if (_preview != null) ov.Children.Remove(_preview);
                _preview = null;
                if (!_moved) break;
                if (_tool == "ashape")
                {
                    if (_shape is ShapeKind.Rect or ShapeKind.Ellipse)
                        await Apply(() => _doc.AddBoxAnnotAsync(page, _shape == ShapeKind.Ellipse, DRect.FromPoints(a.Item1, a.Item2, b.Item1, b.Item2), _stroke, _width), page);
                    else
                    {
                        var strokes = new List<IReadOnlyList<(double, double)>> { new[] { a, b } };
                        if (_shape == ShapeKind.Arrow)
                        {
                            double ang = Math.Atan2(b.Item2 - a.Item2, b.Item1 - a.Item1), len = Math.Max(8, _width * 4);
                            strokes.Add(new[] { (b.Item1 - len * Math.Cos(ang - 0.45), b.Item2 - len * Math.Sin(ang - 0.45)), b, (b.Item1 - len * Math.Cos(ang + 0.45), b.Item2 - len * Math.Sin(ang + 0.45)) });
                        }
                        await Apply(() => _doc.AddInkAsync(page, strokes, _stroke, _width), page);
                    }
                }
                else
                {
                    var objs = await Apply(() => _doc.AddShapeAsync(page, _shape, a, b, _stroke, _fill, _width), page);
                    if (objs != null) await SelectObjects(page, objs);
                }
                break;
            }
            case Drag.Rubber:
                if (_preview != null) ov.Children.Remove(_preview);
                _preview = null;
                if (!_moved) break;
                if (!_redacts.TryGetValue(page, out var list)) _redacts[page] = list = [];
                list.Add(DRect.FromPoints(a.Item1, a.Item2, b.Item1, b.Item2));
                UpdateOverlay(page);
                BuildPanel();
                break;
            case Drag.Markup:
            {
                foreach (var r in _markVis) ov.Children.Remove(r);
                _markVis.Clear();
                var rects = _markRects;
                _markRects = [];
                if (rects.Count == 0 && _moved) rects = [DRect.FromPoints(a.Item1, a.Item2, b.Item1, b.Item2)];
                if (rects.Count == 0) break;
                int sub = _tool switch { "underline" => Pdfium.AnnotUnderline, "strike" => Pdfium.AnnotStrikeout, "squiggly" => Pdfium.AnnotSquiggly, _ => Pdfium.AnnotHighlight };
                uint color = sub == Pdfium.AnnotHighlight ? _markColor : _lineColor;
                await Apply(() => _doc.AddMarkupAsync(page, sub, rects, color), page);
                break;
            }
        }
    }

    private void CancelDrag()
    {
        _drag = Drag.None;
        if (_inkLine?.Parent is XCanvas c1) c1.Children.Remove(_inkLine);
        if (_preview?.Parent is XCanvas c2) c2.Children.Remove(_preview);
        foreach (var r in _markVis) (r.Parent as XCanvas)?.Children.Remove(r);
        _markVis.Clear();
        _inkLine = null; _preview = null;
    }

    private void OnDoubleTap(int page, XCanvas ov, DoubleTappedRoutedEventArgs e)
    {
        if (_mode == "annotate" || _mode == "pages" || _tool != "select" || _sel == null || _sel.Page != page || _sel.Kind != "run") return;
        OpenEditor(page, _sel, 0, 0);
        e.Handled = true;
    }

    private static List<(double X, double Y)> Simplify(List<(double X, double Y)> pts, double min)
    {
        var r = new List<(double, double)>();
        foreach (var p in pts)
            if (r.Count == 0 || Math.Abs(p.X - r[^1].Item1) + Math.Abs(p.Y - r[^1].Item2) >= min) r.Add(p);
        if (r.Count == 1 && pts.Count > 1) r.Add(pts[^1]);
        return r;
    }

    // ---------- Text markup ----------

    private static int NearestChar(PageScan s, double x, double y)
    {
        int best = -1;
        double bd = 8;
        for (int i = 0; i < s.Chars.Count; i++)
        {
            var c = s.Chars[i];
            if (c.Box.W <= 0 || c.Generated) continue;
            double dx = x < c.Box.X ? c.Box.X - x : x > c.Box.Right ? x - c.Box.Right : 0;
            double dy = y < c.Box.Y ? c.Box.Y - y : y > c.Box.Bottom ? y - c.Box.Bottom : 0;
            double d = dx + dy * 2;
            if (d < bd) { bd = d; best = i; }
        }
        return best;
    }

    private void ShowMarkup(int page, XCanvas ov)
    {
        foreach (var r in _markVis) ov.Children.Remove(r);
        _markVis.Clear();
        var s = Cached(page);
        if (s == null || _markStart < 0)
        {
            _markRects = [];
            var box = DRect.FromPoints(_start.X, _start.Y, _last.X, _last.Y);
            var rr = new Rectangle { Fill = new SolidColorBrush(Dialogs.ToColor(_tool == "highlight" ? _markColor : _lineColor)) { Opacity = 0.35 }, IsHitTestVisible = false };
            Place(rr, box, Z);
            ov.Children.Add(rr);
            _markVis.Add(rr);
            return;
        }
        int end = NearestChar(s, _last.X, _last.Y);
        if (end < 0) end = _markStart;
        int i0 = Math.Min(_markStart, end), i1 = Math.Max(_markStart, end);
        var lines = new List<DRect>();
        DRect? cur = null;
        for (int i = i0; i <= i1; i++)
        {
            var c = s.Chars[i];
            if (c.Box.W <= 0 || c.Generated && char.IsWhiteSpace(c.C) && c.C != ' ') continue;
            if (c.Box.W <= 0) continue;
            if (cur != null && Math.Abs((cur.Value.Y + cur.Value.H / 2) - (c.Box.Y + c.Box.H / 2)) > Math.Max(cur.Value.H, c.Box.H) * 0.6)
            { lines.Add(cur.Value); cur = null; }
            cur = cur == null ? c.Box : cur.Value.Union(c.Box);
        }
        if (cur != null) lines.Add(cur.Value);
        _markRects = lines;
        foreach (var l in lines)
        {
            var rr = new Rectangle { Fill = new SolidColorBrush(Dialogs.ToColor(_tool == "highlight" ? _markColor : _lineColor)) { Opacity = 0.35 }, IsHitTestVisible = false };
            Place(rr, l, Z);
            ov.Children.Add(rr);
            _markVis.Add(rr);
        }
    }

    // ---------- Text editor ----------

    private TextStyle CurrentStyle() => new(_face, _bold, _italic, _textSize, _textColor);

    private void OpenEditor(int page, Sel? target, double x, double y)
    {
        CloseEditor(false);
        var run = target?.Run;
        _editor = new TextBox
        {
            Text = run?.Text ?? "",
            AcceptsReturn = run == null,
            TextWrapping = TextWrapping.NoWrap,
            Padding = new Thickness(3, 0, 3, 0),
            MinHeight = 0,
            BorderThickness = new Thickness(1.5),
            BorderBrush = Cobalt,
            Background = new SolidColorBrush(Windows.UI.Color.FromArgb(235, 255, 255, 255)),
            Foreground = new SolidColorBrush(Dialogs.ToColor(run != null && !run.Invisible ? run.Rgba : _textColor)),
            CornerRadius = new CornerRadius(3),
            PlaceholderText = run == null ? "Type here" : "",
            RequestedTheme = ElementTheme.Light,
        };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(_editor, "Text being edited");
        _editing = (page, target, x, y);
        _editor.PreviewKeyDown += (_, e) =>
        {
            if (e.Key == VirtualKey.Escape) { CloseEditor(false); e.Handled = true; Focus(FocusState.Programmatic); }
            else if (e.Key == VirtualKey.Enter && (run != null || !IsShift())) { e.Handled = true; _ = CommitEditor(); }
        };
        _editor.LostFocus += (_, _) => _ = CommitEditor();
        _pages[page].Overlay.Children.Add(_editor);
        PositionEditor();
        _editor.Loaded += (_, _) => { _editor?.Focus(FocusState.Programmatic); _editor?.SelectAll(); };
        StatusHint.Text = run == null ? "Enter adds the text, Shift Enter starts a new line, Esc cancels" : "Enter saves the change, Esc cancels";
    }

    private static bool IsShift() =>
        Microsoft.UI.Input.InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Shift).HasFlag(Windows.UI.Core.CoreVirtualKeyStates.Down);

    private void PositionEditor()
    {
        if (_editor == null || _editing == null) return;
        var (_, target, x, y) = _editing.Value;
        double size = target?.Run?.Size ?? _textSize;
        _editor.FontSize = Math.Max(8, size * Z * 0.95);
        _editor.FontFamily = new FontFamily(_face switch { Face.Serif => "Times New Roman", Face.Mono => "Consolas", _ => "Arial" });
        if (target != null)
        {
            XCanvas.SetLeft(_editor, target.Box.X * Z - 4);
            XCanvas.SetTop(_editor, target.Box.Y * Z - 3);
            _editor.MinWidth = target.Box.W * Z + 40;
        }
        else
        {
            XCanvas.SetLeft(_editor, x * Z - 4);
            XCanvas.SetTop(_editor, y * Z - 3);
            _editor.MinWidth = 160;
        }
    }

    private void CloseEditor(bool keepFocus)
    {
        if (_editor?.Parent is XCanvas c) c.Children.Remove(_editor);
        _editor = null;
        _editing = null;
        if (!keepFocus) AfterToolChangeHintOnly();
    }

    private void AfterToolChangeHintOnly()
    {
        if (StatusHint.Text.StartsWith("Enter")) StatusHint.Text = "Click to select, click again to edit text, drag to move";
    }

    private async Task CommitEditor()
    {
        if (_editor == null || _editing == null) return;
        var (page, target, x, y) = _editing.Value;
        string text = _editor.Text.Replace("\r\n", "\n").Replace('\r', '\n');
        CloseEditor(true);
        AfterToolChangeHintOnly();
        if (target?.Run is { } run)
        {
            if (text == run.Text) return;
            uint paper = 0xFFFFFFFF, ink = 0x000000FF;
            if (run.Invisible) (paper, ink) = await _doc.SampleColorsAsync(page, run.Box);
            var objs = await Apply(() => _doc.SetTextAsync(page, run.Objects, text.Replace('\n', ' '), null, paper, ink), page);
            if (objs is { Length: > 0 }) await SelectObjects(page, objs);
            else ClearSelection();
        }
        else if (text.Trim().Length > 0)
        {
            var objs = await Apply(() => _doc.AddTextAsync(page, x, y, text, CurrentStyle()), page);
            if (objs != null) await SelectObjects(page, objs);
        }
    }

    // ---------- Keyboard ----------

    protected override async void OnKeyDown(KeyRoutedEventArgs e)
    {
        base.OnKeyDown(e);
        if (e.Handled || Typing() || Visibility != Visibility.Visible) return;
        if (e.Key == VirtualKey.Escape && _reading) { e.Handled = true; SetReadMode(false); return; }
        if (e.Key == VirtualKey.Space && !_spaceDown && _drag == Drag.None) { _spaceDown = true; UpdateCursor(); e.Handled = true; return; }
        if (e.Key == VirtualKey.H && !IsCtrl()) { e.Handled = true; SetHand(!_hand); return; }
        if (_mode == "pages")
        {
            if (e.Key == VirtualKey.Delete) { e.Handled = true; await PagesAction("delete"); }
            return;
        }
        if (_sel == null) return;
        var sel = _sel;
        switch (e.Key)
        {
            case VirtualKey.Delete or VirtualKey.Back:
                e.Handled = true;
                await DeleteSelection();
                break;
            case VirtualKey.Escape:
                e.Handled = true;
                ClearSelection();
                break;
            case VirtualKey.Enter when sel.Kind == "run":
                e.Handled = true;
                OpenEditor(sel.Page, sel, 0, 0);
                break;
            case VirtualKey.Left or VirtualKey.Right or VirtualKey.Up or VirtualKey.Down when sel.Kind is not ("annot" or "field"):
            {
                e.Handled = true;
                double step = IsShift() ? 10 : 1;
                double dx = e.Key == VirtualKey.Left ? -step : e.Key == VirtualKey.Right ? step : 0;
                double dy = e.Key == VirtualKey.Up ? -step : e.Key == VirtualKey.Down ? step : 0;
                await Apply(() => _doc.MoveAsync(sel.Page, sel.Objs, dx, dy), sel.Page);
                await SelectObjects(sel.Page, sel.Objs);
                break;
            }
        }
    }

    private async Task DeleteSelection()
    {
        var sel = _sel;
        if (sel == null) return;
        ClearSelection();
        if (sel.Kind == "annot" && sel.Annot != null) await Apply(() => _doc.RemoveAnnotAsync(sel.Page, sel.Annot.Index), sel.Page);
        else if (sel.Kind == "field" && sel.Field != null) await Apply(() => _doc.DeleteFieldAsync(sel.Page, sel.Field.Annot), sel.Page);
        else await Apply(() => _doc.DeleteAsync(sel.Page, sel.Objs), sel.Page);
    }

    // ---------- Images, signatures ----------

    private async Task PlaceImage()
    {
        var files = await _host.Tools.PickImages();
        var path = files.FirstOrDefault();
        if (path == null) return;
        int page = Math.Max(0, _current);
        try
        {
            var px = await Imaging.DecodeAsync(await File.ReadAllBytesAsync(path), 2400, keepAlpha: true);
            var jpeg = await Imaging.JpegAsync(px, 0.9);
            var (pw, ph) = _doc.Sizes[page];
            double w = Math.Min(pw * 0.5, px.Width * 0.75), h = w * px.Height / px.Width;
            if (h > ph * 0.6) { h = ph * 0.6; w = h * px.Width / px.Height; }
            var r = new DRect((pw - w) / 2, (ph - h) / 2, w, h);
            SetToolQuiet("select");
            var objs = await Apply(() => _doc.AddImageAsync(page, jpeg, r, px), page);
            if (objs != null) await SelectObjects(page, objs);
            _host.Toast("Image added. Drag it into place, or drag the corner to resize.");
        }
        catch (Exception ex) { _host.Toast($"That image couldn't be added: {ex.Message}"); }
    }

    private void SetToolQuiet(string tool)
    {
        _tool = tool;
        BuildRail();
        AfterToolChange();
    }

    private async Task NewSignature(string kind)
    {
        var s = await Dialogs.SignaturePad(this, kind);
        if (s == null) return;
        Store.State.Signs.RemoveAll(x => x.Kind == kind);
        Store.State.Signs.Add(s);
        Store.Save();
        BuildPanel();
        _host.Toast("Saved. Click on the page where it should go.");
    }

    private async Task PlaceSignature(int page, Point p, string kind)
    {
        var sign = Store.State.Signs.FirstOrDefault(s => s.Kind == kind);
        if (sign == null) { await NewSignature(kind); return; }
        int[]? objs;
        if (sign.Typed != null)
        {
            double size = kind == "initials" ? 18 : 24;
            objs = await Apply(() => _doc.AddTextAsync(page, p.X, p.Y - size * 0.6, sign.Typed, new TextStyle(Face.Script, false, false, size, _textColor)), page);
        }
        else
        {
            double w = kind == "initials" ? 60 : 150, h = w / Math.Max(0.2, sign.Aspect);
            if (h > (kind == "initials" ? 36 : 60)) { h = kind == "initials" ? 36 : 60; w = h * sign.Aspect; }
            double x0 = p.X, y0 = p.Y - h / 2;
            var strokes = sign.Strokes.Select(st => (IReadOnlyList<(double, double)>)st.Select(q => (x0 + q[0] * w, y0 + q[1] * h)).ToList()).ToList();
            objs = await Apply(() => _doc.AddStrokesAsync(page, strokes, _textColor, kind == "initials" ? 1.1 : 1.4), page);
        }
        if (objs != null) await SelectObjects(page, objs);
    }

    // ---------- Form fields ----------

    private void AddFieldControls(int page, XCanvas ov, PageScan scan)
    {
        foreach (var f in scan.Fields)
        {
            var box = f.Box;
            FrameworkElement el;
            switch (f.Type)
            {
                case Pdfium.FieldText:
                {
                    var tb = new TextBox
                    {
                        Text = f.Value, Padding = new Thickness(3, 0, 3, 0), MinHeight = 0, MinWidth = 0,
                        FontSize = Math.Clamp(box.H * Z * 0.55, 8, 16), BorderThickness = new Thickness(1),
                        // Opaque, so the page's own drawing of the value doesn't show through as a second copy.
                        BorderBrush = Cobalt, Background = new SolidColorBrush(Windows.UI.Color.FromArgb(255, 238, 241, 255)),
                        VerticalContentAlignment = VerticalAlignment.Center, RequestedTheme = ElementTheme.Light,
                        AcceptsReturn = box.H > 40, TextWrapping = box.H > 40 ? TextWrapping.Wrap : TextWrapping.NoWrap,
                    };
                    Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(tb, f.Name.Length > 0 ? f.Name : "Form field");
                    ToolTipService.SetToolTip(tb, f.Name);
                    string original = f.Value;
                    async void Commit()
                    {
                        if (tb.Text == original) return;
                        original = tb.Text;
                        await Apply(() => _doc.SetFieldTextAsync(page, f.Annot, tb.Text), page);
                    }
                    tb.LostFocus += (_, _) => Commit();
                    tb.KeyDown += (_, e) => { if (e.Key == VirtualKey.Enter && !tb.AcceptsReturn) { e.Handled = true; Commit(); } };
                    el = tb;
                    break;
                }
                case Pdfium.FieldCheck or Pdfium.FieldRadio:
                {
                    var b = new Button
                    {
                        Style = (Style)Application.Current.Resources["Plain"], Padding = new Thickness(0),
                        BorderBrush = Cobalt, BorderThickness = new Thickness(1.5), CornerRadius = new CornerRadius(f.Type == Pdfium.FieldRadio ? 20 : 3),
                        Background = new SolidColorBrush(Windows.UI.Color.FromArgb(40, 51, 70, 240)),
                    };
                    Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(b, (f.Checked ? "Untick " : "Tick ") + f.Name);
                    ToolTipService.SetToolTip(b, f.Name);
                    b.Click += async (_, _) => await Apply(() => _doc.ToggleFieldAsync(page, f.Annot), page);
                    el = b;
                    break;
                }
                case Pdfium.FieldCombo or Pdfium.FieldList when f.Options.Length > 0:
                {
                    var cb = new ComboBox { ItemsSource = f.Options, SelectedIndex = f.Selected, MinWidth = 0, MinHeight = 0, Padding = new Thickness(4, 0, 0, 0), FontSize = Math.Clamp(box.H * Z * 0.5, 8, 15), RequestedTheme = ElementTheme.Light };
                    Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(cb, f.Name);
                    cb.SelectionChanged += async (_, _) =>
                    {
                        if (cb.SelectedIndex >= 0 && cb.SelectedIndex != f.Selected)
                            await Apply(() => _doc.SelectOptionAsync(page, f.Annot, cb.SelectedIndex), page);
                    };
                    el = cb;
                    break;
                }
                default:
                    continue;
            }
            Place(el, box, Z);
            ov.Children.Add(el);
        }
    }

    // ---------- Redaction and OCR ----------

    private int PendingRedactions => _redacts.Values.Sum(l => l.Count);

    private async Task ApplyRedactions()
    {
        int n = PendingRedactions;
        if (n == 0) return;
        if (!await Dialogs.Confirm(this, "Remove for good?", $"Everything under the {n} marked area{(n == 1 ? "" : "s")} will be deleted from the file: text, image pixels, drawings and comments. Undo works until you close the file.", "Redact"))
            return;
        int removed = 0;
        var pages = _redacts.Where(kv => kv.Value.Count > 0).ToList();
        _redacts.Clear();
        foreach (var (page, boxes) in pages)
            removed += await Apply(() => _doc.RedactAsync(page, boxes), page);
        BuildPanel();
        _host.Toast($"Redacted {n} area{(n == 1 ? "" : "s")}. Save to keep the change.");
    }

    private async Task MarkMatches(string query)
    {
        query = query.Trim();
        if (query.Length < 2) return;
        int found = 0;
        Busy.Visibility = Visibility.Visible;
        try
        {
            for (int i = 0; i < _doc.PageCount; i++)
            {
                var s = await Scan(i);
                if (s == null) continue;
                var text = new string([.. s.Chars.Select(c => c.C)]);
                int at = 0;
                while ((at = text.IndexOf(query, at, StringComparison.OrdinalIgnoreCase)) >= 0)
                {
                    DRect? box = null;
                    for (int k = at; k < at + query.Length; k++)
                        if (s.Chars[k].Box.W > 0) box = box == null ? s.Chars[k].Box : box.Value.Union(s.Chars[k].Box);
                    if (box != null)
                    {
                        if (!_redacts.TryGetValue(i, out var list)) _redacts[i] = list = [];
                        list.Add(box.Value.Inflate(0.5));
                        found++;
                    }
                    at += query.Length;
                }
                UpdateOverlay(i);
            }
        }
        finally { Busy.Visibility = Visibility.Collapsed; }
        BuildPanel();
        _host.Toast(found == 0 ? $"\"{query}\" doesn't appear in the text. Scanned pages need OCR first." : $"Marked {found} match{(found == 1 ? "" : "es")}. Check them, then choose Redact.");
    }

    private async Task RunOcr(bool allPages)
    {
        if (Ocr.Engine == null)
        {
            _host.Toast("Windows has no text recognition language installed. Add one in Settings > Time & language > Language & region.");
            return;
        }
        var pages = new List<int>();
        if (!allPages) pages.Add(Math.Max(0, _current));
        else
            for (int i = 0; i < _doc.PageCount; i++)
                if ((await _doc.PageTextAsync(i)).Trim().Length < 20) pages.Add(i);
        if (pages.Count == 0) { _host.Toast("Every page already has text. There's nothing to read."); return; }
        int words = 0;
        foreach (var p in pages)
        {
            _host.SetBusy($"Reading page {p + 1} ({pages.IndexOf(p) + 1} of {pages.Count})");
            try
            {
                var lines = await Ocr.ReadPageAsync(_doc, p);
                var ws = await _doc.NewWordsAsync(p, lines.SelectMany(l => l.Words).ToList());
                words += ws.Count;
                if (ws.Count > 0) await Apply(() => _doc.AddOcrTextAsync(p, ws), p);
            }
            catch (Exception ex) { _host.Toast(ex.Message); break; }
        }
        _host.SetBusy(null);
        _host.Toast(words == 0 ? "No new text was found. Words that are already text on the page are left as they are." : $"Read {words} words on {Fmt.Pages(pages.Count)}. The text is now searchable and you can click it to edit.");
    }

    // ---------- Whole-document tools ----------

    private async Task Watermark()
    {
        var o = await Dialogs.Watermark(this);
        if (o == null) return;
        await Apply(() => _doc.WatermarkAsync(o.Text, o.Size, o.Rgba, o.Angle, o.Bold), -1);
        _host.Toast("Watermark added to every page.");
    }

    private async Task PageNumbers()
    {
        var o = await Dialogs.PageNumbers(this);
        if (o == null) return;
        await Apply(() => _doc.PageNumbersAsync(o.Format, o.Spot, o.Size, 0x343A40FF, o.Start, o.SkipFirst), -1);
        _host.Toast("Page numbers added.");
    }

    private async Task Flatten()
    {
        if (!await Dialogs.Confirm(this, "Flatten?", "Highlights, notes, drawings and form fields become part of the pages. They'll look the same but can't be changed or removed afterwards.", "Flatten")) return;
        int n = await Apply(() => _doc.FlattenAsync(), -1);
        _host.Toast(n == 0 ? "There was nothing to flatten." : $"Flattened {Fmt.Pages(n)}.");
    }
}

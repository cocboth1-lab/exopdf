using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices.WindowsRuntime;
using System.Threading.Tasks;
using ExoPdf.Data;
using ExoPdf.Pdf;
using ExoPdf.UI;
using Microsoft.UI.Input;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Windows.ApplicationModel.DataTransfer;
using Windows.Foundation;
using Windows.System;
using XCanvas = Microsoft.UI.Xaml.Controls.Canvas;
using Path = System.IO.Path;

namespace ExoPdf.Views;

/// v0.6 tools: side panels (bookmarks, comments), find and replace, view modes, links, crop, stamps, text boxes,
/// callouts, building forms, margin text and page order tools, and owner restrictions.
public sealed partial class EditorView
{
    private bool _hand, _spaceDown, _reading;
    private string _side = "pages";
    private string? _beforeSnap;
    private DRect? _cropBox;
    private int _cropPage = -1;
    private Point _panStart;
    private double _panH, _panV;

    private sealed record FindHit(int Page, TextRun Run, int Start, int Length, DRect Box);
    private string _findText = "", _replaceText = "";
    private bool _matchCase, _wholeWord;
    private List<FindHit> _hits = [];
    private int _hitIndex = -1;

    private static readonly (string Text, uint Rgba)[] StampPresets =
    [
        ("APPROVED", 0x2F9E44FF), ("REJECTED", 0xE03131FF), ("DRAFT", 0x3346F0FF), ("CONFIDENTIAL", 0xE03131FF), ("FINAL", 0x2F9E44FF),
        ("REVIEWED", 0x3346F0FF), ("RECEIVED", 0x7048E8FF), ("PAID", 0x2F9E44FF), ("VOID", 0xE03131FF), ("SIGN HERE", 0xF08C00FF),
    ];
    private int _stampPick;
    private bool _stampDate = true;
    private double _boxSize = 11;
    private uint _boxText = 0x1B2236FF, _boxBorder = 0x3346F0FF, _boxFill = 0xFFFFFFFF;

    private List<Bookmark> _marks = [];
    private Bookmark? _markSel;
    private List<CommentInfo> _comments = [];

    private static bool IsCtrl() => InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Control).HasFlag(Windows.UI.Core.CoreVirtualKeyStates.Down);

    // ---------- Pointer hooks (called from OnPress, OnMove, OnRelease) ----------

    private async Task<bool> PressExtra(int page, XCanvas ov, PointerRoutedEventArgs e, Point p, string tool)
    {
        if (_hand || _spaceDown)
        {
            _panStart = e.GetCurrentPoint(Scroller).Position;
            _panH = Scroller.HorizontalOffset; _panV = Scroller.VerticalOffset;
            _drag = Drag.Pan;
            ov.CapturePointer(e.Pointer);
            return true;
        }
        if (_mode == "edit" && tool == "select" && IsCtrl())
        {
            var s = Cached(page) ?? await Scan(page);
            var link = s?.Annots.FirstOrDefault(a => a.Subtype == Pdfium.AnnotLink && a.Box.Inflate(1).Contains(p.X, p.Y));
            if (link != null) { await FollowLink(link.Target); return true; }
        }
        switch (tool)
        {
            case "link":
            {
                var s = Cached(page) ?? await Scan(page);
                var link = s?.Annots.FirstOrDefault(a => a.Subtype == Pdfium.AnnotLink && a.Box.Inflate(1).Contains(p.X, p.Y));
                if (link != null) { Select(new Sel { Page = page, Kind = "annot", Box = link.Box, Annot = link }); return true; }
                StartBox(ov, e, false);
                return true;
            }
            case "crop" or "snapshot" or "ftext" or "fdrop" or "fsign" or "fdate" or "fcheck" or "fradio":
                StartBox(ov, e, tool == "crop");
                return true;
            case "callout":
                _preview = new Line { Stroke = new SolidColorBrush(Dialogs.ToColor(_boxBorder != 0 ? _boxBorder : _boxText)), StrokeThickness = 1.5, IsHitTestVisible = false };
                ov.Children.Add(_preview);
                UpdatePreview();
                _drag = Drag.Line;
                ov.CapturePointer(e.Pointer);
                return true;
            case "textbox":
            {
                var text = await Dialogs.AskText(this, "Text box", "", "", "Add", true, "Type the text");
                if (string.IsNullOrWhiteSpace(text)) return true;
                int idx = await Apply(() => _doc.AddTextBoxAsync(page, p.X, p.Y, text.TrimEnd(), new BoxStyle(_boxSize, _boxText, _boxBorder, _boxFill)), page);
                await SelectAnnot(page, idx);
                return true;
            }
            case "stamp":
            {
                var list = AllStamps();
                var pick = list[Math.Clamp(_stampPick, 0, list.Count - 1)];
                int idx;
                if (pick.Jpeg != null)
                {
                    double w = 110, h = w / Math.Max(0.2, pick.Aspect);
                    if (h > 110) { h = 110; w = h * pick.Aspect; }
                    var jpeg = Convert.FromBase64String(pick.Jpeg);
                    var mask = pick.Mask();
                    idx = await Apply(() => _doc.AddImageStampAsync(page, new DRect(p.X - w / 2, p.Y - h / 2, w, h), jpeg, mask), page);
                }
                else
                {
                    string? sub = _stampDate ? DateTime.Now.ToString("d MMM yyyy") : null;
                    idx = await Apply(() => _doc.AddStampAsync(page, p.X, p.Y, pick.Text, pick.Rgba, sub), page);
                }
                await SelectAnnot(page, idx);
                return true;
            }
            case "fselect":
            {
                var s = Cached(page) ?? await Scan(page);
                var f = s?.Fields.Where(x => x.Box.Inflate(2).Contains(p.X, p.Y)).OrderBy(x => x.Box.W * x.Box.H).FirstOrDefault();
                if (f == null) { ClearSelection(); return true; }
                if (_sel?.Kind != "field" || _sel.Field?.Annot != f.Annot || _sel.Page != page)
                    Select(new Sel { Page = page, Kind = "field", Box = f.Box, Field = f });
                _drag = Drag.Move;
                ov.CapturePointer(e.Pointer);
                return true;
            }
            case "select" when _mode == "annotate":
            {
                var s = await Scan(page);
                var a = s == null ? null : HitAnnot(s, p.X, p.Y);
                Select(a == null ? null : new Sel { Page = page, Kind = "annot", Box = a.Box, Annot = a });
                if (a != null && Movable(a)) { _drag = Drag.Move; ov.CapturePointer(e.Pointer); }
                return true;
            }
            case "find":
                return true;
        }
        return false;
    }

    private static bool Movable(AnnotInfo a) => a.Kind is "textbox" or "callout" or "stamp" or "imagestamp";

    private void StartBox(XCanvas ov, PointerRoutedEventArgs e, bool keep)
    {
        _preview = new Rectangle
        {
            Stroke = Cobalt, StrokeThickness = 1.5, StrokeDashArray = [4, 2],
            Fill = new SolidColorBrush(Windows.UI.Color.FromArgb(28, 51, 70, 240)), IsHitTestVisible = false,
        };
        ov.Children.Add(_preview);
        UpdatePreview();
        _drag = Drag.Box;
        ov.CapturePointer(e.Pointer);
        _ = keep;
    }

    private bool MoveExtra(PointerRoutedEventArgs e)
    {
        switch (_drag)
        {
            case Drag.Pan:
            {
                var q = e.GetCurrentPoint(Scroller).Position;
                Scroller.ChangeView(Math.Max(0, _panH - (q.X - _panStart.X)), Math.Max(0, _panV - (q.Y - _panStart.Y)), null, true);
                return true;
            }
            case Drag.Box or Drag.Line:
                UpdatePreview();
                return true;
        }
        return false;
    }

    private async Task<bool> ReleaseExtra(int page, XCanvas ov, Drag drag, (double X, double Y) a, (double X, double Y) b)
    {
        if (drag == Drag.Pan) return true;
        if (drag is not (Drag.Box or Drag.Line)) return false;
        if (_preview != null) ov.Children.Remove(_preview);
        _preview = null;
        var rect = DRect.FromPoints(a.X, a.Y, b.X, b.Y);
        bool small = !_moved || rect.W < 4 || rect.H < 4;
        switch (_tool)
        {
            case "callout":
            {
                if (!_moved) { _host.Toast("Press on the thing to point at, then drag to where the words go."); return true; }
                var text = await Dialogs.AskText(this, "Callout", "", "", "Add", true, "Type the text");
                if (string.IsNullOrWhiteSpace(text)) return true;
                int idx = await Apply(() => _doc.AddTextBoxAsync(page, b.X, b.Y, text.TrimEnd(), new BoxStyle(_boxSize, _boxText, _boxBorder, _boxFill), a), page);
                await SelectAnnot(page, idx);
                return true;
            }
            case "link":
            {
                if (small) { _host.Toast("Drag across the area that should be clickable."); return true; }
                var target = await Dialogs.Link(this, _doc.PageCount, page);
                if (target == null) return true;
                await Apply(() => _doc.AddLinkAsync(page, rect, target.Value.Url, target.Value.Page), page);
                _host.Toast(target.Value.Url != null ? "Link added. Ctrl click it to try it." : $"Link to page {target.Value.Page + 1} added.");
                return true;
            }
            case "crop":
                if (small) { _host.Toast("Drag across the part of the page to keep."); return true; }
                _cropBox = rect;
                _cropPage = page;
                UpdateOverlays();
                BuildPanel();
                return true;
            case "snapshot":
                if (small) { _host.Toast("Drag across the area to copy."); return true; }
                await CopySnapshot(page, rect);
                return true;
            case "ftext" or "fdrop" or "fsign" or "fdate" or "fcheck" or "fradio":
                await CreateField(page, rect, small, a);
                return true;
        }
        return true;
    }

    // ---------- Overlay hook ----------

    private void OverlayExtra(int i, XCanvas ov)
    {
        foreach (var h in _hits.Where(h => h.Page == i))
        {
            bool cur = _hitIndex >= 0 && _hitIndex < _hits.Count && _hits[_hitIndex] == h;
            var r = new Rectangle { Fill = new SolidColorBrush(cur ? Windows.UI.Color.FromArgb(120, 255, 146, 43) : Windows.UI.Color.FromArgb(70, 255, 212, 59)), IsHitTestVisible = false, RadiusX = 1.5, RadiusY = 1.5 };
            Place(r, h.Box.Inflate(1), Z);
            ov.Children.Add(r);
        }
        var scan = Cached(i);
        if (_tool == "link" && scan != null)
            foreach (var l in scan.Annots.Where(a => a.Subtype == Pdfium.AnnotLink))
            {
                var r = new Rectangle { Stroke = Cobalt, StrokeThickness = 1.2, StrokeDashArray = [3, 2], Fill = new SolidColorBrush(Windows.UI.Color.FromArgb(22, 51, 70, 240)), IsHitTestVisible = false };
                Place(r, l.Box, Z);
                ov.Children.Add(r);
            }
        if (_mode == "form" && scan != null)
            foreach (var f in scan.Fields)
            {
                var r = new Border
                {
                    BorderBrush = Cobalt, BorderThickness = new Thickness(1.2), Background = new SolidColorBrush(Windows.UI.Color.FromArgb(26, 51, 70, 240)),
                    IsHitTestVisible = false, CornerRadius = new CornerRadius(f.Type == Pdfium.FieldRadio ? 30 : 2),
                };
                Place(r, f.Box, Z);
                ov.Children.Add(r);
                var label = new Border
                {
                    Background = Cobalt, CornerRadius = new CornerRadius(3), Padding = new Thickness(4, 1, 4, 1), IsHitTestVisible = false,
                    Child = new TextBlock { Text = f.Name, FontSize = 10, Foreground = new SolidColorBrush(Microsoft.UI.Colors.White) },
                };
                XCanvas.SetLeft(label, f.Box.X * Z);
                XCanvas.SetTop(label, f.Box.Y * Z - 16);
                ov.Children.Add(label);
            }
        if (_tool == "crop" && _cropBox is { } c && _cropPage == i)
        {
            var (w, h) = _doc.Sizes[i];
            var shade = new SolidColorBrush(Windows.UI.Color.FromArgb(120, 20, 24, 38));
            foreach (var r in new[] { new DRect(0, 0, w, c.Y), new DRect(0, c.Bottom, w, h - c.Bottom), new DRect(0, c.Y, c.X, c.H), new DRect(c.Right, c.Y, w - c.Right, c.H) })
            {
                if (r.W <= 0 || r.H <= 0) continue;
                var rr = new Rectangle { Fill = shade, IsHitTestVisible = false };
                Place(rr, r, Z);
                ov.Children.Add(rr);
            }
            var edge = new Rectangle { Stroke = Cobalt, StrokeThickness = 1.5, IsHitTestVisible = false };
            Place(edge, c, Z);
            ov.Children.Add(edge);
        }
    }

    // ---------- Panels for the new tools ----------

    private bool FeaturePanel()
    {
        switch (_tool)
        {
            case "find": FindPanel(); return true;
            case "link":
                Head("Link", Ph.Link, "Drag across the clickable area");
                Add(P("Drag a box over words or a picture, then choose a web address or a page in this file. Existing links show with a dashed outline; click one to see where it goes or remove it."));
                Add(P("With Select, Ctrl click a link to follow it."));
                return true;
            case "crop":
                Head("Crop pages", Ph.Crop, _cropBox == null ? "Drag the part to keep" : "Ready to crop");
                Add(P("Drag a box around the part of the page to keep. The rest is hidden, not deleted: Show whole pages brings it back."));
                if (_cropBox != null)
                {
                    var scope = new Dialogs.PageScope(_doc.PageCount, _cropPage, false, "Crop");
                    Add(scope.View);
                    Add(Btn("Crop", Ph.Crop, async () =>
                    {
                        var pages = scope.Pages();
                        if (pages == null) { _host.Toast("Those page numbers aren't right."); return; }
                        var box = _cropBox.Value; int from = _cropPage;
                        _cropBox = null; _cropPage = -1;
                        await Apply(() => _doc.CropAsync(pages, from, box), -1);
                        BuildPanel();
                        _host.Toast($"Cropped {Fmt.Pages(pages.Count)}.");
                    }, true));
                    Add(Btn("Clear", Ph.X, () => { _cropBox = null; _cropPage = -1; UpdateOverlays(); BuildPanel(); }));
                }
                Add(Btn("Show whole pages again", Ph.ArrowsOut, async () =>
                {
                    await Apply(() => _doc.UncropAsync(Enumerable.Range(0, _doc.PageCount)), -1);
                    _host.Toast("Every page shows its full sheet again.");
                }));
                return true;
            case "snapshot":
                Head("Snapshot", Ph.Camera, "Drag across what to copy");
                Add(P("The area is copied as a sharp picture (200 dpi), ready to paste into an email, a chat or a document."));
                return true;
            case "squiggly":
                Head("Squiggly underline", Ph.WaveSine, "Drag across text");
                Add(Dialogs.Swatches(this, Dialogs.InkColors, _lineColor, c => _lineColor = c));
                return true;
            case "textbox" or "callout":
                Head(_tool == "textbox" ? "Text box" : "Callout", _tool == "textbox" ? Ph.Textbox : Ph.ChatCenteredText,
                    _tool == "textbox" ? "Click where it goes" : "Press on the thing, drag to the words");
                Add(P(_tool == "textbox"
                    ? "A comment in a box that sits on top of the page. Click it later with Select to move it or change the words."
                    : "A text box with a line pointing at something. Press on what you mean, then drag to where the words should sit."));
                BoxStyleControls(st => { _boxSize = st.Size; _boxText = st.Text; _boxBorder = st.Border; _boxFill = st.Fill; }, new BoxStyle(_boxSize, _boxText, _boxBorder, _boxFill));
                return true;
            case "stamp":
                StampPanel();
                return true;
            case "fselect":
                FormPanel();
                return true;
            case "ftext" or "fcheck" or "fradio" or "fdrop" or "fsign" or "fdate":
            {
                var (title, glyph) = _tool switch
                {
                    "ftext" => ("Text field", Ph.Textbox), "fcheck" => ("Tick box", Ph.CheckSquare), "fradio" => ("Radio button", Ph.RadioButton),
                    "fdrop" => ("Dropdown", Ph.CaretCircleDown), "fsign" => ("Signature field", Ph.Signature), _ => ("Date field", Ph.CalendarBlank),
                };
                Head(title, glyph, _tool is "fcheck" or "fradio" ? "Click where it goes" : "Drag its size on the page");
                Add(P("The new field works in any PDF app. Switch to Select to move, rename or delete fields; try filling it in Fill & sign."));
                return true;
            }
        }
        return false;
    }

    private void BoxStyleControls(Action<BoxStyle> set, BoxStyle cur)
    {
        var size = new NumberBox { Header = "Text size (pt)", Value = cur.Size, Minimum = 5, Maximum = 72, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Inline, SmallChange = 1 };
        size.ValueChanged += (_, e) => { if (!double.IsNaN(e.NewValue)) { cur = cur with { Size = e.NewValue }; set(cur); } };
        Add(size);
        Add(H("Text colour"));
        Add(Dialogs.Swatches(this, Dialogs.InkColors, cur.Text, c => { cur = cur with { Text = c }; set(cur); }));
        Add(H("Border"));
        Add(Dialogs.Swatches(this, [0, .. Dialogs.InkColors.Take(7)], cur.Border, c => { cur = cur with { Border = c }; set(cur); }));
        Add(H("Fill"));
        Add(Dialogs.Swatches(this, [0, 0xFFFFFFFF, 0xFFF3BFFF, 0xE7F5FFFF, 0xEBFBEEFF, 0xFFF0F6FF], cur.Fill, c => { cur = cur with { Fill = c }; set(cur); }));
    }

    private List<SavedStamp> AllStamps() =>
        [.. StampPresets.Select(s => new SavedStamp { Text = s.Text, Rgba = s.Rgba }), .. Store.State.Stamps];

    private void StampPanel()
    {
        var list = AllStamps();
        _stampPick = Math.Clamp(_stampPick, 0, list.Count - 1);
        Head("Stamp", Ph.Stamp, "Pick one, then click the page");
        var wrap = new VariableSizedWrapGrid { Orientation = Orientation.Horizontal, ItemWidth = 132, ItemHeight = 44 };
        for (int i = 0; i < list.Count; i++)
        {
            var s = list[i];
            int idx = i;
            bool on = i == _stampPick;
            FrameworkElement face = s.Jpeg != null
                ? new TextBlock { Text = "Picture", FontSize = 12, FontWeight = FontWeights.SemiBold, HorizontalAlignment = HorizontalAlignment.Center }
                : new TextBlock { Text = s.Text, FontSize = 11.5, FontWeight = FontWeights.Bold, Foreground = new SolidColorBrush(Dialogs.ToColor(s.Rgba)), HorizontalAlignment = HorizontalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis };
            var chip = new Button
            {
                Style = (Style)Application.Current.Resources["Plain"], Width = 126, Height = 38, Padding = new Thickness(4),
                CornerRadius = new CornerRadius(7), BorderThickness = new Thickness(on ? 2 : 1.5),
                BorderBrush = on ? Cobalt : new SolidColorBrush(Dialogs.ToColor(s.Jpeg != null ? 0x868E96FF : s.Rgba)),
                Background = new SolidColorBrush(on ? Windows.UI.Color.FromArgb(40, 51, 70, 240) : Microsoft.UI.Colors.White),
                Content = face,
            };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(chip, s.Jpeg != null ? "Picture stamp" : s.Text + " stamp");
            chip.Click += (_, _) => { _stampPick = idx; BuildPanel(); };
            wrap.Children.Add(chip);
        }
        Add(wrap);
        var date = new CheckBox { Content = "Add today's date under the words", IsChecked = _stampDate };
        date.Checked += (_, _) => _stampDate = true;
        date.Unchecked += (_, _) => _stampDate = false;
        Add(date);
        Add(Btn("New stamp from words", Ph.Plus, async () =>
        {
            var s = await Dialogs.CustomStamp(this);
            if (s == null) return;
            Store.State.Stamps.Add(s);
            Store.Save();
            _stampPick = AllStamps().Count - 1;
            BuildPanel();
        }));
        Add(Btn("New stamp from a picture", Ph.Image, async () =>
        {
            var path = (await _host.Tools.PickImages()).FirstOrDefault();
            if (path == null) return;
            try
            {
                var px = await Imaging.DecodeAsync(await File.ReadAllBytesAsync(path), 600, keepAlpha: true);
                var jpeg = await Imaging.JpegAsync(px, 0.9);
                Store.State.Stamps.Add(new SavedStamp
                {
                    Text = Path.GetFileNameWithoutExtension(path), Jpeg = Convert.ToBase64String(jpeg), Aspect = px.Width / (double)Math.Max(1, px.Height),
                    Alpha = px.Alpha == null ? null : Convert.ToBase64String(Imaging.Deflate(px.Alpha)), PixelWidth = px.Width, PixelHeight = px.Height,
                });
                Store.Save();
                _stampPick = AllStamps().Count - 1;
                BuildPanel();
            }
            catch (Exception ex) { _host.Toast($"That picture couldn't be used: {ex.Message}"); }
        }));
        if (_stampPick >= StampPresets.Length)
            Add(Btn("Remove this saved stamp", Ph.Trash, () =>
            {
                Store.State.Stamps.RemoveAt(_stampPick - StampPresets.Length);
                Store.Save();
                _stampPick = 0;
                BuildPanel();
            }));
        Add(P("Stamps sit on top of the page. Click one with Select to drag it somewhere else or delete it."));
    }

    private async Task SelectAnnot(int page, int index)
    {
        if (index < 0) return;
        var s = await Scan(page);
        var a = s?.Annots.FirstOrDefault(x => x.Index == index);
        if (a != null) Select(new Sel { Page = page, Kind = "annot", Box = a.Box, Annot = a });
    }

    /// Extra controls for selected annotations (text boxes, links), shown by SelectionPanel.
    private void AnnotExtra(Sel sel, AnnotInfo a)
    {
        if (a.Subtype == Pdfium.AnnotLink)
        {
            bool page = a.Target.StartsWith("page:");
            Add(P(a.Target.Length == 0 ? "This link doesn't say where it goes." : page ? $"Goes to page {int.Parse(a.Target[5..]) + 1}." : $"Opens {a.Target}"));
            if (a.Target.Length > 0) Add(Btn(page ? "Go to that page" : "Open the web address", page ? Ph.ArrowRight : Ph.ArrowSquareOut, () => _ = FollowLink(a.Target), true));
            return;
        }
        if (a.Kind is "textbox" or "callout")
        {
            var box = new TextBox { Text = a.Contents, AcceptsReturn = true, TextWrapping = TextWrapping.Wrap, Height = 100, Header = "Words" };
            Add(box);
            Add(Btn("Change text", Ph.Check, async () =>
            {
                int idx = await Apply(() => _doc.ChangeTextBoxAsync(sel.Page, a.Index, box.Text.TrimEnd()), sel.Page);
                await SelectAnnot(sel.Page, idx);
            }, true));
            Add(H("Look"));
            BoxStyleControls(st => { _boxSize = st.Size; _boxText = st.Text; _boxBorder = st.Border; _boxFill = st.Fill; }, new BoxStyle(_boxSize, _boxText, _boxBorder, _boxFill));
            Add(Btn("Apply this look", Ph.PaintBucket, async () =>
            {
                int idx = await Apply(() => _doc.ChangeTextBoxAsync(sel.Page, a.Index, box.Text.TrimEnd(), new BoxStyle(_boxSize, _boxText, _boxBorder, _boxFill)), sel.Page);
                await SelectAnnot(sel.Page, idx);
            }));
        }
        if (Movable(a)) Add(P("Drag it to move it."));
    }

    private async Task FollowLink(string target)
    {
        if (target.StartsWith("page:") && int.TryParse(target[5..], out int pg)) { GoToPage(pg); return; }
        if (!Uri.TryCreate(target, UriKind.Absolute, out var uri)) { _host.Toast("This link's address isn't valid."); return; }
        if (!await Dialogs.Confirm(this, "Open this link?", $"The PDF links to {target}. Only open it if you trust where the file came from.", "Open")) return;
        await Launcher.LaunchUriAsync(uri);
    }

    // ---------- Snapshot, hand, layout, read mode ----------

    private void OnSnapshot(object sender, RoutedEventArgs e)
    {
        if (_mode == "pages") SetMode("edit");
        if (_tool != "snapshot") _beforeSnap = _tool;
        SetTool("snapshot");
    }

    private async Task CopySnapshot(int page, DRect r)
    {
        try
        {
            var img = await _doc.RenderAreaAsync(page, r, 200);
            if (img == null) return;
            var png = await Imaging.PngAsync(img);
            var ms = new Windows.Storage.Streams.InMemoryRandomAccessStream();
            await ms.WriteAsync(png.AsBuffer());
            ms.Seek(0);
            var pkg = new DataPackage();
            pkg.SetBitmap(Windows.Storage.Streams.RandomAccessStreamReference.CreateFromStream(ms));
            Clipboard.SetContent(pkg);
            Clipboard.Flush();
            _host.Toast("Copied. Paste it wherever you need it.");
        }
        catch (Exception ex) { _host.Toast($"The snapshot couldn't be copied: {ex.Message}"); }
        finally
        {
            if (_beforeSnap != null) { var t = _beforeSnap; _beforeSnap = null; SetTool(t); }
        }
    }

    private void OnHand(object sender, RoutedEventArgs e) => SetHand(!_hand);

    private void SetHand(bool on)
    {
        _hand = on;
        HandBtn.Background = on ? Cobalt : new SolidColorBrush(Microsoft.UI.Colors.Transparent);
        HandBtn.Foreground = on ? new SolidColorBrush(Microsoft.UI.Colors.White) : Theme.Brush(this, "ZoomPillText");
        UpdateCursor();
        StatusHint.Text = on ? "Drag to move around. H turns the hand off." : "Ctrl and scroll to zoom";
    }

    private void UpdateCursor() =>
        ProtectedCursor = _hand || _spaceDown ? InputSystemCursor.Create(_drag == Drag.Pan ? InputSystemCursorShape.SizeAll : InputSystemCursorShape.Hand) : null;

    protected override void OnKeyUp(KeyRoutedEventArgs e)
    {
        base.OnKeyUp(e);
        if (e.Key == VirtualKey.Space && _spaceDown) { _spaceDown = false; UpdateCursor(); }
    }

    private void BuildLayoutMenu()
    {
        var m = new MenuFlyout();
        void Radio(string text, string key)
        {
            var it = new RadioMenuFlyoutItem { Text = text, GroupName = "layout", IsChecked = _layout == key };
            it.Click += (_, _) => SetLayout(key);
            m.Items.Add(it);
        }
        Radio("One page at a time", "single");
        Radio("Two pages side by side", "two");
        Radio("Two pages, cover on its own", "cover");
        m.Items.Add(new MenuFlyoutSeparator());
        var read = new MenuFlyoutItem { Text = "Read mode", Icon = Theme.Icon(Ph.BookOpenText, 16), KeyboardAcceleratorTextOverride = "F11" };
        read.Click += (_, _) => SetReadMode(true);
        m.Items.Add(read);
        m.Opening += (_, _) =>
        {
            foreach (var r in m.Items.OfType<RadioMenuFlyoutItem>()) r.IsChecked = (r.Text, _layout) switch
            {
                ("One page at a time", "single") or ("Two pages side by side", "two") or ("Two pages, cover on its own", "cover") => true,
                _ => false,
            };
        };
        LayoutBtn.Flyout = m;
    }

    public void SetReadMode(bool on)
    {
        if (on == _reading) return;
        _ = CommitEditor();
        ClearSelection();
        if (on && _mode == "pages") SetMode("edit");
        _reading = on;
        var vis = on ? Visibility.Collapsed : Visibility.Visible;
        TopBar.Visibility = StatusBar.Visibility = RailBox.Visibility = SideBox.Visibility = InspBox.Visibility = vis;
        RailCol.Width = new GridLength(on ? 0 : 62);
        ThumbCol.Width = new GridLength(on ? 0 : _side == "pages" ? 150 : 270);
        InspCol.Width = new GridLength(on ? 0 : 310);
        ReadExit.Visibility = on ? Visibility.Visible : Visibility.Collapsed;
        _host.SetFullScreen(on);
        DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () =>
        {
            SetZoom(on ? FitPage() : FitWidth(), null);
            GoToPage(Math.Max(0, _current));
            Focus(FocusState.Programmatic);
        });
        if (on) _host.Toast("Read mode. Page Down turns the page, Esc leaves.");
    }

    private void OnReadExit(object sender, RoutedEventArgs e) => SetReadMode(false);

    // ---------- Side panel: pages, bookmarks, comments ----------

    private void BuildSideTabs()
    {
        SideTabs.Children.Clear();
        foreach (var (key, glyph, label) in new[] { ("pages", Ph.SquaresFour, "Pages"), ("bookmarks", Ph.BookmarkSimple, "Bookmarks"), ("comments", Ph.ChatCircleText, "Comments") })
        {
            bool on = key == _side;
            var b = new Button
            {
                Style = (Style)Application.Current.Resources["Plain"], Width = 38, Height = 30, CornerRadius = new CornerRadius(8), Padding = new Thickness(0),
                Background = on ? Theme.Brush(this, "SegOn") : new SolidColorBrush(Microsoft.UI.Colors.Transparent),
                Foreground = Theme.Brush(this, on ? "SegOnText" : "WbMuted"),
                Content = Theme.Icon(glyph, 16),
            };
            ToolTipService.SetToolTip(b, label);
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(b, label);
            b.Click += (_, _) => _ = SetSide(key);
            SideTabs.Children.Add(b);
        }
    }

    public async Task SetSide(string side)
    {
        if (_mode == "pages" && side != "pages") SetMode("edit");
        _side = side;
        BuildSideTabs();
        bool pages = side == "pages";
        ThumbScroller.Visibility = pages ? Visibility.Visible : Visibility.Collapsed;
        SideScroller.Visibility = pages ? Visibility.Collapsed : Visibility.Visible;
        if (!_reading) ThumbCol.Width = new GridLength(pages ? 150 : 270);
        if (side == "bookmarks") { _marks = await _doc.BookmarksAsync(); BuildBookmarks(); }
        else if (side == "comments") { _comments = await _doc.CommentsAsync(); BuildComments(); }
        else { _thumbTimer.Stop(); _thumbTimer.Start(); }
        _renderTimer.Stop(); _renderTimer.Start();
    }

    /// Keeps the open side panel in step with the document after a change.
    private async Task RefreshSide()
    {
        if (_side == "bookmarks") { _marks = await _doc.BookmarksAsync(); BuildBookmarks(); }
        else if (_side == "comments") { _comments = await _doc.CommentsAsync(); BuildComments(); }
    }

    private TextBlock SideTitle(string text) => new() { Text = text, FontSize = 13, FontWeight = FontWeights.SemiBold, Foreground = Theme.Brush(this, "WbText"), Margin = new Thickness(2, 4, 0, 2) };

    private Button SideButton(string glyph, string tip, Action click)
    {
        var b = new Button { Style = (Style)Application.Current.Resources["Plain"], Width = 30, Height = 28, Padding = new Thickness(0), CornerRadius = new CornerRadius(7), Foreground = Theme.Brush(this, "WbText"), Content = Theme.Icon(glyph, 15) };
        ToolTipService.SetToolTip(b, tip);
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(b, tip);
        b.Click += (_, _) => click();
        return b;
    }

    private void BuildBookmarks()
    {
        SidePanel.Children.Clear();
        var head = new Grid();
        head.Children.Add(SideTitle("Bookmarks"));
        var tools = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right, Spacing = 2 };
        tools.Children.Add(SideButton(Ph.Plus, "Add a bookmark for this page", () => _ = AddBookmark()));
        tools.Children.Add(SideButton(Ph.Sparkle, "Make bookmarks from the headings", () => _ = BookmarksFromHeadings()));
        head.Children.Add(tools);
        SidePanel.Children.Add(head);
        if (_marks.Count == 0)
        {
            SidePanel.Children.Add(P("No bookmarks yet. Add one for the page you're on, or let ExoPdf make them from the headings."));
            return;
        }
        void Rows(List<Bookmark> list, int depth)
        {
            foreach (var b in list)
            {
                bool on = b == _markSel;
                var row = new Grid { Padding = new Thickness(6 + depth * 14, 5, 6, 5), CornerRadius = new CornerRadius(6), Background = on ? Cobalt : new SolidColorBrush(Microsoft.UI.Colors.Transparent) };
                row.ColumnDefinitions.Add(new ColumnDefinition());
                row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                var fg = on ? new SolidColorBrush(Microsoft.UI.Colors.White) : Theme.Brush(this, "WbText");
                row.Children.Add(new TextBlock { Text = b.Title, FontSize = 12.5, Foreground = fg, TextTrimming = TextTrimming.CharacterEllipsis, FontWeight = depth == 0 ? FontWeights.SemiBold : FontWeights.Normal });
                var num = new TextBlock { Text = b.Page >= 0 ? (b.Page + 1).ToString() : "", FontSize = 11.5, Foreground = on ? fg : Theme.Brush(this, "WbMuted"), Margin = new Thickness(8, 0, 0, 0) };
                Grid.SetColumn(num, 1);
                row.Children.Add(num);
                var btn = new Button { Style = (Style)Application.Current.Resources["Plain"], Padding = new Thickness(0), HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Stretch, Content = row };
                Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(btn, $"Bookmark {b.Title}");
                var bb = b;
                btn.Click += (_, _) => { _markSel = bb; if (bb.Page >= 0) GoToPage(bb.Page); BuildBookmarks(); };
                SidePanel.Children.Add(btn);
                Rows(b.Kids, depth + 1);
            }
        }
        Rows(_marks, 0);
        if (_markSel != null && Find(_marks, _markSel) != null)
        {
            var bar = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 2, Margin = new Thickness(0, 6, 0, 0), HorizontalAlignment = HorizontalAlignment.Center };
            bar.Children.Add(SideButton(Ph.PencilSimple, "Rename", () => _ = RenameBookmark()));
            bar.Children.Add(SideButton(Ph.ArrowUp, "Move up", () => _ = MoveBookmark(-1)));
            bar.Children.Add(SideButton(Ph.ArrowDown, "Move down", () => _ = MoveBookmark(1)));
            bar.Children.Add(SideButton(Ph.TextIndent, "Put inside the one above", () => _ = IndentBookmark(true)));
            bar.Children.Add(SideButton(Ph.TextOutdent, "Move out a level", () => _ = IndentBookmark(false)));
            bar.Children.Add(SideButton(Ph.Trash, "Delete", () => _ = DeleteBookmark()));
            SidePanel.Children.Add(bar);
            SidePanel.Children.Add(P("Points to the page you were on when it was made. Rename it, reorder it, or nest it under the one above."));
        }
    }

    /// The list that holds <paramref name="b"/>, searching the whole tree.
    private static List<Bookmark>? Find(List<Bookmark> list, Bookmark b)
    {
        if (list.Contains(b)) return list;
        foreach (var k in list) if (Find(k.Kids, b) is { } f) return f;
        return null;
    }

    private static Bookmark? ParentOf(List<Bookmark> list, Bookmark b, Bookmark? parent = null)
    {
        if (list.Contains(b)) return parent;
        foreach (var k in list) if (Find(k.Kids, b) != null) return ParentOf(k.Kids, b, k);
        return null;
    }

    private async Task SaveBookmarks(string toast)
    {
        var sel = _markSel;
        string? selTitle = sel?.Title; int selPage = sel?.Page ?? -1;
        await Apply(() => _doc.SetBookmarksAsync(_marks), Math.Max(0, _current));
        _marks = await _doc.BookmarksAsync();
        _markSel = Flatten(_marks).FirstOrDefault(m => m.Title == selTitle && m.Page == selPage);
        BuildBookmarks();
        if (toast.Length > 0) _host.Toast(toast);
    }

    private static IEnumerable<Bookmark> Flatten(List<Bookmark> list) => list.SelectMany(b => new[] { b }.Concat(Flatten(b.Kids)));

    private async Task AddBookmark()
    {
        int page = Math.Max(0, _current);
        string suggested = $"Page {page + 1}";
        var s = Cached(page) ?? await Scan(page);
        var top = s?.Runs.Where(r => !r.Invisible && r.Text.Trim().Length > 2).OrderByDescending(r => r.Size).ThenBy(r => r.Box.Y).FirstOrDefault();
        if (top != null) suggested = top.Text.Trim().Length > 80 ? top.Text.Trim()[..80] : top.Text.Trim();
        var title = await Dialogs.AskText(this, "New bookmark", $"Goes to page {page + 1}.", suggested, "Add bookmark");
        if (string.IsNullOrWhiteSpace(title)) return;
        var b = new Bookmark { Title = title.Trim(), Page = page };
        // Keep bookmarks in page order at the top level.
        int at = _marks.FindIndex(m => m.Page > page);
        if (at < 0) _marks.Add(b); else _marks.Insert(at, b);
        _markSel = b;
        await SaveBookmarks("");
    }

    private async Task BookmarksFromHeadings()
    {
        var found = await _doc.HeadingBookmarksAsync();
        if (found.Count == 0) { _host.Toast("No clear headings were found. Headings need to be set larger than the body text."); return; }
        if (_marks.Count > 0 && !await Dialogs.Confirm(this, "Replace the bookmarks?", $"Found {found.Sum(f => f.Count)} headings. They'll replace the {Flatten(_marks).Count()} bookmarks this file has now.", "Replace")) return;
        _marks = found;
        _markSel = null;
        await SaveBookmarks($"Made {found.Sum(f => f.Count)} bookmarks from the headings.");
    }

    private async Task RenameBookmark()
    {
        if (_markSel == null) return;
        var t = await Dialogs.AskText(this, "Rename bookmark", "", _markSel.Title, "Rename");
        if (string.IsNullOrWhiteSpace(t)) return;
        _markSel.Title = t.Trim();
        await SaveBookmarks("");
    }

    private async Task MoveBookmark(int dir)
    {
        if (_markSel == null || Find(_marks, _markSel) is not { } list) return;
        int i = list.IndexOf(_markSel), j = i + dir;
        if (j < 0 || j >= list.Count) return;
        (list[i], list[j]) = (list[j], list[i]);
        await SaveBookmarks("");
    }

    private async Task IndentBookmark(bool indent)
    {
        if (_markSel == null || Find(_marks, _markSel) is not { } list) return;
        int i = list.IndexOf(_markSel);
        if (indent)
        {
            if (i == 0) return;
            list.RemoveAt(i);
            list[i - 1].Kids.Add(_markSel);
        }
        else
        {
            var parent = ParentOf(_marks, _markSel);
            if (parent == null) return;
            var outer = Find(_marks, parent)!;
            list.RemoveAt(i);
            outer.Insert(outer.IndexOf(parent) + 1, _markSel);
        }
        await SaveBookmarks("");
    }

    private async Task DeleteBookmark()
    {
        if (_markSel == null || Find(_marks, _markSel) is not { } list) return;
        int i = list.IndexOf(_markSel);
        list.RemoveAt(i);
        list.InsertRange(i, _markSel.Kids);   // keep its children
        _markSel = null;
        await SaveBookmarks("Bookmark deleted.");
    }

    private void BuildComments()
    {
        SidePanel.Children.Clear();
        var head = new Grid();
        head.Children.Add(SideTitle(_comments.Count == 0 ? "Comments" : $"Comments ({_comments.Count})"));
        var tools = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right, Spacing = 2 };
        if (_comments.Count > 0)
        {
            var save = SideButton(Ph.Export, "Save a summary", () => { });
            var menu = new MenuFlyout();
            var txt = new MenuFlyoutItem { Text = "Summary as a text file" };
            txt.Click += (_, _) => _ = SaveComments(false);
            var csv = new MenuFlyoutItem { Text = "List as a spreadsheet (CSV)" };
            csv.Click += (_, _) => _ = SaveComments(true);
            menu.Items.Add(txt); menu.Items.Add(csv);
            save.Flyout = menu;
            tools.Children.Add(save);
            tools.Children.Add(SideButton(Ph.Trash, "Delete every comment", () => _ = DeleteAllComments()));
        }
        head.Children.Add(tools);
        SidePanel.Children.Add(head);
        if (_comments.Count == 0)
        {
            SidePanel.Children.Add(P("Highlights, notes, drawings, stamps and text boxes show up here, so you can find and go through them."));
            return;
        }
        int lastPage = -1;
        foreach (var c in _comments)
        {
            if (c.Page != lastPage)
            {
                lastPage = c.Page;
                SidePanel.Children.Add(new TextBlock { Text = $"Page {c.Page + 1}", FontSize = 11.5, FontWeight = FontWeights.SemiBold, Foreground = Theme.Brush(this, "WbMuted"), Margin = new Thickness(2, 8, 0, 0) });
            }
            var st = new StackPanel { Spacing = 2 };
            var top = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
            var dot = new Border { Width = 8, Height = 8, CornerRadius = new CornerRadius(4), VerticalAlignment = VerticalAlignment.Center, Background = new SolidColorBrush(Dialogs.ToColor(c.Subtype == Pdfium.AnnotStamp ? 0x2F9E44FF : 0xF08C00FF)) };
            top.Children.Add(dot);
            top.Children.Add(new TextBlock { Text = PdfDoc.CommentName(c.Subtype, c.Kind), FontSize = 12.5, FontWeight = FontWeights.SemiBold, Foreground = Theme.Brush(this, "WbText") });
            if (c.Date is { } d) top.Children.Add(new TextBlock { Text = d.ToString("d MMM"), FontSize = 11, Foreground = Theme.Brush(this, "WbMuted"), VerticalAlignment = VerticalAlignment.Center });
            st.Children.Add(top);
            string body = c.Contents.Length > 0 ? c.Contents : c.Marked.Length > 0 ? $"“{c.Marked}”" : "";
            if (body.Length > 0) st.Children.Add(new TextBlock { Text = body, FontSize = 12, Foreground = Theme.Brush(this, "WbMuted"), TextWrapping = TextWrapping.Wrap, MaxLines = 3, TextTrimming = TextTrimming.CharacterEllipsis });
            var b = new Button { Style = (Style)Application.Current.Resources["Plain"], Padding = new Thickness(8, 6, 8, 6), CornerRadius = new CornerRadius(7), HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Left, Content = st };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(b, $"{PdfDoc.CommentName(c.Subtype, c.Kind)} on page {c.Page + 1}");
            var cc = c;
            b.Click += async (_, _) =>
            {
                if (_mode != "annotate") SetMode("annotate");
                SetToolQuiet("select");
                GoToPage(cc.Page);
                await SelectAnnot(cc.Page, cc.Index);
            };
            SidePanel.Children.Add(b);
        }
    }

    private async Task SaveComments(bool csv)
    {
        var name = Path.GetFileNameWithoutExtension(_doc.Path) + " comments";
        var target = await _host.Tools.SaveAs(name, csv ? ".csv" : ".txt", csv ? "Spreadsheet (CSV)" : "Text");
        if (target == null) return;
        if (csv)
        {
            var rows = new List<string[]> { new[] { "Page", "Type", "Comment", "Marked text", "Author", "Date" } };
            rows.AddRange(_comments.Select(c => new[] { (c.Page + 1).ToString(), PdfDoc.CommentName(c.Subtype, c.Kind), c.Contents, c.Marked, c.Author, c.Date?.ToString("yyyy-MM-dd HH:mm") ?? "" }));
            await File.WriteAllBytesAsync(target, Export.Csv(rows));
        }
        else
        {
            var sb = new System.Text.StringBuilder();
            sb.AppendLine($"Comments in {Path.GetFileName(_doc.Path)}");
            sb.AppendLine($"{_comments.Count} comment{(_comments.Count == 1 ? "" : "s")}, listed {DateTime.Now:d MMM yyyy HH:mm}");
            int last = -1;
            foreach (var c in _comments)
            {
                if (c.Page != last) { last = c.Page; sb.AppendLine(); sb.AppendLine($"Page {c.Page + 1}"); }
                var line = $"  {PdfDoc.CommentName(c.Subtype, c.Kind)}";
                if (c.Author.Length > 0) line += $", {c.Author}";
                if (c.Date is { } d) line += $", {d:d MMM yyyy HH:mm}";
                sb.AppendLine(line);
                if (c.Marked.Length > 0) sb.AppendLine($"    Marked: “{c.Marked}”");
                if (c.Contents.Length > 0) foreach (var l in c.Contents.Replace("\r\n", "\n").Split('\n')) sb.AppendLine($"    {l}");
            }
            await File.WriteAllTextAsync(target, sb.ToString(), new System.Text.UTF8Encoding(true));
        }
        _host.Toast($"Saved {Path.GetFileName(target)}.");
    }

    private async Task DeleteAllComments()
    {
        if (!await Dialogs.Confirm(this, "Delete every comment?", $"All {_comments.Count} comments and marks go: highlights, notes, drawings, stamps and text boxes. Links and form fields stay. Undo brings them back.", "Delete all")) return;
        int n = await Apply(() => _doc.RemoveAllCommentsAsync(), -1);
        _host.Toast($"Deleted {n} comment{(n == 1 ? "" : "s")}.");
    }

    // ---------- Find and replace ----------

    private TextBox? _findBox;

    private void FindPanel()
    {
        Head("Find and replace", Ph.MagnifyingGlass, _hits.Count == 0 ? (_findText.Length == 0 ? "Search this file's text" : "No matches") : $"{_hitIndex + 1} of {_hits.Count}");
        var find = new TextBox { Header = "Find", Text = _findText, PlaceholderText = "Words to look for" };
        var repl = new TextBox { Header = "Replace with", Text = _replaceText, PlaceholderText = "Leave empty to delete them" };
        _findBox = find;
        find.TextChanged += (_, _) => _findText = find.Text;
        repl.TextChanged += (_, _) => _replaceText = repl.Text;
        find.KeyDown += (_, e) => { if (e.Key == VirtualKey.Enter) { e.Handled = true; _ = RunFind(_hits.Count > 0 && _findText == _lastQuery ? 1 : 0); } };
        Add(find, repl);
        var opts = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 14 };
        var mc = new CheckBox { Content = "Match case", IsChecked = _matchCase, MinWidth = 0 };
        mc.Checked += (_, _) => _matchCase = true; mc.Unchecked += (_, _) => _matchCase = false;
        var ww = new CheckBox { Content = "Whole words", IsChecked = _wholeWord, MinWidth = 0 };
        ww.Checked += (_, _) => _wholeWord = true; ww.Unchecked += (_, _) => _wholeWord = false;
        opts.Children.Add(mc); opts.Children.Add(ww);
        Add(opts);
        var nav = new Grid { ColumnSpacing = 8 };
        nav.ColumnDefinitions.Add(new ColumnDefinition()); nav.ColumnDefinitions.Add(new ColumnDefinition());
        var prev = Btn("Previous", Ph.ArrowUp, () => _ = RunFind(-1));
        var next = Btn("Next", Ph.ArrowDown, () => _ = RunFind(1), true);
        Grid.SetColumn(next, 1);
        nav.Children.Add(prev); nav.Children.Add(next);
        Add(nav);
        Add(Btn("Replace this one", Ph.Swap, () => _ = ReplaceOne()));
        Add(Btn(_hits.Count > 0 ? $"Replace all {_hits.Count}" : "Replace all", Ph.ArrowsDownUp, () => _ = ReplaceAll()));
        Add(P("Finds words in the text layer, including text added by OCR. A replacement keeps the line's font when it has the letters needed, otherwise it uses a close match."));
        find.Loaded += (_, _) => { if (FocusManager.GetFocusedElement(XamlRoot) is not TextBox) find.Focus(FocusState.Programmatic); };
    }

    private string _lastQuery = "";

    private bool IsMatch(string text, int at, int len)
    {
        if (!_wholeWord) return true;
        bool before = at == 0 || !char.IsLetterOrDigit(text[at - 1]);
        bool after = at + len >= text.Length || !char.IsLetterOrDigit(text[at + len]);
        return before && after;
    }

    private async Task Search()
    {
        _hits = [];
        _lastQuery = _findText;
        if (_findText.Length == 0) return;
        var cmp = _matchCase ? StringComparison.Ordinal : StringComparison.OrdinalIgnoreCase;
        Busy.Visibility = Visibility.Visible;
        try
        {
            for (int i = 0; i < _doc.PageCount; i++)
            {
                var s = await Scan(i);
                if (s == null) continue;
                // Find on the page's characters (exact boxes), then map each match to its line (run) and to
                // the same occurrence in that line's text, which is what gets rewritten.
                var page = new string([.. s.Chars.Select(c => c.C)]);
                var perRun = new Dictionary<TextRun, int>();
                int at = 0;
                while ((at = page.IndexOf(_findText, at, cmp)) >= 0)
                {
                    int len = _findText.Length;
                    if (IsMatch(page, at, len))
                    {
                        DRect? box = null;
                        int obj = -1;
                        for (int k = at; k < at + len; k++)
                        {
                            var ch = s.Chars[k];
                            if (ch.Box.W > 0) box = box == null ? ch.Box : box.Value.Union(ch.Box);
                            if (obj < 0 && ch.Obj >= 0) obj = ch.Obj;
                        }
                        var run = obj < 0 ? null : s.Runs.FirstOrDefault(r => r.Objects.Contains(obj));
                        if (box != null && run != null)
                        {
                            int nth = perRun.GetValueOrDefault(run);
                            perRun[run] = nth + 1;
                            int start = -1, from = 0;
                            for (int n = 0; n <= nth; n++)
                            {
                                do { start = run.Text.IndexOf(_findText, from, cmp); from = start + 1; }
                                while (start >= 0 && !IsMatch(run.Text, start, len));
                                if (start < 0) break;
                            }
                            if (start >= 0) _hits.Add(new FindHit(i, run, start, len, box.Value));
                        }
                    }
                    at += Math.Max(1, len);
                }
            }
        }
        finally { Busy.Visibility = Visibility.Collapsed; }
    }

    /// dir: 0 = search again from the top, 1 next, -1 previous.
    private async Task RunFind(int dir)
    {
        if (_findText.Length == 0) { _hits = []; UpdateOverlays(); BuildPanel(); return; }
        if (dir == 0 || _findText != _lastQuery || _hits.Count == 0)
        {
            await Search();
            _hitIndex = _hits.Count == 0 ? -1 : Math.Max(0, _hits.FindIndex(h => h.Page >= Math.Max(0, _current)));
        }
        else _hitIndex = (_hitIndex + dir + _hits.Count) % _hits.Count;
        UpdateOverlays();
        BuildPanel();
        if (_hitIndex >= 0) ShowHit(_hits[_hitIndex]);
        else _host.Toast($"\"{_findText}\" isn't in the text. Scanned pages need Read scanned text (OCR) first.");
    }

    private void ShowHit(FindHit h)
    {
        double y = TopOf(h.Page) + h.Box.Y * Z - Scroller.ViewportHeight * 0.35;
        Scroller.ChangeView(null, Math.Max(0, y), null, false);
    }

    private async Task ReplaceOne()
    {
        if (_hitIndex < 0 || _hitIndex >= _hits.Count) { await RunFind(0); return; }
        var h = _hits[_hitIndex];
        var text = h.Run.Text.Remove(h.Start, h.Length).Insert(h.Start, _replaceText);
        uint paper = 0xFFFFFFFF, ink = 0x000000FF;
        if (h.Run.Invisible) (paper, ink) = await _doc.SampleColorsAsync(h.Page, h.Run.Box);
        await Apply(() => _doc.SetTextAsync(h.Page, h.Run.Objects, text, null, paper, ink), h.Page);
        int keep = _hitIndex;
        await Search();
        _hitIndex = _hits.Count == 0 ? -1 : Math.Min(keep, _hits.Count - 1);
        UpdateOverlays();
        BuildPanel();
        if (_hitIndex >= 0) ShowHit(_hits[_hitIndex]);
        else _host.Toast("Replaced. That was the last one.");
    }

    private async Task ReplaceAll()
    {
        if (_findText != _lastQuery || _hits.Count == 0) await Search();
        if (_hits.Count == 0) { _host.Toast($"\"{_findText}\" isn't in the text."); return; }
        var cmp = _matchCase ? StringComparison.Ordinal : StringComparison.OrdinalIgnoreCase;
        var pages = new Dictionary<int, List<(int[], string, uint, uint)>>();
        int count = _hits.Count;
        foreach (var g in _hits.GroupBy(h => (h.Page, h.Run)))
        {
            var run = g.Key.Run;
            // Rebuild the line, replacing each match from the end so earlier positions stay valid.
            var text = run.Text;
            foreach (var h in g.OrderByDescending(h => h.Start)) text = text.Remove(h.Start, h.Length).Insert(h.Start, _replaceText);
            uint paper = 0xFFFFFFFF, ink = 0x000000FF;
            if (run.Invisible) (paper, ink) = await _doc.SampleColorsAsync(g.Key.Page, run.Box);
            if (!pages.TryGetValue(g.Key.Page, out var list)) pages[g.Key.Page] = list = [];
            list.Add((run.Objects, text, paper, ink));
        }
        await Apply(() => _doc.ReplaceRunsAsync(pages), pages.Count == 1 ? pages.Keys.First() : -1);
        _ = cmp;
        _hits = [];
        _hitIndex = -1;
        UpdateOverlays();
        BuildPanel();
        _host.Toast($"Replaced {count} match{(count == 1 ? "" : "es")} on {Fmt.Pages(pages.Count)}. Undo puts them all back.");
    }

    // ---------- Building forms ----------

    private async Task CreateField(int page, DRect rect, bool small, (double X, double Y) at)
    {
        var kind = _tool switch { "ftext" => NewField.Text, "fcheck" => NewField.Check, "fradio" => NewField.Radio, "fdrop" => NewField.Dropdown, "fsign" => NewField.Signature, _ => NewField.Date };
        if (small || kind is NewField.Check or NewField.Radio && rect.W < 30)
        {
            var (w, h) = kind switch { NewField.Check or NewField.Radio => (14.0, 14.0), NewField.Signature => (180.0, 44.0), NewField.Date => (110.0, 20.0), NewField.Dropdown => (150.0, 20.0), _ => (180.0, 20.0) };
            rect = new DRect(at.X - (kind is NewField.Check or NewField.Radio ? w / 2 : 0), at.Y - h / 2, w, h);
        }
        var scan = Cached(page) ?? await Scan(page);
        var groups = new List<string>();
        for (int i = 0; i < _doc.PageCount; i++) if (Cached(i) is { } s) groups.AddRange(s.Fields.Where(f => f.Type == Pdfium.FieldRadio).Select(f => f.Name));
        string stem = kind switch { NewField.Text => "Text", NewField.Check => "Tick", NewField.Radio => groups.LastOrDefault() ?? "Choice", NewField.Dropdown => "List", NewField.Signature => "Signature", _ => "Date" };
        int n = (scan?.Fields.Count ?? 0) + 1;
        var setup = await Dialogs.NewFieldSetup(this, kind, kind is NewField.Radio or NewField.Signature or NewField.Date ? stem : $"{stem} {n}", groups);
        if (setup == null) return;
        if (kind == NewField.Dropdown && setup.Options.Length == 0) { _host.Toast("A dropdown needs at least one choice."); return; }
        string fmt = _dateFormat.ToLowerInvariant();
        var name = await Apply(() => _doc.AddFieldAsync(page, rect, kind, setup.Name, setup.Value, setup.Options, fmt), page);
        if (name != null) _host.Toast(name == setup.Name ? $"Added the field \"{name}\"." : $"Added the field as \"{name}\", since that name was taken.");
    }

    private void FormPanel()
    {
        int count = _scans.Values.Sum(s => s.Fields.Count);
        Head("Form", Ph.Textbox, count == 0 ? "No fields yet" : "Click a field to change it");
        Add(P("Add fields with the tools on the left: drag a box for text, dropdowns, dates and signatures, click for tick boxes and radio buttons. They work in Acrobat and every other PDF app."));
        Add(Btn("Export the answers", Ph.Export, () => _ = ExportFormData(), true));
        Add(Btn("Clear all answers", Ph.Eraser, () => _ = ResetForm()));
    }

    private async Task ExportFormData()
    {
        var rows = await _doc.FormDataAsync();
        if (rows.Count == 0) { _host.Toast("This PDF has no form fields."); return; }
        var target = await _host.Tools.SaveAs(Path.GetFileNameWithoutExtension(_doc.Path) + " answers", ".xlsx", "Excel workbook");
        if (target == null) return;
        var data = new List<string[]> { new[] { "Field", "Answer", "Page" } };
        data.AddRange(rows.Select(r => new[] { r.Name, r.Value, (r.Page + 1).ToString() }));
        await File.WriteAllBytesAsync(target, Path.GetExtension(target).Equals(".csv", StringComparison.OrdinalIgnoreCase) ? Export.Csv(data) : Export.Sheet("Answers", data));
        _host.Toast($"Saved {rows.Count} answers to {Path.GetFileName(target)}.");
    }

    private async Task ResetForm()
    {
        if (!await Dialogs.Confirm(this, "Clear all answers?", "Every text field is emptied and every tick box and radio button switched off. Undo brings the answers back.", "Clear")) return;
        int n = await Apply(() => _doc.ResetFormAsync(), -1);
        _host.Toast(n == 0 ? "The form was already empty." : $"Cleared {n} field{(n == 1 ? "" : "s")}.");
    }

    private void FieldPanel(Sel sel, FieldInfo f)
    {
        string type = f.Type switch
        {
            Pdfium.FieldText => "Text field", Pdfium.FieldCheck => "Tick box", Pdfium.FieldRadio => "Radio button", Pdfium.FieldCombo => "Dropdown",
            Pdfium.FieldList => "List", Pdfium.FieldSignature => "Signature field", Pdfium.FieldPush => "Button", _ => "Field",
        };
        Head(type, Ph.Textbox, $"Page {sel.Page + 1}");
        var name = new TextBox { Header = f.Type == Pdfium.FieldRadio ? "Group name" : "Name", Text = f.Name };
        Add(name);
        Add(Btn("Rename", Ph.PencilSimple, async () =>
        {
            if (name.Text.Trim().Length == 0 || name.Text == f.Name) return;
            await Apply(() => _doc.RenameFieldAsync(sel.Page, f.Annot, name.Text.Trim()), sel.Page);
            ClearSelection();
        }, true));
        if (f.Options.Length > 0) Add(P("Choices: " + string.Join(", ", f.Options)));
        Add(Btn("Delete field", Ph.Trash, async () =>
        {
            ClearSelection();
            await Apply(() => _doc.DeleteFieldAsync(sel.Page, f.Annot), sel.Page);
        }));
        Add(P("Drag the field to move it."));
    }

    // ---------- Owner restrictions ----------

    /// Asks for the owner password when the file limits changes. True when editing may go ahead.
    private async Task<bool> Unrestrict()
    {
        if (!_doc.Restricted) return true;
        bool wrong = false;
        while (true)
        {
            var pw = await Dialogs.OwnerPassword(this, RestrictionText(), wrong);
            if (pw == null) return false;
            if (await _doc.UnlockAsync(pw))
            {
                BuildDetails();
                UpdateState();
                _host.Toast("Unlocked. The limits are lifted in the file when you save.");
                return true;
            }
            wrong = true;
        }
    }

    private string RestrictionText()
    {
        uint p = _doc.Restrictions;
        var no = new List<string>();
        if ((p & 4) == 0) no.Add("printing");
        if ((p & 16) == 0) no.Add("copying");
        if ((p & 8) == 0) no.Add("changes");
        if ((p & 32) == 0) no.Add("comments");
        if ((p & 256) == 0 && (p & 32) == 0) no.Add("form filling");
        return no.Count == 0 ? "some actions" : no.Count == 1 ? no[0] : string.Join(", ", no.Take(no.Count - 1)) + " and " + no[^1];
    }

    // ---------- Whole-document and page tools ----------

    private async Task HeaderFooterTool(bool bates)
    {
        var spec = await Dialogs.HeaderFooter(this, _doc.PageCount, Path.GetFileName(_doc.Path), bates);
        if (spec == null) return;
        int n = await Apply(() => _doc.HeaderFooterAsync(spec), -1);
        _host.Toast(bates ? $"Numbered {Fmt.Pages(n)}." : $"Added to {Fmt.Pages(n)}.");
    }

    private async Task BackgroundTool()
    {
        var o = await Dialogs.Background(this, _doc.PageCount, Math.Max(0, _current));
        if (o == null) return;
        int n = await Apply(() => _doc.BackgroundAsync(o.Value.Pages, o.Value.Rgba), -1);
        _host.Toast($"Background added to {Fmt.Pages(n)}.");
    }

    private async Task ResizeTool(List<int>? picked = null)
    {
        int cur = Math.Max(0, picked?.FirstOrDefault() ?? _current);
        var o = await Dialogs.Resize(this, _doc.PageCount, cur, _doc.Sizes[cur]);
        if (o == null) return;
        await Apply(() => _doc.ResizeAsync(o.Value.Pages, o.Value.W, o.Value.H, o.Value.Fit), -1);
        _host.Toast($"Resized {Fmt.Pages(o.Value.Pages.Count)} to {Fmt.Paper(o.Value.W, o.Value.H)}.");
    }

    private async Task ReplacePagesTool(List<int> pages)
    {
        if (pages.Count == 0) { _host.Toast("Pick the pages to replace first."); return; }
        var path = (await _host.Tools.PickPdfs()).FirstOrDefault();
        if (path == null) return;
        using var other = await _host.Tools.Load(path);
        if (other == null) return;
        var which = await Dialogs.PagesOfOther(this, "Replace pages", $"The {Fmt.Pages(pages.Count)} you picked will be swapped for pages of {Path.GetFileName(path)}.", other.PageCount, "Replace");
        if (which == null) return;
        var bytes = await other.BytesAsync();
        int n = await Apply(() => _doc.ReplacePagesAsync(pages, bytes, other.Password, which.Count == 0 ? null : which), -1);
        _host.Toast($"Replaced {Fmt.Pages(pages.Count)} with {Fmt.Pages(n)} from {Path.GetFileName(path)}.");
    }

    private async Task InterleaveTool()
    {
        var path = (await _host.Tools.PickPdfs()).FirstOrDefault();
        if (path == null) return;
        using var other = await _host.Tools.Load(path);
        if (other == null) return;
        var rev = await Dialogs.Interleave(this, Path.GetFileName(path));
        if (rev == null) return;
        var bytes = await other.BytesAsync();
        int n = await Apply(() => _doc.InterleaveAsync(bytes, other.Password, rev.Value), -1);
        _host.Toast($"Wove in {Fmt.Pages(n)} from {Path.GetFileName(path)}.");
    }

    private async Task ReverseTool(List<int>? picked)
    {
        await Apply(() => _doc.ReversePagesAsync(picked is { Count: > 1 } ? picked : null), -1);
        _host.Toast(picked is { Count: > 1 } ? $"Reversed the order of {Fmt.Pages(picked.Count)}." : "Reversed the page order.");
    }

    private async Task SwapTool(List<int> picked)
    {
        if (picked.Count != 2) { _host.Toast("Pick exactly two pages to swap (Ctrl click the second)."); return; }
        var order = Enumerable.Range(0, _doc.PageCount).ToList();
        (order[picked[0]], order[picked[1]]) = (order[picked[1]], order[picked[0]]);
        await Apply(() => _doc.ReorderAsync(order), -1);
        _host.Toast($"Swapped pages {picked[0] + 1} and {picked[1] + 1}.");
    }
}

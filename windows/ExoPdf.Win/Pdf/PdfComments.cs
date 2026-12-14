using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Threading.Tasks;

namespace ExoPdf.Pdf;

/// One comment or mark, for the comments list and its summary.
public sealed record CommentInfo(int Page, int Index, int Subtype, string Kind, string Contents, string Author, DateTime? Date, DRect Box, string Marked);

/// How a text box or callout looks. Colours are RGBA; 0 means none.
public sealed record BoxStyle(double Size, uint Text, uint Border, uint Fill);

/// Stamps, text boxes and callouts. They're stamp annotations whose appearance is built from page objects,
/// so every PDF app shows them, and they stay separate from the page so they can be moved or removed.
public sealed partial class PdfDoc
{
    private static string Hex(uint c) => c.ToString("X8");
    private static uint FromHex(string s, uint fallback) => uint.TryParse(s, NumberStyles.HexNumber, CultureInfo.InvariantCulture, out var v) ? v : fallback;
    private static string P(double v) => v.ToString("0.###", CultureInfo.InvariantCulture);

    /// A rounded rectangle path in device points, converted to page space.
    private static IntPtr RoundRect(PageGeo g, DRect r, double radius)
    {
        double k = 0.5523 * radius;
        (double, double) Pg(double x, double y) => g.ToPage(x, y);
        var p0 = Pg(r.X + radius, r.Y);
        var path = Pdfium.FPDFPageObj_CreateNewPath((float)p0.Item1, (float)p0.Item2);
        void L(double x, double y) { var p = Pg(x, y); Pdfium.FPDFPath_LineTo(path, (float)p.Item1, (float)p.Item2); }
        void C(double x1, double y1, double x2, double y2, double x3, double y3)
        {
            var a = Pg(x1, y1); var b = Pg(x2, y2); var c = Pg(x3, y3);
            Pdfium.FPDFPath_BezierTo(path, (float)a.Item1, (float)a.Item2, (float)b.Item1, (float)b.Item2, (float)c.Item1, (float)c.Item2);
        }
        L(r.Right - radius, r.Y); C(r.Right - radius + k, r.Y, r.Right, r.Y + radius - k, r.Right, r.Y + radius);
        L(r.Right, r.Bottom - radius); C(r.Right, r.Bottom - radius + k, r.Right - radius + k, r.Bottom, r.Right - radius, r.Bottom);
        L(r.X + radius, r.Bottom); C(r.X + radius - k, r.Bottom, r.X, r.Bottom - radius + k, r.X, r.Bottom - radius);
        L(r.X, r.Y + radius); C(r.X, r.Y + radius - k, r.X + radius - k, r.Y, r.X + radius, r.Y);
        Pdfium.FPDFPath_Close(path);
        return path;
    }

    /// A text line's objects with the top-left of its line box at a device point.
    private List<IntPtr> TextAt(IntPtr doc, PageGeo g, string text, double x, double top, double size, bool bold, uint rgba)
    {
        var m = g.Upright(1, 1, x, top + size * 0.8);
        var objs = NewTextLine(doc, text, Face.Sans, bold, false, size, m);
        foreach (var o in objs) Fill(o, rgba);
        return objs;
    }

    private double LineWidthStyled(IntPtr doc, string text, double size, bool bold)
    {
        var id = new Pdfium.FsMatrix { A = 1, D = 1 };
        double l = double.MaxValue, r = double.MinValue;
        foreach (var o in NewTextLine(doc, text, Face.Sans, bold, false, size, id))
        {
            Pdfium.FPDFPageObj_GetBounds(o, out float ol, out _, out float or, out _);
            l = Math.Min(l, ol); r = Math.Max(r, or);
            Pdfium.FPDFPageObj_Destroy(o);
        }
        return r > l ? r - l : 0;
    }

    /// Creates a stamp annotation at <paramref name="box"/> showing <paramref name="objs"/>. Returns its index.
    private static int StampAnnot(IntPtr page, PageGeo g, DRect box, IEnumerable<IntPtr> objs, string kind, string contents, Dictionary<string, string>? extra = null)
    {
        var a = Pdfium.FPDFPage_CreateAnnot(page, Pdfium.AnnotStamp);
        if (a == IntPtr.Zero) throw new InvalidOperationException("Couldn't add it to the page.");
        try
        {
            SetAnnotRect(a, g, box);
            Pdfium.FPDFAnnot_SetFlags(a, 4);
            Pdfium.FPDFAnnot_SetStringValue(a, "Contents", contents);
            Pdfium.FPDFAnnot_SetStringValue(a, "ExoKind", kind);
            Pdfium.FPDFAnnot_SetStringValue(a, "M", "D:" + DateTime.Now.ToString("yyyyMMddHHmmss"));
            if (extra != null) foreach (var (k, v) in extra) Pdfium.FPDFAnnot_SetStringValue(a, k, v);
            foreach (var o in objs)
                if (Pdfium.FPDFAnnot_AppendObject(a, o) == 0) { Pdfium.FPDFPageObj_Destroy(o); }
        }
        finally { Pdfium.FPDFPage_CloseAnnot(a); }
        return Pdfium.FPDFPage_GetAnnotCount(page) - 1;
    }

    // ---------- Stamps ----------

    /// A rubber stamp centred on a device point: a rounded frame with the words, and an optional second line.
    public Task<int> AddStampAsync(int index, double cx, double cy, string text, uint rgba, string? sub, double scale = 1) =>
        EditAsync(doc => OnPage(doc, index, (page, g) =>
        {
            double size = 17 * scale, subSize = 7.5 * scale, padX = 11 * scale, padY = 6 * scale;
            double tw = LineWidthStyled(doc, text, size, true);
            double sw = sub == null ? 0 : LineWidthStyled(doc, sub, subSize, false);
            double w = Math.Max(tw, sw) + padX * 2, h = size * 1.05 + (sub == null ? 0 : subSize * 1.5) + padY * 2;
            var box = new DRect(cx - w / 2, cy - h / 2, w, h);
            var objs = new List<IntPtr>();
            var frame = RoundRect(g, box.Inflate(-1.2 * scale), 5 * scale);
            Stroke(frame, rgba | 0xFF);
            Fill(frame, (rgba & 0xFFFFFF00) | 0x14);
            Pdfium.FPDFPageObj_SetStrokeWidth(frame, (float)(2.4 * scale));
            Pdfium.FPDFPath_SetDrawMode(frame, 1, 1);
            objs.Add(frame);
            objs.AddRange(TextAt(doc, g, text, box.X + (w - tw) / 2, box.Y + padY, size, true, rgba | 0xFF));
            if (sub != null) objs.AddRange(TextAt(doc, g, sub, box.X + (w - sw) / 2, box.Y + padY + size * 1.1, subSize, false, rgba | 0xFF));
            return StampAnnot(page, g, box.Inflate(1), objs, "stamp", sub == null ? text : $"{text} ({sub})");
        }, generate: false));

    /// An image stamp (a saved picture such as a company seal) in a device rectangle.
    public Task<int> AddImageStampAsync(int index, DRect r, byte[] jpeg, Imaging.Pixels? mask = null) => EditAsync(doc =>
    {
        int idx = OnPage(doc, index, (page, g) =>
        {
            var o = Pdfium.FPDFPageObj_NewImageObj(doc);
            if (!Pdfium.LoadJpeg(o, jpeg)) { Pdfium.FPDFPageObj_Destroy(o); throw new InvalidDataException("That image couldn't be read."); }
            var m = g.Upright(r.W, r.H, r.X, r.Bottom);
            Pdfium.FPDFPageObj_SetMatrix(o, ref m);
            return StampAnnot(page, g, r, [o], "imagestamp", "Image stamp");
        }, generate: false);
        AttachMaskLocked(jpeg, mask);
        return idx;
    });

    // ---------- Text boxes and callouts ----------

    /// Builds a text box (and for callouts a pointer line to <paramref name="target"/>) with its top left at <paramref name="at"/>.
    private int TextBoxLocked(IntPtr doc, IntPtr page, PageGeo g, (double X, double Y) at, (double X, double Y)? target, string text, BoxStyle st)
    {
        var lines = text.Replace("\r\n", "\n").Replace('\r', '\n').Split('\n');
        double pad = Math.Max(4, st.Size * 0.45), lh = st.Size * 1.25;
        double w = lines.Max(l => l.Length == 0 ? 0 : LineWidthStyled(doc, l, st.Size, false)) + pad * 2;
        double h = lines.Length * lh + pad * 2 - (lh - st.Size * 1.05);
        var box = new DRect(at.X, at.Y, Math.Max(w, st.Size * 2), h);
        var objs = new List<IntPtr>();
        var all = box;
        if (target is { } tp)
        {
            // From the box edge nearest the target, to the target, ending in a small dot.
            double ex = Math.Clamp(tp.X, box.X, box.Right), ey = Math.Clamp(tp.Y, box.Y, box.Bottom);
            if (ex > box.X && ex < box.Right && ey > box.Y && ey < box.Bottom) { ex = box.X; ey = box.Y + box.H / 2; }
            uint lineColor = st.Border != 0 ? st.Border : st.Text;
            objs.Add(StrokesPath(g, [[(ex, ey), (tp.X, tp.Y)]], lineColor | 0xFF, 1.2));
            double rr = 2.2;
            var dot = RoundRect(g, new DRect(tp.X - rr, tp.Y - rr, rr * 2, rr * 2), rr);
            Fill(dot, lineColor | 0xFF);
            Pdfium.FPDFPath_SetDrawMode(dot, 1, 0);
            objs.Add(dot);
            all = all.Union(new DRect(tp.X - rr - 1, tp.Y - rr - 1, rr * 2 + 2, rr * 2 + 2));
        }
        if (st.Fill != 0 || st.Border != 0)
        {
            var frame = RoundRect(g, box, 2.5);
            if (st.Fill != 0) Fill(frame, st.Fill);
            if (st.Border != 0) { Stroke(frame, st.Border | 0xFF); Pdfium.FPDFPageObj_SetStrokeWidth(frame, 1); }
            Pdfium.FPDFPath_SetDrawMode(frame, st.Fill != 0 ? 1 : 0, st.Border != 0 ? 1 : 0);
            objs.Add(frame);
        }
        for (int i = 0; i < lines.Length; i++)
            if (lines[i].Length > 0) objs.AddRange(TextAt(doc, g, lines[i], box.X + pad, box.Y + pad + i * lh, st.Size, false, st.Text | 0xFF));
        var pAt = g.ToPage(at.X, at.Y);
        var extra = new Dictionary<string, string>
        {
            ["ExoStyle"] = $"{P(st.Size)};{Hex(st.Text)};{Hex(st.Border)};{Hex(st.Fill)}",
            ["ExoAt"] = $"{P(pAt.X)},{P(pAt.Y)}",
        };
        if (target is { } t2) { var pt = g.ToPage(t2.X, t2.Y); extra["ExoTarget"] = $"{P(pt.X)},{P(pt.Y)}"; }
        return StampAnnot(page, g, all.Inflate(1.5), objs, target == null ? "textbox" : "callout", text, extra);
    }

    public Task<int> AddTextBoxAsync(int index, double x, double y, string text, BoxStyle st, (double X, double Y)? target = null) =>
        EditAsync(doc => OnPage(doc, index, (page, g) => TextBoxLocked(doc, page, g, (x, y), target, text, st), generate: false));

    private static (double, double)? ParsePoint(string s)
    {
        var p = s.Split(',');
        return p.Length == 2 && double.TryParse(p[0], NumberStyles.Float, CultureInfo.InvariantCulture, out var x)
            && double.TryParse(p[1], NumberStyles.Float, CultureInfo.InvariantCulture, out var y) ? (x, y) : null;
    }

    /// Rewrites a text box or callout with new words (and optionally a new look), keeping its place.
    public Task<int> ChangeTextBoxAsync(int index, int annot, string text, BoxStyle? style = null) => EditAsync(doc => OnPage(doc, index, (page, g) =>
    {
        var a = Pdfium.FPDFPage_GetAnnot(page, annot);
        if (a == IntPtr.Zero) throw new InvalidOperationException("That text box couldn't be found.");
        string kind, st, at, target;
        try
        {
            kind = Pdfium.AnnotString(a, "ExoKind");
            st = Pdfium.AnnotString(a, "ExoStyle");
            at = Pdfium.AnnotString(a, "ExoAt");
            target = Pdfium.AnnotString(a, "ExoTarget");
        }
        finally { Pdfium.FPDFPage_CloseAnnot(a); }
        if (kind is not ("textbox" or "callout")) throw new InvalidOperationException("Only text boxes and callouts can be changed this way.");
        var parts = st.Split(';');
        var old = parts.Length == 4 && double.TryParse(parts[0], NumberStyles.Float, CultureInfo.InvariantCulture, out var sz)
            ? new BoxStyle(sz, FromHex(parts[1], 0x1B2236FF), FromHex(parts[2], 0), FromHex(parts[3], 0)) : new BoxStyle(12, 0x1B2236FF, 0, 0xFFFFFFFF);
        var pAt = ParsePoint(at) ?? throw new InvalidOperationException("That text box can't be edited.");
        var dAt = g.ToDev(pAt.Item1, pAt.Item2);
        (double, double)? dTarget = ParsePoint(target) is { } pt ? g.ToDev(pt.Item1, pt.Item2) : null;
        Pdfium.FPDFPage_RemoveAnnot(page, annot);
        return TextBoxLocked(doc, page, g, dAt, kind == "callout" ? dTarget : null, text, style ?? old);
    }, generate: false));

    /// Moves a stamp, text box or callout by a device offset.
    public Task MoveAnnotAsync(int index, int annot, double ddx, double ddy) => EditAsync(doc => OnPage(doc, index, (page, g) =>
    {
        var a = Pdfium.FPDFPage_GetAnnot(page, annot);
        if (a == IntPtr.Zero) return false;
        try
        {
            Pdfium.FPDFAnnot_GetRect(a, out var r);
            double px = g.IA * ddx + g.IC * ddy, py = g.IB * ddx + g.ID * ddy;
            var moved = new Pdfium.FsRectF { Left = (float)(r.Left + px), Right = (float)(r.Right + px), Top = (float)(r.Top + py), Bottom = (float)(r.Bottom + py) };
            Pdfium.FPDFAnnot_SetRect(a, ref moved);
            foreach (var key in new[] { "ExoAt", "ExoTarget" })
                if (ParsePoint(Pdfium.AnnotString(a, key)) is { } p) Pdfium.FPDFAnnot_SetStringValue(a, key, $"{P(p.Item1 + px)},{P(p.Item2 + py)}");
        }
        finally { Pdfium.FPDFPage_CloseAnnot(a); }
        return true;
    }, generate: false));

    // ---------- Comments list ----------

    private static DateTime? PdfDate(string s)
    {
        if (s.StartsWith("D:")) s = s[2..];
        s = new string([.. s.TakeWhile(char.IsDigit)]);
        return s.Length >= 8 && DateTime.TryParseExact(s.PadRight(14, '0')[..14], "yyyyMMddHHmmss", CultureInfo.InvariantCulture, DateTimeStyles.None, out var d) ? d : null;
    }

    public Task<List<CommentInfo>> CommentsAsync() => ReadAsync(doc =>
    {
        var list = new List<CommentInfo>();
        for (int i = 0; i < Pdfium.FPDF_GetPageCount(doc); i++)
        {
            var page = Pdfium.FPDF_LoadPage(doc, i);
            if (page == IntPtr.Zero) continue;
            var tp = Pdfium.FPDFText_LoadPage(page);
            try
            {
                var g = PageGeo.Of(page);
                int n = Pdfium.FPDFPage_GetAnnotCount(page);
                for (int k = 0; k < n; k++)
                {
                    var a = Pdfium.FPDFPage_GetAnnot(page, k);
                    if (a == IntPtr.Zero) continue;
                    try
                    {
                        int sub = Pdfium.FPDFAnnot_GetSubtype(a);
                        if (sub is Pdfium.AnnotLink or Pdfium.AnnotPopup or Pdfium.AnnotWidget or 0) continue;
                        Pdfium.FPDFAnnot_GetRect(a, out var r);
                        string marked = "";
                        if (sub is Pdfium.AnnotHighlight or Pdfium.AnnotUnderline or Pdfium.AnnotStrikeout or Pdfium.AnnotSquiggly && tp != IntPtr.Zero)
                            marked = Pdfium.BoundedText(tp, r.Left, r.Top, r.Right, r.Bottom).Replace("\r\n", " ").Replace('\n', ' ').Trim();
                        list.Add(new CommentInfo(i, k, sub, Pdfium.AnnotString(a, "ExoKind"), Pdfium.AnnotString(a, "Contents"),
                            Pdfium.AnnotString(a, "T"), PdfDate(Pdfium.AnnotString(a, "M")), g.DevRect(r.Left, r.Bottom, r.Right, r.Top), marked));
                    }
                    finally { Pdfium.FPDFPage_CloseAnnot(a); }
                }
            }
            finally
            {
                if (tp != IntPtr.Zero) Pdfium.FPDFText_ClosePage(tp);
                Pdfium.FPDF_ClosePage(page);
            }
        }
        return list;
    });

    public static string CommentName(int subtype, string kind) => kind switch
    {
        "textbox" => "Text box", "callout" => "Callout", "stamp" => "Stamp", "imagestamp" => "Image stamp",
        _ => subtype switch
        {
            Pdfium.AnnotHighlight => "Highlight", Pdfium.AnnotUnderline => "Underline", Pdfium.AnnotStrikeout => "Strike out",
            Pdfium.AnnotSquiggly => "Squiggly underline", Pdfium.AnnotInk => "Drawing", Pdfium.AnnotSquare => "Box",
            Pdfium.AnnotCircle => "Oval", Pdfium.AnnotText => "Note", Pdfium.AnnotFreeText => "Text box", Pdfium.AnnotStamp => "Stamp",
            Pdfium.AnnotLine => "Line", _ => "Mark",
        },
    };

    /// Removes every comment and mark (not links or form fields).
    public Task<int> RemoveAllCommentsAsync() => EditAsync(doc =>
    {
        int removed = 0;
        for (int i = 0; i < Pdfium.FPDF_GetPageCount(doc); i++)
            removed += OnPage(doc, i, (page, _) =>
            {
                int n = 0;
                for (int k = Pdfium.FPDFPage_GetAnnotCount(page) - 1; k >= 0; k--)
                {
                    var a = Pdfium.FPDFPage_GetAnnot(page, k);
                    if (a == IntPtr.Zero) continue;
                    int sub = Pdfium.FPDFAnnot_GetSubtype(a);
                    Pdfium.FPDFPage_CloseAnnot(a);
                    if (sub is Pdfium.AnnotLink or Pdfium.AnnotWidget) continue;
                    if (Pdfium.FPDFPage_RemoveAnnot(page, k) != 0) n++;
                }
                return n;
            }, generate: false);
        return removed;
    });

    // ---------- Snapshot ----------

    /// Renders part of a page (device rectangle) at <paramref name="dpi"/>.
    public Task<PageImage?> RenderAreaAsync(int index, DRect r, double dpi) => Task.Run(() =>
    {
        lock (Pdfium.Gate)
        {
            if (_disposed || index >= PageCount) return null;
            var (pw, ph) = Sizes[index];
            double k = dpi / 72;
            int fw = (int)Math.Round(pw * k), fh = (int)Math.Round(ph * k);
            int rx = Math.Clamp((int)(r.X * k), 0, fw - 1), ry = Math.Clamp((int)(r.Y * k), 0, fh - 1);
            int rw = Math.Clamp((int)Math.Ceiling(r.W * k), 1, fw - rx), rh = Math.Clamp((int)Math.Ceiling(r.H * k), 1, fh - ry);
            return RenderLocked(index, fw, fh, rx, ry, rw, rh);
        }
    });
}

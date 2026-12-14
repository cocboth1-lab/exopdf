using System;
using System.Collections.Generic;
using System.Linq;
using System.Text;
using System.Threading.Tasks;

namespace ExoPdf.Pdf;

/// A rectangle in device points: the page as it's shown (rotation applied), origin top left, y down.
public readonly record struct DRect(double X, double Y, double W, double H)
{
    public double Right => X + W;
    public double Bottom => Y + H;
    public bool Contains(double x, double y) => x >= X && x <= Right && y >= Y && y <= Bottom;
    public bool Intersects(DRect o) => o.X < Right && o.Right > X && o.Y < Bottom && o.Bottom > Y;
    public DRect Union(DRect o)
    {
        double x = Math.Min(X, o.X), y = Math.Min(Y, o.Y);
        return new DRect(x, y, Math.Max(Right, o.Right) - x, Math.Max(Bottom, o.Bottom) - y);
    }
    public DRect Inflate(double d) => new(X - d, Y - d, W + 2 * d, H + 2 * d);
    public static DRect FromPoints(double x1, double y1, double x2, double y2) =>
        new(Math.Min(x1, x2), Math.Min(y1, y2), Math.Abs(x2 - x1), Math.Abs(y2 - y1));
}

/// Maps PDF page space (points, y up, maybe rotated or offset) to device points and back.
public sealed class PageGeo
{
    public double W, H;          // device size in points
    public int Rotation;         // 0..3, quarter turns clockwise
    // page -> device: dx = A*x + C*y + E, dy = B*x + D*y + F
    public double A, B, C, D, E, F;
    // device -> page
    public double IA, IB, IC, ID, IE, IF;

    public (double X, double Y) ToDev(double x, double y) => (A * x + C * y + E, B * x + D * y + F);
    public (double X, double Y) ToPage(double x, double y) => (IA * x + IC * y + IE, IB * x + ID * y + IF);

    public DRect DevRect(double l, double b, double r, double t)
    {
        var p1 = ToDev(l, b); var p2 = ToDev(r, t); var p3 = ToDev(l, t); var p4 = ToDev(r, b);
        double x0 = Math.Min(Math.Min(p1.X, p2.X), Math.Min(p3.X, p4.X)), x1 = Math.Max(Math.Max(p1.X, p2.X), Math.Max(p3.X, p4.X));
        double y0 = Math.Min(Math.Min(p1.Y, p2.Y), Math.Min(p3.Y, p4.Y)), y1 = Math.Max(Math.Max(p1.Y, p2.Y), Math.Max(p3.Y, p4.Y));
        return new DRect(x0, y0, x1 - x0, y1 - y0);
    }

    /// Page-space bounds (l, b, r, t) of a device rectangle.
    public (double L, double B, double R, double T) PageRect(DRect r)
    {
        var p1 = ToPage(r.X, r.Y); var p2 = ToPage(r.Right, r.Bottom); var p3 = ToPage(r.X, r.Bottom); var p4 = ToPage(r.Right, r.Y);
        return (Math.Min(Math.Min(p1.X, p2.X), Math.Min(p3.X, p4.X)), Math.Min(Math.Min(p1.Y, p2.Y), Math.Min(p3.Y, p4.Y)),
                Math.Max(Math.Max(p1.X, p2.X), Math.Max(p3.X, p4.X)), Math.Max(Math.Max(p1.Y, p2.Y), Math.Max(p3.Y, p4.Y)));
    }

    /// A page-space matrix that draws upright on screen: local x right, local y up, scaled by sx, sy, placed at device point (dx, dy).
    internal Pdfium.FsMatrix Upright(double sx, double sy, double dx, double dy, double angleDeg = 0)
    {
        double rad = angleDeg * Math.PI / 180, cos = Math.Cos(rad), sin = Math.Sin(rad);
        // local -> device (y down): (x, y) -> (cos*x - sin*y, -(sin*x + cos*y))
        double la = cos * sx, lb = -sin * sx, lc = -sin * sy, ld = -cos * sy;
        // device linear -> page linear
        double a = IA * la + IC * lb, b = IB * la + ID * lb;
        double c = IA * lc + IC * ld, d = IB * lc + ID * ld;
        var o = ToPage(dx, dy);
        return new Pdfium.FsMatrix { A = (float)a, B = (float)b, C = (float)c, D = (float)d, E = (float)o.X, F = (float)o.Y };
    }

    internal static PageGeo Of(IntPtr page)
    {
        double w = Pdfium.FPDF_GetPageWidthF(page), h = Pdfium.FPDF_GetPageHeightF(page);
        const int K = 64;
        int sx = (int)Math.Round(w * K), sy = (int)Math.Round(h * K);
        Pdfium.FPDF_PageToDevice(page, 0, 0, sx, sy, 0, 0, 0, out int x0, out int y0);
        Pdfium.FPDF_PageToDevice(page, 0, 0, sx, sy, 0, 1000, 0, out int x1, out int y1);
        Pdfium.FPDF_PageToDevice(page, 0, 0, sx, sy, 0, 0, 1000, out int x2, out int y2);
        var g = new PageGeo
        {
            W = w, H = h, Rotation = Pdfium.FPDFPage_GetRotation(page),
            E = x0 / (double)K, F = y0 / (double)K,
            A = (x1 - x0) / (1000.0 * K), B = (y1 - y0) / (1000.0 * K),
            C = (x2 - x0) / (1000.0 * K), D = (y2 - y0) / (1000.0 * K),
        };
        double det = g.A * g.D - g.B * g.C;
        if (Math.Abs(det) < 1e-12) det = 1;
        g.IA = g.D / det; g.IB = -g.B / det; g.IC = -g.C / det; g.ID = g.A / det;
        g.IE = -(g.IA * g.E + g.IC * g.F);
        g.IF = -(g.IB * g.E + g.ID * g.F);
        return g;
    }
}

public sealed record PageObj(int Index, int Type, DRect Box, string Text, double Size, uint Rgba, bool Invisible,
    long FontKey, double BaseY, double Angle);

public sealed record TextChar(char C, DRect Box, int Obj, bool Generated);

/// Kind is ExoPdf's own tag (textbox, callout, stamp...). Target is a link's web address, or "page:N" (0-based).
public sealed record AnnotInfo(int Index, int Subtype, DRect Box, string Contents, uint Rgba, string Kind = "", string Target = "");

public sealed record FieldInfo(int Annot, int Type, string Name, string Value, bool Checked, DRect Box, string[] Options, int Selected);

/// A group of text objects that read as one line of text, edited and moved together.
public sealed record TextRun(int[] Objects, DRect Box, string Text, double Size, uint Rgba, bool Invisible);

/// Everything the editor needs to know about one page, in device points.
public sealed class PageScan
{
    public required int Page;
    public required int Version;
    public required PageGeo Geo;
    public List<PageObj> Objects = [];
    public List<TextChar> Chars = [];
    public List<AnnotInfo> Annots = [];
    public List<FieldInfo> Fields = [];
    public List<TextRun> Runs = [];
}

public sealed partial class PdfDoc
{
    public Task<PageScan?> ScanAsync(int index) => Task.Run(() =>
    {
        lock (Pdfium.Gate)
        {
            if (_disposed || index >= PageCount) return null;
            return ScanLocked(index);
        }
    });

    private PageScan? ScanLocked(int index)
    {
        var page = Pdfium.FPDF_LoadPage(_doc, index);
        if (page == IntPtr.Zero) return null;
        if (_form != IntPtr.Zero) Pdfium.FORM_OnAfterLoadPage(page, _form);
        var tp = Pdfium.FPDFText_LoadPage(page);
        try
        {
            var geo = PageGeo.Of(page);
            var scan = new PageScan { Page = index, Version = Version, Geo = geo };
            int n = Pdfium.FPDFPage_CountObjects(page);
            var handles = new Dictionary<IntPtr, int>();
            for (int i = 0; i < n; i++)
            {
                var o = Pdfium.FPDFPage_GetObject(page, i);
                handles[o] = i;
                int type = Pdfium.FPDFPageObj_GetType(o);
                Pdfium.FPDFPageObj_GetBounds(o, out float l, out float b, out float r, out float t);
                var box = geo.DevRect(l, b, r, t);
                string text = ""; double size = 0; uint rgba = 0; bool inv = false; long fk = 0; double baseY = 0, angle = 0;
                if (type == Pdfium.ObjText)
                {
                    text = tp != IntPtr.Zero ? Pdfium.TextOf(o, tp) : "";
                    Pdfium.FPDFTextObj_GetFontSize(o, out float fs);
                    Pdfium.FPDFPageObj_GetMatrix(o, out var m);
                    double scale = Math.Sqrt(Math.Abs(m.A * m.D - m.B * m.C));
                    size = fs * (scale > 0 ? scale : 1);
                    Pdfium.FPDFPageObj_GetFillColor(o, out uint cr, out uint cg, out uint cb, out uint ca);
                    rgba = (cr << 24) | (cg << 16) | (cb << 8) | ca;
                    inv = Pdfium.FPDFTextObj_GetTextRenderMode(o) == 3;
                    fk = Pdfium.FPDFTextObj_GetFont(o).ToInt64();
                    var origin = geo.ToDev(m.E, m.F);
                    baseY = origin.Y;
                    var dir = geo.ToDev(m.E + m.A, m.F + m.B);
                    angle = Math.Atan2(dir.Y - origin.Y, dir.X - origin.X) * 180 / Math.PI;
                }
                scan.Objects.Add(new PageObj(i, type, box, text, size, rgba, inv, fk, baseY, angle));
            }
            if (tp != IntPtr.Zero)
            {
                int cn = Pdfium.FPDFText_CountChars(tp);
                for (int i = 0; i < cn; i++)
                {
                    char c = (char)Pdfium.FPDFText_GetUnicode(tp, i);
                    bool gen = Pdfium.FPDFText_IsGenerated(tp, i) == 1;
                    DRect box = default;
                    if (Pdfium.FPDFText_GetLooseCharBox(tp, i, out var r) != 0)
                        box = geo.DevRect(r.Left, r.Bottom, r.Right, r.Top);
                    var obj = Pdfium.FPDFText_GetTextObject(tp, i);
                    scan.Chars.Add(new TextChar(c, box, obj != IntPtr.Zero && handles.TryGetValue(obj, out int oi) ? oi : -1, gen));
                }
            }
            int an = Pdfium.FPDFPage_GetAnnotCount(page);
            for (int i = 0; i < an; i++)
            {
                var a = Pdfium.FPDFPage_GetAnnot(page, i);
                if (a == IntPtr.Zero) continue;
                try
                {
                    int sub = Pdfium.FPDFAnnot_GetSubtype(a);
                    Pdfium.FPDFAnnot_GetRect(a, out var r);
                    var box = geo.DevRect(r.Left, r.Bottom, r.Right, r.Top);
                    if (sub == Pdfium.AnnotWidget && _form != IntPtr.Zero)
                    {
                        int ft = Pdfium.FPDFAnnot_GetFormFieldType(_form, a);
                        string name = Str((b, l) => Pdfium.FPDFAnnot_GetFormFieldName(_form, a, b, l));
                        string value = Str((b, l) => Pdfium.FPDFAnnot_GetFormFieldValue(_form, a, b, l));
                        bool chk = (ft == Pdfium.FieldCheck || ft == Pdfium.FieldRadio) && Pdfium.FPDFAnnot_IsChecked(_form, a) != 0;
                        var opts = new List<string>(); int sel = -1;
                        if (ft == Pdfium.FieldCombo || ft == Pdfium.FieldList)
                        {
                            int oc = Pdfium.FPDFAnnot_GetOptionCount(_form, a);
                            for (int k = 0; k < oc; k++)
                            {
                                int kk = k;
                                opts.Add(Str((b, l) => Pdfium.FPDFAnnot_GetOptionLabel(_form, a, kk, b, l)));
                                if (sel < 0 && Pdfium.FPDFAnnot_IsOptionSelected(_form, a, k) != 0) sel = k;
                            }
                        }
                        scan.Fields.Add(new FieldInfo(i, ft, name, value, chk, box, [.. opts], sel));
                        continue;
                    }
                    uint rgba = 0;
                    if (Pdfium.FPDFAnnot_GetColor(a, 0, out uint cr, out uint cg, out uint cb, out uint ca) != 0)
                        rgba = (cr << 24) | (cg << 16) | (cb << 8) | ca;
                    string target = sub == Pdfium.AnnotLink ? LinkTarget(a) : "";
                    scan.Annots.Add(new AnnotInfo(i, sub, box, Pdfium.AnnotString(a, "Contents"), rgba, Pdfium.AnnotString(a, "ExoKind"), target));
                }
                finally { Pdfium.FPDFPage_CloseAnnot(a); }
            }
            scan.Runs = BuildRuns(scan);
            return scan;
        }
        finally
        {
            if (tp != IntPtr.Zero) Pdfium.FPDFText_ClosePage(tp);
            if (_form != IntPtr.Zero) Pdfium.FORM_OnBeforeClosePage(page, _form);
            Pdfium.FPDF_ClosePage(page);
        }
    }

    /// Where a link annotation goes: its web address, or "page:N".
    private string LinkTarget(IntPtr annot)
    {
        var link = Pdfium.FPDFAnnot_GetLink(annot);
        if (link == IntPtr.Zero) return "";
        var action = Pdfium.FPDFLink_GetAction(link);
        if (action != IntPtr.Zero && Pdfium.FPDFAction_GetType(action) == Pdfium.ActionUri)
        {
            uint n = Pdfium.FPDFAction_GetURIPath(_doc, action, null, 0);
            if (n <= 1) return "";
            var b = new byte[n];
            Pdfium.FPDFAction_GetURIPath(_doc, action, b, n);
            return System.Text.Encoding.UTF8.GetString(b, 0, (int)n - 1);
        }
        var dest = Pdfium.FPDFLink_GetDest(_doc, link);
        if (dest == IntPtr.Zero && action != IntPtr.Zero && Pdfium.FPDFAction_GetType(action) == Pdfium.ActionGoTo) dest = Pdfium.FPDFAction_GetDest(_doc, action);
        int pg = dest == IntPtr.Zero ? -1 : Pdfium.FPDFDest_GetDestPageIndex(_doc, dest);
        return pg >= 0 ? $"page:{pg}" : "";
    }

    private static string Str(Func<byte[]?, uint, uint> get)
    {
        uint n = get(null, 0);
        if (n <= 2) return "";
        var b = new byte[n];
        get(b, n);
        return Pdfium.Utf16(b, n);
    }

    /// Joins text objects on the same baseline, in the same font and size, into lines that edit as one.
    private static List<TextRun> BuildRuns(PageScan scan)
    {
        var texts = scan.Objects.Where(o => o.Type == Pdfium.ObjText && o.Text.Length > 0 && o.Box.W > 0).ToList();
        var runs = new List<TextRun>();
        var used = new HashSet<int>();
        // Upright text sorted top to bottom, left to right.
        foreach (var o in texts.OrderBy(o => Math.Round(o.BaseY, 1)).ThenBy(o => o.Box.X))
        {
            if (used.Contains(o.Index)) continue;
            var members = new List<PageObj> { o };
            used.Add(o.Index);
            if (Math.Abs(o.Angle) < 1)
            {
                var last = o;
                while (true)
                {
                    var next = texts.Where(t => !used.Contains(t.Index) && Math.Abs(t.Angle) < 1
                            && t.FontKey == o.FontKey && Math.Abs(t.Size - o.Size) < 0.6 && t.Invisible == o.Invisible
                            && Math.Abs(t.BaseY - o.BaseY) < o.Size * 0.25
                            && t.Box.X >= last.Box.Right - o.Size * 0.3 && t.Box.X - last.Box.Right < o.Size * 1.1)
                        .OrderBy(t => t.Box.X).FirstOrDefault();
                    if (next == null) break;
                    members.Add(next);
                    used.Add(next.Index);
                    last = next;
                }
            }
            var sb = new StringBuilder(members[0].Text);
            var box = members[0].Box;
            for (int k = 1; k < members.Count; k++)
            {
                var prev = members[k - 1]; var cur = members[k];
                double gap = cur.Box.X - prev.Box.Right;
                if (gap > o.Size * 0.15 && !sb.ToString().EndsWith(' ') && !cur.Text.StartsWith(' ')) sb.Append(' ');
                sb.Append(cur.Text);
                box = box.Union(cur.Box);
            }
            runs.Add(new TextRun([.. members.Select(m => m.Index)], box, sb.ToString().TrimEnd('\r', '\n'), o.Size, o.Rgba, o.Invisible));
        }
        return runs;
    }
}

using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading.Tasks;

namespace ExoPdf.Pdf;

public enum NumberSpot { BottomCenter, BottomRight, BottomLeft, TopRight, TopCenter }

/// Annotations, form fields, page organisation and whole-document changes.
public sealed partial class PdfDoc
{
    // ---------- Annotations ----------

    private static void SetAnnotRect(IntPtr a, PageGeo g, DRect r)
    {
        var (l, b, rr, t) = g.PageRect(r);
        var rect = new Pdfium.FsRectF { Left = (float)l, Bottom = (float)b, Right = (float)rr, Top = (float)t };
        Pdfium.FPDFAnnot_SetRect(a, ref rect);
    }

    private static void AnnotColor(IntPtr a, uint c, int type = 0)
    {
        Rgba(c, out var r, out var g, out var b, out var al);
        Pdfium.FPDFAnnot_SetColor(a, type, r, g, b, al);
    }

    /// Highlight, underline or strikeout over line rectangles (device points).
    public Task AddMarkupAsync(int index, int subtype, IReadOnlyList<DRect> lines, uint rgba) => EditAsync(doc => OnPage(doc, index, (page, g) =>
    {
        if (lines.Count == 0) return false;
        var a = Pdfium.FPDFPage_CreateAnnot(page, subtype);
        if (a == IntPtr.Zero) throw new InvalidOperationException("Couldn't add the mark.");
        try
        {
            AnnotColor(a, rgba);
            Pdfium.FPDFAnnot_SetFlags(a, 4);
            Pdfium.FPDFAnnot_SetStringValue(a, "M", "D:" + DateTime.Now.ToString("yyyyMMddHHmmss"));
            var all = lines[0];
            foreach (var r in lines)
            {
                all = all.Union(r);
                var tl = g.ToPage(r.X, r.Y); var tr = g.ToPage(r.Right, r.Y);
                var bl = g.ToPage(r.X, r.Bottom); var br = g.ToPage(r.Right, r.Bottom);
                var q = new Pdfium.FsQuad
                {
                    X1 = (float)tl.X, Y1 = (float)tl.Y, X2 = (float)tr.X, Y2 = (float)tr.Y,
                    X3 = (float)bl.X, Y3 = (float)bl.Y, X4 = (float)br.X, Y4 = (float)br.Y,
                };
                Pdfium.FPDFAnnot_AppendAttachmentPoints(a, ref q);
            }
            SetAnnotRect(a, g, all);
        }
        finally { Pdfium.FPDFPage_CloseAnnot(a); }
        return true;
    }, generate: false));

    /// Freehand pen or marker strokes as an ink annotation.
    public Task AddInkAsync(int index, IReadOnlyList<IReadOnlyList<(double X, double Y)>> strokes, uint rgba, double width) =>
        EditAsync(doc => OnPage(doc, index, (page, g) =>
        {
            var a = Pdfium.FPDFPage_CreateAnnot(page, Pdfium.AnnotInk);
            if (a == IntPtr.Zero) throw new InvalidOperationException("Couldn't add the drawing.");
            try
            {
                AnnotColor(a, rgba);
                Pdfium.FPDFAnnot_SetFlags(a, 4);
                Pdfium.FPDFAnnot_SetStringValue(a, "M", "D:" + DateTime.Now.ToString("yyyyMMddHHmmss"));
            Pdfium.FPDFAnnot_SetStringValue(a, "M", "D:" + DateTime.Now.ToString("yyyyMMddHHmmss"));
                Pdfium.FPDFAnnot_SetBorder(a, 0, 0, (float)width);
                DRect? all = null;
                foreach (var s in strokes)
                {
                    if (s.Count == 0) continue;
                    var pts = s.Select(p => { var q = g.ToPage(p.X, p.Y); return new Pdfium.FsPointF { X = (float)q.X, Y = (float)q.Y }; }).ToArray();
                    if (pts.Length == 1) pts = [pts[0], new Pdfium.FsPointF { X = pts[0].X + 0.2f, Y = pts[0].Y }];
                    Pdfium.FPDFAnnot_AddInkStroke(a, pts, (nuint)pts.Length);
                    foreach (var p in s) { var r = new DRect(p.X, p.Y, 0, 0); all = all == null ? r : all.Value.Union(r); }
                }
                if (all != null) SetAnnotRect(a, g, all.Value.Inflate(width + 1));
            }
            finally { Pdfium.FPDFPage_CloseAnnot(a); }
            return true;
        }, generate: false));

    /// Rectangle (Square) or ellipse (Circle) annotation.
    public Task AddBoxAnnotAsync(int index, bool ellipse, DRect r, uint rgba, double width) => EditAsync(doc => OnPage(doc, index, (page, g) =>
    {
        var a = Pdfium.FPDFPage_CreateAnnot(page, ellipse ? Pdfium.AnnotCircle : Pdfium.AnnotSquare);
        if (a == IntPtr.Zero) throw new InvalidOperationException("Couldn't add the shape.");
        try
        {
            AnnotColor(a, rgba);
            Pdfium.FPDFAnnot_SetFlags(a, 4);
            Pdfium.FPDFAnnot_SetStringValue(a, "M", "D:" + DateTime.Now.ToString("yyyyMMddHHmmss"));
            Pdfium.FPDFAnnot_SetBorder(a, 0, 0, (float)width);
            SetAnnotRect(a, g, r.Inflate(width / 2));
        }
        finally { Pdfium.FPDFPage_CloseAnnot(a); }
        return true;
    }, generate: false));

    /// A sticky note at a device point.
    public Task AddNoteAsync(int index, double dx, double dy, string text, uint rgba) => EditAsync(doc => OnPage(doc, index, (page, g) =>
    {
        var a = Pdfium.FPDFPage_CreateAnnot(page, Pdfium.AnnotText);
        if (a == IntPtr.Zero) throw new InvalidOperationException("Couldn't add the note.");
        try
        {
            AnnotColor(a, rgba);
            Pdfium.FPDFAnnot_SetFlags(a, 4 | 8 | 16);   // print, no zoom, no rotate
            SetAnnotRect(a, g, new DRect(dx, dy, 22, 22));
            Pdfium.FPDFAnnot_SetStringValue(a, "Contents", text);
            Pdfium.FPDFAnnot_SetStringValue(a, "M", "D:" + DateTime.Now.ToString("yyyyMMddHHmmss"));
        }
        finally { Pdfium.FPDFPage_CloseAnnot(a); }
        return true;
    }, generate: false));

    public Task RemoveAnnotAsync(int index, int annot) => EditAsync(doc => OnPage(doc, index, (page, _) =>
        Pdfium.FPDFPage_RemoveAnnot(page, annot) != 0, generate: false));

    public Task SetAnnotTextAsync(int index, int annot, string text) => EditAsync(doc => OnPage(doc, index, (page, _) =>
    {
        var a = Pdfium.FPDFPage_GetAnnot(page, annot);
        if (a == IntPtr.Zero) return false;
        try { Pdfium.FPDFAnnot_SetStringValue(a, "Contents", text); }
        finally { Pdfium.FPDFPage_CloseAnnot(a); }
        return true;
    }, generate: false));

    // ---------- Form fields ----------

    private bool OnFormPage(IntPtr doc, int index, int annot, Func<IntPtr, double, double, bool> work)
    {
        if (_form == IntPtr.Zero) throw new InvalidOperationException("This PDF has no fillable form.");
        var page = Pdfium.FPDF_LoadPage(doc, index);
        if (page == IntPtr.Zero) return false;
        Pdfium.FORM_OnAfterLoadPage(page, _form);
        try
        {
            var a = Pdfium.FPDFPage_GetAnnot(page, annot);
            if (a == IntPtr.Zero) return false;
            Pdfium.FPDFAnnot_GetRect(a, out var r);
            Pdfium.FPDFPage_CloseAnnot(a);
            double cx = (r.Left + r.Right) / 2, cy = (r.Top + r.Bottom) / 2;
            bool ok = work(page, cx, cy);
            Pdfium.FORM_ForceToKillFocus(_form);
            return ok;
        }
        finally
        {
            Pdfium.FORM_OnBeforeClosePage(page, _form);
            Pdfium.FPDF_ClosePage(page);
        }
    }

    public Task SetFieldTextAsync(int index, int annot, string text) => EditAsync(doc => OnFormPage(doc, index, annot, (page, x, y) =>
    {
        if (Pdfium.FORM_OnFocus(_form, page, 0, x, y) == 0) return false;
        Pdfium.FORM_SelectAllText(_form, page);
        Pdfium.FORM_ReplaceSelection(_form, page, text);
        return true;
    }));

    public Task ToggleFieldAsync(int index, int annot) => EditAsync(doc => OnFormPage(doc, index, annot, (page, x, y) =>
    {
        Pdfium.FORM_OnLButtonDown(_form, page, 0, x, y);
        Pdfium.FORM_OnLButtonUp(_form, page, 0, x, y);
        return true;
    }));

    public Task SelectOptionAsync(int index, int annot, int option) => EditAsync(doc => OnFormPage(doc, index, annot, (page, x, y) =>
    {
        if (Pdfium.FORM_OnFocus(_form, page, 0, x, y) == 0) return false;
        return Pdfium.FORM_SetIndexSelected(_form, page, option, 1) != 0;
    }));

    // ---------- Pages ----------

    public Task RotatePagesAsync(IEnumerable<int> pages, int quarterTurns) => EditAsync(doc =>
    {
        foreach (var i in pages)
            OnPage(doc, i, (page, _) => { Pdfium.FPDFPage_SetRotation(page, ((Pdfium.FPDFPage_GetRotation(page) + quarterTurns) % 4 + 4) % 4); return true; }, generate: false);
    });

    public Task DeletePagesAsync(IEnumerable<int> pages) => EditAsync(doc =>
    {
        var list = pages.Distinct().OrderByDescending(i => i).ToList();
        if (list.Count >= Pdfium.FPDF_GetPageCount(doc)) throw new InvalidOperationException("A PDF needs at least one page. Keep one, or close the file instead.");
        foreach (var i in list) Pdfium.FPDFPage_Delete(doc, i);
    });

    /// Puts pages in a new order: <paramref name="order"/>[k] is the current index of the page that should end up at k.
    public Task ReorderAsync(IReadOnlyList<int> order) => EditAsync(doc =>
    {
        var cur = Enumerable.Range(0, order.Count).ToList();
        for (int k = 0; k < order.Count; k++)
        {
            int pos = cur.IndexOf(order[k]);
            if (pos == k) continue;
            if (Pdfium.FPDF_MovePages(doc, [pos], 1, k) == 0) throw new InvalidOperationException("Couldn't move the pages.");
            cur.RemoveAt(pos);
            cur.Insert(k, order[k]);
        }
    });

    public Task DuplicatePagesAsync(IEnumerable<int> pages) => EditAsync(doc =>
    {
        var copy = Pdfium.Save(doc);
        WithSource(copy, _password, src =>
        {
            foreach (var i in pages.Distinct().OrderByDescending(i => i))
                Pdfium.FPDF_ImportPagesByIndex(doc, src, [i], 1, i + 1);
        });
    });

    public Task InsertBlankAsync(int at, double w, double h) => EditAsync(doc =>
    {
        var p = Pdfium.FPDFPage_New(doc, at, w, h);
        if (p == IntPtr.Zero) throw new InvalidOperationException("Couldn't add a page.");
        Pdfium.FPDF_ClosePage(p);
    });

    /// Inserts every page of another PDF at <paramref name="at"/>.
    public Task<int> InsertPdfAsync(byte[] bytes, string? password, int at) => EditAsync(doc =>
    {
        int added = 0;
        WithSource(bytes, password, src =>
        {
            added = Pdfium.FPDF_GetPageCount(src);
            if (Pdfium.FPDF_ImportPagesByIndex(doc, src, null, 0, at) == 0) throw new InvalidOperationException("Those pages couldn't be added.");
        });
        return added;
    });

    /// The chosen pages as a new PDF.
    public Task<byte[]> ExtractAsync(IEnumerable<int> pages) => ReadAsync(doc =>
    {
        var dest = Pdfium.FPDF_CreateNewDocument();
        try
        {
            var idx = pages.Distinct().OrderBy(i => i).ToArray();
            if (Pdfium.FPDF_ImportPagesByIndex(dest, doc, idx, (uint)idx.Length, 0) == 0) throw new InvalidOperationException("Couldn't copy those pages.");
            return Pdfium.Save(dest);
        }
        finally { Pdfium.FPDF_CloseDocument(dest); }
    });

    internal static void WithSource(byte[] bytes, string? password, Action<IntPtr> work)
    {
        var mem = System.Runtime.InteropServices.Marshal.AllocHGlobal(bytes.Length);
        System.Runtime.InteropServices.Marshal.Copy(bytes, 0, mem, bytes.Length);
        var src = Pdfium.FPDF_LoadMemDocument64(mem, (nuint)bytes.Length, password);
        try
        {
            if (src == IntPtr.Zero)
            {
                uint err = Pdfium.FPDF_GetLastError();
                throw err == Pdfium.ErrPassword ? new PasswordNeededException(password != null) : new System.IO.InvalidDataException("That file isn't a readable PDF.");
            }
            work(src);
        }
        finally
        {
            if (src != IntPtr.Zero) Pdfium.FPDF_CloseDocument(src);
            System.Runtime.InteropServices.Marshal.FreeHGlobal(mem);
        }
    }

    // ---------- Whole document ----------

    public Task WatermarkAsync(string text, double size, uint rgba, double angle, bool bold) => EditAsync(doc =>
    {
        for (int i = 0; i < Pdfium.FPDF_GetPageCount(doc); i++)
            OnPage(doc, i, (page, g) =>
            {
                var o = NewText(doc, text, Face.Sans, bold, false, size);
                var id = new Pdfium.FsMatrix { A = 1, D = 1 };
                Pdfium.FPDFPageObj_SetMatrix(o, ref id);
                Pdfium.FPDFPageObj_GetBounds(o, out float l, out float b, out float r, out float t);
                double w = r - l, h = size * 0.7;
                double rad = angle * Math.PI / 180, cos = Math.Cos(rad), sin = Math.Sin(rad);
                // Centre the text on the page centre, in screen orientation.
                double cx = g.W / 2, cy = g.H / 2;
                double ox = cx - (cos * w / 2 - sin * h / 2), oy = cy + (sin * w / 2 + cos * h / 2);
                var m = g.Upright(1, 1, ox, oy, angle);
                Pdfium.FPDFPageObj_SetMatrix(o, ref m);
                Fill(o, rgba);
                Insert(page, o);
                return true;
            });
    });

    public Task PageNumbersAsync(string format, NumberSpot spot, double size, uint rgba, int start, bool skipFirst) => EditAsync(doc =>
    {
        int n = Pdfium.FPDF_GetPageCount(doc);
        int total = n - (skipFirst ? 1 : 0) + start - 1;
        for (int i = 0; i < n; i++)
        {
            if (skipFirst && i == 0) continue;
            int num = i + start - (skipFirst ? 1 : 0);
            string text = format.Replace("{n}", num.ToString()).Replace("{total}", total.ToString());
            OnPage(doc, i, (page, g) =>
            {
                var o = NewText(doc, text, Face.Sans, false, false, size);
                var id = new Pdfium.FsMatrix { A = 1, D = 1 };
                Pdfium.FPDFPageObj_SetMatrix(o, ref id);
                Pdfium.FPDFPageObj_GetBounds(o, out float l, out _, out float r, out _);
                double w = r - l, margin = 28;
                double x = spot switch
                {
                    NumberSpot.BottomRight or NumberSpot.TopRight => g.W - margin - w,
                    NumberSpot.BottomLeft => margin,
                    _ => (g.W - w) / 2,
                };
                double y = spot is NumberSpot.TopRight or NumberSpot.TopCenter ? margin + size * 0.8 : g.H - margin + size * 0.2 - size * 0.2;
                var m = g.Upright(1, 1, x, spot is NumberSpot.TopRight or NumberSpot.TopCenter ? y : g.H - margin);
                Pdfium.FPDFPageObj_SetMatrix(o, ref m);
                Fill(o, rgba);
                Insert(page, o);
                return true;
            });
        }
    });

    /// Bakes annotations and form fields into the page content.
    public Task<int> FlattenAsync() => EditAsync(doc =>
    {
        int done = 0;
        for (int i = 0; i < Pdfium.FPDF_GetPageCount(doc); i++)
        {
            var page = Pdfium.FPDF_LoadPage(doc, i);
            if (page == IntPtr.Zero) continue;
            try { if (Pdfium.FPDFPage_Flatten(page, 1) == 1) done++; }
            finally { Pdfium.FPDF_ClosePage(page); }
        }
        return done;
    });
}

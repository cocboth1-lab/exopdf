using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading.Tasks;

namespace ExoPdf.Pdf;

/// What to stamp in the margins of each page. Slots: 0 top left, 1 top centre, 2 top right, 3 bottom left, 4 bottom centre, 5 bottom right.
/// Tokens: {page} {pages} {date} {file} {bates}.
public sealed record HeaderFooter(string[] Slots, double Size, uint Rgba, double Margin, int FirstPage, int LastPage,
    int PageStart = 1, string BatesPrefix = "", string BatesSuffix = "", int BatesStart = 1, int BatesDigits = 6, string File = "");

/// Page boxes, sizes, order and margin text.
public sealed partial class PdfDoc
{
    // ---------- Crop and resize ----------

    /// Crops each page to the device rectangle <paramref name="area"/>, measured on page <paramref name="from"/> and kept
    /// at the same place on the others (clamped to each page).
    public Task CropAsync(IEnumerable<int> pages, int from, DRect area) => EditAsync(doc =>
    {
        // Express the area as fractions of the measuring page, so pages of other sizes crop proportionally.
        var (fw, fh) = Sizes[from];
        double x0 = area.X / fw, y0 = area.Y / fh, x1 = area.Right / fw, y1 = area.Bottom / fh;
        foreach (var i in pages.Distinct())
            OnPage(doc, i, (page, g) =>
            {
                var r = new DRect(Math.Clamp(x0, 0, 1) * g.W, Math.Clamp(y0, 0, 1) * g.H, (Math.Clamp(x1, 0, 1) - Math.Clamp(x0, 0, 1)) * g.W, (Math.Clamp(y1, 0, 1) - Math.Clamp(y0, 0, 1)) * g.H);
                if (r.W < 18 || r.H < 18) return false;
                var (l, b, rr, t) = g.PageRect(r);
                Pdfium.FPDFPage_SetCropBox(page, (float)l, (float)b, (float)rr, (float)t);
                return true;
            }, generate: false);
    });

    /// Shows the whole sheet again (crop box back to the media box).
    public Task UncropAsync(IEnumerable<int> pages) => EditAsync(doc =>
    {
        foreach (var i in pages.Distinct())
            OnPage(doc, i, (page, _) =>
            {
                if (Pdfium.FPDFPage_GetMediaBox(page, out float l, out float b, out float r, out float t) == 0) return false;
                Pdfium.FPDFPage_SetCropBox(page, l, b, r, t);
                return true;
            }, generate: false);
    });

    /// Changes the paper size. <paramref name="fit"/> scales the content to fit; otherwise it keeps its size, centred.
    /// <paramref name="w"/> and <paramref name="h"/> are the size as seen (rotation applied), in points.
    public Task ResizeAsync(IEnumerable<int> pages, double w, double h, bool fit) => EditAsync(doc =>
    {
        foreach (var i in pages.Distinct())
            OnPage(doc, i, (page, _) =>
            {
                int rot = Pdfium.FPDFPage_GetRotation(page);
                double tw = rot % 2 == 1 ? h : w, th = rot % 2 == 1 ? w : h;
                if (Pdfium.FPDFPage_GetCropBox(page, out float l, out float b, out float r, out float t) == 0)
                    Pdfium.FPDFPage_GetMediaBox(page, out l, out b, out r, out t);
                double cw = Math.Abs(r - l), ch = Math.Abs(t - b);
                if (cw < 1 || ch < 1) return false;
                double s = fit ? Math.Min(tw / cw, th / ch) : 1;
                double tx = (tw - cw * s) / 2 - Math.Min(l, r) * s, ty = (th - ch * s) / 2 - Math.Min(b, t) * s;
                var m = new Pdfium.FsMatrix { A = (float)s, D = (float)s, E = (float)tx, F = (float)ty };
                var clip = new Pdfium.FsRectF { Left = Math.Min(l, r), Bottom = Math.Min(b, t), Right = Math.Max(l, r), Top = Math.Max(b, t) };
                if (Pdfium.FPDFPage_TransFormWithClip(page, ref m, ref clip) == 0) throw new InvalidOperationException($"Page {i + 1} couldn't be resized.");
                Pdfium.FPDFPage_TransformAnnots(page, s, 0, 0, s, tx, ty);
                Pdfium.FPDFPage_SetMediaBox(page, 0, 0, (float)tw, (float)th);
                Pdfium.FPDFPage_SetCropBox(page, 0, 0, (float)tw, (float)th);
                return true;
            }, generate: false);
    });

    // ---------- Order ----------

    /// Puts the given pages (or all) in reverse order, in place.
    public Task ReversePagesAsync(IReadOnlyList<int>? pages = null)
    {
        var order = Enumerable.Range(0, PageCount).ToList();
        var pick = (pages is { Count: > 1 } ? pages : order).OrderBy(i => i).ToList();
        var reversed = Enumerable.Reverse(pick).ToList();
        for (int k = 0; k < pick.Count; k++) order[pick[k]] = reversed[k];
        return ReorderAsync(order);
    }

    /// Weaves another PDF's pages in after each of this one's: 1, A, 2, B... (for scans of fronts and backs).
    /// <paramref name="reverseOther"/> takes the other file back to front, as a turned-over stack scans.
    public Task<int> InterleaveAsync(byte[] other, string? password, bool reverseOther) => EditAsync(doc =>
    {
        int n = Pdfium.FPDF_GetPageCount(doc), added = 0;
        WithSource(other, password, src =>
        {
            added = Pdfium.FPDF_GetPageCount(src);
            if (Pdfium.FPDF_ImportPagesByIndex(doc, src, null, 0, n) == 0) throw new InvalidOperationException("Those pages couldn't be added.");
        });
        var mine = Enumerable.Range(0, n).ToList();
        var theirs = Enumerable.Range(n, added).ToList();
        if (reverseOther) theirs.Reverse();
        var order = new List<int>();
        for (int k = 0; k < Math.Max(n, added); k++)
        {
            if (k < n) order.Add(mine[k]);
            if (k < added) order.Add(theirs[k]);
        }
        var cur = Enumerable.Range(0, order.Count).ToList();
        for (int k = 0; k < order.Count; k++)
        {
            int pos = cur.IndexOf(order[k]);
            if (pos == k) continue;
            Pdfium.FPDF_MovePages(doc, [pos], 1, k);
            cur.RemoveAt(pos);
            cur.Insert(k, order[k]);
        }
        return added;
    });

    /// Swaps the chosen pages for pages of another PDF (0-based <paramref name="srcPages"/>, null = all of it).
    public Task<int> ReplacePagesAsync(IReadOnlyList<int> pages, byte[] other, string? password, IReadOnlyList<int>? srcPages) => EditAsync(doc =>
    {
        var del = pages.Distinct().OrderBy(i => i).ToList();
        if (del.Count == 0) throw new InvalidOperationException("Pick the pages to replace first.");
        int at = del[0], added = 0;
        WithSource(other, password, src =>
        {
            int sn = Pdfium.FPDF_GetPageCount(src);
            int[]? idx = srcPages?.Where(i => i >= 0 && i < sn).ToArray();
            if (idx is { Length: 0 }) throw new InvalidOperationException("Those page numbers aren't in the other file.");
            added = idx?.Length ?? sn;
            if (Pdfium.FPDF_ImportPagesByIndex(doc, src, idx, (uint)(idx?.Length ?? 0), at) == 0) throw new InvalidOperationException("Those pages couldn't be added.");
        });
        foreach (var i in del.OrderByDescending(i => i)) Pdfium.FPDFPage_Delete(doc, i + added);
        return added;
    });

    // ---------- Margin text and background ----------

    /// Writes header, footer and Bates text on the chosen pages.
    public Task<int> HeaderFooterAsync(HeaderFooter spec) => EditAsync(doc =>
    {
        int n = Pdfium.FPDF_GetPageCount(doc), done = 0;
        int first = Math.Clamp(spec.FirstPage, 0, n - 1), last = Math.Clamp(spec.LastPage < 0 ? n - 1 : spec.LastPage, first, n - 1);
        int total = last - first + spec.PageStart;
        string date = DateTime.Now.ToString("d MMM yyyy");
        for (int i = first; i <= last; i++)
        {
            int num = i - first + spec.PageStart;
            string bates = spec.BatesPrefix + (spec.BatesStart + i - first).ToString().PadLeft(Math.Clamp(spec.BatesDigits, 1, 12), '0') + spec.BatesSuffix;
            OnPage(doc, i, (page, g) =>
            {
                for (int slot = 0; slot < 6; slot++)
                {
                    var raw = slot < spec.Slots.Length ? spec.Slots[slot] : "";
                    if (string.IsNullOrWhiteSpace(raw)) continue;
                    string text = raw.Replace("{page}", num.ToString()).Replace("{pages}", total.ToString())
                        .Replace("{date}", date).Replace("{file}", spec.File).Replace("{bates}", bates);
                    double width = LineWidth(doc, text, spec.Size);
                    double x = (slot % 3) switch { 0 => spec.Margin, 1 => (g.W - width) / 2, _ => g.W - spec.Margin - width };
                    double baseline = slot < 3 ? spec.Margin + spec.Size * 0.8 : g.H - spec.Margin;
                    var m = g.Upright(1, 1, x, baseline);
                    foreach (var o in NewTextLine(doc, text, Face.Sans, false, false, spec.Size, m))
                    {
                        Fill(o, spec.Rgba);
                        Insert(page, o);
                    }
                }
                done++;
                return true;
            });
        }
        return done;
    });

    /// Width of a line of text at a size, in points.
    private double LineWidth(IntPtr doc, string text, double size)
    {
        var id = new Pdfium.FsMatrix { A = 1, D = 1 };
        double l = double.MaxValue, r = double.MinValue;
        foreach (var o in NewTextLine(doc, text, Face.Sans, false, false, size, id))
        {
            Pdfium.FPDFPageObj_GetBounds(o, out float ol, out _, out float or, out _);
            l = Math.Min(l, ol); r = Math.Max(r, or);
            Pdfium.FPDFPageObj_Destroy(o);
        }
        return r > l ? r - l : 0;
    }

    /// Fills behind the page content with a colour (alpha in the low byte), on the chosen pages.
    public Task<int> BackgroundAsync(IEnumerable<int> pages, uint rgba) => EditAsync(doc =>
    {
        int done = 0;
        foreach (var i in pages.Distinct())
            OnPage(doc, i, (page, g) =>
            {
                var (l, b, r, t) = g.PageRect(new DRect(0, 0, g.W, g.H));
                var rect = Pdfium.FPDFPageObj_CreateNewRect((float)l, (float)b, (float)(r - l), (float)(t - b));
                Fill(rect, rgba);
                Pdfium.FPDFPath_SetDrawMode(rect, 1, 0);
                if (Pdfium.FPDFPage_InsertObjectAtIndex(page, rect, 0) == 0) Pdfium.FPDFPage_InsertObject(page, rect);
                done++;
                return true;
            });
        return done;
    });

    // ---------- Forms ----------

    /// Clears every field: text emptied, tick boxes and radio buttons off.
    public Task<int> ResetFormAsync() => EditAsync(doc =>
    {
        if (_form == IntPtr.Zero) return 0;
        int cleared = 0, radios = 0;
        for (int i = 0; i < Pdfium.FPDF_GetPageCount(doc); i++)
        {
            var page = Pdfium.FPDF_LoadPage(doc, i);
            if (page == IntPtr.Zero) continue;
            Pdfium.FORM_OnAfterLoadPage(page, _form);
            try
            {
                int an = Pdfium.FPDFPage_GetAnnotCount(page);
                for (int k = 0; k < an; k++)
                {
                    var a = Pdfium.FPDFPage_GetAnnot(page, k);
                    if (a == IntPtr.Zero) continue;
                    int ft = Pdfium.FPDFAnnot_GetSubtype(a) == Pdfium.AnnotWidget ? Pdfium.FPDFAnnot_GetFormFieldType(_form, a) : -1;
                    bool on = (ft == Pdfium.FieldCheck || ft == Pdfium.FieldRadio) && Pdfium.FPDFAnnot_IsChecked(_form, a) != 0;
                    bool hasText = ft is Pdfium.FieldText && Str((bb, l) => Pdfium.FPDFAnnot_GetFormFieldValue(_form, a, bb, l)).Length > 0;
                    Pdfium.FPDFAnnot_GetRect(a, out var r);
                    Pdfium.FPDFPage_CloseAnnot(a);
                    double x = (r.Left + r.Right) / 2, y = (r.Top + r.Bottom) / 2;
                    if (hasText && Pdfium.FORM_OnFocus(_form, page, 0, x, y) != 0)
                    {
                        Pdfium.FORM_SelectAllText(_form, page);
                        Pdfium.FORM_ReplaceSelection(_form, page, "");
                        Pdfium.FORM_ForceToKillFocus(_form);
                        cleared++;
                    }
                    else if (on && ft == Pdfium.FieldCheck)
                    {
                        Pdfium.FORM_OnLButtonDown(_form, page, 0, x, y);
                        Pdfium.FORM_OnLButtonUp(_form, page, 0, x, y);
                        Pdfium.FORM_ForceToKillFocus(_form);
                        cleared++;
                    }
                    else if (on && ft == Pdfium.FieldRadio) radios++;
                }
            }
            finally
            {
                Pdfium.FORM_OnBeforeClosePage(page, _form);
                Pdfium.FPDF_ClosePage(page);
            }
        }
        if (radios > 0)
        {
            // Radio buttons can't be clicked off; switch every group off in the file itself.
            var cleaned = Sharp(Pdfium.Save(doc), sd =>
            {
                var af = sd.Internals.Catalog.Elements.GetDictionary("/AcroForm");
                foreach (var f in AllFields(af?.Elements.GetArray("/Fields")))
                {
                    if (f.Elements.GetName("/FT") != "/Btn" || (f.Elements.GetInteger("/Ff") & 32768) == 0) continue;
                    f.Elements.SetName("/V", "/Off");
                    foreach (var k in AllFields(f.Elements.GetArray("/Kids"))) k.Elements.SetName("/AS", "/Off");
                }
            });
            LoadLocked(cleaned);
            cleared += radios;
        }
        return cleared;
    });
}

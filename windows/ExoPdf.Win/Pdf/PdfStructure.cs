using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text;
using System.Threading.Tasks;
using PdfSharp.Pdf;
using PdfSharp.Pdf.Advanced;
using PdfSharp.Pdf.IO;
using SharpDoc = PdfSharp.Pdf.PdfDocument;

namespace ExoPdf.Pdf;

/// A bookmark (outline entry). Page is 0-based; -1 when it doesn't point anywhere.
public sealed class Bookmark
{
    public string Title = "";
    public int Page;
    public List<Bookmark> Kids = [];
    public int Count => 1 + Kids.Sum(k => k.Count);
}

public enum NewField { Text, Check, Radio, Dropdown, Signature, Date }

/// Bookmarks, links and form fields: read through PDFium, written with PDFsharp (PDFium can't create them).
public sealed partial class PdfDoc
{
    // ---------- PDFsharp plumbing ----------

    /// Opens the bytes in PDFsharp, lets <paramref name="work"/> change them, and returns the saved file.
    private byte[] Sharp(byte[] bytes, Action<SharpDoc> work)
    {
        using var input = new MemoryStream(bytes);
        SharpDoc doc;
        try
        {
            doc = _password != null
                ? PdfReader.Open(input, _password, PdfDocumentOpenMode.Modify)
                : PdfReader.Open(input, PdfDocumentOpenMode.Modify);
        }
        catch (Exception ex) when (ex is PdfReaderException or InvalidOperationException)
        {
            throw new InvalidOperationException("This file's password only allows reading, so this change needs the owner password.");
        }
        using (doc)
        {
            work(doc);
            if (_password != null)
            {
                // Opening for changes needed the owner password, so it's safe to keep using it for both.
                doc.SecuritySettings.UserPassword = _password;
                doc.SecuritySettings.OwnerPassword = _password;
                doc.SecurityHandler.SetEncryptionToV5();
            }
            using var output = new MemoryStream();
            doc.Save(output, false);
            return output.ToArray();
        }
    }

    /// Page-space rectangle (l, b, r, t) of a device rectangle on a page, read with PDFium. Lock must be held.
    private (double L, double B, double R, double T) PageRectLocked(int index, DRect r) =>
        OnPage(_doc, index, (_, g) => g.PageRect(r), generate: false);

    private (double X, double Y) PageVectorLocked(int index, double dx, double dy) =>
        OnPage(_doc, index, (_, g) => (g.IA * dx + g.IC * dy, g.IB * dx + g.ID * dy), generate: false);

    // ---------- Bookmarks ----------

    public Task<List<Bookmark>> BookmarksAsync() => ReadAsync(doc =>
    {
        var seen = new HashSet<IntPtr>();
        int budget = 5000;
        List<Bookmark> Read(IntPtr parent, int depth)
        {
            var list = new List<Bookmark>();
            var bm = Pdfium.FPDFBookmark_GetFirstChild(doc, parent);
            while (bm != IntPtr.Zero && budget-- > 0 && seen.Add(bm))
            {
                uint n = Pdfium.FPDFBookmark_GetTitle(bm, null, 0);
                var buf = new byte[Math.Max(2, n)];
                if (n > 0) Pdfium.FPDFBookmark_GetTitle(bm, buf, n);
                var dest = Pdfium.FPDFBookmark_GetDest(doc, bm);
                if (dest == IntPtr.Zero)
                {
                    var action = Pdfium.FPDFBookmark_GetAction(bm);
                    if (action != IntPtr.Zero && Pdfium.FPDFAction_GetType(action) == Pdfium.ActionGoTo) dest = Pdfium.FPDFAction_GetDest(doc, action);
                }
                list.Add(new Bookmark
                {
                    Title = Pdfium.Utf16(buf, n).Trim(),
                    Page = dest == IntPtr.Zero ? -1 : Pdfium.FPDFDest_GetDestPageIndex(doc, dest),
                    Kids = depth < 16 ? Read(bm, depth + 1) : [],
                });
                bm = Pdfium.FPDFBookmark_GetNextSibling(doc, bm);
            }
            return list;
        }
        return Read(IntPtr.Zero, 0);
    });

    /// Replaces every bookmark with <paramref name="marks"/>.
    public Task SetBookmarksAsync(IReadOnlyList<Bookmark> marks) => EditBytesAsync(bytes => Sharp(bytes, doc =>
    {
        doc.Internals.Catalog.Elements.Remove("/Outlines");
        void Add(PdfOutlineCollection into, Bookmark b)
        {
            int p = Math.Clamp(b.Page, 0, doc.PageCount - 1);
            var o = into.Add(b.Title.Length == 0 ? "Untitled" : b.Title, doc.Pages[p], b.Kids.Count > 0);
            foreach (var k in b.Kids) Add(o.Outlines, k);
        }
        foreach (var b in marks) Add(doc.Outlines, b);
        if (marks.Count > 0) doc.PageMode = PdfPageMode.UseOutlines;
    }));

    /// Suggests bookmarks from headings: lines set clearly larger than the body text.
    public Task<List<Bookmark>> HeadingBookmarksAsync() => Task.Run(() =>
    {
        lock (Pdfium.Gate)
        {
            if (_disposed) return [];
            var lines = new List<(int Page, double Y, double Size, string Text)>();
            var weights = new Dictionary<double, int>();
            for (int i = 0; i < PageCount; i++)
            {
                var s = ScanLocked(i);
                if (s == null) continue;
                foreach (var r in s.Runs.Where(r => !r.Invisible))
                {
                    double size = Math.Round(r.Size * 2) / 2;
                    weights[size] = weights.GetValueOrDefault(size) + r.Text.Length;
                    lines.Add((i, r.Box.Y, size, r.Text.Trim()));
                }
            }
            if (weights.Count == 0) return [];
            double body = weights.OrderByDescending(kv => kv.Value).First().Key;
            var heads = lines.Where(l => l.Size >= body * 1.2 && l.Size >= body + 1.5 && l.Text.Length is >= 3 and <= 90
                    && l.Text.Any(char.IsLetter))
                .OrderBy(l => l.Page).ThenBy(l => l.Y).ToList();
            // Join a heading that wraps onto a second line of the same size.
            var joined = new List<(int Page, double Y, double Size, string Text)>();
            foreach (var h in heads)
            {
                if (joined.Count > 0 && joined[^1].Page == h.Page && Math.Abs(joined[^1].Size - h.Size) < 0.6 && h.Y - joined[^1].Y < h.Size * 1.6 && h.Y > joined[^1].Y)
                    joined[^1] = (h.Page, h.Y, h.Size, joined[^1].Text + " " + h.Text);
                else joined.Add(h);
            }
            var sizes = joined.Select(h => h.Size).Distinct().OrderByDescending(x => x).ToList();
            var result = new List<Bookmark>();
            foreach (var h in joined.Take(400))
            {
                var b = new Bookmark { Title = h.Text, Page = h.Page };
                if (sizes.IndexOf(h.Size) > 0 && result.Count > 0) result[^1].Kids.Add(b);
                else result.Add(b);
            }
            return result;
        }
    });

    // ---------- Links ----------

    /// Adds a clickable area that opens <paramref name="url"/> or goes to page <paramref name="targetPage"/> (0-based).
    public Task AddLinkAsync(int index, DRect area, string? url, int targetPage) => EditBytesAsync(bytes =>
    {
        var (l, b, r, t) = PageRectLocked(index, area);
        return Sharp(bytes, doc =>
        {
            var page = doc.Pages[index];
            var rect = new PdfRectangle(new PdfSharp.Drawing.XPoint(l, b), new PdfSharp.Drawing.XPoint(r, t));
            if (url != null) page.AddWebLink(rect, url);
            else page.AddDocumentLink(rect, Math.Clamp(targetPage, 0, doc.PageCount - 1) + 1);
        });
    });

    // ---------- Form fields ----------

    private static PdfDictionary AcroForm(SharpDoc doc)
    {
        var cat = doc.Internals.Catalog;
        var af = cat.Elements.GetDictionary("/AcroForm");
        if (af == null)
        {
            af = new PdfDictionary(doc);
            doc.Internals.AddObject(af);
            cat.Elements["/AcroForm"] = af.Reference;
        }
        if (af.Elements.GetArray("/Fields") == null) af.Elements["/Fields"] = new PdfArray(doc);
        // Fonts fields can name in their /DA, and a request that viewers draw fields themselves.
        var dr = af.Elements.GetDictionary("/DR");
        if (dr == null) { dr = new PdfDictionary(doc); af.Elements["/DR"] = dr; }
        var fonts = dr.Elements.GetDictionary("/Font");
        if (fonts == null) { fonts = new PdfDictionary(doc); dr.Elements["/Font"] = fonts; }
        if (fonts.Elements["/Helv"] == null) fonts.Elements["/Helv"] = StdFont(doc, "Helvetica").Reference;
        if (fonts.Elements["/ZaDb"] == null) fonts.Elements["/ZaDb"] = StdFont(doc, "ZapfDingbats").Reference;
        if (af.Elements["/DA"] == null) af.Elements.SetString("/DA", "/Helv 0 Tf 0 g");
        af.Elements.SetBoolean("/NeedAppearances", true);
        return af;
    }

    private static PdfDictionary StdFont(SharpDoc doc, string name)
    {
        var f = new PdfDictionary(doc);
        f.Elements.SetName("/Type", "/Font");
        f.Elements.SetName("/Subtype", "/Type1");
        f.Elements.SetName("/BaseFont", "/" + name);
        if (name == "Helvetica") f.Elements.SetName("/Encoding", "/WinAnsiEncoding");
        doc.Internals.AddObject(f);
        return f;
    }

    private static PdfArray Annots(SharpDoc doc, PdfPage page)
    {
        var a = page.Elements.GetArray("/Annots");
        if (a == null) { a = new PdfArray(doc); page.Elements["/Annots"] = a; }
        return a;
    }

    private static string F(double v) => v.ToString("0.###", CultureInfo.InvariantCulture);

    /// A form XObject used as a field's appearance.
    private static PdfDictionary Appearance(SharpDoc doc, double w, double h, string content, PdfDictionary? font = null)
    {
        var d = new PdfDictionary(doc);
        d.Elements.SetName("/Type", "/XObject");
        d.Elements.SetName("/Subtype", "/Form");
        d.Elements["/BBox"] = new PdfArray(doc, new PdfReal(0), new PdfReal(0), new PdfReal(w), new PdfReal(h));
        var res = new PdfDictionary(doc);
        if (font != null)
        {
            var fd = new PdfDictionary(doc);
            fd.Elements["/Helv"] = font.Reference;
            res.Elements["/Font"] = fd;
        }
        d.Elements["/Resources"] = res;
        d.CreateStream(Encoding.ASCII.GetBytes(content));
        doc.Internals.AddObject(d);
        return d;
    }

    private static string Box(double w, double h, bool fill = true) =>
        (fill ? $"q 1 1 1 rg 0 0 {F(w)} {F(h)} re f Q " : "") + $"q 0.55 0.6 0.7 RG 0.8 w 0.4 0.4 {F(w - 0.8)} {F(h - 0.8)} re S Q ";

    private static string Circle(double cx, double cy, double r)
    {
        double k = 0.5523 * r;
        return $"{F(cx + r)} {F(cy)} m {F(cx + r)} {F(cy + k)} {F(cx + k)} {F(cy + r)} {F(cx)} {F(cy + r)} c "
             + $"{F(cx - k)} {F(cy + r)} {F(cx - r)} {F(cy + k)} {F(cx - r)} {F(cy)} c "
             + $"{F(cx - r)} {F(cy - k)} {F(cx - k)} {F(cy - r)} {F(cx)} {F(cy - r)} c "
             + $"{F(cx + k)} {F(cy - r)} {F(cx + r)} {F(cy - k)} {F(cx + r)} {F(cy)} c ";
    }

    private static IEnumerable<PdfDictionary> AllFields(PdfArray? fields, int depth = 0)
    {
        if (fields == null || depth > 12) yield break;
        foreach (var item in fields.Elements)
        {
            var d = (item as PdfReference)?.Value as PdfDictionary ?? item as PdfDictionary;
            if (d == null) continue;
            yield return d;
            foreach (var k in AllFields(d.Elements.GetArray("/Kids"), depth + 1)) yield return k;
        }
    }

    private static string UniqueName(PdfDictionary af, string stem)
    {
        var used = AllFields(af.Elements.GetArray("/Fields")).Select(d => d.Elements.GetString("/T")).ToHashSet(StringComparer.OrdinalIgnoreCase);
        if (!used.Contains(stem)) return stem;
        for (int i = 2; ; i++) if (!used.Contains($"{stem} {i}")) return $"{stem} {i}";
    }

    /// Creates a fillable field. For radio buttons, <paramref name="name"/> is the group and <paramref name="value"/> this button's choice.
    /// Returns the field's final name.
    public Task<string> AddFieldAsync(int index, DRect area, NewField kind, string name, string value = "", string[]? options = null, string dateFormat = "dd/mm/yyyy") =>
        EditBytesAsync(bytes =>
        {
            var (l, b, r, t) = PageRectLocked(index, area);
            string finalName = name;
            var outBytes = Sharp(bytes, doc =>
            {
                var page = doc.Pages[index];
                var af = AcroForm(doc);
                var fields = af.Elements.GetArray("/Fields")!;
                double w = r - l, h = t - b;
                var widget = new PdfDictionary(doc);
                widget.Elements.SetName("/Type", "/Annot");
                widget.Elements.SetName("/Subtype", "/Widget");
                widget.Elements["/Rect"] = new PdfArray(doc, new PdfReal(l), new PdfReal(b), new PdfReal(r), new PdfReal(t));
                widget.Elements.SetInteger("/F", 4);
                doc.Internals.AddObject(widget);
                widget.Elements["/P"] = page.Reference;
                var mk = new PdfDictionary(doc);
                mk.Elements["/BC"] = new PdfArray(doc, new PdfReal(0.55), new PdfReal(0.6), new PdfReal(0.7));
                widget.Elements["/MK"] = mk;
                var bs = new PdfDictionary(doc);
                bs.Elements.SetInteger("/W", 1);
                bs.Elements.SetName("/S", "/S");
                widget.Elements["/BS"] = bs;
                var ap = new PdfDictionary(doc);
                widget.Elements["/AP"] = ap;
                var helv = af.Elements.GetDictionary("/DR")!.Elements.GetDictionary("/Font")!.Elements.GetDictionary("/Helv");

                switch (kind)
                {
                    case NewField.Text or NewField.Date:
                    {
                        finalName = UniqueName(af, name);
                        widget.Elements.SetName("/FT", "/Tx");
                        widget.Elements.SetString("/T", finalName);
                        widget.Elements.SetString("/DA", $"/Helv {F(h > 34 ? 11 : Math.Clamp(h * 0.6, 6, 12))} Tf 0 g");
                        if (h > 34 && kind == NewField.Text) widget.Elements.SetInteger("/Ff", 4096);   // multi-line
                        mk.Elements["/BG"] = new PdfArray(doc, new PdfReal(1), new PdfReal(1), new PdfReal(1));
                        ap.Elements["/N"] = Appearance(doc, w, h, Box(w, h)).Reference;
                        if (kind == NewField.Date)
                        {
                            widget.Elements.SetString("/TU", "Date (" + dateFormat + ")");
                            var aa = new PdfDictionary(doc);
                            aa.Elements["/F"] = Js(doc, $"AFDate_FormatEx(\"{dateFormat}\");");
                            aa.Elements["/K"] = Js(doc, $"AFDate_KeystrokeEx(\"{dateFormat}\");");
                            widget.Elements["/AA"] = aa;
                        }
                        fields.Elements.Add(widget.Reference!);
                        break;
                    }
                    case NewField.Check:
                    {
                        finalName = UniqueName(af, name);
                        widget.Elements.SetName("/FT", "/Btn");
                        widget.Elements.SetString("/T", finalName);
                        widget.Elements.SetName("/V", "/Off");
                        widget.Elements.SetName("/AS", "/Off");
                        widget.Elements.SetString("/DA", "/ZaDb 0 Tf 0 g");
                        mk.Elements.SetString("/CA", "4");
                        var n = new PdfDictionary(doc);
                        double s = Math.Min(w, h);
                        string tick = $"q 0.1 0.13 0.2 RG {F(Math.Max(1, s / 10))} w 1 J 1 j {F(w / 2 - s * 0.3)} {F(h / 2)} m {F(w / 2 - s * 0.08)} {F(h / 2 - s * 0.22)} l {F(w / 2 + s * 0.32)} {F(h / 2 + s * 0.26)} l S Q";
                        n.Elements["/Yes"] = Appearance(doc, w, h, Box(w, h) + tick).Reference;
                        n.Elements["/Off"] = Appearance(doc, w, h, Box(w, h)).Reference;
                        ap.Elements["/N"] = n;
                        fields.Elements.Add(widget.Reference!);
                        break;
                    }
                    case NewField.Radio:
                    {
                        string choice = value.Length > 0 ? value : "Choice";
                        string key = "/" + new string([.. choice.Where(char.IsLetterOrDigit)]);
                        if (key.Length == 1) key = "/Choice";
                        var parent = AllFields(fields).FirstOrDefault(d => d.Elements.GetString("/T") == name
                            && d.Elements.GetName("/FT") == "/Btn" && (d.Elements.GetInteger("/Ff") & 32768) != 0);
                        if (parent == null)
                        {
                            parent = new PdfDictionary(doc);
                            parent.Elements.SetName("/FT", "/Btn");
                            parent.Elements.SetInteger("/Ff", 49152);
                            parent.Elements.SetString("/T", UniqueName(af, name));
                            parent.Elements.SetName("/V", "/Off");
                            parent.Elements["/Kids"] = new PdfArray(doc);
                            doc.Internals.AddObject(parent);
                            fields.Elements.Add(parent.Reference!);
                        }
                        finalName = parent.Elements.GetString("/T");
                        // Each button in a group needs its own on-state name.
                        var kids = parent.Elements.GetArray("/Kids")!;
                        var taken = AllFields(kids).Select(k => k.Elements.GetDictionary("/AP")?.Elements.GetDictionary("/N")?.Elements.Keys.FirstOrDefault(x => x != "/Off")).ToHashSet();
                        string baseKey = key;
                        for (int i = 2; taken.Contains(key); i++) key = baseKey + i;
                        widget.Elements["/Parent"] = parent.Reference;
                        widget.Elements.SetName("/AS", "/Off");
                        widget.Elements.SetString("/DA", "/ZaDb 0 Tf 0 g");
                        mk.Elements.SetString("/CA", "l");
                        double rad = Math.Min(w, h) / 2 - 0.8;
                        string ring = $"q 1 1 1 rg {Circle(w / 2, h / 2, rad)}f Q q 0.55 0.6 0.7 RG 0.8 w {Circle(w / 2, h / 2, rad)}S Q ";
                        var n = new PdfDictionary(doc);
                        n.Elements[key] = Appearance(doc, w, h, ring + $"q 0.1 0.13 0.2 rg {Circle(w / 2, h / 2, rad * 0.5)}f Q").Reference;
                        n.Elements["/Off"] = Appearance(doc, w, h, ring).Reference;
                        ap.Elements["/N"] = n;
                        kids.Elements.Add(widget.Reference!);
                        break;
                    }
                    case NewField.Dropdown:
                    {
                        finalName = UniqueName(af, name);
                        widget.Elements.SetName("/FT", "/Ch");
                        widget.Elements.SetString("/T", finalName);
                        widget.Elements.SetInteger("/Ff", 131072);   // combo box
                        widget.Elements.SetString("/DA", $"/Helv {F(Math.Clamp(h * 0.6, 6, 12))} Tf 0 g");
                        var opt = new PdfArray(doc);
                        foreach (var o in options ?? []) opt.Elements.Add(new PdfString(o));
                        widget.Elements["/Opt"] = opt;
                        mk.Elements["/BG"] = new PdfArray(doc, new PdfReal(1), new PdfReal(1), new PdfReal(1));
                        string arrow = $"q 0.45 0.5 0.6 rg {F(w - h * 0.75)} {F(h * 0.6)} m {F(w - h * 0.25)} {F(h * 0.6)} l {F(w - h * 0.5)} {F(h * 0.35)} l f Q";
                        ap.Elements["/N"] = Appearance(doc, w, h, Box(w, h) + arrow).Reference;
                        fields.Elements.Add(widget.Reference!);
                        break;
                    }
                    case NewField.Signature:
                    {
                        finalName = UniqueName(af, name);
                        widget.Elements.SetName("/FT", "/Sig");
                        widget.Elements.SetString("/T", finalName);
                        double fs = Math.Clamp(h * 0.3, 6, 10);
                        string label = $"q 0.97 0.97 1 rg 0 0 {F(w)} {F(h)} re f Q q 0.55 0.6 0.7 RG 0.8 w [3 2] 0 d 0.4 0.4 {F(w - 0.8)} {F(h - 0.8)} re S Q "
                            + $"q 0.45 0.5 0.6 rg BT /Helv {F(fs)} Tf 4 {F(Math.Max(2, fs * 0.5))} Td (Sign here) Tj ET Q";
                        ap.Elements["/N"] = Appearance(doc, w, h, label, helv).Reference;
                        fields.Elements.Add(widget.Reference!);
                        break;
                    }
                }
                Annots(doc, page).Elements.Add(widget.Reference!);
            });
            return (outBytes, finalName);
        });

    private static PdfDictionary Js(SharpDoc doc, string script)
    {
        var a = new PdfDictionary(doc);
        a.Elements.SetName("/S", "/JavaScript");
        a.Elements.SetString("/JS", script);
        return a;
    }

    /// The widget dictionary at a page's annotation index (same order PDFium uses).
    private static PdfDictionary? WidgetAt(SharpDoc doc, int page, int annot)
    {
        var arr = doc.Pages[page].Elements.GetArray("/Annots");
        if (arr == null || annot < 0 || annot >= arr.Elements.Count) return null;
        var item = arr.Elements[annot];
        return (item as PdfReference)?.Value as PdfDictionary ?? item as PdfDictionary;
    }

    /// The dictionary holding a widget's field name: the widget itself, or its parent for grouped fields.
    private static PdfDictionary FieldOf(PdfDictionary widget) =>
        widget.Elements["/T"] != null ? widget : (widget.Elements.GetDictionary("/Parent") ?? widget);

    public Task MoveFieldAsync(int index, int annot, double ddx, double ddy) => EditBytesAsync(bytes =>
    {
        var (px, py) = PageVectorLocked(index, ddx, ddy);
        return Sharp(bytes, doc =>
        {
            var w = WidgetAt(doc, index, annot) ?? throw new InvalidOperationException("That field couldn't be found.");
            var r = w.Elements.GetArray("/Rect")!;
            double[] v = [.. Enumerable.Range(0, 4).Select(i => Num(r.Elements[i]))];
            w.Elements["/Rect"] = new PdfArray(doc, new PdfReal(v[0] + px), new PdfReal(v[1] + py), new PdfReal(v[2] + px), new PdfReal(v[3] + py));
        });
    });

    private static double Num(PdfItem i) => i switch
    {
        PdfReal r => r.Value, PdfInteger n => n.Value, PdfReference rf when rf.Value is PdfRealObject r2 => r2.Value,
        PdfReference rf when rf.Value is PdfIntegerObject n2 => n2.Value, _ => 0,
    };

    public Task RenameFieldAsync(int index, int annot, string name) => EditBytesAsync(bytes => Sharp(bytes, doc =>
    {
        var w = WidgetAt(doc, index, annot) ?? throw new InvalidOperationException("That field couldn't be found.");
        var f = FieldOf(w);
        var af = AcroForm(doc);
        string current = f.Elements.GetString("/T");
        if (!string.Equals(current, name, StringComparison.OrdinalIgnoreCase)) name = UniqueName(af, name);
        f.Elements.SetString("/T", name);
    }));

    public Task DeleteFieldAsync(int index, int annot) => EditBytesAsync(bytes => Sharp(bytes, doc =>
    {
        var page = doc.Pages[index];
        var arr = page.Elements.GetArray("/Annots");
        var w = WidgetAt(doc, index, annot) ?? throw new InvalidOperationException("That field couldn't be found.");
        arr!.Elements.RemoveAt(annot);
        static void Drop(PdfArray? list, PdfDictionary d)
        {
            if (list == null) return;
            for (int i = list.Elements.Count - 1; i >= 0; i--)
                if (ReferenceEquals((list.Elements[i] as PdfReference)?.Value, d) || ReferenceEquals(list.Elements[i], d)) list.Elements.RemoveAt(i);
        }
        var af = AcroForm(doc);
        var parent = w.Elements["/T"] == null ? w.Elements.GetDictionary("/Parent") : null;
        if (parent != null)
        {
            Drop(parent.Elements.GetArray("/Kids"), w);
            if (parent.Elements.GetArray("/Kids") is { Elements.Count: 0 }) Drop(af.Elements.GetArray("/Fields"), parent);
        }
        else Drop(af.Elements.GetArray("/Fields"), w);
    }));

    /// Field names and values for export: one row per field (radio groups once).
    public async Task<List<(string Name, string Value, int Page)>> FormDataAsync()
    {
        var rows = new List<(string Name, string Value, int Page)>();
        var seen = new HashSet<string>();
        for (int i = 0; i < PageCount; i++)
        {
            var s = await ScanAsync(i);
            if (s == null) continue;
            foreach (var f in s.Fields)
            {
                if (f.Type == Pdfium.FieldPush) continue;
                string key = f.Name.Length > 0 ? f.Name : $"Field on page {i + 1}";
                if (f.Type == Pdfium.FieldRadio)
                {
                    if (!seen.Add(key)) { if (f.Checked) rows[rows.FindIndex(r => r.Name == key)] = (key, f.Value, i); continue; }
                    rows.Add((key, f.Checked ? f.Value : "", i));
                    continue;
                }
                if (!seen.Add(key)) continue;
                string v = f.Type == Pdfium.FieldCheck ? (f.Checked ? "Yes" : "No") : f.Value;
                rows.Add((key, v, i));
            }
        }
        return rows;
    }
}

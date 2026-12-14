using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading.Tasks;

namespace ExoPdf.Pdf;

public enum Face { Sans, Serif, Mono, Script }

public sealed record TextStyle(Face Face, bool Bold, bool Italic, double Size, uint Rgba);

public enum ShapeKind { Rect, Ellipse, Line, Arrow }

/// Content editing: text, objects, images, shapes, redaction and OCR text, all through PDFium.
public sealed partial class PdfDoc
{
    private readonly Dictionary<string, IntPtr> _fonts = [];

    private void ReleaseFonts()
    {
        foreach (var f in _fonts.Values) Pdfium.FPDFFont_Close(f);
        _fonts.Clear();
    }

    // ---------- Fonts ----------

    private static readonly HashSet<char> Cp1252Extra = [.. "€‚ƒ„…†‡ˆ‰Š‹ŒŽ‘’“”•–—˜™š›œžŸ"];

    public static bool IsWinAnsi(string s) => s.All(c => c is >= ' ' and < (char)0x7F or >= (char)0xA0 and <= (char)0xFF || Cp1252Extra.Contains(c));

    private static string StdName(Face f, bool bold, bool italic) => f switch
    {
        Face.Serif => bold && italic ? "Times-BoldItalic" : bold ? "Times-Bold" : italic ? "Times-Italic" : "Times-Roman",
        Face.Mono => bold && italic ? "Courier-BoldOblique" : bold ? "Courier-Bold" : italic ? "Courier-Oblique" : "Courier",
        _ => bold && italic ? "Helvetica-BoldOblique" : bold ? "Helvetica-Bold" : italic ? "Helvetica-Oblique" : "Helvetica",
    };

    private static string TtfName(Face f, bool bold, bool italic) => f switch
    {
        Face.Serif => bold && italic ? "timesbi.ttf" : bold ? "timesbd.ttf" : italic ? "timesi.ttf" : "times.ttf",
        Face.Mono => bold && italic ? "courbi.ttf" : bold ? "courbd.ttf" : italic ? "couri.ttf" : "cour.ttf",
        Face.Script => bold ? "segoescb.ttf" : "segoesc.ttf",
        _ => bold && italic ? "arialbi.ttf" : bold ? "arialbd.ttf" : italic ? "ariali.ttf" : "arial.ttf",
    };

    private IntPtr TtfFont(IntPtr doc, string file)
    {
        if (_fonts.TryGetValue(file, out var f)) return f;
        string dir = Environment.GetFolderPath(Environment.SpecialFolder.Fonts);
        string path = System.IO.Path.Combine(dir, file);
        if (!File.Exists(path)) path = System.IO.Path.Combine(dir, "arial.ttf");
        var bytes = File.ReadAllBytes(path);
        f = Pdfium.FPDFText_LoadFont(doc, bytes, (uint)bytes.Length, 2, 1);
        if (f == IntPtr.Zero) throw new InvalidOperationException("Couldn't load the font " + file);
        _fonts[file] = f;
        return f;
    }

    /// A new text object. Plain Latin text uses the standard PDF fonts (nothing embedded); anything else embeds a Windows font.
    /// Font class for a character: 0 standard PDF font, 1 Arial-family, 2 symbols, 3 CJK and Hangul.
    private static int FontClass(char c, Face face)
    {
        if (face == Face.Script) return 1;
        if (c is >= ' ' and < (char)0x7F or >= (char)0xA0 and <= (char)0xFF || Cp1252Extra.Contains(c)) return 0;
        if (c is >= (char)0x2190 and <= (char)0x2BFF || char.IsSurrogate(c)) return 2;
        if (c is >= (char)0x2E80 and <= (char)0x9FFF or >= (char)0xAC00 and <= (char)0xD7AF or >= (char)0xF900 and <= (char)0xFAFF or >= (char)0xFF00 and <= (char)0xFFEF) return 3;
        return 1;
    }

    private IntPtr NewChunk(IntPtr doc, string text, int cls, Face face, bool bold, bool italic, double size)
    {
        IntPtr o = cls switch
        {
            0 => Pdfium.FPDFPageObj_NewTextObj(doc, StdName(face, bold, italic), (float)size),
            2 => Pdfium.FPDFPageObj_CreateTextObj(doc, TtfFont(doc, "seguisym.ttf"), (float)size),
            3 => Pdfium.FPDFPageObj_CreateTextObj(doc, TtfFont(doc, "malgun.ttf"), (float)size),
            _ => Pdfium.FPDFPageObj_CreateTextObj(doc, TtfFont(doc, TtfName(face, bold, italic)), (float)size),
        };
        if (o == IntPtr.Zero) throw new InvalidOperationException("Couldn't create text.");
        Pdfium.FPDFText_SetText(o, text);
        return o;
    }

    /// Advance width of a text chunk in text space (font size units at scale 1).
    private double Advance(IntPtr doc, string text, int cls, Face face, bool bold, bool italic, double size)
    {
        double Right(string t)
        {
            var o = NewChunk(doc, t, cls, face, bold, italic, size);
            var id = new Pdfium.FsMatrix { A = 1, D = 1 };
            Pdfium.FPDFPageObj_SetMatrix(o, ref id);
            Pdfium.FPDFPageObj_GetBounds(o, out _, out _, out float r, out _);
            Pdfium.FPDFPageObj_Destroy(o);
            return r;
        }
        return Right(text + "H") - Right("H");
    }

    /// One line of text as one or more objects: plain Latin in a standard font, other scripts in a Windows font
    /// that has the letters. Spaces always stay in the standard font so copy and search see real spaces.
    private List<IntPtr> NewTextLine(IntPtr doc, string text, Face face, bool bold, bool italic, double size, Pdfium.FsMatrix m)
    {
        var chunks = new List<(string Text, int Cls)>();
        foreach (char c in text)
        {
            int cls = FontClass(c, face);
            if (c == ' ' && chunks.Count > 0 && face != Face.Script) cls = chunks[^1].Cls == 0 ? 0 : 0;
            if (chunks.Count > 0 && chunks[^1].Cls == cls) chunks[^1] = (chunks[^1].Text + c, cls);
            else chunks.Add((c.ToString(), cls));
        }
        var objs = new List<IntPtr>();
        double x = 0;
        for (int i = 0; i < chunks.Count; i++)
        {
            var (t, cls) = chunks[i];
            var o = NewChunk(doc, t, cls, face, bold, italic, size);
            var mm = m;
            mm.E = (float)(m.E + m.A * x); mm.F = (float)(m.F + m.B * x);
            Pdfium.FPDFPageObj_SetMatrix(o, ref mm);
            objs.Add(o);
            if (i < chunks.Count - 1) x += Advance(doc, t, cls, face, bold, italic, size);
        }
        return objs;
    }

    private IntPtr NewText(IntPtr doc, string text, Face face, bool bold, bool italic, double size)
    {
        IntPtr o = face != Face.Script && IsWinAnsi(text)
            ? Pdfium.FPDFPageObj_NewTextObj(doc, StdName(face, bold, italic), (float)size)
            : Pdfium.FPDFPageObj_CreateTextObj(doc, TtfFont(doc, TtfName(face, bold, italic)), (float)size);
        if (o == IntPtr.Zero) throw new InvalidOperationException("Couldn't create text.");
        Pdfium.FPDFText_SetText(o, text);
        return o;
    }

    private static (Face Face, bool Bold, bool Italic) StyleOf(IntPtr font)
    {
        if (font == IntPtr.Zero) return (Face.Sans, false, false);
        int flags = Pdfium.FPDFFont_GetFlags(font);
        int weight = Pdfium.FPDFFont_GetWeight(font);
        nuint n = Pdfium.FPDFFont_GetFamilyName(font, null, 0);
        string name = "";
        if (n > 1)
        {
            var b = new byte[(int)n];
            Pdfium.FPDFFont_GetFamilyName(font, b, n);
            name = System.Text.Encoding.UTF8.GetString(b, 0, (int)n - 1);
        }
        string ln = name.ToLowerInvariant();
        bool bold = weight >= 600 || ln.Contains("bold") || ln.Contains("black") || ln.Contains("heavy") || ln.Contains("semibold");
        bool italic = (flags & 64) != 0 || ln.Contains("italic") || ln.Contains("oblique");
        Face face = (flags & 1) != 0 || ln.Contains("mono") || ln.Contains("courier") || ln.Contains("consol") ? Face.Mono
            : (flags & 2) != 0 || ln.Contains("times") || ln.Contains("serif") && !ln.Contains("sans") || ln.Contains("georgia") || ln.Contains("garamond") ? Face.Serif
            : Face.Sans;
        return (face, bold, italic);
    }

    // ---------- Page helpers ----------

    private static T OnPage<T>(IntPtr doc, int index, Func<IntPtr, PageGeo, T> work, bool generate = true)
    {
        var page = Pdfium.FPDF_LoadPage(doc, index);
        if (page == IntPtr.Zero) throw new InvalidOperationException($"Page {index + 1} couldn't be loaded.");
        try
        {
            var r = work(page, PageGeo.Of(page));
            if (generate) Regenerate(page);
            return r;
        }
        finally { Pdfium.FPDF_ClosePage(page); }
    }

    /// Rewrites the whole page content. PDFium otherwise rewrites only the streams it touched and can drop
    /// graphics-state resources that untouched streams still use, which breaks the page in other viewers.
    internal static void Regenerate(IntPtr page)
    {
        int n = Pdfium.FPDFPage_CountObjects(page);
        for (int i = 0; i < n; i++) Pdfium.FPDFPageObj_Transform(Pdfium.FPDFPage_GetObject(page, i), 1, 0, 0, 1, 0, 0);
        Pdfium.FPDFPage_GenerateContent(page);
    }

    private static void Rgba(uint c, out uint r, out uint g, out uint b, out uint a)
    {
        r = c >> 24; g = (c >> 16) & 0xFF; b = (c >> 8) & 0xFF; a = c & 0xFF;
    }

    private static void Fill(IntPtr o, uint c) { Rgba(c, out var r, out var g, out var b, out var a); Pdfium.FPDFPageObj_SetFillColor(o, r, g, b, a); }
    private static void Stroke(IntPtr o, uint c) { Rgba(c, out var r, out var g, out var b, out var a); Pdfium.FPDFPageObj_SetStrokeColor(o, r, g, b, a); }

    private static IntPtr[] Handles(IntPtr page, int[] idx) => [.. idx.Select(i => Pdfium.FPDFPage_GetObject(page, i)).Where(h => h != IntPtr.Zero)];

    private static void RemoveAll(IntPtr page, IEnumerable<IntPtr> objs)
    {
        foreach (var o in objs)
            if (Pdfium.FPDFPage_RemoveObject(page, o) != 0) Pdfium.FPDFPageObj_Destroy(o);
    }

    /// Inserts objects and returns their new indices.
    private static int[] Insert(IntPtr page, params IntPtr[] objs)
    {
        int n = Pdfium.FPDFPage_CountObjects(page);
        foreach (var o in objs) Pdfium.FPDFPage_InsertObject(page, o);
        return [.. Enumerable.Range(n, objs.Length)];
    }

    // ---------- Objects ----------

    public Task MoveAsync(int index, int[] objs, double ddx, double ddy) => EditAsync(doc => OnPage(doc, index, (page, g) =>
    {
        double px = g.IA * ddx + g.IC * ddy, py = g.IB * ddx + g.ID * ddy;
        foreach (var o in Handles(page, objs)) Pdfium.FPDFPageObj_Transform(o, 1, 0, 0, 1, px, py);
        return true;
    }));

    /// Scales objects about a device point (the corner that stays put).
    public Task ScaleAsync(int index, int[] objs, double k, double ax, double ay) => EditAsync(doc => OnPage(doc, index, (page, g) =>
    {
        var (x, y) = g.ToPage(ax, ay);
        foreach (var o in Handles(page, objs)) Pdfium.FPDFPageObj_Transform(o, k, 0, 0, k, x - k * x, y - k * y);
        return true;
    }));

    public Task DeleteAsync(int index, int[] objs) => EditAsync(doc => OnPage(doc, index, (page, _) =>
    {
        RemoveAll(page, Handles(page, objs));
        return true;
    }));

    public Task SetColorAsync(int index, int[] objs, uint rgba) => EditAsync(doc => OnPage(doc, index, (page, _) =>
    {
        foreach (var o in Handles(page, objs))
        {
            if (Pdfium.FPDFPageObj_GetType(o) == Pdfium.ObjText) Fill(o, rgba);
            else if (Pdfium.FPDFPageObj_GetType(o) == Pdfium.ObjPath) Stroke(o, rgba);
        }
        return true;
    }));

    /// Replaces the text of a run. Keeps the original font when it has every glyph needed;
    /// otherwise swaps in the closest Windows font at the same size and position.
    /// For invisible OCR text, covers the scanned words with <paramref name="paper"/> and shows the new text in <paramref name="ink"/>.
    public Task<int[]> SetTextAsync(int index, int[] objs, string text, TextStyle? style, uint paper = 0xFFFFFFFF, uint ink = 0x000000FF) =>
        EditAsync(doc => OnPage(doc, index, (page, g) =>
        {
            var hs = Handles(page, objs);
            if (hs.Length == 0) return Array.Empty<int>();
            var (inPlace, added, textObjs) = SetTextCore(doc, page, hs, text, style, paper, ink);
            if (inPlace) return new[] { objs[0] };
            var ids = Insert(page, [.. added, .. textObjs]);
            return ids.Skip(added.Count).ToArray();
        }));

    /// Replaces the words in many runs of one page at once, as one change (Search and replace).
    /// For OCR runs, <paramref name="items"/> carry the paper and ink colours to use.
    public Task<int> ReplaceRunsAsync(IReadOnlyDictionary<int, List<(int[] Objs, string Text, uint Paper, uint Ink)>> pages) => EditAsync(doc =>
    {
        int n = 0;
        foreach (var (index, items) in pages)
            OnPage(doc, index, (page, g) =>
            {
                // Resolve every run first: removing objects shifts the indices of the rest.
                var resolved = items.Select(it => (Hs: Handles(page, it.Objs), it.Text, it.Paper, it.Ink)).Where(x => x.Hs.Length > 0).ToList();
                var toInsert = new List<IntPtr>();
                foreach (var (hs, text, paper, ink) in resolved)
                {
                    var (inPlace, added, textObjs) = SetTextCore(doc, page, hs, text, null, paper, ink);
                    if (!inPlace) toInsert.AddRange([.. added, .. textObjs]);
                    n++;
                }
                if (toInsert.Count > 0) Insert(page, [.. toInsert]);
                return true;
            });
        return n;
    });

    /// The heart of a text change. Either rewrites the object in place (inPlace), or removes the run and returns
    /// the new objects for the caller to insert: cover rectangles first, then the text.
    private (bool InPlace, List<IntPtr> Added, List<IntPtr> TextObjs) SetTextCore(IntPtr doc, IntPtr page, IntPtr[] hs, string text, TextStyle? style, uint paper, uint ink)
    {
        {
            var first = hs[0];
            var font = Pdfium.FPDFTextObj_GetFont(first);
            Pdfium.FPDFTextObj_GetFontSize(first, out float fs);
            Pdfium.FPDFPageObj_GetMatrix(first, out var m);
            Pdfium.FPDFPageObj_GetFillColor(first, out uint cr, out uint cg, out uint cb, out uint ca);
            uint orig = (cr << 24) | (cg << 16) | (cb << 8) | ca;
            bool invisible = Pdfium.FPDFTextObj_GetTextRenderMode(first) == 3;
            double scale = Math.Sqrt(Math.Abs(m.A * m.D - m.B * m.C));
            if (scale <= 0) scale = 1;
            double curSize = fs * scale;
            uint color = style?.Rgba ?? (invisible ? ink : orig);
            var (face0, bold0, italic0) = StyleOf(font);
            bool restyle = style != null && (style.Face != face0 || style.Bold != bold0 || style.Italic != italic0);

            if (hs.Length == 1 && !invisible && !restyle && text.Length > 0 && FontHasGlyphs(page, font, text, Pdfium.FPDFFont_GetIsEmbedded(font) != 0))
            {
                Pdfium.FPDFText_SetText(first, text);
                Fill(first, color);
                if (style != null && Math.Abs(style.Size - curSize) > 0.05)
                {
                    double k = style.Size / curSize;
                    m.A = (float)(m.A * k); m.B = (float)(m.B * k); m.C = (float)(m.C * k); m.D = (float)(m.D * k);
                    Pdfium.FPDFPageObj_SetMatrix(first, ref m);
                }
                return (true, [], []);
            }

            var added = new List<IntPtr>();
            var textObjs = new List<IntPtr>();
            if (invisible)
            {
                // Cover the scanned words, then write the new text on top.
                double l = double.MaxValue, b = double.MaxValue, r = double.MinValue, t = double.MinValue;
                foreach (var h in hs)
                {
                    Pdfium.FPDFPageObj_GetBounds(h, out float hl, out float hb, out float hr, out float ht);
                    l = Math.Min(l, hl); b = Math.Min(b, hb); r = Math.Max(r, hr); t = Math.Max(t, ht);
                }
                // OCR text boxes are approximate: cover generously so no scanned ink peeks out.
                double padX = curSize * 0.45, padY = curSize * 0.4;
                var rect = Pdfium.FPDFPageObj_CreateNewRect((float)(l - padX), (float)(b - padY), (float)(r - l + 2 * padX), (float)(t - b + 2 * padY));
                Fill(rect, paper | 0xFF);
                Pdfium.FPDFPath_SetDrawMode(rect, 1, 0);
                added.Add(rect);
            }
            RemoveAll(page, hs);
            if (text.Length > 0)
            {
                var f = style?.Face ?? face0;
                double k = style != null ? style.Size / curSize : 1;
                if (invisible)
                {
                    // OCR words are stretched to fit the scan; new text should use normal letter widths.
                    double up = Math.Sqrt(m.C * m.C + m.D * m.D), along = Math.Sqrt(m.A * m.A + m.B * m.B);
                    if (along > 0) { m.A = (float)(m.A / along * up); m.B = (float)(m.B / along * up); }
                }
                var mm = m;
                mm.A = (float)(m.A * k); mm.B = (float)(m.B * k); mm.C = (float)(m.C * k); mm.D = (float)(m.D * k);
                foreach (var o in NewTextLine(doc, text, f, style?.Bold ?? bold0, style?.Italic ?? italic0, fs, mm))
                {
                    Fill(o, color);
                    textObjs.Add(o);
                }
            }
            return (false, added, textObjs);
        }
    }

    /// True when every character of <paramref name="text"/> already appears in this font on the page,
    /// so an embedded subset font can draw it.
    private static bool FontHasGlyphs(IntPtr page, IntPtr font, string text, bool embedded)
    {
        if (!embedded) return IsWinAnsi(text);
        var have = new HashSet<char>();
        var tp = Pdfium.FPDFText_LoadPage(page);
        if (tp == IntPtr.Zero) return false;
        try
        {
            int n = Pdfium.FPDFText_CountChars(tp);
            for (int i = 0; i < n; i++)
            {
                var o = Pdfium.FPDFText_GetTextObject(tp, i);
                if (o != IntPtr.Zero && Pdfium.FPDFTextObj_GetFont(o) == font) have.Add((char)Pdfium.FPDFText_GetUnicode(tp, i));
            }
        }
        finally { Pdfium.FPDFText_ClosePage(tp); }
        return text.All(c => c == ' ' || have.Contains(c));
    }

    /// Adds text with its top left at a device point. Each line becomes its own object. Returns the new object indices.
    public Task<int[]> AddTextAsync(int index, double dx, double dy, string text, TextStyle s) => EditAsync(doc => OnPage(doc, index, (page, g) =>
    {
        var lines = text.Replace("\r\n", "\n").Replace('\r', '\n').Split('\n');
        var objs = new List<IntPtr>();
        for (int i = 0; i < lines.Length; i++)
        {
            if (lines[i].Length == 0) continue;
            var m = g.Upright(1, 1, dx, dy + s.Size * (0.8 + 1.25 * i));
            foreach (var o in NewTextLine(doc, lines[i], s.Face, s.Bold, s.Italic, s.Size, m))
            {
                Fill(o, s.Rgba);
                objs.Add(o);
            }
        }
        return Insert(page, [.. objs]);
    }));

    /// Places a JPEG in a device rectangle. <paramref name="mask"/> (from <see cref="Imaging.DecodeAsync"/>) keeps a
    /// transparent picture transparent.
    public Task<int[]> AddImageAsync(int index, byte[] jpeg, DRect r, Imaging.Pixels? mask = null) => EditAsync(doc =>
    {
        var objs = OnPage(doc, index, (page, g) =>
        {
            var o = Pdfium.FPDFPageObj_NewImageObj(doc);
            if (!Pdfium.LoadJpeg(o, jpeg)) { Pdfium.FPDFPageObj_Destroy(o); throw new InvalidDataException("That image couldn't be read."); }
            var m = g.Upright(r.W, r.H, r.X, r.Bottom);
            Pdfium.FPDFPageObj_SetMatrix(o, ref m);
            return Insert(page, o);
        });
        AttachMaskLocked(jpeg, mask);
        return objs;
    });

    /// JPEG has no transparency, so a transparent picture goes in as a JPEG plus a soft mask (/SMask) holding its alpha.
    /// PDFium can't add one, so the image it just wrote is found by its bytes and given the mask with PDFsharp. Lock must be held.
    private void AttachMaskLocked(byte[] jpeg, Imaging.Pixels? px)
    {
        if (px?.Alpha == null) return;
        var masked = Sharp(Pdfium.Save(_doc), sd =>
        {
            PdfSharp.Pdf.PdfDictionary? mask = null;
            // Page images live in page resources, stamp images inside the stamp's appearance: look at every object.
            foreach (var obj in sd.Internals.GetAllObjects())
            {
                if (obj is not PdfSharp.Pdf.PdfDictionary img || img.Stream == null || img.Elements.GetName("/Subtype") != "/Image" || img.Elements["/SMask"] != null) continue;
                if (img.Stream.Value.Length != jpeg.Length || !img.Stream.Value.AsSpan().SequenceEqual(jpeg)) continue;
                if (mask == null)
                {
                    mask = new PdfSharp.Pdf.PdfDictionary(sd);
                    mask.Elements.SetName("/Type", "/XObject");
                    mask.Elements.SetName("/Subtype", "/Image");
                    mask.Elements.SetInteger("/Width", px.Width);
                    mask.Elements.SetInteger("/Height", px.Height);
                    mask.Elements.SetName("/ColorSpace", "/DeviceGray");
                    mask.Elements.SetInteger("/BitsPerComponent", 8);
                    mask.Elements.SetName("/Filter", "/FlateDecode");
                    mask.CreateStream(Imaging.Deflate(px.Alpha));
                    sd.Internals.AddObject(mask);
                }
                img.Elements["/SMask"] = mask.Reference;
            }
        });
        LoadLocked(masked);
    }

    /// Draws vector strokes (device points). Used for shapes and signatures.
    public Task<int[]> AddStrokesAsync(int index, IReadOnlyList<IReadOnlyList<(double X, double Y)>> strokes, uint rgba, double width) =>
        EditAsync(doc => OnPage(doc, index, (page, g) => Insert(page, StrokesPath(g, strokes, rgba, width))));

    private static IntPtr StrokesPath(PageGeo g, IReadOnlyList<IReadOnlyList<(double X, double Y)>> strokes, uint rgba, double width)
    {
        IntPtr path = IntPtr.Zero;
        foreach (var s in strokes)
        {
            if (s.Count == 0) continue;
            var p0 = g.ToPage(s[0].X, s[0].Y);
            if (path == IntPtr.Zero) path = Pdfium.FPDFPageObj_CreateNewPath((float)p0.X, (float)p0.Y);
            else Pdfium.FPDFPath_MoveTo(path, (float)p0.X, (float)p0.Y);
            if (s.Count == 1) Pdfium.FPDFPath_LineTo(path, (float)p0.X + 0.01f, (float)p0.Y);
            for (int i = 1; i < s.Count; i++)
            {
                var p = g.ToPage(s[i].X, s[i].Y);
                Pdfium.FPDFPath_LineTo(path, (float)p.X, (float)p.Y);
            }
        }
        if (path == IntPtr.Zero) throw new InvalidOperationException("Nothing to draw.");
        Stroke(path, rgba);
        Pdfium.FPDFPageObj_SetStrokeWidth(path, (float)width);
        Pdfium.FPDFPageObj_SetLineCap(path, 1);
        Pdfium.FPDFPageObj_SetLineJoin(path, 1);
        Pdfium.FPDFPath_SetDrawMode(path, 0, 1);
        return path;
    }

    public Task<int[]> AddShapeAsync(int index, ShapeKind kind, (double X, double Y) a, (double X, double Y) b, uint stroke, uint fill, double width) =>
        EditAsync(doc => OnPage(doc, index, (page, g) =>
        {
            IntPtr path;
            if (kind is ShapeKind.Line or ShapeKind.Arrow)
            {
                var strokes = new List<IReadOnlyList<(double, double)>> { new[] { a, b } };
                if (kind == ShapeKind.Arrow)
                {
                    double ang = Math.Atan2(b.Y - a.Y, b.X - a.X), len = Math.Max(8, width * 4);
                    strokes.Add(new[]
                    {
                        (b.X - len * Math.Cos(ang - 0.45), b.Y - len * Math.Sin(ang - 0.45)), b,
                        (b.X - len * Math.Cos(ang + 0.45), b.Y - len * Math.Sin(ang + 0.45)),
                    });
                }
                return Insert(page, StrokesPath(g, strokes, stroke, width));
            }
            var r = DRect.FromPoints(a.X, a.Y, b.X, b.Y);
            if (kind == ShapeKind.Rect)
            {
                var (l, bb, rr, t) = g.PageRect(r);
                path = Pdfium.FPDFPageObj_CreateNewRect((float)l, (float)bb, (float)(rr - l), (float)(t - bb));
            }
            else
            {
                double cx = r.X + r.W / 2, cy = r.Y + r.H / 2, rx = r.W / 2, ry = r.H / 2, k = 0.5523;
                (double, double) P(double x, double y) => g.ToPage(x, y);
                var s0 = P(cx + rx, cy);
                path = Pdfium.FPDFPageObj_CreateNewPath((float)s0.Item1, (float)s0.Item2);
                void Bez((double, double) c1, (double, double) c2, (double, double) e) =>
                    Pdfium.FPDFPath_BezierTo(path, (float)c1.Item1, (float)c1.Item2, (float)c2.Item1, (float)c2.Item2, (float)e.Item1, (float)e.Item2);
                Bez(P(cx + rx, cy + k * ry), P(cx + k * rx, cy + ry), P(cx, cy + ry));
                Bez(P(cx - k * rx, cy + ry), P(cx - rx, cy + k * ry), P(cx - rx, cy));
                Bez(P(cx - rx, cy - k * ry), P(cx - k * rx, cy - ry), P(cx, cy - ry));
                Bez(P(cx + k * rx, cy - ry), P(cx + rx, cy - k * ry), P(cx + rx, cy));
                Pdfium.FPDFPath_Close(path);
            }
            Stroke(path, stroke);
            Pdfium.FPDFPageObj_SetStrokeWidth(path, (float)width);
            bool filled = (fill & 0xFF) != 0;
            if (filled) Fill(path, fill);
            Pdfium.FPDFPath_SetDrawMode(path, filled ? 1 : 0, (stroke & 0xFF) != 0 ? 1 : 0);
            return Insert(page, path);
        }));

    // ---------- Redaction ----------

    /// Removes everything under the boxes for good (text, image pixels, drawings, annotations), then blacks the boxes out.
    public Task<int> RedactAsync(int index, IReadOnlyList<DRect> boxes) => EditAsync(doc => OnPage(doc, index, (page, g) =>
    {
        int removed = 0;
        bool Hit(DRect r) => boxes.Any(b => b.Intersects(r));
        bool Inside(DRect r) => boxes.Any(b => b.X <= r.X + 0.5 && b.Y <= r.Y + 0.5 && b.Right >= r.Right - 0.5 && b.Bottom >= r.Bottom - 0.5);

        // Text: work out which characters fall under a box, per text object.
        var tp = Pdfium.FPDFText_LoadPage(page);
        var perObj = new Dictionary<IntPtr, List<(char C, bool Gone, double Ox, double Oy)>>();
        if (tp != IntPtr.Zero)
        {
            try
            {
                int n = Pdfium.FPDFText_CountChars(tp);
                for (int i = 0; i < n; i++)
                {
                    if (Pdfium.FPDFText_IsGenerated(tp, i) == 1) continue;
                    var o = Pdfium.FPDFText_GetTextObject(tp, i);
                    if (o == IntPtr.Zero) continue;
                    bool gone = false;
                    if (Pdfium.FPDFText_GetLooseCharBox(tp, i, out var r) != 0)
                    {
                        var d = g.DevRect(r.Left, r.Bottom, r.Right, r.Top);
                        var cx = d.X + d.W / 2; var cy = d.Y + d.H / 2;
                        gone = boxes.Any(b => b.Contains(cx, cy)) || boxes.Any(b => b.Intersects(d) && Overlap(b, d) > 0.3);
                    }
                    Pdfium.FPDFText_GetCharOrigin(tp, i, out double ox, out double oy);
                    if (!perObj.TryGetValue(o, out var list)) perObj[o] = list = [];
                    list.Add(((char)Pdfium.FPDFText_GetUnicode(tp, i), gone, ox, oy));
                }
            }
            finally { Pdfium.FPDFText_ClosePage(tp); }
        }
        var toRemove = new List<IntPtr>();
        var toAdd = new List<IntPtr>();
        foreach (var (o, chars) in perObj)
        {
            if (!chars.Any(c => c.Gone)) continue;
            removed += chars.Count(c => c.Gone);
            toRemove.Add(o);
            var font = Pdfium.FPDFTextObj_GetFont(o);
            Pdfium.FPDFTextObj_GetFontSize(o, out float fs);
            Pdfium.FPDFPageObj_GetMatrix(o, out var m);
            Pdfium.FPDFPageObj_GetFillColor(o, out uint cr, out uint cg, out uint cb, out uint ca);
            int mode = Pdfium.FPDFTextObj_GetTextRenderMode(o);
            // Re-create each surviving stretch of characters in the same font, at its original origin.
            int k = 0;
            while (k < chars.Count)
            {
                if (chars[k].Gone) { k++; continue; }
                int start = k;
                while (k < chars.Count && !chars[k].Gone) k++;
                string seg = new([.. chars.Skip(start).Take(k - start).Select(c => c.C)]);
                if (seg.Trim().Length == 0) continue;
                var no = Pdfium.FPDFPageObj_CreateTextObj(doc, font, fs);
                if (no == IntPtr.Zero) continue;
                Pdfium.FPDFText_SetText(no, seg);
                var mm = m;
                mm.E = (float)chars[start].Ox; mm.F = (float)chars[start].Oy;
                Pdfium.FPDFPageObj_SetMatrix(no, ref mm);
                Pdfium.FPDFPageObj_SetFillColor(no, cr, cg, cb, ca);
                Pdfium.FPDFTextObj_SetTextRenderMode(no, mode);
                toAdd.Add(no);
            }
        }

        // Images, drawings and other objects.
        int count = Pdfium.FPDFPage_CountObjects(page);
        for (int i = 0; i < count; i++)
        {
            var o = Pdfium.FPDFPage_GetObject(page, i);
            if (toRemove.Contains(o)) continue;
            int type = Pdfium.FPDFPageObj_GetType(o);
            Pdfium.FPDFPageObj_GetBounds(o, out float l, out float b, out float r, out float t);
            var d = g.DevRect(l, b, r, t);
            if (!Hit(d)) continue;
            if (type == Pdfium.ObjText) continue;
            if (Inside(d)) { toRemove.Add(o); removed++; continue; }
            if (type == Pdfium.ObjImage && BlackOutImage(o, g, boxes)) removed++;
            else if (type == Pdfium.ObjPath && d.W * d.H < boxes.Sum(x => x.W * x.H) * 4) { toRemove.Add(o); removed++; }
        }
        RemoveAll(page, toRemove);

        // Annotations under the boxes go too.
        for (int i = Pdfium.FPDFPage_GetAnnotCount(page) - 1; i >= 0; i--)
        {
            var a = Pdfium.FPDFPage_GetAnnot(page, i);
            if (a == IntPtr.Zero) continue;
            Pdfium.FPDFAnnot_GetRect(a, out var ar);
            Pdfium.FPDFPage_CloseAnnot(a);
            if (Hit(g.DevRect(ar.Left, ar.Bottom, ar.Right, ar.Top))) { Pdfium.FPDFPage_RemoveAnnot(page, i); removed++; }
        }

        foreach (var box in boxes)
        {
            var (bl, bb, br, bt) = g.PageRect(box);
            var rect = Pdfium.FPDFPageObj_CreateNewRect((float)bl, (float)bb, (float)(br - bl), (float)(bt - bb));
            Pdfium.FPDFPageObj_SetFillColor(rect, 0, 0, 0, 255);
            Pdfium.FPDFPath_SetDrawMode(rect, 1, 0);
            toAdd.Add(rect);
        }
        Insert(page, [.. toAdd]);
        return removed;
    }));

    private static double Overlap(DRect a, DRect b)
    {
        double w = Math.Min(a.Right, b.Right) - Math.Max(a.X, b.X), h = Math.Min(a.Bottom, b.Bottom) - Math.Max(a.Y, b.Y);
        if (w <= 0 || h <= 0 || b.W * b.H <= 0) return 0;
        return w * h / (b.W * b.H);
    }

    /// Paints the image's own pixels black under the boxes, so the hidden part is gone from the file.
    private static bool BlackOutImage(IntPtr o, PageGeo g, IReadOnlyList<DRect> boxes)
    {
        var src = Pdfium.FPDFImageObj_GetBitmap(o);
        if (src == IntPtr.Zero) return false;
        try
        {
            int w = Pdfium.FPDFBitmap_GetWidth(src), h = Pdfium.FPDFBitmap_GetHeight(src);
            int stride = Pdfium.FPDFBitmap_GetStride(src), fmt = Pdfium.FPDFBitmap_GetFormat(src);
            int bpp = fmt switch { 1 => 1, 2 => 3, 3 => 4, 4 => 4, _ => 0 };
            if (bpp == 0 || w <= 0 || h <= 0) return false;
            var srcBuf = Pdfium.FPDFBitmap_GetBuffer(src);
            var row = new byte[stride];
            var outBuf = new byte[w * h * 4];
            for (int y = 0; y < h; y++)
            {
                System.Runtime.InteropServices.Marshal.Copy(srcBuf + y * stride, row, 0, stride);
                for (int x = 0; x < w; x++)
                {
                    int di = (y * w + x) * 4;
                    if (bpp == 1) { outBuf[di] = outBuf[di + 1] = outBuf[di + 2] = row[x]; }
                    else { outBuf[di] = row[x * bpp]; outBuf[di + 1] = row[x * bpp + 1]; outBuf[di + 2] = row[x * bpp + 2]; }
                    outBuf[di + 3] = 255;
                }
            }
            Pdfium.FPDFPageObj_GetMatrix(o, out var m);
            bool any = false;
            for (int y = 0; y < h; y++)
            {
                double v = 1 - (y + 0.5) / h;
                for (int x = 0; x < w; x++)
                {
                    double u = (x + 0.5) / w;
                    var (dx, dy) = g.ToDev(m.A * u + m.C * v + m.E, m.B * u + m.D * v + m.F);
                    foreach (var b in boxes)
                        if (b.Contains(dx, dy))
                        {
                            int di = (y * w + x) * 4;
                            outBuf[di] = outBuf[di + 1] = outBuf[di + 2] = 0;
                            any = true;
                            break;
                        }
                }
            }
            if (!any) return false;
            var bmp = Pdfium.FPDFBitmap_Create(w, h, 0);
            try
            {
                var dst = Pdfium.FPDFBitmap_GetBuffer(bmp);
                int ds = Pdfium.FPDFBitmap_GetStride(bmp);
                for (int y = 0; y < h; y++) System.Runtime.InteropServices.Marshal.Copy(outBuf, y * w * 4, dst + y * ds, w * 4);
                return Pdfium.FPDFImageObj_SetBitmap(null, 0, o, bmp) != 0;
            }
            finally { Pdfium.FPDFBitmap_Destroy(bmp); }
        }
        finally { Pdfium.FPDFBitmap_Destroy(src); }
    }

    // ---------- OCR text layer ----------

    public sealed record OcrWord(string Text, DRect Box, double LineHeight);

    /// Drops words the page already carries as text (real text or an earlier OCR pass), so nothing is read twice.
    public Task<List<OcrWord>> NewWordsAsync(int index, IReadOnlyList<OcrWord> words) => ReadAsync(doc => OnPage(doc, index, (page, g) =>
    {
        // Text the page already carries (real or an earlier OCR pass) is not recognised twice.
        var have = new List<DRect>();
        var tp = Pdfium.FPDFText_LoadPage(page);
        if (tp != IntPtr.Zero)
        {
            int n = Pdfium.FPDFText_CountChars(tp);
            for (int i = 0; i < n; i++)
            {
                if (Pdfium.FPDFText_GetCharBox(tp, i, out double cl, out double cr, out double cb, out double ct) == 0) continue;
                if (cr - cl <= 0 || ct - cb <= 0) continue;
                have.Add(g.DevRect(cl, cb, cr, ct));
            }
            Pdfium.FPDFText_ClosePage(tp);
        }
        bool Known(DRect b)
        {
            var mid = new DRect(b.X + b.W * 0.25, b.Y + b.H * 0.3, b.W * 0.5, b.H * 0.4);
            return have.Any(c => c.Intersects(mid) && mid.Contains(c.X + c.W / 2, c.Y + c.H / 2));
        }
        return words.Where(w => !Known(w.Box)).ToList();
    }, generate: false));

    /// Adds recognised words as invisible text placed over the scan, so the page becomes searchable,
    /// selectable and editable.
    public Task AddOcrTextAsync(int index, IReadOnlyList<OcrWord> words) => EditAsync(doc => OnPage(doc, index, (page, g) =>
    {
        var objs = new List<IntPtr>();
        foreach (var w in words)
        {
            if (string.IsNullOrWhiteSpace(w.Text) || w.Box.W <= 0) continue;
            double size = Math.Max(2, w.LineHeight * 0.82);
            var o = NewText(doc, w.Text, Face.Sans, false, false, size);
            var id = new Pdfium.FsMatrix { A = 1, D = 1 };
            Pdfium.FPDFPageObj_SetMatrix(o, ref id);
            Pdfium.FPDFPageObj_GetBounds(o, out float l, out _, out float r, out _);
            double natural = Math.Max(0.1, r - l);
            double sx = w.Box.W / natural;
            var m = g.Upright(sx, 1, w.Box.X, w.Box.Bottom - w.LineHeight * 0.18);
            Pdfium.FPDFPageObj_SetMatrix(o, ref m);
            Pdfium.FPDFTextObj_SetTextRenderMode(o, 3);
            Pdfium.FPDFPageObj_SetFillColor(o, 0, 0, 0, 255);
            objs.Add(o);
        }
        Insert(page, [.. objs]);
        return true;
    }));

    /// Background and ink colours of a device rectangle, read from the rendered page (for covering scanned words).
    public Task<(uint Paper, uint Ink)> SampleColorsAsync(int index, DRect r) => Task.Run(() =>
    {
        lock (Pdfium.Gate)
        {
            if (_disposed || index >= PageCount) return (0xFFFFFFFFu, 0x000000FFu);
            var (pw, ph) = Sizes[index];
            const double s = 3;
            int fw = (int)(pw * s), fh = (int)(ph * s);
            int rx = Math.Clamp((int)(r.X * s), 0, fw - 1), ry = Math.Clamp((int)(r.Y * s), 0, fh - 1);
            int rw = Math.Clamp((int)(r.W * s), 1, fw - rx), rh = Math.Clamp((int)(r.H * s), 1, fh - ry);
            var img = RenderLocked(index, fw, fh, rx, ry, rw, rh);
            if (img == null) return (0xFFFFFFFFu, 0x000000FFu);
            return Colors(img);
        }
    });

    private static (uint Paper, uint Ink) Colors(PageImage img)
    {
        var counts = new Dictionary<int, int>();
        var px = img.Pixels;
        int W = img.Width, H = img.Height;
        void Count(int x, int y)
        {
            int i = (y * W + x) * 4;
            int q = (px[i + 2] & 0xF0) << 16 | (px[i + 1] & 0xF0) << 8 | (px[i] & 0xF0);
            counts[q] = counts.GetValueOrDefault(q) + 1;
        }
        for (int x = 0; x < W; x++) { Count(x, 0); Count(x, H - 1); }
        for (int y = 0; y < H; y++) { Count(0, y); Count(W - 1, y); }
        int bg = counts.OrderByDescending(kv => kv.Value).First().Key;
        // Average the real colour of the border pixels in the winning bucket.
        long sr = 0, sg = 0, sb = 0, n = 0;
        int br0 = (bg >> 16) & 0xF0, bg0 = (bg >> 8) & 0xF0, bb0 = bg & 0xF0;
        for (int y = 0; y < H; y++)
            for (int x = 0; x < W; x++)
            {
                if (x != 0 && y != 0 && x != W - 1 && y != H - 1) continue;
                int i = (y * W + x) * 4;
                if ((px[i + 2] & 0xF0) == br0 && (px[i + 1] & 0xF0) == bg0 && (px[i] & 0xF0) == bb0) { sr += px[i + 2]; sg += px[i + 1]; sb += px[i]; n++; }
            }
        uint paper = n > 0 ? (uint)((sr / n) << 24 | (sg / n) << 16 | (sb / n) << 8 | 0xFF) : 0xFFFFFFFF;
        // Ink: the pixels furthest from the paper colour.
        double pr = (paper >> 24) & 0xFF, pg = (paper >> 16) & 0xFF, pb = (paper >> 8) & 0xFF;
        var dist = new List<(double D, int I)>(W * H);
        for (int i = 0; i < W * H * 4; i += 4)
        {
            double d = Math.Abs(px[i + 2] - pr) + Math.Abs(px[i + 1] - pg) + Math.Abs(px[i] - pb);
            dist.Add((d, i));
        }
        var top = dist.OrderByDescending(d => d.D).Take(Math.Max(1, dist.Count / 12)).ToList();
        if (top[0].D < 60) return (paper, 0x000000FF);
        long ir = 0, ig = 0, ib = 0;
        foreach (var (_, i) in top) { ir += px[i + 2]; ig += px[i + 1]; ib += px[i]; }
        uint ink = (uint)((ir / top.Count) << 24 | (ig / top.Count) << 16 | (ib / top.Count) << 8 | 0xFF);
        return (paper, ink);
    }
}

using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Threading.Tasks;

namespace ExoPdf.Pdf;

public sealed record PdfSource(string Path, string? Password = null);

/// File-to-file tools: merge, split, compress, protect, unlock, clean, repair, images to PDF, blank pages.
public static class PdfTools
{
    public static Task<byte[]> MergeAsync(IReadOnlyList<PdfSource> files) => Task.Run(() =>
    {
        Pdfium.EnsureInit();
        var datas = files.Select(f => File.ReadAllBytes(f.Path)).ToList();
        lock (Pdfium.Gate)
        {
            var dest = Pdfium.FPDF_CreateNewDocument();
            try
            {
                for (int i = 0; i < files.Count; i++)
                {
                    PdfDoc.WithSource(datas[i], files[i].Password, src =>
                    {
                        int at = Pdfium.FPDF_GetPageCount(dest);
                        if (Pdfium.FPDF_ImportPagesByIndex(dest, src, null, 0, at) == 0)
                            throw new InvalidDataException($"{System.IO.Path.GetFileName(files[i].Path)} couldn't be added.");
                    });
                }
                return Pdfium.Save(dest);
            }
            finally { Pdfium.FPDF_CloseDocument(dest); }
        }
    });

    /// Parses "1-3, 5, 8-" into zero-based page lists, one list per comma group.
    public static List<int[]> ParseRanges(string text, int pageCount)
    {
        var groups = new List<int[]>();
        foreach (var part in text.Split([',', ';'], StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries))
        {
            var bits = part.Split(['-', '–'], StringSplitOptions.TrimEntries);
            if (bits.Length == 1 && int.TryParse(bits[0], out int one) && one >= 1 && one <= pageCount) { groups.Add([one - 1]); continue; }
            if (bits.Length == 2)
            {
                int a = bits[0].Length == 0 ? 1 : int.TryParse(bits[0], out var x) ? x : -1;
                int b = bits[1].Length == 0 ? pageCount : int.TryParse(bits[1], out var y) ? y : -1;
                if (a >= 1 && b >= a && b <= pageCount) { groups.Add([.. Enumerable.Range(a - 1, b - a + 1)]); continue; }
            }
            throw new FormatException($"\"{part}\" isn't a page range in this {pageCount}-page file. Use numbers like 1-3, 5, 8-{pageCount}.");
        }
        if (groups.Count == 0) throw new FormatException("Type at least one page or range, such as 1-3.");
        return groups;
    }

    /// Re-encodes large photos as JPEG at the given quality and size. Returns how many images changed.
    public static async Task<int> CompressImagesAsync(PdfDoc doc, double quality, int maxSide)
    {
        var found = await doc.ReadAsync(d =>
        {
            var list = new List<(int Page, int Obj, Imaging.Pixels Px, long Raw)>();
            for (int p = 0; p < Pdfium.FPDF_GetPageCount(d); p++)
            {
                var page = Pdfium.FPDF_LoadPage(d, p);
                if (page == IntPtr.Zero) continue;
                try
                {
                    int n = Pdfium.FPDFPage_CountObjects(page);
                    for (int i = 0; i < n; i++)
                    {
                        var o = Pdfium.FPDFPage_GetObject(page, i);
                        if (Pdfium.FPDFPageObj_GetType(o) != Pdfium.ObjImage) continue;
                        if (Pdfium.FPDFImageObj_GetImagePixelSize(o, out uint w, out uint h) == 0 || (long)w * h < 120_000) continue;
                        long raw = (long)Pdfium.FPDFImageObj_GetImageDataRaw(o, null, 0);
                        if (HasFilter(o, "CCITTFaxDecode") || HasFilter(o, "JBIG2Decode") || HasFilter(o, "JPXDecode") && raw < w * h / 4) continue;
                        if (HasTransparency(d, page, o)) continue;
                        var px = Raw(o);
                        if (px != null) list.Add((p, i, px, raw));
                    }
                }
                finally { Pdfium.FPDF_ClosePage(page); }
            }
            return list;
        });
        var jpegs = new List<(int Page, int Obj, byte[] Jpeg)>();
        foreach (var f in found)
        {
            var j = await Imaging.JpegAsync(f.Px, quality, maxSide);
            if (j.Length < f.Raw * 0.85) jpegs.Add((f.Page, f.Obj, j));
        }
        if (jpegs.Count == 0) return 0;
        await doc.EditAsync(d =>
        {
            foreach (var grp in jpegs.GroupBy(j => j.Page))
            {
                var page = Pdfium.FPDF_LoadPage(d, grp.Key);
                if (page == IntPtr.Zero) continue;
                try
                {
                    foreach (var j in grp) Pdfium.LoadJpeg(Pdfium.FPDFPage_GetObject(page, j.Obj), j.Jpeg);
                    PdfDoc.Regenerate(page);
                }
                finally { Pdfium.FPDF_ClosePage(page); }
            }
        });
        return jpegs.Count;
    }

    private static bool HasFilter(IntPtr o, string name)
    {
        int n = Pdfium.FPDFImageObj_GetImageFilterCount(o);
        for (int i = 0; i < n; i++)
        {
            uint len = Pdfium.FPDFImageObj_GetImageFilter(o, i, null, 0);
            if (len == 0) continue;
            var b = new byte[len];
            Pdfium.FPDFImageObj_GetImageFilter(o, i, b, len);
            if (System.Text.Encoding.ASCII.GetString(b, 0, (int)len - 1) == name) return true;
        }
        return false;
    }

    private static bool HasTransparency(IntPtr doc, IntPtr page, IntPtr o)
    {
        var bmp = Pdfium.FPDFImageObj_GetRenderedBitmap(doc, page, o);
        if (bmp == IntPtr.Zero) return true;
        try
        {
            if (Pdfium.FPDFBitmap_GetFormat(bmp) != 4) return false;
            int w = Pdfium.FPDFBitmap_GetWidth(bmp), h = Pdfium.FPDFBitmap_GetHeight(bmp), s = Pdfium.FPDFBitmap_GetStride(bmp);
            var row = new byte[s];
            var buf = Pdfium.FPDFBitmap_GetBuffer(bmp);
            for (int y = 0; y < h; y++)
            {
                Marshal.Copy(buf + y * s, row, 0, s);
                for (int x = 0; x < w; x++) if (row[x * 4 + 3] < 250) return true;
            }
            return false;
        }
        finally { Pdfium.FPDFBitmap_Destroy(bmp); }
    }

    private static Imaging.Pixels? Raw(IntPtr o)
    {
        var bmp = Pdfium.FPDFImageObj_GetBitmap(o);
        if (bmp == IntPtr.Zero) return null;
        try
        {
            int w = Pdfium.FPDFBitmap_GetWidth(bmp), h = Pdfium.FPDFBitmap_GetHeight(bmp), s = Pdfium.FPDFBitmap_GetStride(bmp);
            int bpp = Pdfium.FPDFBitmap_GetFormat(bmp) switch { 1 => 1, 2 => 3, 3 => 4, 4 => 4, _ => 0 };
            if (bpp == 0) return null;
            var row = new byte[s];
            var px = new byte[w * h * 4];
            var buf = Pdfium.FPDFBitmap_GetBuffer(bmp);
            for (int y = 0; y < h; y++)
            {
                Marshal.Copy(buf + y * s, row, 0, s);
                for (int x = 0; x < w; x++)
                {
                    int d = (y * w + x) * 4;
                    if (bpp == 1) px[d] = px[d + 1] = px[d + 2] = row[x];
                    else { px[d] = row[x * bpp]; px[d + 1] = row[x * bpp + 1]; px[d + 2] = row[x * bpp + 2]; }
                    px[d + 3] = 255;
                }
            }
            return new Imaging.Pixels(w, h, px);
        }
        finally { Pdfium.FPDFBitmap_Destroy(bmp); }
    }

    /// Adds an open password (AES-256). Anyone opening the file needs it.
    public static byte[] Protect(byte[] pdf, string password) => Protect(pdf, password, password, Permissions.All);

    /// What people may do with a protected file without the owner password.
    public sealed record Permissions(bool Print, bool Copy, bool Edit, bool Comment, bool FillForms, bool Assemble)
    {
        public static readonly Permissions All = new(true, true, true, true, true, true);
        public bool Any => !(Print && Copy && Edit && Comment && FillForms && Assemble);
    }

    /// AES-256 protection. An empty <paramref name="openPassword"/> means the file opens freely but keeps the restrictions.
    public static byte[] Protect(byte[] pdf, string? openPassword, string ownerPassword, Permissions p)
    {
        using var input = new MemoryStream(pdf);
        using var doc = PdfSharp.Pdf.IO.PdfReader.Open(input, PdfSharp.Pdf.IO.PdfDocumentOpenMode.Modify);
        var s = doc.SecuritySettings;
        s.UserPassword = openPassword ?? "";
        s.OwnerPassword = ownerPassword;
        s.PermitPrint = p.Print;
        s.PermitFullQualityPrint = p.Print;
        s.PermitExtractContent = p.Copy;
        s.PermitModifyDocument = p.Edit;
        s.PermitAnnotations = p.Comment;
        s.PermitFormsFill = p.FillForms || p.Comment;
        s.PermitAssembleDocument = p.Assemble;
        doc.SecurityHandler.SetEncryptionToV5();
        using var output = new MemoryStream();
        doc.Save(output, false);
        return output.ToArray();
    }

    /// True when <paramref name="password"/> is the owner password (the one that may change restrictions).
    public static bool IsOwnerPassword(byte[] pdf, string password)
    {
        try
        {
            using var input = new MemoryStream(pdf);
            using var doc = PdfSharp.Pdf.IO.PdfReader.Open(input, password, PdfSharp.Pdf.IO.PdfDocumentOpenMode.Modify);
            return true;
        }
        catch { return false; }
    }

    /// Removes title, author, producer, dates and XMP metadata.
    public static byte[] StripMetadata(byte[] pdf)
    {
        using var input = new MemoryStream(pdf);
        using var doc = PdfSharp.Pdf.IO.PdfReader.Open(input, PdfSharp.Pdf.IO.PdfDocumentOpenMode.Modify);
        doc.Info.Elements.Clear();
        doc.Internals.Catalog.Elements.Remove("/Metadata");
        using var output = new MemoryStream();
        doc.Save(output, false);
        return output.ToArray();
    }

    /// One page per image, sized to the image's shape at A4 width.
    public static async Task<byte[]> ImagesToPdfAsync(IReadOnlyList<string> paths)
    {
        Pdfium.EnsureInit();
        var pages = new List<(byte[] Jpeg, int W, int H)>();
        foreach (var p in paths)
        {
            try
            {
                var px = await Imaging.DecodeAsync(await File.ReadAllBytesAsync(p), 3000);
                pages.Add((await Imaging.JpegAsync(px, 0.9), px.Width, px.Height));
            }
            catch (Exception) { /* unreadable images are skipped and reported by count */ }
        }
        if (pages.Count == 0) throw new InvalidDataException("None of those images could be read.");
        return await Task.Run(() =>
        {
            lock (Pdfium.Gate)
            {
                var doc = Pdfium.FPDF_CreateNewDocument();
                try
                {
                    for (int i = 0; i < pages.Count; i++)
                    {
                        var (jpeg, w, h) = pages[i];
                        double pw = w >= h ? 842 : 595, ph = pw * h / w;
                        var page = Pdfium.FPDFPage_New(doc, i, pw, ph);
                        var o = Pdfium.FPDFPageObj_NewImageObj(doc);
                        Pdfium.LoadJpeg(o, jpeg);
                        Pdfium.FPDFImageObj_SetMatrix(o, pw, 0, 0, ph, 0, 0);
                        Pdfium.FPDFPage_InsertObject(page, o);
                        Pdfium.FPDFPage_GenerateContent(page);
                        Pdfium.FPDF_ClosePage(page);
                    }
                    return Pdfium.Save(doc);
                }
                finally { Pdfium.FPDF_CloseDocument(doc); }
            }
        });
    }

    public static Task<byte[]> BlankAsync(double w, double h, int count) => Task.Run(() =>
    {
        Pdfium.EnsureInit();
        lock (Pdfium.Gate)
        {
            var doc = Pdfium.FPDF_CreateNewDocument();
            try
            {
                for (int i = 0; i < count; i++) Pdfium.FPDF_ClosePage(Pdfium.FPDFPage_New(doc, i, w, h));
                return Pdfium.Save(doc);
            }
            finally { Pdfium.FPDF_CloseDocument(doc); }
        }
    });

    /// Each page as a PNG at the given DPI. Returns the files written.
    public static async Task<int> PagesToPngAsync(PdfDoc doc, string folder, string baseName, double dpi, IProgress<int>? progress = null)
    {
        int n = 0;
        for (int i = 0; i < doc.PageCount; i++)
        {
            var (w, h) = doc.Sizes[i];
            double k = dpi / 72;
            if (w * h * k * k > 60_000_000) k = Math.Sqrt(60_000_000 / (w * h));
            var img = await doc.RenderAsync(i, (int)(w * k), (int)(h * k));
            if (img == null) continue;
            var png = await Imaging.PngAsync(img);
            await File.WriteAllBytesAsync(System.IO.Path.Combine(folder, $"{baseName} page {i + 1}.png"), png);
            n++;
            progress?.Report(i + 1);
        }
        return n;
    }

    /// A free file name next to <paramref name="path"/>: "name (2).pdf" and so on.
    public static string FreeName(string path)
    {
        if (!File.Exists(path)) return path;
        string dir = System.IO.Path.GetDirectoryName(path)!, name = System.IO.Path.GetFileNameWithoutExtension(path), ext = System.IO.Path.GetExtension(path);
        for (int i = 2; ; i++)
        {
            var p = System.IO.Path.Combine(dir, $"{name} ({i}){ext}");
            if (!File.Exists(p)) return p;
        }
    }
}

using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Text;
using System.Threading.Tasks;
using ExoPdf.Pdf;

namespace ExoPdf;

/// Engine checks run with "ExoPdf.exe --selftest folder" on generated test files. Writes selftest.txt there.
internal static class SelfTest
{
    public static async Task<int> Run(string dir)
    {
        var log = new StringBuilder();
        int fails = 0;
        void Check(string name, bool ok, string detail = "")
        {
            log.AppendLine($"{(ok ? "PASS" : "FAIL")}  {name}{(detail.Length > 0 ? "  -- " + detail : "")}");
            if (!ok) fails++;
        }
        async Task Step(string name, Func<Task> f)
        {
            try { await f(); }
            catch (Exception ex) { Check(name, false, ex.GetType().Name + ": " + ex.Message); }
        }
        string test = Path.Combine(dir, "test.pdf");
        PdfDoc doc = await PdfDoc.OpenAsync(test);
        await Step("scan", async () =>
        {
            var s = await doc.ScanAsync(0);
            Check("scan runs", s!.Runs.Count >= 5, string.Join(" | ", s.Runs.Select(r => $"[{r.Text}] {r.Size:0.#}")));
            Check("scan fields", s.Fields.Count == 2, string.Join(",", s.Fields.Select(f => $"{f.Name}:{f.Type}")));
        });
        await Step("edit text in place", async () =>
        {
            var s = (await doc.ScanAsync(0))!;
            var run = s.Runs.First(r => r.Text.StartsWith("Quarterly"));
            await doc.SetTextAsync(0, run.Objects, "Quarterly report for Halden Ltd", null);
            var t = await doc.PageTextAsync(0);
            Check("edit text in place", t.Contains("Halden Ltd") && !t.Contains("Freight"), t.Split('\n')[0]);
        });
        await Step("edit embedded font text with new letters", async () =>
        {
            var s = (await doc.ScanAsync(0))!;
            var run = s.Runs.First(r => r.Text.StartsWith("Embedded"));
            await doc.SetTextAsync(0, run.Objects, "Embedded line now says Wxyz 2026 ✓", null);
            var t = await doc.PageTextAsync(0);
            Check("edit with fallback font", t.Contains("Wxyz 2026"), t.Replace("\r\n", " | "));
        });
        await Step("move", async () =>
        {
            var s = (await doc.ScanAsync(0))!;
            var run = s.Runs.First(r => r.Text.StartsWith("Invoice"));
            await doc.MoveAsync(0, run.Objects, 30, 40);
            var s2 = (await doc.ScanAsync(0))!;
            var r2 = s2.Runs.First(r => r.Text.StartsWith("Invoice"));
            Check("move text", Math.Abs(r2.Box.X - run.Box.X - 30) < 1 && Math.Abs(r2.Box.Y - run.Box.Y - 40) < 1, $"{run.Box} -> {r2.Box}");
        });
        await Step("add text", async () =>
        {
            var ids = await doc.AddTextAsync(0, 300, 500, "Plain added\nΩmega ünïcode 日本", new TextStyle(Face.Serif, true, false, 14, 0x3346F0FF));
            var t = await doc.PageTextAsync(0);
            Check("add text", ids.Length >= 2 && t.Contains("Plain added") && t.Contains("Ωmega"), t.Replace("\r\n", " | "));
        });
        await Step("add image", async () =>
        {
            var px = await Imaging.DecodeAsync(await File.ReadAllBytesAsync(Path.Combine(dir, "photo.png")), 800);
            var j = await Imaging.JpegAsync(px);
            var ids = await doc.AddImageAsync(0, j, new DRect(350, 600, 150, 200));
            var s = (await doc.ScanAsync(0))!;
            var o = s.Objects[ids[0]];
            Check("add image", o.Type == Pdfium.ObjImage && Math.Abs(o.Box.X - 350) < 1 && Math.Abs(o.Box.W - 150) < 1, o.Box.ToString());
        });
        await Step("shapes", async () =>
        {
            var a = await doc.AddShapeAsync(0, ShapeKind.Ellipse, (100, 700), (200, 760), 0xE5484DFF, 0, 2);
            var b = await doc.AddShapeAsync(0, ShapeKind.Arrow, (100, 780), (250, 790), 0x1B2236FF, 0, 2);
            Check("shapes", a.Length == 1 && b.Length == 1);
        });
        await Step("scale", async () =>
        {
            var s = (await doc.ScanAsync(0))!;
            var img = s.Objects.Last(o => o.Type == Pdfium.ObjImage);
            await doc.ScaleAsync(0, [img.Index], 0.5, img.Box.X, img.Box.Y);
            var s2 = (await doc.ScanAsync(0))!;
            Check("scale", Math.Abs(s2.Objects[img.Index].Box.W - img.Box.W / 2) < 1, s2.Objects[img.Index].Box.ToString());
        });
        await Step("redact", async () =>
        {
            var s = (await doc.ScanAsync(0))!;
            var text = new string(s.Chars.Select(c => c.C).ToArray());
            int at = text.IndexOf("99-1234-5678");
            var box = s.Chars.Skip(at).Take(12).Select(c => c.Box).Aggregate((x, y) => x.Union(y));
            int n = await doc.RedactAsync(0, [box]);
            var t = await doc.PageTextAsync(0);
            Check("redact removes text", !t.Contains("1234") && t.Contains("Secret account number") && t.Contains("stays private"), t.Replace("\r\n", " | "));
        });
        await Step("redact image pixels", async () =>
        {
            int n = await doc.RedactAsync(2, [new DRect(100, 100, 100, 100)]);
            Check("redact image", n >= 1, $"removed {n}");
        });
        await Step("annotations", async () =>
        {
            var s = (await doc.ScanAsync(0))!;
            var run = s.Runs.First(r => r.Text.StartsWith("Quarterly"));
            await doc.AddMarkupAsync(0, Pdfium.AnnotHighlight, [run.Box], 0xFFD84AFF);
            await doc.AddMarkupAsync(0, Pdfium.AnnotUnderline, [run.Box], 0xE5484DFF);
            await doc.AddInkAsync(0, [[(100, 400), (150, 420), (200, 400)]], 0x3346F0FF, 2);
            await doc.AddBoxAnnotAsync(0, false, new DRect(300, 300, 80, 40), 0xE5484DFF, 2);
            await doc.AddNoteAsync(0, 500, 100, "Check this figure", 0xFFD84AFF);
            var s2 = (await doc.ScanAsync(0))!;
            Check("annotations added", s2.Annots.Count == 5, string.Join(",", s2.Annots.Select(a => a.Subtype)));
            Check("note text", s2.Annots.Any(a => a.Contents == "Check this figure"));
            await doc.RemoveAnnotAsync(0, s2.Annots.First(a => a.Subtype == Pdfium.AnnotSquare).Index);
            Check("annotation removed", (await doc.ScanAsync(0))!.Annots.Count == 4);
            // Highlight renders: page pixels under the run turn yellowish.
            var img = await doc.RenderAsync(0, 595, 842);
            int x = (int)(run.Box.X + 5), y = (int)(run.Box.Y + run.Box.H / 2);
            int i = (y * 595 + x) * 4;
            Check("highlight visible", img!.Pixels[i] < 200 && img.Pixels[i + 2] > 200, $"bgr {img.Pixels[i]},{img.Pixels[i + 1]},{img.Pixels[i + 2]}");
        });
        await Step("forms", async () =>
        {
            var s = (await doc.ScanAsync(0))!;
            var name = s.Fields.First(f => f.Type == Pdfium.FieldText);
            var chk = s.Fields.First(f => f.Type == Pdfium.FieldCheck);
            await doc.SetFieldTextAsync(0, name.Annot, "Shanif Test");
            await doc.ToggleFieldAsync(0, chk.Annot);
            var s2 = (await doc.ScanAsync(0))!;
            Check("form text", s2.Fields.First(f => f.Type == Pdfium.FieldText).Value == "Shanif Test", s2.Fields.First(f => f.Type == Pdfium.FieldText).Value);
            Check("form checkbox", s2.Fields.First(f => f.Type == Pdfium.FieldCheck).Checked);
        });
        await Step("ocr", async () =>
        {
            var lines = await Ocr.ReadPageAsync(doc, 1);
            var all = string.Join(" / ", lines.Select(l => l.Text));
            Check("ocr reads", all.Contains("warehouse", StringComparison.OrdinalIgnoreCase), all);
            var fresh = await doc.NewWordsAsync(1, lines.SelectMany(l => l.Words).ToList());
            await doc.AddOcrTextAsync(1, fresh);
            var again = await doc.NewWordsAsync(1, lines.SelectMany(l => l.Words).ToList());
            Check("ocr not twice", fresh.Count >= 4 && again.Count == 0, $"{fresh.Count} then {again.Count}");
            var t = await doc.PageTextAsync(1);
            Check("ocr text layer", t.Contains("warehouse", StringComparison.OrdinalIgnoreCase), t.Replace("\r\n", " | "));
            var s = (await doc.ScanAsync(1))!;
            var run = s.Runs.First(r => r.Text.Contains("warehouse"));
            Check("ocr run grouped", run.Invisible && run.Text.Split(' ').Length >= 4, run.Text);
            var (paper, ink) = await doc.SampleColorsAsync(1, run.Box);
            await doc.SetTextAsync(1, run.Objects, "Please call the office on Monday", null, paper, ink);
            var t2 = await doc.PageTextAsync(1);
            Check("ocr edit", t2.Contains("office on Monday") && !t2.Contains("warehouse"), $"paper {paper:X8} ink {ink:X8}");
        });
        await Step("undo redo", async () =>
        {
            await doc.UndoAsync();
            Check("undo", (await doc.PageTextAsync(1)).Contains("warehouse"));
            await doc.RedoAsync();
            Check("redo", (await doc.PageTextAsync(1)).Contains("office on Monday"));
        });
        await Step("pages", async () =>
        {
            await doc.RotatePagesAsync([0], 1);
            Check("rotate", doc.Sizes[0].W > doc.Sizes[0].H, doc.Sizes[0].ToString());
            await doc.RotatePagesAsync([0], -1);
            await doc.DuplicatePagesAsync([0]);
            Check("duplicate", doc.PageCount == 4 && (await doc.PageTextAsync(1)).Contains("Halden Ltd"));
            await doc.ReorderAsync([3, 0, 1, 2]);
            Check("reorder", (await doc.PageTextAsync(1)).Contains("Halden Ltd") && (await doc.PageTextAsync(0)).Length < 20);
            await doc.DeletePagesAsync([0]);
            await doc.InsertBlankAsync(1, 595, 842);
            Check("delete + blank", doc.PageCount == 4, doc.PageCount.ToString());
            var other = await File.ReadAllBytesAsync(Path.Combine(dir, "other.pdf"));
            int n = await doc.InsertPdfAsync(other, null, doc.PageCount);
            Check("insert pdf", n == 3 && doc.PageCount == 7 && (await doc.PageTextAsync(6)).Contains("Other file page 3"));
            var ex = await doc.ExtractAsync([0, 6]);
            using var e = PdfDoc.FromBytes(ex, "x.pdf");
            Check("extract", e.PageCount == 2);
        });
        await Step("watermark + numbers", async () =>
        {
            await doc.WatermarkAsync("Draft", 72, 0x868E962E, 45, true);
            await doc.PageNumbersAsync("Page {n} of {total}", NumberSpot.BottomCenter, 10, 0x343A40FF, 1, false);
            var t = await doc.PageTextAsync(0);
            Check("watermark + numbers", t.Contains("Draft") && t.Contains("Page 1 of 7"), t.Replace("\r\n", " | "));
        });
        await Step("flatten", async () =>
        {
            int n = await doc.FlattenAsync();
            Check("flatten", n >= 1 && (await doc.ScanAsync(0))!.Annots.Count == 0, n.ToString());
        });
        string saved = Path.Combine(dir, "saved.pdf");
        await Step("save + reopen", async () =>
        {
            await doc.SaveAsync(saved);
            using var r = await PdfDoc.OpenAsync(saved);
            var t = await r.PageTextAsync(0);
            Check("save + reopen", r.PageCount == 7 && t.Contains("Halden Ltd") && !t.Contains("1234"), $"{r.PageCount} pages");
        });
        await Step("merge", async () =>
        {
            var m = await PdfTools.MergeAsync([new PdfSource(test), new PdfSource(Path.Combine(dir, "other.pdf"))]);
            using var r = PdfDoc.FromBytes(m, "m.pdf");
            Check("merge", r.PageCount == 6);
        });
        await Step("compress", async () =>
        {
            using var c = await PdfDoc.OpenAsync(test);
            int n = await PdfTools.CompressImagesAsync(c, 0.7, 1900);
            var b = await c.BytesAsync();
            Check("compress", n >= 1 && b.Length < new FileInfo(test).Length / 2, $"{n} images, {new FileInfo(test).Length} -> {b.Length}");
            using var r = PdfDoc.FromBytes(b, "c.pdf");
            var img = await r.RenderAsync(2, 300, 424);
            Check("compressed renders", img != null);
        });
        await Step("protect", async () =>
        {
            var p = PdfTools.Protect(await File.ReadAllBytesAsync(Path.Combine(dir, "other.pdf")), "secret1");
            try { PdfDoc.FromBytes(p, "p.pdf").Dispose(); Check("protect needs password", false); }
            catch (PasswordNeededException) { Check("protect needs password", true); }
            using var ok = PdfDoc.FromBytes(p, "p.pdf", "secret1");
            Check("protect opens", ok.PageCount == 3 && ok.Encrypted);
            using var plain = PdfDoc.FromBytes(await ok.BytesAsync(3), "u.pdf");
            Check("unlock", plain.PageCount == 3);
        });
        await Step("strip", async () =>
        {
            var b = PdfTools.StripMetadata(await File.ReadAllBytesAsync(saved));
            using var r = PdfDoc.FromBytes(b, "s.pdf");
            Check("strip", r.PageCount == 7 && r.Title == "" && r.Author == "");
        });
        await Step("images to pdf", async () =>
        {
            var b = await PdfTools.ImagesToPdfAsync([Path.Combine(dir, "photo.png"), Path.Combine(dir, "photo.png")]);
            using var r = PdfDoc.FromBytes(b, "i.pdf");
            Check("images to pdf", r.PageCount == 2);
        });
        await Step("blank", async () =>
        {
            using var r = PdfDoc.FromBytes(await PdfTools.BlankAsync(595, 842, 2), "b.pdf");
            Check("blank", r.PageCount == 2);
        });
        await Step("word + excel", async () =>
        {
            using var src = await PdfDoc.OpenAsync(test);
            var w = await Export.ToWordAsync(src);
            await File.WriteAllBytesAsync(Path.Combine(dir, "out.docx"), w);
            using var z = new ZipArchive(new MemoryStream(w));
            var xml = new StreamReader(z.GetEntry("word/document.xml")!.Open()).ReadToEnd();
            Check("word", xml.Contains("Halden Freight") && xml.Contains("warehouse", StringComparison.OrdinalIgnoreCase), xml.Length.ToString());
            var x = await Export.ToExcelAsync(src);
            await File.WriteAllBytesAsync(Path.Combine(dir, "out.xlsx"), x);
            using var zx = new ZipArchive(new MemoryStream(x));
            Check("excel", zx.Entries.Count(e => e.FullName.StartsWith("xl/worksheets/")) == 3);
        });
        doc.Dispose();

        // ---------- v0.6 ----------
        using var d6 = await PdfDoc.OpenAsync(test);
        var other6 = await File.ReadAllBytesAsync(Path.Combine(dir, "other.pdf"));
        static int Count(PageImage img, Func<byte, byte, byte, bool> pick)
        {
            int n = 0;
            for (int i = 0; i < img.Pixels.Length; i += 4) if (pick(img.Pixels[i + 2], img.Pixels[i + 1], img.Pixels[i])) n++;
            return n;
        }
        await Step("bookmarks", async () =>
        {
            await d6.SetBookmarksAsync([new Bookmark { Title = "Report", Page = 0, Kids = [new Bookmark { Title = "Scanned letter", Page = 1 }] }, new Bookmark { Title = "Photo", Page = 2 }]);
            var b = await d6.BookmarksAsync();
            Check("bookmarks write + read", b.Count == 2 && b[0].Title == "Report" && b[0].Kids.Count == 1 && b[0].Kids[0].Page == 1 && b[1].Page == 2,
                string.Join(" | ", b.Select(x => $"{x.Title}@{x.Page}+{x.Kids.Count}")));
            var h = await d6.HeadingBookmarksAsync();
            Check("bookmarks from headings", h.Any(x => x.Title.StartsWith("Quarterly")), string.Join(" | ", h.Select(x => x.Title)));
            Check("fields survive PDFsharp", (await d6.ScanAsync(0))!.Fields.Count == 2);
        });
        await Step("links", async () =>
        {
            await d6.AddLinkAsync(0, new DRect(60, 300, 120, 16), "https://example.org/exo", -1);
            await d6.AddLinkAsync(0, new DRect(60, 330, 120, 16), null, 2);
            var links = (await d6.ScanAsync(0))!.Annots.Where(a => a.Subtype == Pdfium.AnnotLink).ToList();
            Check("links", links.Any(l => l.Target == "https://example.org/exo") && links.Any(l => l.Target == "page:2") && links.All(l => Math.Abs(l.Box.X - 60) < 1),
                string.Join(" | ", links.Select(l => $"{l.Target} {l.Box}")));
        });
        await Step("replace all", async () =>
        {
            var s = (await d6.ScanAsync(0))!;
            var a = s.Runs.First(r => r.Text.StartsWith("Secret account"));
            var b = s.Runs.First(r => r.Text.StartsWith("Item"));
            int n = await d6.ReplaceRunsAsync(new Dictionary<int, List<(int[], string, uint, uint)>>
            {
                [0] = [(a.Objects, a.Text.Replace("private", "hidden"), 0xFFFFFFFF, 0x000000FF), (b.Objects, b.Text.Replace("Price", "Cost"), 0xFFFFFFFF, 0x000000FF)],
            });
            var t = await d6.PageTextAsync(0);
            Check("replace all (one change)", n == 2 && t.Contains("stays hidden") && t.Contains("Cost") && !t.Contains("Price"), t.Replace("\r\n", " | "));
            await d6.UndoAsync();
            Check("replace all undoes in one step", (await d6.PageTextAsync(0)).Contains("stays private"));
        });
        await Step("crop + resize", async () =>
        {
            await d6.CropAsync([0], 0, new DRect(40, 40, 400, 300));
            Check("crop", Math.Abs(d6.Sizes[0].W - 400) < 1 && Math.Abs(d6.Sizes[0].H - 300) < 1, d6.Sizes[0].ToString());
            await d6.UncropAsync([0]);
            Check("uncrop", d6.Sizes[0].W > 590 && d6.Sizes[0].H > 840, d6.Sizes[0].ToString());
            await d6.ResizeAsync([1], 612, 792, true);
            var img = (await d6.RenderAsync(1, 306, 396))!;
            Check("resize", Math.Abs(d6.Sizes[1].W - 612) < 1 && Math.Abs(d6.Sizes[1].H - 792) < 1 && Count(img, (r, g, b) => r < 120) > 50, $"{d6.Sizes[1]} dark {Count(img, (r, g, b) => r < 120)}");
        });
        await Step("page order", async () =>
        {
            await d6.ReversePagesAsync();
            Check("reverse", (await d6.PageTextAsync(2)).Contains("Halden"));
            await d6.ReversePagesAsync();
            int n = await d6.InterleaveAsync(other6, null, false);
            Check("interleave", n == 3 && d6.PageCount == 6 && (await d6.PageTextAsync(1)).Contains("Other file page 1") && (await d6.PageTextAsync(3)).Contains("Other file page 2"),
                string.Join(" | ", Enumerable.Range(0, d6.PageCount).Select(i => d6.PageTextAsync(i).Result.Split('\n')[0].Trim())));
            await d6.UndoAsync();
            int r = await d6.ReplacePagesAsync([1], other6, null, [2]);
            Check("replace pages", r == 1 && d6.PageCount == 3 && (await d6.PageTextAsync(1)).Contains("Other file page 3"));
            await d6.UndoAsync();
            Check("undo order changes", d6.PageCount == 3 && (await d6.PageTextAsync(0)).Contains("Halden"));
        });
        await Step("header footer bates background", async () =>
        {
            int n = await d6.HeaderFooterAsync(new HeaderFooter(["", "{file}", "", "{bates}", "", "Page {page} of {pages}"], 9, 0x343A40FF, 30, 0, -1,
                BatesPrefix: "EXO-", BatesDigits: 6, File: "test.pdf"));
            var t0 = await d6.PageTextAsync(0); var t2 = await d6.PageTextAsync(2);
            Check("header + footer", n == 3 && t0.Contains("Page 1 of 3") && t0.Contains("test.pdf") && t2.Contains("Page 3 of 3"), t2.Replace("\r\n", " | "));
            Check("bates", t0.Contains("EXO-000001") && t2.Contains("EXO-000003"));
            await d6.BackgroundAsync([2], 0xFFE9A8FF);
            var img = (await d6.RenderAsync(2, 120, 170))!;
            int p = (5 * 120 + 5) * 4;
            Check("background", img.Pixels[p + 2] > 240 && img.Pixels[p + 1] > 220 && img.Pixels[p] < 200, $"{img.Pixels[p + 2]},{img.Pixels[p + 1]},{img.Pixels[p]}");
        });
        await Step("stamps text boxes callouts", async () =>
        {
            int st = await d6.AddStampAsync(0, 400, 600, "APPROVED", 0x2F9E44FF, "13 Dec 2026");
            await d6.AddTextBoxAsync(0, 60, 660, "Check this total\nSecond line", new BoxStyle(11, 0x1B2236FF, 0x3346F0FF, 0xFFF3BFFF));
            await d6.AddTextBoxAsync(0, 300, 700, "Look here", new BoxStyle(10, 0xE5484DFF, 0xE5484DFF, 0xFFFFFFFF), (200, 650));
            var s = (await d6.ScanAsync(0))!;
            var stamp = s.Annots.FirstOrDefault(a => a.Kind == "stamp");
            var box = s.Annots.FirstOrDefault(a => a.Kind == "textbox");
            var call = s.Annots.FirstOrDefault(a => a.Kind == "callout");
            Check("stamp added", stamp != null && Math.Abs(stamp.Box.X + stamp.Box.W / 2 - 400) < 2, stamp?.Box.ToString() ?? "none");
            var img = (await d6.RenderAsync(0, 595, 842))!;
            int green = 0;
            for (int y = 580; y < 620; y++) for (int x = 340; x < 460; x++) { int i = (y * 595 + x) * 4; if (img.Pixels[i + 1] > 120 && img.Pixels[i + 2] < 120) green++; }
            Check("stamp renders", green > 80, green.ToString());
            Check("text box + callout", box != null && call != null && box.Contents.StartsWith("Check this") && call.Box.X < 205, $"{box?.Box} {call?.Box}");
            await d6.ChangeTextBoxAsync(0, box!.Index, "Changed words");
            var s2 = (await d6.ScanAsync(0))!;
            var box2 = s2.Annots.First(a => a.Kind == "textbox");
            Check("change text box", box2.Contents == "Changed words" && Math.Abs(box2.Box.X - box.Box.X) < 1, box2.Box.ToString());
            await d6.MoveAnnotAsync(0, box2.Index, 50, 20);
            var box3 = (await d6.ScanAsync(0))!.Annots.First(a => a.Kind == "textbox");
            Check("move text box", Math.Abs(box3.Box.X - box2.Box.X - 50) < 1 && Math.Abs(box3.Box.Y - box2.Box.Y - 20) < 1);
            await d6.ChangeTextBoxAsync(0, box3.Index, "After move");
            var box4 = (await d6.ScanAsync(0))!.Annots.First(a => a.Kind == "textbox");
            Check("edit after move keeps place", Math.Abs(box4.Box.X - box3.Box.X) < 1.5 && Math.Abs(box4.Box.Y - box3.Box.Y) < 1.5, $"{box3.Box} -> {box4.Box}");
            _ = st;
        });
        await Step("squiggly + comments list", async () =>
        {
            var run = (await d6.ScanAsync(0))!.Runs.First(r => r.Text.StartsWith("Invoice"));
            await d6.AddMarkupAsync(0, Pdfium.AnnotHighlight, [run.Box], 0xFFD84AFF);
            await d6.AddMarkupAsync(0, Pdfium.AnnotSquiggly, [run.Box], 0xE5484DFF);
            var list = await d6.CommentsAsync();
            var hl = list.FirstOrDefault(c => c.Subtype == Pdfium.AnnotHighlight);
            Check("comments list", list.Count >= 5 && list.Any(c => c.Subtype == Pdfium.AnnotSquiggly) && hl != null && hl.Marked.Contains("Invoice"),
                string.Join(" | ", list.Select(c => $"{PdfDoc.CommentName(c.Subtype, c.Kind)}:{c.Marked}{c.Contents}")));
        });
        await Step("form fields", async () =>
        {
            string n1 = await d6.AddFieldAsync(0, new DRect(300, 760, 180, 20), NewField.Text, "Customer");
            string n2 = await d6.AddFieldAsync(0, new DRect(300, 790, 14, 14), NewField.Check, "Terms");
            string n3 = await d6.AddFieldAsync(0, new DRect(330, 790, 14, 14), NewField.Radio, "Size", "Small");
            string n4 = await d6.AddFieldAsync(0, new DRect(350, 790, 14, 14), NewField.Radio, "Size", "Large");
            string n5 = await d6.AddFieldAsync(0, new DRect(380, 785, 100, 20), NewField.Dropdown, "Colour", "", ["Red", "Blue"]);
            string n6 = await d6.AddFieldAsync(0, new DRect(60, 760, 180, 40), NewField.Signature, "Signature");
            string n7 = await d6.AddFieldAsync(0, new DRect(60, 805, 100, 18), NewField.Date, "Date");
            var f = (await d6.ScanAsync(0))!.Fields;
            Check("create fields", f.Count == 9 && f.Any(x => x.Name == "Customer" && x.Type == Pdfium.FieldText) && f.Count(x => x.Name == "Size" && x.Type == Pdfium.FieldRadio) == 2
                && f.Any(x => x.Name == "Colour" && x.Options.Length == 2) && f.Any(x => x.Type == Pdfium.FieldSignature) && n3 == n4,
                string.Join(" | ", f.Select(x => $"{x.Name}:{x.Type}")));
            var cust = f.First(x => x.Name == "Customer");
            await d6.SetFieldTextAsync(0, cust.Annot, "Acme Ltd");
            await d6.ToggleFieldAsync(0, f.First(x => x.Name == "Terms").Annot);
            await d6.ToggleFieldAsync(0, f.Last(x => x.Name == "Size").Annot);
            await d6.SelectOptionAsync(0, f.First(x => x.Name == "Colour").Annot, 1);
            var f2 = (await d6.ScanAsync(0))!.Fields;
            Check("fill new fields", f2.First(x => x.Name == "Customer").Value == "Acme Ltd" && f2.First(x => x.Name == "Terms").Checked
                && f2.Last(x => x.Name == "Size").Checked && f2.First(x => x.Name == "Colour").Selected == 1,
                string.Join(" | ", f2.Select(x => $"{x.Name}={x.Value}/{x.Checked}/{x.Selected}")));
            var img = (await d6.RenderAsync(0, 595, 842))!;
            int ink = 0;
            for (int y = 762; y < 778; y++) for (int x = 302; x < 400; x++) { int i = (y * 595 + x) * 4; if (img.Pixels[i] < 90) ink++; }
            Check("field value renders", ink > 20, ink.ToString());
            var data = await d6.FormDataAsync();
            Check("form data", data.Any(r => r.Name == "Customer" && r.Value == "Acme Ltd") && data.Count(r => r.Name == "Size") == 1 && data.Any(r => r.Name == "Terms" && r.Value == "Yes"),
                string.Join(" | ", data.Select(r => $"{r.Name}={r.Value}")));
            var xl = Export.Sheet("Form", [["Field", "Value"], .. data.Select(r => new[] { r.Name, r.Value })]);
            using (var zx = new ZipArchive(new MemoryStream(xl))) Check("form data xlsx", zx.GetEntry("xl/worksheets/sheet1.xml") != null);
            await d6.RenameFieldAsync(0, cust.Annot, "Client");
            await d6.MoveFieldAsync(0, cust.Annot, 0, -30);
            var f3 = (await d6.ScanAsync(0))!.Fields;
            var client = f3.FirstOrDefault(x => x.Name == "Client");
            Check("rename + move field", client != null && Math.Abs(client.Box.Y - (cust.Box.Y - 30)) < 1 && client.Value == "Acme Ltd", client?.Box.ToString() ?? "none");
            int cleared = await d6.ResetFormAsync();
            var f4 = (await d6.ScanAsync(0))!.Fields;
            Check("reset form", f4.First(x => x.Name == "Client").Value == "" && !f4.First(x => x.Name == "Terms").Checked && !f4.Any(x => x.Name == "Size" && x.Checked),
                $"{cleared}: " + string.Join(" | ", f4.Select(x => $"{x.Name}={x.Value}/{x.Checked}")));
            await d6.DeleteFieldAsync(0, f4.First(x => x.Name == "Date").Annot);
            Check("delete field", !(await d6.ScanAsync(0))!.Fields.Any(x => x.Name == "Date"));
            _ = (n1, n2, n5, n6, n7);
        });
        await Step("save v0.6", async () =>
        {
            string v6 = Path.Combine(dir, "v6.pdf");
            await d6.SaveAsync(v6);
            using var re = await PdfDoc.OpenAsync(v6);
            Check("save + reopen v0.6", re.PageCount == 3 && (await re.BookmarksAsync()).Count == 2 && (await re.ScanAsync(0))!.Fields.Count == 8);
            var snap = await re.RenderAreaAsync(0, new DRect(50, 50, 200, 100), 144);
            Check("snapshot area", snap != null && snap.Width == 400 && snap.Height == 200, $"{snap?.Width}x{snap?.Height}");
        });
        await Step("permissions", async () =>
        {
            var plain = await File.ReadAllBytesAsync(test);
            var locked = PdfTools.Protect(plain, "", "owner-pw", new PdfTools.Permissions(false, false, false, false, true, false));
            using var r = PdfDoc.FromBytes(locked, "locked.pdf");
            Check("restrictions detected", r.Restricted && r.PageCount == 3, r.Restrictions.ToString("X"));
            Check("wrong owner password", !await r.UnlockAsync("nope"));
            Check("unlock with owner password", await r.UnlockAsync("owner-pw") && !r.Restricted);
            var userLocked = PdfTools.Protect(plain, "open-me");
            using var u = PdfDoc.FromBytes(userLocked, "u.pdf", "open-me");
            await u.SetBookmarksAsync([new Bookmark { Title = "Still locked", Page = 0 }]);
            var again = await u.BytesAsync();
            bool needs = false;
            try { using var x = PdfDoc.FromBytes(again, "x.pdf"); } catch (PasswordNeededException) { needs = true; }
            using var y = PdfDoc.FromBytes(again, "y.pdf", "open-me");
            Check("PDFsharp edit keeps the password", needs && (await y.BookmarksAsync()).Count == 1);
        });
        await Step("transparent picture", async () =>
        {
            using var t = PdfDoc.FromBytes(other6, "t.pdf");
            await t.BackgroundAsync([0], 0xE03131FF);
            // Left half opaque blue, right half fully clear: the red page must show through on the right.
            var px = await Imaging.DecodeAsync(await File.ReadAllBytesAsync(Path.Combine(dir, "clear.png")), 0, keepAlpha: true);
            Check("png alpha decoded", px.Alpha != null && px.Alpha[0] == 255 && px.Alpha[150] == 0);
            var jpeg = await Imaging.JpegAsync(px, 0.9);
            var objs = await t.AddImageAsync(0, jpeg, new DRect(100, 100, 200, 100), px);
            var (pw, ph) = t.Sizes[0];
            async Task<(bool Blue, bool Red)> At(PdfDoc d, int x1, int x2)
            {
                var img = (await d.RenderAsync(0, (int)pw, (int)ph))!;
                bool Is(int x, Func<byte, byte, byte, bool> f) { int i = (150 * img.Width + x) * 4; return f(img.Pixels[i + 2], img.Pixels[i + 1], img.Pixels[i]); }
                return (Is(x1, (r, g, b) => b > 180 && r < 80), Is(x2, (r, g, b) => r > 180 && b < 90 && g < 90));
            }
            var a = await At(t, 150, 250);
            Check("transparent picture shows the page through", a.Blue && a.Red, a.ToString());
            await t.MoveAsync(0, objs, 60, 0);
            var m = await At(t, 210, 310);
            Check("still transparent after moving", m.Blue && m.Red, m.ToString());
            using var re = PdfDoc.FromBytes(await t.BytesAsync(), "re.pdf");
            var s = await At(re, 210, 310);
            Check("still transparent after saving", s.Blue && s.Red, s.ToString());
            await t.AddImageStampAsync(0, new DRect(100, 400, 200, 100), jpeg, px);
            var img2 = (await t.RenderAsync(0, (int)pw, (int)ph))!;
            int k = (450 * img2.Width + 250) * 4;
            Check("transparent picture stamp", img2.Pixels[k + 2] > 180 && img2.Pixels[k] < 90, $"{img2.Pixels[k + 2]},{img2.Pixels[k + 1]},{img2.Pixels[k]}");
        });
        await Step("office to pdf", async () =>
        {
            foreach (var (file, app) in new[] { ("out.docx", Office.App.Word), ("out.xlsx", Office.App.Excel) })
            {
                if (!Office.Has(app)) { Check($"{app} to pdf (not installed, skipped)", true); continue; }
                string src = Path.Combine(dir, file), pdf = Path.Combine(dir, file + ".pdf");
                if (File.Exists(pdf)) File.Delete(pdf);
                await Office.ConvertAsync(src, pdf);
                using var o = await PdfDoc.OpenAsync(pdf);
                var t = await o.PageTextAsync(0);
                Check($"{app} to pdf", o.PageCount >= 1 && t.Contains("Halden"), $"{o.PageCount} pages: {t.Split('\n')[0]}");
            }
        });

        await BooksChecks(dir, Step, Check);

        log.AppendLine(fails == 0 ? "ALL PASSED" : $"{fails} FAILED");
        await File.WriteAllTextAsync(Path.Combine(dir, "selftest.txt"), log.ToString());
        return fails == 0 ? 0 : 1;
    }

    /// eBook and comic checks; also run on their own with "--selftest-books folder".
    public static async Task<int> RunBooks(string dir)
    {
        var log = new StringBuilder();
        int fails = 0;
        void Check(string name, bool ok, string detail = "")
        {
            log.AppendLine($"{(ok ? "PASS" : "FAIL")}  {name}{(detail.Length > 0 ? "  -- " + detail : "")}");
            if (!ok) fails++;
        }
        async Task Step(string name, Func<Task> f)
        {
            try { await f(); }
            catch (Exception ex) { Check(name, false, ex.GetType().Name + ": " + ex.Message); }
        }
        await BooksChecks(dir, Step, Check);
        log.AppendLine(fails == 0 ? "ALL PASSED" : $"{fails} FAILED");
        await File.WriteAllTextAsync(Path.Combine(dir, "selftest-books.txt"), log.ToString());
        return fails == 0 ? 0 : 1;
    }

    private static async Task BooksChecks(string dir, Func<string, Func<Task>, Task> Step, Action<string, bool, string> check)
    {
        void Check(string name, bool ok, string detail = "") => check(name, ok, detail);
        await Step("ebooks and comics", async () =>
        {
            // A 2x3 red PNG, as small as a valid page picture gets.
            byte[] png = Convert.FromBase64String("iVBORw0KGgoAAAANSUhEUgAAAAIAAAADCAIAAAA2iEnWAAAAEklEQVR4nGP4z8DAwMDAwMAAABH0Af/Z9D2QAAAAAElFTkSuQmCC");
            byte[] Zip(params (string Name, byte[] Data)[] files)
            {
                using var ms = new MemoryStream();
                using (var z = new ZipArchive(ms, ZipArchiveMode.Create, true))
                    foreach (var (n, d) in files) { using var e = z.CreateEntry(n).Open(); e.Write(d); }
                return ms.ToArray();
            }
            Check("natural page order", new[] { "p10.png", "p2.png", "p1.png" }.OrderBy(x => x, Books.Natural).SequenceEqual(new[] { "p1.png", "p2.png", "p10.png" }));
            string cbz = Path.Combine(dir, "comic.cbz");
            await File.WriteAllBytesAsync(cbz, Zip(("10.png", png), ("2.png", png), ("notes.txt", [1]), ("__MACOSX/._2.png", png), ("1.png", png)));
            Check("comic detected", Books.Detect(cbz) == BookFormat.Comic);
            using (var c = ComicBook.Open(cbz))
            {
                Check("comic pages in order", c.Pages.SequenceEqual(new[] { "1.png", "2.png", "10.png" }), string.Join(",", c.Pages));
                var pdf = await Books.ComicToPdfAsync(c);
                using var d = PdfDoc.FromBytes(pdf, "comic.pdf");
                Check("comic to pdf", d.PageCount == 3, $"{d.PageCount} pages");
            }
            string opf = "<?xml version=\"1.0\"?><package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>The Harbour</dc:title><dc:creator>A. Writer</dc:creator></metadata>"
                + "<manifest><item id=\"c2\" href=\"text/two.xhtml\" media-type=\"application/xhtml+xml\"/><item id=\"c1\" href=\"text/one.xhtml\" media-type=\"application/xhtml+xml\"/><item id=\"p\" href=\"img/a b.png\" media-type=\"image/png\"/></manifest>"
                + "<spine><itemref idref=\"c1\"/><itemref idref=\"c2\"/></spine></package>";
            string epub = Path.Combine(dir, "book.epub");
            await File.WriteAllBytesAsync(epub, Zip(
                ("mimetype", Encoding.ASCII.GetBytes("application/epub+zip")),
                ("META-INF/container.xml", Encoding.UTF8.GetBytes("<?xml version=\"1.0\"?><container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"OEBPS/content.opf\"/></rootfiles></container>")),
                ("OEBPS/content.opf", Encoding.UTF8.GetBytes(opf)),
                ("OEBPS/text/one.xhtml", Encoding.UTF8.GetBytes("<html><head><title>t</title></head><body><h1>Chapter One</h1><p>First words.</p><script>alert(1)</script></body></html>")),
                ("OEBPS/text/two.xhtml", Encoding.UTF8.GetBytes("<html><body><h1>Chapter Two</h1><img src=\"../img/a%20b.png\"/></body></html>")),
                ("OEBPS/img/a b.png", png)));
            Check("epub detected", Books.Detect(epub) == BookFormat.Epub);
            using (var b = EpubBook.Open(epub))
            {
                Check("epub title and author", b.Title == "The Harbour" && b.Author == "A. Writer");
                Check("epub spine order", b.Chapters.SequenceEqual(new[] { "OEBPS/text/one.xhtml", "OEBPS/text/two.xhtml" }), string.Join(",", b.Chapters));
                string page = b.WriteReadingPage(Path.Combine(dir, "book-unpacked"));
                string html = await File.ReadAllTextAsync(page);
                Check("epub reading page", html.Contains("Chapter One") && html.Contains("Chapter Two") && !html.Contains("alert(1)")
                    && html.Contains("src=\"OEBPS/img/a%20b.png\"") && File.Exists(Path.Combine(dir, "book-unpacked", "OEBPS", "img", "a b.png")));
            }
        });

    }
}

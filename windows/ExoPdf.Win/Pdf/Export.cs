using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Security;
using System.Text;
using System.Threading.Tasks;

namespace ExoPdf.Pdf;

/// Converts a PDF into an editable Word (.docx) or Excel (.xlsx) file. Scanned pages are read with OCR first.
public static class Export
{
    private sealed record Cell(string Text, DRect Box);

    private sealed record TLine(string Text, DRect Box, double Size, bool Bold, bool Italic, uint Rgb, List<Cell> Cells);

    private sealed record PageText(int Index, List<TLine> Lines, double Width);

    // ---------- Reading ----------

    private static async Task<List<PageText>> ReadAsync(PdfDoc doc, IProgress<string>? progress)
    {
        var pages = new List<PageText>();
        for (int i = 0; i < doc.PageCount; i++)
        {
            progress?.Report($"Reading page {i + 1} of {doc.PageCount}");
            var lines = await doc.ReadAsync(d => LinesLocked(d, i));
            if (lines.Sum(l => l.Text.Length) < 12 && Ocr.Engine != null)
            {
                progress?.Report($"Reading scanned page {i + 1} with OCR");
                lines = [.. (await Ocr.ReadPageAsync(doc, i)).Select(l => new TLine(l.Text, l.Box, Math.Max(6, l.Height * 0.8), false, false, 0,
                    Cells(l.Words.Select(w => (w.Text, w.Box)).ToList(), l.Height)))];
            }
            pages.Add(new PageText(i, lines, doc.Sizes[i].W));
        }
        return pages;
    }

    private static List<Cell> Cells(List<(string Text, DRect Box)> words, double size)
    {
        var cells = new List<Cell>();
        foreach (var (t, b) in words)
        {
            if (cells.Count > 0 && b.X - cells[^1].Box.Right < Math.Max(size * 1.6, 10))
                cells[^1] = new Cell(cells[^1].Text + " " + t, cells[^1].Box.Union(b));
            else cells.Add(new Cell(t, b));
        }
        return cells;
    }

    private static List<TLine> LinesLocked(IntPtr doc, int index)
    {
        var lines = new List<TLine>();
        var page = Pdfium.FPDF_LoadPage(doc, index);
        if (page == IntPtr.Zero) return lines;
        var tp = Pdfium.FPDFText_LoadPage(page);
        try
        {
            if (tp == IntPtr.Zero) return lines;
            var g = PageGeo.Of(page);
            int n = Pdfium.FPDFText_CountChars(tp);
            var cur = new List<(char C, DRect Box, double Size, int Weight, uint Rgb, bool Gen)>();
            void Flush()
            {
                var real = cur.Where(c => !c.Gen && c.Box.W >= 0 && !char.IsWhiteSpace(c.C)).ToList();
                if (real.Count == 0) { cur.Clear(); return; }
                var box = real.Select(c => c.Box).Aggregate((a, b) => a.Union(b));
                double size = real.Select(c => c.Size).OrderBy(s => s).ElementAt(real.Count / 2);
                bool bold = real.Count(c => c.Weight >= 600) > real.Count / 2;
                // Split into cells at wide gaps.
                var words = new List<(string, DRect)>();
                var sb = new StringBuilder();
                DRect? wb = null;
                DRect? prev = null;
                foreach (var c in cur)
                {
                    bool space = char.IsWhiteSpace(c.C);
                    bool gap = prev != null && !space && c.Box.X - prev.Value.Right > Math.Max(size * 1.6, 10);
                    if ((space || gap) && sb.Length > 0) { words.Add((sb.ToString(), wb!.Value)); sb.Clear(); wb = null; }
                    if (gap && words.Count > 0) words.Add(("\u0001", default)); // cell break marker
                    if (space) continue;
                    sb.Append(c.C);
                    wb = wb == null ? c.Box : wb.Value.Union(c.Box);
                    prev = c.Box;
                }
                if (sb.Length > 0) words.Add((sb.ToString(), wb!.Value));
                var cells = new List<Cell>();
                var cellText = new StringBuilder(); DRect? cellBox = null;
                foreach (var (t, b) in words)
                {
                    if (t == "\u0001") { if (cellBox != null) cells.Add(new Cell(cellText.ToString(), cellBox.Value)); cellText.Clear(); cellBox = null; continue; }
                    if (cellText.Length > 0) cellText.Append(' ');
                    cellText.Append(t);
                    cellBox = cellBox == null ? b : cellBox.Value.Union(b);
                }
                if (cellBox != null) cells.Add(new Cell(cellText.ToString(), cellBox.Value));
                string text = string.Join(" ", cells.Select(c => c.Text));
                lines.Add(new TLine(text, box, size, bold, false, real[0].Rgb, cells));
                cur.Clear();
            }
            for (int i = 0; i < n; i++)
            {
                char c = (char)Pdfium.FPDFText_GetUnicode(tp, i);
                if (c == '\r' || c == '\n') { Flush(); continue; }
                bool gen = Pdfium.FPDFText_IsGenerated(tp, i) == 1;
                DRect box = new(-1, -1, -1, -1);
                if (Pdfium.FPDFText_GetLooseCharBox(tp, i, out var r) != 0) box = g.DevRect(r.Left, r.Bottom, r.Right, r.Top);
                if (cur.Count > 0 && !gen && box.W >= 0)
                {
                    var last = cur.LastOrDefault(x => !x.Gen && x.Box.W >= 0);
                    if (last.Box.W >= 0 && last.C != 0 && Math.Abs((last.Box.Y + last.Box.H / 2) - (box.Y + box.H / 2)) > Math.Max(last.Box.H, box.H) * 0.7) Flush();
                }
                double size = Pdfium.FPDFText_GetFontSize(tp, i);
                int weight = Pdfium.FPDFText_GetFontWeight(tp, i);
                uint rgb = 0;
                if (Pdfium.FPDFText_GetFillColor(tp, i, out uint cr, out uint cg, out uint cb, out _) != 0) rgb = (cr << 16) | (cg << 8) | cb;
                cur.Add((c, box, size, weight, rgb, gen));
            }
            Flush();
        }
        finally
        {
            if (tp != IntPtr.Zero) Pdfium.FPDFText_ClosePage(tp);
            Pdfium.FPDF_ClosePage(page);
        }
        return [.. lines.OrderBy(l => Math.Round(l.Box.Y / 2)).ThenBy(l => l.Box.X)];
    }

    // ---------- Word ----------

    public static async Task<byte[]> ToWordAsync(PdfDoc doc, IProgress<string>? progress = null)
    {
        var pages = await ReadAsync(doc, progress);
        var all = pages.SelectMany(p => p.Lines).ToList();
        double body = all.Count == 0 ? 11 : all.GroupBy(l => Math.Round(l.Size)).OrderByDescending(g => g.Sum(l => l.Text.Length)).First().Key;
        var x = new StringBuilder();
        x.Append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>");
        for (int pi = 0; pi < pages.Count; pi++)
        {
            var p = pages[pi];
            bool firstOnPage = true;
            string Break() { var s = pi > 0 && firstOnPage ? "<w:pageBreakBefore/>" : ""; firstOnPage = false; return s; }
            var lines = p.Lines;
            int k = 0;
            while (k < lines.Count)
            {
                // Table: two or more consecutive lines that split into cells.
                int t = k;
                while (t < lines.Count && lines[t].Cells.Count >= 2) t++;
                if (t - k >= 2)
                {
                    var rows = lines.Skip(k).Take(t - k).ToList();
                    var cols = Columns(rows);
                    if (pi > 0 && firstOnPage) { x.Append($"<w:p><w:pPr>{Break()}</w:pPr></w:p>"); }
                    x.Append("<w:tbl><w:tblPr><w:tblStyle w:val=\"TableGrid\"/><w:tblW w:w=\"0\" w:type=\"auto\"/><w:tblBorders>");
                    foreach (var side in new[] { "top", "left", "bottom", "right", "insideH", "insideV" })
                        x.Append($"<w:{side} w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BFBFBF\"/>");
                    x.Append("</w:tblBorders></w:tblPr><w:tblGrid>");
                    foreach (var _ in cols) x.Append("<w:gridCol/>");
                    x.Append("</w:tblGrid>");
                    foreach (var row in rows)
                    {
                        x.Append("<w:tr>");
                        var cells = new string[cols.Count];
                        foreach (var c in row.Cells) { int ci = Col(cols, c.Box.X); cells[ci] = cells[ci] == null ? c.Text : cells[ci] + " " + c.Text; }
                        foreach (var c in cells)
                            x.Append($"<w:tc><w:p>{Run(c ?? "", row.Size, row.Bold, row.Rgb, body)}</w:p></w:tc>");
                        x.Append("</w:tr>");
                    }
                    x.Append("</w:tbl>");
                    k = t;
                    continue;
                }
                // Paragraph: join wrapped lines of the same style.
                var para = new List<TLine> { lines[k] };
                double maxRight = lines.Count == 0 ? 0 : lines.Max(l => l.Box.Right);
                int j = k + 1;
                while (j < lines.Count)
                {
                    var a = para[^1]; var b = lines[j];
                    bool same = Math.Abs(a.Size - b.Size) < 0.8 && a.Bold == b.Bold && b.Cells.Count < 2;
                    bool close = b.Box.Y - a.Box.Bottom < a.Size * 0.9 && b.Box.Y > a.Box.Y;
                    bool wrapped = a.Box.Right > maxRight - a.Size * 6;
                    bool aligned = Math.Abs(b.Box.X - para[0].Box.X) < a.Size * 2.5;
                    if (!(same && close && wrapped && aligned)) break;
                    para.Add(b);
                    j++;
                }
                var sb = new StringBuilder();
                foreach (var l in para)
                {
                    var tx = l.Text.Trim();
                    if (sb.Length > 0)
                    {
                        if (sb[^1] == '-' && tx.Length > 0 && char.IsLower(tx[0])) sb.Length--;
                        else sb.Append(' ');
                    }
                    sb.Append(tx);
                }
                var f = para[0];
                bool heading = f.Size >= body * 1.25;
                string after = j < lines.Count ? Math.Clamp((int)((lines[j].Box.Y - para[^1].Box.Bottom) * 20 * 0.6), 0, 600).ToString() : "120";
                string align = Math.Abs((f.Box.X + f.Box.Right) / 2 - p.Width / 2) < p.Width * 0.04 && f.Box.W < p.Width * 0.7 ? "<w:jc w:val=\"center\"/>" : "";
                x.Append($"<w:p><w:pPr>{Break()}<w:spacing w:before=\"0\" w:after=\"{after}\"/>{align}</w:pPr>{Run(sb.ToString(), f.Size, f.Bold || heading, f.Rgb, body)}</w:p>");
                k = j;
            }
            if (lines.Count == 0) x.Append($"<w:p><w:pPr>{Break()}</w:pPr></w:p>");
        }
        x.Append("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"709\" w:footer=\"709\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>");

        return Zip(new()
        {
            ["[Content_Types].xml"] = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>",
            ["_rels/.rels"] = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>",
            ["word/document.xml"] = x.ToString(),
        });
    }

    private static string Run(string text, double size, bool bold, uint rgb, double body)
    {
        int half = (int)Math.Round(Math.Clamp(size, 6, 72) * 2);
        string color = rgb != 0 ? $"<w:color w:val=\"{rgb:X6}\"/>" : "";
        return $"<w:r><w:rPr>{(bold ? "<w:b/>" : "")}{color}<w:sz w:val=\"{half}\"/><w:szCs w:val=\"{half}\"/></w:rPr><w:t xml:space=\"preserve\">{Esc(text)}</w:t></w:r>";
    }

    private static List<double> Columns(IEnumerable<TLine> rows)
    {
        var starts = rows.SelectMany(r => r.Cells.Select(c => c.Box.X)).OrderBy(v => v).ToList();
        var cols = new List<double>();
        foreach (var s in starts) if (cols.Count == 0 || s - cols[^1] > 14) cols.Add(s);
        return cols;
    }

    private static int Col(List<double> cols, double x)
    {
        int k = 0;
        for (int i = 0; i < cols.Count; i++) if (cols[i] <= x + 7) k = i;
        return k;
    }

    // ---------- Excel ----------

    public static async Task<byte[]> ToExcelAsync(PdfDoc doc, IProgress<string>? progress = null)
    {
        var pages = await ReadAsync(doc, progress);
        var files = new Dictionary<string, string>();
        var sheets = new StringBuilder();
        var rels = new StringBuilder();
        var types = new StringBuilder();
        int sn = 0;
        foreach (var p in pages)
        {
            sn++;
            var cols = Columns(p.Lines.Where(l => l.Cells.Count >= 2));
            if (cols.Count == 0) cols.Add(0);
            var x = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">");
            x.Append("<cols>");
            for (int c = 0; c < cols.Count; c++)
            {
                double w = c + 1 < cols.Count ? (cols[c + 1] - cols[c]) / 5.5 : 30;
                x.Append($"<col min=\"{c + 1}\" max=\"{c + 1}\" width=\"{Math.Clamp(w, 8, 80).ToString("0.0", CultureInfo.InvariantCulture)}\" customWidth=\"1\"/>");
            }
            x.Append("</cols><sheetData>");
            int r = 0;
            foreach (var line in p.Lines)
            {
                r++;
                x.Append($"<row r=\"{r}\">");
                var cells = new SortedDictionary<int, string>();
                if (line.Cells.Count >= 2)
                    foreach (var c in line.Cells) { int ci = Col(cols, c.Box.X); cells[ci] = cells.TryGetValue(ci, out var e) ? e + " " + c.Text : c.Text; }
                else cells[Col(cols, line.Box.X)] = line.Text;
                foreach (var (ci, text) in cells)
                {
                    string refc = ColName(ci) + r;
                    if (Number(text, out var num))
                        x.Append($"<c r=\"{refc}\"{(line.Bold ? " s=\"1\"" : "")}><v>{num.ToString(CultureInfo.InvariantCulture)}</v></c>");
                    else
                        x.Append($"<c r=\"{refc}\" t=\"inlineStr\"{(line.Bold ? " s=\"1\"" : "")}><is><t xml:space=\"preserve\">{Esc(text)}</t></is></c>");
                }
                x.Append("</row>");
            }
            x.Append("</sheetData></worksheet>");
            files[$"xl/worksheets/sheet{sn}.xml"] = x.ToString();
            sheets.Append($"<sheet name=\"Page {p.Index + 1}\" sheetId=\"{sn}\" r:id=\"rId{sn}\"/>");
            rels.Append($"<Relationship Id=\"rId{sn}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet{sn}.xml\"/>");
            types.Append($"<Override PartName=\"/xl/worksheets/sheet{sn}.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>");
        }
        rels.Append($"<Relationship Id=\"rId{sn + 1}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>");
        files["[Content_Types].xml"] = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/><Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>" + types + "</Types>";
        files["_rels/.rels"] = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>";
        files["xl/workbook.xml"] = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets>" + sheets + "</sheets></workbook>";
        files["xl/_rels/workbook.xml.rels"] = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" + rels + "</Relationships>";
        files["xl/styles.xml"] = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><fonts count=\"2\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font><font><b/><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts><fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills><borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs><cellXfs count=\"2\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/><xf numFmtId=\"0\" fontId=\"1\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyFont=\"1\"/></cellXfs></styleSheet>";
        return Zip(files);
    }

    /// A one-sheet workbook; the first row is bold (headings).
    public static byte[] Sheet(string name, IReadOnlyList<string[]> rows)
    {
        var x = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><cols><col min=\"1\" max=\"1\" width=\"28\" customWidth=\"1\"/><col min=\"2\" max=\"8\" width=\"34\" customWidth=\"1\"/></cols><sheetData>");
        for (int r = 0; r < rows.Count; r++)
        {
            x.Append($"<row r=\"{r + 1}\">");
            for (int c = 0; c < rows[r].Length; c++)
                x.Append($"<c r=\"{ColName(c)}{r + 1}\" t=\"inlineStr\"{(r == 0 ? " s=\"1\"" : "")}><is><t xml:space=\"preserve\">{Esc(rows[r][c] ?? "")}</t></is></c>");
            x.Append("</row>");
        }
        x.Append("</sheetData></worksheet>");
        string sheetName = Esc(name.Length > 31 ? name[..31] : name);
        var files = new Dictionary<string, string>
        {
            ["[Content_Types].xml"] = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/><Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/><Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/></Types>",
            ["_rels/.rels"] = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>",
            ["xl/workbook.xml"] = $"<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets><sheet name=\"{sheetName}\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>",
            ["xl/_rels/workbook.xml.rels"] = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/><Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/></Relationships>",
            ["xl/styles.xml"] = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><fonts count=\"2\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font><font><b/><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts><fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills><borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs><cellXfs count=\"2\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/><xf numFmtId=\"0\" fontId=\"1\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyFont=\"1\"/></cellXfs></styleSheet>",
            ["xl/worksheets/sheet1.xml"] = x.ToString(),
        };
        return Zip(files);
    }

    /// Comma-separated values with quoting, UTF-8 with a byte-order mark so Excel reads accents correctly.
    public static byte[] Csv(IReadOnlyList<string[]> rows)
    {
        var sb = new StringBuilder();
        foreach (var r in rows)
            sb.AppendLine(string.Join(",", r.Select(c => (c ?? "").IndexOfAny([',', '"', '\n', '\r']) >= 0 ? "\"" + c!.Replace("\"", "\"\"") + "\"" : c ?? "")));
        return [.. Encoding.UTF8.GetPreamble(), .. Encoding.UTF8.GetBytes(sb.ToString())];
    }

    private static bool Number(string s, out double v)
    {
        var t = s.Trim().Replace(",", "");
        if (t.Length == 0 || t.Length > 18 || (t.Length > 1 && t[0] == '0' && t[1] != '.')) { v = 0; return false; }
        return double.TryParse(t, NumberStyles.Float, CultureInfo.InvariantCulture, out v);
    }

    private static string ColName(int i)
    {
        var s = "";
        i++;
        while (i > 0) { int m = (i - 1) % 26; s = (char)('A' + m) + s; i = (i - 1) / 26; }
        return s;
    }

    private static string Esc(string s)
    {
        var clean = new string([.. s.Where(c => c == '\t' || c >= ' ' && !char.IsSurrogate(c) || char.IsSurrogate(c))]);
        return SecurityElement.Escape(clean) ?? "";
    }

    private static byte[] Zip(Dictionary<string, string> files)
    {
        using var ms = new MemoryStream();
        using (var zip = new ZipArchive(ms, ZipArchiveMode.Create, true))
        {
            foreach (var (name, content) in files)
            {
                var e = zip.CreateEntry(name, CompressionLevel.Optimal);
                using var w = new StreamWriter(e.Open(), new UTF8Encoding(false));
                w.Write(content);
            }
        }
        return ms.ToArray();
    }

    // ---------- Plain text ----------

    public static async Task<string> ToTextAsync(PdfDoc doc)
    {
        var sb = new StringBuilder();
        for (int i = 0; i < doc.PageCount; i++)
        {
            if (i > 0) sb.Append("\r\n\f\r\n");
            sb.Append(await doc.PageTextAsync(i));
        }
        return sb.ToString();
    }
}

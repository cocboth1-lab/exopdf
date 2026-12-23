using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Net;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Xml.Linq;
using SharpCompress.Archives;

namespace ExoPdf.Pdf;

public enum BookFormat { Pdf, Epub, Comic }

/// eBooks and comic books: what a file is, reading it, and turning it into a PDF.
public static class Books
{
    public static readonly string[] Extensions = [".epub", ".cbz", ".cbr", ".cb7", ".cbt"];

    public static bool IsBookFile(string path) => Extensions.Contains(Path.GetExtension(path).ToLowerInvariant());

    /// By content first (zip, rar, 7z, tar, PDF signatures), name second.
    public static BookFormat? Detect(string path)
    {
        byte[] head = new byte[300];
        int n;
        using (var f = File.OpenRead(path)) n = f.Read(head, 0, head.Length);
        bool Sig(int at, params byte[] s) => n >= at + s.Length && s.Select((b, i) => head[at + i] == b).All(x => x);
        string ext = Path.GetExtension(path).ToLowerInvariant();
        if (Sig(0, (byte)'%', (byte)'P', (byte)'D', (byte)'F')) return BookFormat.Pdf;
        if (Sig(0, 0x50, 0x4B, 0x03, 0x04))
        {
            if (ext == ".epub") return BookFormat.Epub;
            try { using var z = ZipFile.OpenRead(path); return z.GetEntry("META-INF/container.xml") != null ? BookFormat.Epub : BookFormat.Comic; }
            catch { return null; }
        }
        if (Sig(0, (byte)'R', (byte)'a', (byte)'r', (byte)'!') || Sig(0, 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C)
            || Sig(257, (byte)'u', (byte)'s', (byte)'t', (byte)'a', (byte)'r')) return BookFormat.Comic;
        return ext switch { ".pdf" => BookFormat.Pdf, ".epub" => BookFormat.Epub, ".cbz" or ".cbr" or ".cb7" or ".cbt" => BookFormat.Comic, _ => null };
    }

    /// "p2" before "p10", ignoring case.
    public static int NaturalCompare(string? a, string? b)
    {
        var ra = Regex.Matches((a ?? "").ToLowerInvariant(), @"\d+|\D+").Select(m => m.Value).ToList();
        var rb = Regex.Matches((b ?? "").ToLowerInvariant(), @"\d+|\D+").Select(m => m.Value).ToList();
        for (int i = 0; i < Math.Min(ra.Count, rb.Count); i++)
        {
            string x = ra[i], y = rb[i];
            int c = char.IsDigit(x[0]) && char.IsDigit(y[0])
                ? (System.Numerics.BigInteger.Parse(x).CompareTo(System.Numerics.BigInteger.Parse(y)) is var k && k != 0 ? k : x.Length - y.Length)
                : string.CompareOrdinal(x, y);
            if (c != 0) return c;
        }
        return ra.Count - rb.Count;
    }

    public static readonly Comparer<string> Natural = Comparer<string>.Create(NaturalCompare);

    internal static bool IsPage(string name)
    {
        var n = name.Replace('\\', '/');
        if (n.EndsWith('/') || n.StartsWith("__MACOSX/") || Path.GetFileName(n).StartsWith('.')) return false;
        return Path.GetExtension(n).ToLowerInvariant() is ".jpg" or ".jpeg" or ".png" or ".webp" or ".gif" or ".bmp";
    }

    /// One page per picture, through the same engine as Images to PDF.
    public static async Task<byte[]> ComicToPdfAsync(ComicBook comic, Action<string>? progress = null)
    {
        if (comic.Pages.Count == 0) throw new InvalidDataException("This comic has no pages.");
        string dir = Path.Combine(Path.GetTempPath(), "ExoPdf-comic-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(dir);
        try
        {
            var files = new List<string>();
            for (int i = 0; i < comic.Pages.Count; i++)
            {
                progress?.Invoke($"Page {i + 1} of {comic.Pages.Count}");
                string f = Path.Combine(dir, $"{i:D5}{Path.GetExtension(comic.Pages[i])}");
                await File.WriteAllBytesAsync(f, comic.Read(i));
                files.Add(f);
            }
            return await PdfTools.ImagesToPdfAsync(files);
        }
        finally { try { Directory.Delete(dir, true); } catch { } }
    }
}

/// The page pictures of a comic archive (CBZ, CBR including RAR 5, CB7, CBT) in reading order.
public sealed class ComicBook : IDisposable
{
    private readonly IArchive _archive;
    private readonly Dictionary<string, IArchiveEntry> _entries;
    private readonly Dictionary<int, byte[]> _cache = new();
    public IReadOnlyList<string> Pages { get; }

    private ComicBook(IArchive a)
    {
        _archive = a;
        _entries = a.Entries.Where(e => !e.IsDirectory && e.Key != null && Books.IsPage(e.Key))
            .GroupBy(e => e.Key!.Replace('\\', '/')).ToDictionary(g => g.Key, g => g.First());
        Pages = _entries.Keys.OrderBy(k => k, Books.Natural).ToList();
    }

    public static ComicBook Open(string path) => new(ArchiveFactory.Open(path));
    public static ComicBook Open(Stream s) => new(ArchiveFactory.Open(s));

    public byte[] Read(int index)
    {
        lock (_cache)
        {
            if (_cache.TryGetValue(index, out var b)) return b;
            using var s = _entries[Pages[index]].OpenEntryStream();
            using var ms = new MemoryStream();
            s.CopyTo(ms);
            b = ms.ToArray();
            if (_cache.Count > 12) _cache.Clear();
            _cache[index] = b;
            return b;
        }
    }

    public void Dispose() => _archive.Dispose();
}

/// A DRM-free EPUB: title, author, chapters in reading order, files inside.
public sealed class EpubBook : IDisposable
{
    private readonly ZipArchive _zip;
    public string? Title { get; }
    public string? Author { get; }
    public IReadOnlyList<string> Chapters { get; }

    private EpubBook(ZipArchive zip)
    {
        _zip = zip;
        var container = XDocument.Load(EntryStream("META-INF/container.xml") ?? throw new InvalidDataException("Not an EPUB: no container.xml"));
        string opfPath = container.Descendants().FirstOrDefault(e => e.Name.LocalName == "rootfile")?.Attribute("full-path")?.Value
            ?? throw new InvalidDataException("Not an EPUB: no package file");
        var opf = XDocument.Load(EntryStream(opfPath) ?? throw new InvalidDataException("Not an EPUB: package file missing"));
        string? First(string tag) => opf.Descendants().FirstOrDefault(e => e.Name.LocalName == tag)?.Value.Trim() is { Length: > 0 } v ? v : null;
        Title = First("title");
        Author = First("creator");
        var manifest = opf.Descendants().Where(e => e.Name.LocalName == "item")
            .Select(e => (Id: (string?)e.Attribute("id"), Href: (string?)e.Attribute("href"), Type: (string?)e.Attribute("media-type")))
            .Where(x => x.Id != null && x.Href != null).GroupBy(x => x.Id!).ToDictionary(g => g.Key, g => g.First());
        Chapters = opf.Descendants().Where(e => e.Name.LocalName == "itemref" && (string?)e.Attribute("linear") != "no")
            .Select(e => (string?)e.Attribute("idref")).Where(id => id != null && manifest.ContainsKey(id!))
            .Select(id => manifest[id!]).Where(m => m.Type?.Contains("html") == true)
            .Select(m => Resolve(opfPath, m.Href!)).ToList();
    }

    public static EpubBook Open(string path) => new(ZipFile.OpenRead(path));
    public static EpubBook Open(Stream s) => new(new ZipArchive(s, ZipArchiveMode.Read));

    private Stream? EntryStream(string path) => _zip.GetEntry(path)?.Open();

    public byte[]? Resource(string path)
    {
        using var s = EntryStream(path);
        if (s == null) return null;
        using var ms = new MemoryStream();
        s.CopyTo(ms);
        return ms.ToArray();
    }

    public string Text(string path) => Resource(path) is { } b ? Encoding.UTF8.GetString(b) : "";

    /// <paramref name="href"/> as written in <paramref name="from"/>, as a path inside the archive.
    public static string Resolve(string from, string href)
    {
        string clean = WebUtility.UrlDecode(href.Split('#')[0].Split('?')[0]);
        if (clean.StartsWith('/')) return clean.TrimStart('/');
        var parts = from.Contains('/') ? from[..from.LastIndexOf('/')].Split('/', StringSplitOptions.RemoveEmptyEntries).ToList() : new List<string>();
        foreach (var p in clean.Split('/'))
        {
            if (p is "" or ".") continue;
            if (p == "..") { if (parts.Count > 0) parts.RemoveAt(parts.Count - 1); }
            else parts.Add(p);
        }
        return string.Join('/', parts);
    }

    /// Unpacks the book into <paramref name="dir"/> and writes one page with every chapter in reading order,
    /// pictures and style sheets linked from where they were unpacked. Returns that page's path.
    public string WriteReadingPage(string dir)
    {
        Directory.CreateDirectory(dir);
        string root = Path.GetFullPath(dir) + Path.DirectorySeparatorChar;
        foreach (var e in _zip.Entries)
        {
            if (string.IsNullOrEmpty(e.Name)) continue;
            string target = Path.GetFullPath(Path.Combine(dir, e.FullName));
            if (!target.StartsWith(root, StringComparison.OrdinalIgnoreCase)) continue;   // no paths outside the folder
            Directory.CreateDirectory(Path.GetDirectoryName(target)!);
            e.ExtractToFile(target, true);
        }
        var css = new List<string>();
        var body = new StringBuilder();
        body.Append("<section class=\"exo-title\"><h1>").Append(WebUtility.HtmlEncode(Title ?? "Untitled")).Append("</h1>");
        if (Author != null) body.Append("<p>").Append(WebUtility.HtmlEncode(Author)).Append("</p>");
        body.Append("</section>");
        foreach (var ch in Chapters)
        {
            string html = Text(ch);
            foreach (Match m in Regex.Matches(html, "<link[^>]+href=\"([^\"]+\\.css)\"", RegexOptions.IgnoreCase))
            {
                string c = Resolve(ch, m.Groups[1].Value);
                if (!css.Contains(c)) css.Add(c);
            }
            var bm = Regex.Match(html, "<body[^>]*>(.*)</body>", RegexOptions.IgnoreCase | RegexOptions.Singleline);
            string inner = bm.Success ? bm.Groups[1].Value : html;
            inner = Regex.Replace(inner, "<script\\b.*?</script>", "", RegexOptions.IgnoreCase | RegexOptions.Singleline);
            inner = Regex.Replace(inner, "\\b(src|href|xlink:href)=\"([^\"]*)\"", m =>
            {
                string v = m.Groups[2].Value;
                if (v.Length == 0 || v.StartsWith('#') || Regex.IsMatch(v, "^[a-zA-Z][a-zA-Z0-9+.-]*:")) return m.Value;
                return $"{m.Groups[1].Value}=\"{string.Join('/', Resolve(ch, v).Split('/').Select(Uri.EscapeDataString))}\"";
            }, RegexOptions.IgnoreCase);
            body.Append("<section class=\"exo-chapter\">").Append(inner).Append("</section>");
        }
        var page = new StringBuilder("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>")
            .Append(WebUtility.HtmlEncode(Title ?? "Book")).Append("</title>");
        foreach (var c in css) page.Append("<link rel=\"stylesheet\" href=\"").Append(string.Join('/', c.Split('/').Select(Uri.EscapeDataString))).Append("\">");
        page.Append("<style>")
            .Append("html{font-size:var(--exo-size,18px)}body{max-width:40em;margin:0 auto;padding:2em 1.5em;font-family:Georgia,'Times New Roman',serif;line-height:1.55;color:#1b1d22;background:#fff}")
            .Append("img,svg{max-width:100%;height:auto}.exo-title{text-align:center;padding:30vh 0 0}.exo-chapter{break-before:page}")
            .Append("@page{size:A5;margin:16mm}@media print{html{font-size:11pt}body{max-width:none;padding:0}.exo-title{padding-top:35%}}")
            .Append("</style></head><body>").Append(body).Append("</body></html>");
        string file = Path.Combine(dir, "__exopdf_reading.html");
        File.WriteAllText(file, page.ToString());
        return file;
    }

    public void Dispose() => _zip.Dispose();
}

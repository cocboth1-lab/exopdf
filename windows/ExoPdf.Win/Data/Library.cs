using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using System.Threading.Tasks;
using ExoPdf.Pdf;
using ExoPdf.UI;

namespace ExoPdf.Data;

public sealed record SearchHit(string Name, string Detail, string Path, int Page)
{
    public override string ToString() => $"{Name}, {Detail}";
}

/// Keeps a thumbnail and the plain text of every opened file, so search can look inside documents.
public static class Library
{
    private const char PageBreak = '\f';

    public static async Task Index(PdfDoc doc)
    {
        try
        {
            var (w, h) = doc.Sizes.Count > 0 ? doc.Sizes[0] : (595, 842);
            int tw = 220, th = (int)Math.Round(tw * h / Math.Max(1, w));
            var img = await doc.RenderAsync(0, tw, Math.Clamp(th, 40, 600));
            if (img != null) await Bitmaps.SavePng(img, Store.ThumbPath(doc.Path));

            var sb = new StringBuilder();
            for (int i = 0; i < doc.PageCount && sb.Length < 4_000_000; i++)
            {
                if (i > 0) sb.Append(PageBreak);
                sb.Append((await doc.PageTextAsync(i)).Replace(PageBreak, ' '));
            }
            await File.WriteAllTextAsync(Store.TextPath(doc.Path), sb.ToString());
            App.Main?.DispatcherQueue.TryEnqueue(() => Store.Save());
        }
        catch { /* indexing is a nicety; opening still works */ }
    }

    public static List<SearchHit> Search(string query)
    {
        var q = query.Trim();
        var hits = new List<SearchHit>();
        if (q.Length == 0) return hits;
        foreach (var r in Store.State.Recents)
        {
            if (r.Name.Contains(q, StringComparison.OrdinalIgnoreCase))
                hits.Add(new SearchHit(r.Name, $"{Fmt.Pages(r.Pages)}, {Path.GetDirectoryName(r.Path)}", r.Path, -1));
        }
        if (q.Length >= 2)
        {
            foreach (var r in Store.State.Recents)
            {
                var tp = Store.TextPath(r.Path);
                if (!File.Exists(tp)) continue;
                string text;
                try { text = File.ReadAllText(tp); } catch { continue; }
                int at = text.IndexOf(q, StringComparison.OrdinalIgnoreCase);
                if (at < 0) continue;
                int page = text.AsSpan(0, at).Count(PageBreak);
                hits.Add(new SearchHit(r.Name, $"Page {page + 1}: {Snippet(text, at, q.Length)}", r.Path, page));
                if (hits.Count >= 12) break;
            }
        }
        return hits.Take(12).ToList();
    }

    private static string Snippet(string text, int at, int len)
    {
        int s = Math.Max(0, at - 30), e = Math.Min(text.Length, at + len + 50);
        var sn = text[s..e].Replace(PageBreak, ' ').Replace('\r', ' ').Replace('\n', ' ');
        while (sn.Contains("  ")) sn = sn.Replace("  ", " ");
        return (s > 0 ? "…" : "") + sn.Trim() + (e < text.Length ? "…" : "");
    }
}

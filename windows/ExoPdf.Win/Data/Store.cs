using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace ExoPdf.Data;

public sealed class Recent
{
    public string Path { get; set; } = "";
    public string Name { get; set; } = "";
    public int Pages { get; set; }
    public long Size { get; set; }
    public DateTime Opened { get; set; }
    public bool Starred { get; set; }
    public int LastPage { get; set; }
    [System.Text.Json.Serialization.JsonIgnore] public string Key => Store.KeyFor(Path);
}

public sealed class State
{
    public List<Recent> Recents { get; set; } = [];
    /// "system", "light" or "dark", same values as the phone app.
    public string Appearance { get; set; } = "system";
    /// Saved signature and initials, kept on this PC only.
    public List<SavedSign> Signs { get; set; } = [];
    /// Stamps the person made: words and a colour, or a small picture (JPEG, base64).
    public List<SavedStamp> Stamps { get; set; } = [];
    /// eBook text size, in pixels.
    public double BookTextSize { get; set; } = 18;
}

public sealed class SavedStamp
{
    public string Text { get; set; } = "";
    public uint Rgba { get; set; } = 0x3346F0FF;
    public string? Jpeg { get; set; }
    public double Aspect { get; set; } = 1;
    /// Transparency of a picture stamp: zlib-compressed, one byte per pixel; null when the picture is opaque.
    public string? Alpha { get; set; }
    public int PixelWidth { get; set; }
    public int PixelHeight { get; set; }

    public ExoPdf.Pdf.Imaging.Pixels? Mask()
    {
        if (Alpha == null || PixelWidth <= 0 || PixelHeight <= 0) return null;
        using var src = new System.IO.MemoryStream(Convert.FromBase64String(Alpha));
        using var z = new System.IO.Compression.ZLibStream(src, System.IO.Compression.CompressionMode.Decompress);
        using var dst = new System.IO.MemoryStream();
        z.CopyTo(dst);
        var a = dst.ToArray();
        return a.Length == PixelWidth * PixelHeight ? new ExoPdf.Pdf.Imaging.Pixels(PixelWidth, PixelHeight, [], a) : null;
    }
}

/// A signature drawn as strokes (points scaled to a 0..1 box of the given aspect) or typed in a script font.
public sealed class SavedSign
{
    public string Kind { get; set; } = "sign";   // "sign" or "initials"
    public List<List<double[]>> Strokes { get; set; } = [];
    public double Aspect { get; set; } = 3;      // width / height
    public string? Typed { get; set; }
}

/// Everything ExoPdf remembers lives in %LOCALAPPDATA%\ExoPdf. Nothing leaves this PC.
public static class Store
{
    public static readonly string Root = System.IO.Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "ExoPdf");
    public static readonly string Thumbs = System.IO.Path.Combine(Root, "thumbs");
    public static readonly string Texts = System.IO.Path.Combine(Root, "text");
    private static readonly string StateFile = System.IO.Path.Combine(Root, "state.json");
    private static readonly JsonSerializerOptions Json = new() { WriteIndented = true };

    public static State State { get; private set; } = new();
    public static event Action? Changed;

    public static void Load()
    {
        Directory.CreateDirectory(Thumbs);
        Directory.CreateDirectory(Texts);
        try
        {
            if (File.Exists(StateFile))
                State = JsonSerializer.Deserialize<State>(File.ReadAllText(StateFile), Json) ?? new();
        }
        catch { State = new(); }
    }

    public static void Save()
    {
        try
        {
            var tmp = StateFile + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(State, Json));
            File.Move(tmp, StateFile, true);
        }
        catch { /* a failed save only loses the recents list */ }
        Changed?.Invoke();
    }

    public static string KeyFor(string path) =>
        Convert.ToHexString(SHA1.HashData(Encoding.UTF8.GetBytes(path.ToLowerInvariant())))[..16];

    public static string ThumbPath(string path) => System.IO.Path.Combine(Thumbs, KeyFor(path) + ".png");
    public static string TextPath(string path) => System.IO.Path.Combine(Texts, KeyFor(path) + ".txt");

    public static Recent? Find(string path) =>
        State.Recents.FirstOrDefault(r => string.Equals(r.Path, path, StringComparison.OrdinalIgnoreCase));

    public static Recent Touch(string path, int pages, long size)
    {
        var r = Find(path);
        if (r == null)
        {
            r = new Recent { Path = path };
            State.Recents.Insert(0, r);
        }
        else
        {
            State.Recents.Remove(r);
            State.Recents.Insert(0, r);
        }
        r.Name = System.IO.Path.GetFileName(path);
        r.Pages = pages;
        r.Size = size;
        r.Opened = DateTime.Now;
        if (State.Recents.Count > 200) State.Recents.RemoveRange(200, State.Recents.Count - 200);
        Save();
        return r;
    }

    public static void Forget(Recent r)
    {
        State.Recents.Remove(r);
        TryDelete(ThumbPath(r.Path));
        TryDelete(TextPath(r.Path));
        Save();
    }

    private static void TryDelete(string p) { try { File.Delete(p); } catch { } }
}

using System;
using System.IO;
using System.Runtime.InteropServices.WindowsRuntime;
using System.Threading.Tasks;
using Windows.Graphics.Imaging;
using Windows.Storage.Streams;

namespace ExoPdf.Pdf;

/// Image decode/encode through Windows' own codecs (JPEG, PNG, BMP, GIF, TIFF, HEIC and WebP when installed).
public static class Imaging
{
    /// Decoded pixels. <see cref="Alpha"/> holds one transparency byte per pixel, or null when the image is fully opaque.
    public sealed record Pixels(int Width, int Height, byte[] Bgra, byte[]? Alpha = null);

    /// Decodes an image file upright (EXIF orientation applied), flattened onto white.
    /// With <paramref name="keepAlpha"/>, a transparent image keeps its transparency in <see cref="Pixels.Alpha"/>
    /// and its colours unflattened, so edges don't pick up a white fringe.
    public static async Task<Pixels> DecodeAsync(byte[] bytes, int maxSide = 0, bool keepAlpha = false)
    {
        using var mem = new InMemoryRandomAccessStream();
        await mem.WriteAsync(bytes.AsBuffer());
        mem.Seek(0);
        var dec = await BitmapDecoder.CreateAsync(mem);
        uint w = dec.OrientedPixelWidth, h = dec.OrientedPixelHeight;
        var t = new BitmapTransform();
        if (maxSide > 0 && Math.Max(w, h) > maxSide)
        {
            double k = maxSide / (double)Math.Max(w, h);
            // Scaled sizes refer to the decoded frame before orientation.
            t.ScaledWidth = (uint)Math.Max(1, Math.Round(dec.PixelWidth * k));
            t.ScaledHeight = (uint)Math.Max(1, Math.Round(dec.PixelHeight * k));
            t.InterpolationMode = BitmapInterpolationMode.Fant;
            w = (uint)Math.Max(1, Math.Round(w * k)); h = (uint)Math.Max(1, Math.Round(h * k));
        }
        var data = await dec.GetPixelDataAsync(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Straight, t,
            ExifOrientationMode.RespectExifOrientation, ColorManagementMode.ColorManageToSRgb);
        var px = data.DetachPixelData();
        byte[]? alpha = null;
        if (keepAlpha)
        {
            for (int i = 3; i < px.Length; i += 4) if (px[i] != 255) { alpha = new byte[px.Length / 4]; break; }
            if (alpha != null)
            {
                for (int i = 0, k = 0; i < px.Length; i += 4, k++)
                {
                    alpha[k] = px[i + 3];
                    // Fully clear pixels carry no colour; white keeps the JPEG clean around them.
                    if (px[i + 3] == 0) { px[i] = px[i + 1] = px[i + 2] = 255; }
                    px[i + 3] = 255;
                }
                return new Pixels((int)w, (int)h, px, alpha);
            }
        }
        for (int i = 0; i < px.Length; i += 4)
        {
            int a = px[i + 3];
            if (a == 255) continue;
            px[i] = (byte)((px[i] * a + 255 * (255 - a)) / 255);
            px[i + 1] = (byte)((px[i + 1] * a + 255 * (255 - a)) / 255);
            px[i + 2] = (byte)((px[i + 2] * a + 255 * (255 - a)) / 255);
            px[i + 3] = 255;
        }
        return new Pixels((int)w, (int)h, px);
    }

    /// zlib-compressed bytes, as a PDF FlateDecode stream wants them.
    public static byte[] Deflate(byte[] data)
    {
        using var ms = new MemoryStream();
        using (var z = new System.IO.Compression.ZLibStream(ms, System.IO.Compression.CompressionLevel.Optimal, leaveOpen: true)) z.Write(data);
        return ms.ToArray();
    }

    public static async Task<byte[]> JpegAsync(Pixels p, double quality = 0.88, int maxSide = 0)
    {
        using var mem = new InMemoryRandomAccessStream();
        var props = new BitmapPropertySet { { "ImageQuality", new BitmapTypedValue(quality, Windows.Foundation.PropertyType.Single) } };
        var enc = await BitmapEncoder.CreateAsync(BitmapEncoder.JpegEncoderId, mem, props);
        enc.SetPixelData(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Ignore, (uint)p.Width, (uint)p.Height, 96, 96, p.Bgra);
        if (maxSide > 0 && Math.Max(p.Width, p.Height) > maxSide)
        {
            double k = maxSide / (double)Math.Max(p.Width, p.Height);
            enc.BitmapTransform.ScaledWidth = (uint)Math.Max(1, Math.Round(p.Width * k));
            enc.BitmapTransform.ScaledHeight = (uint)Math.Max(1, Math.Round(p.Height * k));
            enc.BitmapTransform.InterpolationMode = BitmapInterpolationMode.Fant;
        }
        await enc.FlushAsync();
        var bytes = new byte[mem.Size];
        mem.Seek(0);
        await mem.ReadAsync(bytes.AsBuffer(), (uint)bytes.Length, InputStreamOptions.None);
        return bytes;
    }

    public static async Task<byte[]> PngAsync(PageImage img)
    {
        using var mem = new InMemoryRandomAccessStream();
        var enc = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, mem);
        enc.SetPixelData(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Ignore, (uint)img.Width, (uint)img.Height, 96, 96, img.Pixels);
        await enc.FlushAsync();
        var bytes = new byte[mem.Size];
        mem.Seek(0);
        await mem.ReadAsync(bytes.AsBuffer(), (uint)bytes.Length, InputStreamOptions.None);
        return bytes;
    }

    public static bool IsImageFile(string path) => Path.GetExtension(path).ToLowerInvariant() is
        ".jpg" or ".jpeg" or ".png" or ".bmp" or ".gif" or ".tif" or ".tiff" or ".heic" or ".heif" or ".webp" or ".jfif";
}

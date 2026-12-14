using System;
using System.Collections.Generic;
using System.Linq;
using System.Runtime.InteropServices.WindowsRuntime;
using System.Threading.Tasks;
using Windows.Graphics.Imaging;
using Windows.Media.Ocr;

namespace ExoPdf.Pdf;

/// Offline text recognition with the OCR engine built into Windows. Nothing is uploaded.
public static class Ocr
{
    public sealed record Line(List<PdfDoc.OcrWord> Words, DRect Box, double Height)
    {
        public string Text => string.Join(" ", Words.Select(w => w.Text));
    }

    private static OcrEngine? _engine;

    public static OcrEngine? Engine => _engine ??= OcrEngine.TryCreateFromUserProfileLanguages();

    public static string LanguageName => Engine?.RecognizerLanguage.DisplayName ?? "";

    /// Reads one page. Coordinates come back in device points, like the rest of the editor.
    public static async Task<List<Line>> ReadPageAsync(PdfDoc doc, int index)
    {
        var engine = Engine ?? throw new InvalidOperationException(
            "Windows has no text recognition language installed. Add one in Settings > Time & language > Language & region (Optical character recognition).");
        var (w, h) = doc.Sizes[index];
        double k = Math.Min(300.0 / 72, Math.Min(OcrEngine.MaxImageDimension, 4200) / Math.Max(w, h));
        var img = await doc.RenderAsync(index, (int)(w * k), (int)(h * k)) ?? throw new InvalidOperationException("The page couldn't be drawn for reading.");
        using var sb = SoftwareBitmap.CreateCopyFromBuffer(img.Pixels.AsBuffer(), BitmapPixelFormat.Bgra8, img.Width, img.Height, BitmapAlphaMode.Premultiplied);
        var result = await engine.RecognizeAsync(sb);
        var lines = new List<Line>();
        foreach (var l in result.Lines)
        {
            var words = new List<PdfDoc.OcrWord>();
            double height = l.Words.Count == 0 ? 0 : l.Words.Max(x => x.BoundingRect.Height) / k;
            DRect? box = null;
            foreach (var wd in l.Words)
            {
                var r = new DRect(wd.BoundingRect.X / k, wd.BoundingRect.Y / k, wd.BoundingRect.Width / k, wd.BoundingRect.Height / k);
                words.Add(new PdfDoc.OcrWord(wd.Text, r, height));
                box = box == null ? r : box.Value.Union(r);
            }
            if (box != null) lines.Add(new Line(words, box.Value, height));
        }
        return lines;
    }
}

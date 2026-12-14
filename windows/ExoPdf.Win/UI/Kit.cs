using System;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices.WindowsRuntime;
using System.Threading.Tasks;
using ExoPdf.Pdf;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.Graphics.Imaging;
using Windows.Storage.Streams;

namespace ExoPdf.UI;

public static class Theme
{
    /// Resolves a themed brush for the theme <paramref name="scope"/> is actually showing.
    public static Brush Brush(FrameworkElement scope, string key)
    {
        string theme = scope.ActualTheme == ElementTheme.Dark ? "Dark" : "Light";
        var res = Application.Current.Resources;
        foreach (var md in res.MergedDictionaries.Reverse())
        {
            if (md.ThemeDictionaries.TryGetValue(theme, out var d) && d is ResourceDictionary rd && rd.TryGetValue(key, out var v) && v is Brush b)
                return b;
            if (md.TryGetValue(key, out var plain) && plain is Brush pb) return pb;
        }
        return new SolidColorBrush(Microsoft.UI.Colors.Magenta);
    }

    public static Windows.UI.Color Color(FrameworkElement scope, string key)
    {
        string theme = scope.ActualTheme == ElementTheme.Dark ? "Dark" : "Light";
        foreach (var md in Application.Current.Resources.MergedDictionaries.Reverse())
            if (md.ThemeDictionaries.TryGetValue(theme, out var d) && d is ResourceDictionary rd && rd.TryGetValue(key, out var v) && v is Windows.UI.Color c)
                return c;
        return Microsoft.UI.Colors.Magenta;
    }

    public static FontFamily Font(string key) => (FontFamily)Application.Current.Resources[key];

    public static FontIcon Icon(string glyph, double size = 18, string font = "Ph") =>
        new() { Glyph = glyph, FontSize = size, FontFamily = Font(font) };
}

public static class Fmt
{
    public static string Size(long bytes) => bytes switch
    {
        < 1024 => $"{bytes} B",
        < 1024 * 1024 => $"{bytes / 1024.0:0} KB",
        _ => $"{bytes / (1024.0 * 1024):0.0} MB",
    };

    public static string When(DateTime t)
    {
        var now = DateTime.Now;
        var span = now - t;
        if (span.TotalMinutes < 1) return "Just now";
        if (span.TotalMinutes < 60) return $"{(int)span.TotalMinutes} minute{((int)span.TotalMinutes == 1 ? "" : "s")} ago";
        if (t.Date == now.Date) return $"Today, {t:HH:mm}";
        if (t.Date == now.Date.AddDays(-1)) return "Yesterday";
        if (span.TotalDays < 7) return t.ToString("dddd");
        return t.Year == now.Year ? t.ToString("d MMM") : t.ToString("d MMM yyyy");
    }

    public static string Pages(int n) => n == 1 ? "1 page" : $"{n} pages";

    /// "A4, 210 × 297 mm" for a page size in points.
    public static string Paper(double w, double h)
    {
        double mmW = w / 72 * 25.4, mmH = h / 72 * 25.4;
        (string Name, double W, double H)[] known =
        [
            ("A3", 297, 420), ("A4", 210, 297), ("A5", 148, 210), ("Letter", 215.9, 279.4),
            ("Legal", 215.9, 355.6), ("Tabloid", 279.4, 431.8), ("B5", 176, 250),
        ];
        double a = Math.Min(mmW, mmH), b = Math.Max(mmW, mmH);
        var hit = known.FirstOrDefault(k => Math.Abs(k.W - a) < 2.5 && Math.Abs(k.H - b) < 2.5);
        string size = $"{mmW:0} × {mmH:0} mm";
        if (hit.Name == null) return size;
        return $"{hit.Name}{(mmW > mmH ? " landscape" : "")}, {size}";
    }
}

public static class Bitmaps
{
    public static WriteableBitmap ToBitmap(PageImage img)
    {
        var wb = new WriteableBitmap(img.Width, img.Height);
        using (var s = wb.PixelBuffer.AsStream()) s.Write(img.Pixels, 0, img.Pixels.Length);
        wb.Invalidate();
        return wb;
    }

    public static async Task SavePng(PageImage img, string path)
    {
        using var mem = new InMemoryRandomAccessStream();
        var enc = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, mem);
        enc.SetPixelData(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Ignore, (uint)img.Width, (uint)img.Height, 96, 96, img.Pixels);
        await enc.FlushAsync();
        var bytes = new byte[mem.Size];
        mem.Seek(0);
        await mem.ReadAsync(bytes.AsBuffer(), (uint)bytes.Length, InputStreamOptions.None);
        await File.WriteAllBytesAsync(path, bytes);
    }

    /// Loads an image file without the URI cache, so a refreshed thumbnail shows at once.
    public static BitmapImage? Load(string path)
    {
        if (!File.Exists(path)) return null;
        try
        {
            var bi = new BitmapImage();
            var bytes = File.ReadAllBytes(path);
            var mem = new InMemoryRandomAccessStream();
            mem.WriteAsync(bytes.AsBuffer()).AsTask().Wait();
            mem.Seek(0);
            bi.SetSource(mem);
            return bi;
        }
        catch { return null; }
    }
}

/// Document tabs in the title bar, drawn to match the approved concept.
public static class TabVisual
{
    public static Button Create(string name, Action select, Action close)
    {
        var icon = Theme.Icon(Ph.FilePdf, 15, "PhFill");
        icon.Foreground = (Brush)Application.Current.Resources["Signal"];
        var label = new TextBlock { Text = name, FontSize = 12.5, TextTrimming = TextTrimming.CharacterEllipsis, VerticalAlignment = VerticalAlignment.Center };
        var x = new Button
        {
            Style = (Style)Application.Current.Resources["Plain"],
            Width = 22, Height = 22, CornerRadius = new CornerRadius(5),
            Content = Theme.Icon(Ph.X, 12),
        };
        ToolTipService.SetToolTip(x, "Close (Ctrl W)");
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(x, $"Close {name}");
        x.Click += (_, _) => close();
        var grid = new Grid { ColumnSpacing = 9 };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.Children.Add(icon);
        Grid.SetColumn(label, 1); grid.Children.Add(label);
        Grid.SetColumn(x, 2); grid.Children.Add(x);

        var b = new Button
        {
            Style = (Style)Application.Current.Resources["Plain"],
            Height = 36, MinWidth = 150, MaxWidth = 230,
            Padding = new Thickness(12, 0, 6, 0),
            CornerRadius = new CornerRadius(8, 8, 0, 0),
            Content = grid,
            Tag = label,
            VerticalContentAlignment = VerticalAlignment.Center,
        };
        ToolTipService.SetToolTip(b, name);
        b.Click += (_, _) => select();
        b.PointerReleased += (_, e) =>
        {
            if (e.GetCurrentPoint(b).Properties.PointerUpdateKind == Microsoft.UI.Input.PointerUpdateKind.MiddleButtonReleased) close();
        };
        return b;
    }

    public static void Style(Button b, bool on, FrameworkElement scope)
    {
        b.Background = on ? Theme.Brush(scope, "WbBar") : new SolidColorBrush(Microsoft.UI.Colors.Transparent);
        b.Foreground = Theme.Brush(scope, on ? "WbText" : "WbMuted");
        b.BorderBrush = Theme.Brush(scope, "WbLine");
        b.BorderThickness = on && scope.ActualTheme != ElementTheme.Dark ? new Thickness(1, 1, 1, 0) : new Thickness(0);
        if (b.Tag is TextBlock t) t.FontWeight = on ? FontWeights.SemiBold : FontWeights.Normal;
    }
}

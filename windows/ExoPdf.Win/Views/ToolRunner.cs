using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using ExoPdf.Pdf;
using ExoPdf.UI;
using Windows.Storage.Pickers;

namespace ExoPdf.Views;

/// Runs the tools from the Tools page, the home quick actions and the editor's menus.
public sealed class ToolRunner(MainWindow host)
{
    private Microsoft.UI.Xaml.FrameworkElement Scope => host.Scope;

    // ---------- Pickers ----------

    public async Task<List<string>> PickFiles(bool multiple, params string[] types)
    {
        var picker = new FileOpenPicker { SuggestedStartLocation = PickerLocationId.DocumentsLibrary, ViewMode = PickerViewMode.List };
        foreach (var t in types) picker.FileTypeFilter.Add(t);
        WinRT.Interop.InitializeWithWindow.Initialize(picker, host.Hwnd);
        if (multiple) return [.. (await picker.PickMultipleFilesAsync()).Select(f => f.Path)];
        var one = await picker.PickSingleFileAsync();
        return one == null ? [] : [one.Path];
    }

    public Task<List<string>> PickPdfs(bool multiple = false) => PickFiles(multiple, ".pdf");

    public Task<List<string>> PickImages() => PickFiles(true, ".jpg", ".jpeg", ".png", ".bmp", ".gif", ".tif", ".tiff", ".heic", ".webp", ".jfif");

    public async Task<string?> SaveAs(string suggested, string ext, string label)
    {
        var picker = new FileSavePicker { SuggestedFileName = suggested, SuggestedStartLocation = PickerLocationId.DocumentsLibrary };
        picker.FileTypeChoices.Add(label, [ext]);
        WinRT.Interop.InitializeWithWindow.Initialize(picker, host.Hwnd);
        var f = await picker.PickSaveFileAsync();
        return f?.Path;
    }

    public async Task<string?> PickFolder()
    {
        var picker = new FolderPicker { SuggestedStartLocation = PickerLocationId.DocumentsLibrary };
        picker.FileTypeFilter.Add("*");
        WinRT.Interop.InitializeWithWindow.Initialize(picker, host.Hwnd);
        var f = await picker.PickSingleFolderAsync();
        return f?.Path;
    }

    private static string Base(string path) => Path.GetFileNameWithoutExtension(path);

    /// Opens a PDF for a tool (asking for its password if needed). The caller disposes it.
    public async Task<PdfDoc?> Load(string path)
    {
        string? pw = null;
        while (true)
        {
            try { return await PdfDoc.OpenAsync(path, pw); }
            catch (PasswordNeededException ex)
            {
                pw = await host.AskPassword(Path.GetFileName(path), ex.Wrong);
                if (pw == null) return null;
            }
            catch (Exception ex) when (ex is InvalidDataException or IOException or UnauthorizedAccessException)
            {
                host.Toast($"{Path.GetFileName(path)}: {ex.Message}");
                return null;
            }
        }
    }

    /// Picks a PDF, or uses the one given, and runs <paramref name="work"/> on it.
    private async Task WithPdf(PdfDoc? open, Func<PdfDoc, Task> work)
    {
        if (open != null) { await work(open); return; }
        var path = (await PickPdfs()).FirstOrDefault();
        if (path == null) return;
        using var doc = await Load(path);
        if (doc != null) await work(doc);
    }

    private async Task Write(string target, byte[] bytes, bool openPdf)
    {
        await File.WriteAllBytesAsync(target, bytes);
        if (openPdf) await host.OpenPath(target);
    }

    private async Task Guard(string what, Func<Task> work)
    {
        try { await work(); }
        catch (Exception ex) { host.Toast($"{what} didn't work: {ex.Message}"); }
        finally { host.SetBusy(null); }
    }

    // ---------- Tools ----------

    public Task NewBlank() => Guard("New blank PDF", async () =>
    {
        var target = await SaveAs("Untitled", ".pdf", "PDF");
        if (target == null) return;
        await Write(target, await PdfTools.BlankAsync(595.28, 841.89, 1), true);
        host.Toast("Made a blank A4 page. Add text with the Text tool, or add pages in Pages.");
    });

    public Task ImagesToPdf(IReadOnlyList<string>? given = null) => Guard("Images to PDF", async () =>
    {
        var files = given?.ToList() ?? await PickImages();
        if (files.Count == 0) return;
        host.SetBusy($"Making a PDF from {files.Count} image{(files.Count == 1 ? "" : "s")}");
        var bytes = await PdfTools.ImagesToPdfAsync(files);
        host.SetBusy(null);
        var target = await SaveAs(files.Count == 1 ? Base(files[0]) : "Images", ".pdf", "PDF");
        if (target == null) return;
        await Write(target, bytes, true);
    });

    /// Opens the book in its reader and asks where to save the PDF straight away.
    public Task BookToPdf() => Guard("eBook or comic to PDF", async () =>
    {
        var files = await PickFiles(false, Books.Extensions);
        if (files.Count == 0) return;
        new BookWindow(host, files[0], convertNow: true).Activate();
    });

    public async Task<List<Dialogs.MergeItem>> MergeItems(IEnumerable<string> paths)
    {
        var list = new List<Dialogs.MergeItem>();
        foreach (var p in paths)
        {
            using var d = await Load(p);
            if (d != null) list.Add(new Dialogs.MergeItem { Path = p, Password = d.Password, Pages = d.PageCount, Size = d.FileSize });
        }
        return list;
    }

    public Task Merge(PdfDoc? first = null) => Guard("Merge", async () =>
    {
        var start = new List<Dialogs.MergeItem>();
        if (first != null)
        {
            if (first.Dirty) { host.Toast("Save your changes first, then merge."); return; }
            start.Add(new Dialogs.MergeItem { Path = first.Path, Password = first.Password, Pages = first.PageCount, Size = first.FileSize });
        }
        else start = await MergeItems(await PickPdfs(true));
        if (first == null && start.Count == 0) return;
        var items = await Dialogs.Merge(Scope, start, async () => await MergeItems(await PickPdfs(true)));
        if (items == null) return;
        host.SetBusy($"Merging {items.Count} files");
        var bytes = await PdfTools.MergeAsync([.. items.Select(i => new PdfSource(i.Path, i.Password))]);
        host.SetBusy(null);
        var target = await SaveAs(Base(items[0].Path) + " merged", ".pdf", "PDF");
        if (target == null) return;
        await Write(target, bytes, true);
        host.Toast($"Merged {items.Count} files into {Path.GetFileName(target)}.");
    });

    public Task Split(PdfDoc? open = null) => Guard("Split", () => WithPdf(open, async doc =>
    {
        var groups = await Dialogs.Split(Scope, doc.PageCount);
        if (groups == null) return;
        var folder = await PickFolder();
        if (folder == null) return;
        host.SetBusy("Splitting");
        var name = Base(doc.Path);
        string? last = null;
        for (int i = 0; i < groups.Count; i++)
        {
            var g = groups[i];
            var bytes = await doc.ExtractAsync(g);
            string label = g.Length == 1 ? $"page {g[0] + 1}" : $"pages {g[0] + 1}-{g[^1] + 1}";
            last = PdfTools.FreeName(Path.Combine(folder, $"{name} {label}.pdf"));
            await File.WriteAllBytesAsync(last, bytes);
        }
        host.SetBusy(null);
        host.Toast($"Split into {groups.Count} files.");
        if (last != null) HomeView.ShowInFolder(last);
    }));

    public Task Compress(PdfDoc? open = null) => Guard("Compress", () => WithPdf(open, async doc =>
    {
        var opt = await Dialogs.Compress(Scope);
        if (opt == null) return;
        host.SetBusy("Compressing images");
        // Work on a copy so the open document and its undo history stay as they are.
        var copyBytes = await doc.BytesAsync();
        using var copy = PdfDoc.FromBytes(copyBytes, doc.Path, doc.Password);
        int changed = await PdfTools.CompressImagesAsync(copy, opt.Value.Quality, opt.Value.MaxSide);
        var bytes = await copy.BytesAsync();
        host.SetBusy(null);
        if (changed == 0 || bytes.Length >= doc.FileSize)
        {
            host.Toast("This PDF is already compact. There were no large photos to shrink.");
            return;
        }
        var target = await SaveAs(Base(doc.Path) + " compressed", ".pdf", "PDF");
        if (target == null) return;
        await Write(target, bytes, false);
        host.Toast($"Compressed from {Fmt.Size(doc.FileSize)} to {Fmt.Size(bytes.Length)}. Saved as {Path.GetFileName(target)}.");
    }));

    public Task Protect(PdfDoc? open = null) => Guard("Password", () => WithPdf(open, async doc =>
    {
        if (doc.Encrypted)
        {
            if (!await Dialogs.Confirm(Scope, "Remove the password?", $"{Path.GetFileName(doc.Path)} is protected. Save a copy that opens without a password?", "Save unprotected copy")) return;
            var plain = await doc.BytesAsync(3);
            var t = await SaveAs(Base(doc.Path) + " unlocked", ".pdf", "PDF");
            if (t == null) return;
            await Write(t, plain, false);
            host.Toast($"Saved {Path.GetFileName(t)} without a password.");
            return;
        }
        var choice = await Dialogs.Protect(Scope);
        if (choice == null) return;
        host.SetBusy("Encrypting");
        var src = await doc.BytesAsync(doc.Restricted ? 3u : 0u);
        var bytes = await Task.Run(() => PdfTools.Protect(src, choice.OpenPassword, choice.OwnerPassword, choice.Permissions));
        host.SetBusy(null);
        var target = await SaveAs(Base(doc.Path) + " protected", ".pdf", "PDF");
        if (target == null) return;
        await Write(target, bytes, false);
        host.Toast(choice.OpenPassword != null
            ? $"Saved {Path.GetFileName(target)} with a password (AES-256)."
            : $"Saved {Path.GetFileName(target)}. It opens freely, with the limits you chose.");
    }));

    public Task StripMetadata(PdfDoc? open = null) => Guard("Strip metadata", () => WithPdf(open, async doc =>
    {
        var src = await doc.BytesAsync(doc.Encrypted ? 3u : 0u);
        var bytes = await Task.Run(() => PdfTools.StripMetadata(src));
        var target = await SaveAs(Base(doc.Path) + " clean", ".pdf", "PDF");
        if (target == null) return;
        await Write(target, bytes, false);
        host.Toast("Saved a copy without title, author, dates or other hidden details.");
    }));

    public Task Repair() => Guard("Repair", () => WithPdf(null, async doc =>
    {
        var bytes = await doc.BytesAsync();
        var target = await SaveAs(Base(doc.Path) + " repaired", ".pdf", "PDF");
        if (target == null) return;
        await Write(target, bytes, true);
        host.Toast("Rebuilt the file's structure and saved it.");
    }));

    public Task ToOffice(bool excel, PdfDoc? open = null) => Guard(excel ? "Export to Excel" : "Export to Word", () => WithPdf(open, async doc =>
    {
        var progress = new Progress<string>(s => host.SetBusy(s));
        host.SetBusy("Reading the pages");
        var bytes = excel ? await Export.ToExcelAsync(doc, progress) : await Export.ToWordAsync(doc, progress);
        host.SetBusy(null);
        var target = await SaveAs(Base(doc.Path), excel ? ".xlsx" : ".docx", excel ? "Excel workbook" : "Word document");
        if (target == null) return;
        await File.WriteAllBytesAsync(target, bytes);
        host.Toast($"Saved {Path.GetFileName(target)}.");
        await Windows.System.Launcher.LaunchFileAsync(await Windows.Storage.StorageFile.GetFileFromPathAsync(target));
    }));

    public Task ToText(PdfDoc? open = null) => Guard("Export text", () => WithPdf(open, async doc =>
    {
        var text = await Export.ToTextAsync(doc);
        var target = await SaveAs(Base(doc.Path), ".txt", "Text");
        if (target == null) return;
        await File.WriteAllTextAsync(target, text);
        host.Toast($"Saved {Path.GetFileName(target)}.");
    }));

    public Task ToImages(PdfDoc? open = null) => Guard("Export images", () => WithPdf(open, async doc =>
    {
        var folder = await PickFolder();
        if (folder == null) return;
        var progress = new Progress<int>(i => host.SetBusy($"Saving page {i} of {doc.PageCount}"));
        host.SetBusy("Saving pages as images");
        int n = await PdfTools.PagesToPngAsync(doc, folder, Base(doc.Path), 200, progress);
        host.SetBusy(null);
        host.Toast($"Saved {n} page image{(n == 1 ? "" : "s")} (PNG, 200 dpi).");
        HomeView.ShowInFolder(Path.Combine(folder, $"{Base(doc.Path)} page 1.png"));
    }));

    public Task OfficeToPdf(IReadOnlyList<string>? given = null) => Guard("Convert to PDF", async () =>
    {
        if (!Office.HasAny)
        {
            host.Toast("Converting Word, Excel and PowerPoint files needs Microsoft Office on this PC, and it isn't installed.");
            return;
        }
        var types = new List<string>();
        foreach (var a in new[] { Office.App.Word, Office.App.Excel, Office.App.PowerPoint })
            if (Office.Has(a)) types.AddRange(a switch { Office.App.Word => Office.WordTypes, Office.App.Excel => Office.ExcelTypes, _ => Office.PowerPointTypes });
        var files = given?.ToList() ?? await PickFiles(true, [.. types]);
        if (files.Count == 0) return;
        string? last = null;
        int done = 0;
        foreach (var f in files)
        {
            var app = Office.AppFor(f);
            if (app == null) continue;
            if (!Office.Has(app.Value)) { host.Toast($"{Path.GetFileName(f)} needs Microsoft {Office.Name(app.Value)}, which isn't installed."); continue; }
            string target;
            if (files.Count == 1)
            {
                var t = await SaveAs(Base(f), ".pdf", "PDF");
                if (t == null) return;
                target = t;
            }
            else target = PdfTools.FreeName(Path.Combine(Path.GetDirectoryName(f)!, Base(f) + ".pdf"));
            host.SetBusy($"{Office.Name(app.Value)} is converting {Path.GetFileName(f)}");
            await Office.ConvertAsync(f, target);
            last = target;
            done++;
        }
        host.SetBusy(null);
        if (last == null) return;
        if (done == 1) await host.OpenPath(last);
        else { host.Toast($"Made {done} PDFs, next to the original files."); HomeView.ShowInFolder(last); }
    });

    /// Tools that work inside the editor: open a file first, then start the tool there.
    public async Task InEditor(string action)
    {
        var path = (await PickPdfs()).FirstOrDefault();
        if (path == null) return;
        var view = await host.OpenPath(path);
        view?.StartTool(action);
    }

    public Task Run(string key) => key switch
    {
        "new" => NewBlank(),
        "merge" => Merge(),
        "split" => Split(),
        "compress" => Compress(),
        "images" => ImagesToPdf(),
        "book" => BookToPdf(),
        "word" => ToOffice(false),
        "excel" => ToOffice(true),
        "text" => ToText(),
        "toimages" => ToImages(),
        "password" => Protect(),
        "strip" => StripMetadata(),
        "repair" => Repair(),
        "office" => OfficeToPdf(),
        _ => InEditor(key),   // ocr, redact, fill, sign, watermark, numbers, flatten, edit, annotate, pages, headerfooter, bates...
    };
}

using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;

namespace ExoPdf.Pdf;

/// Word, Excel and PowerPoint files to PDF, through Microsoft Office when it's installed on this PC.
/// Office does the layout, so the PDF looks exactly as the document does there. Without Office, this isn't offered.
public static class Office
{
    public enum App { Word, Excel, PowerPoint }

    public static readonly string[] WordTypes = [".docx", ".doc", ".docm", ".dotx", ".rtf", ".odt"];
    public static readonly string[] ExcelTypes = [".xlsx", ".xls", ".xlsm", ".xlsb", ".csv", ".ods"];
    public static readonly string[] PowerPointTypes = [".pptx", ".ppt", ".pptm", ".ppsx", ".odp"];

    public static App? AppFor(string path)
    {
        string ext = Path.GetExtension(path).ToLowerInvariant();
        if (Array.IndexOf(WordTypes, ext) >= 0) return App.Word;
        if (Array.IndexOf(ExcelTypes, ext) >= 0) return App.Excel;
        if (Array.IndexOf(PowerPointTypes, ext) >= 0) return App.PowerPoint;
        return null;
    }

    private static string ProgId(App a) => a switch { App.Word => "Word.Application", App.Excel => "Excel.Application", _ => "PowerPoint.Application" };

    public static bool Has(App a)
    {
        try { return Type.GetTypeFromProgID(ProgId(a)) != null; }
        catch { return false; }
    }

    public static bool HasAny => Has(App.Word) || Has(App.Excel) || Has(App.PowerPoint);

    public static string Name(App a) => a switch { App.Word => "Word", App.Excel => "Excel", _ => "PowerPoint" };

    /// Converts <paramref name="source"/> to a PDF at <paramref name="target"/>. Office runs hidden and is closed afterwards.
    public static Task ConvertAsync(string source, string target)
    {
        var app = AppFor(source) ?? throw new InvalidOperationException("That isn't a Word, Excel or PowerPoint file.");
        if (!Has(app)) throw new InvalidOperationException($"Microsoft {Name(app)} isn't installed on this PC, so ExoPdf can't convert this file.");
        var done = new TaskCompletionSource();
        // Office automation wants a single-threaded apartment.
        var t = new Thread(() =>
        {
            try { Run(app, Path.GetFullPath(source), Path.GetFullPath(target)); done.SetResult(); }
            catch (Exception ex) { done.SetException(Friendly(ex, app)); }
        });
        t.SetApartmentState(ApartmentState.STA);
        t.IsBackground = true;
        t.Start();
        return done.Task;
    }

    private static Exception Friendly(Exception ex, App app)
    {
        var inner = ex is System.Reflection.TargetInvocationException { InnerException: { } i } ? i : ex;
        string msg = inner.Message;
        if (msg.Contains("password", StringComparison.OrdinalIgnoreCase))
            return new InvalidOperationException("That file has a password. Open it in " + Name(app) + ", remove the password, then try again.");
        return new InvalidOperationException($"{Name(app)} couldn't convert it: {msg}");
    }

    private static void Run(App app, string source, string target)
    {
        var type = Type.GetTypeFromProgID(ProgId(app))!;
        dynamic office = Activator.CreateInstance(type)!;
        dynamic? file = null;
        try
        {
            switch (app)
            {
                case App.Word:
                    office.Visible = false;
                    office.DisplayAlerts = 0;   // wdAlertsNone
                    file = office.Documents.Open(source, false, true, false, "", "", false, "", "", 0, Type.Missing, false);
                    file.ExportAsFixedFormat(target, 17);   // wdExportFormatPDF
                    file.Close(false);
                    break;
                case App.Excel:
                    office.Visible = false;
                    office.DisplayAlerts = false;
                    office.AskToUpdateLinks = false;
                    file = office.Workbooks.Open(source, 0, true, Type.Missing, "", "", true, Type.Missing, Type.Missing, false, false, Type.Missing, false);
                    file.ExportAsFixedFormat(0, target);   // xlTypePDF
                    file.Close(false);
                    break;
                case App.PowerPoint:
                    file = office.Presentations.Open(source, -1, 0, 0);   // read-only, not untitled, no window
                    file.SaveAs(target, 32);   // ppSaveAsPDF
                    file.Close();
                    break;
            }
        }
        finally
        {
            if (file != null) try { Marshal.FinalReleaseComObject(file); } catch { }
            try { office.Quit(); } catch { }
            try { Marshal.FinalReleaseComObject(office); } catch { }
            GC.Collect();
            GC.WaitForPendingFinalizers();
        }
        if (!File.Exists(target)) throw new InvalidOperationException("No PDF came out.");
    }
}

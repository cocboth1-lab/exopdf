using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;

namespace ExoPdf.Pdf;

public sealed class PasswordNeededException(bool wrong) : Exception(wrong ? "Wrong password" : "Password needed")
{
    public bool Wrong { get; } = wrong;
}

/// A rendered page: 32-bit BGRA pixels, top row first.
public sealed record PageImage(int Width, int Height, byte[] Pixels);

/// An open PDF held in memory. All PDFium work runs off the UI thread, one call at a time.
/// Every edit snapshots the document first, so undo and redo are exact.
public sealed partial class PdfDoc : IDisposable
{
    private IntPtr _data;
    private IntPtr _doc;
    private IntPtr _form;
    private IntPtr _formInfo;
    private bool _disposed;
    private string? _password;
    private readonly List<byte[]> _undo = [];
    private readonly List<byte[]> _redo = [];
    private const long UndoBudget = 700L * 1024 * 1024;

    public string Path { get; private set; }
    public long FileSize { get; private set; }
    public int PageCount { get; private set; }
    /// Page sizes in PDF points (1/72 inch), as displayed (rotation applied).
    public IReadOnlyList<(double W, double H)> Sizes { get; private set; } = [];
    public string Title { get; private set; } = "";
    public string Author { get; private set; } = "";
    public string Producer { get; private set; } = "";
    public bool Encrypted { get; private set; }
    /// Permission bits (PDF /P) when the file has owner restrictions and opened without a password, else 0.
    public uint Restrictions { get; private set; }
    public bool Restricted => Restrictions != 0;
    public string? Password => _password;
    public bool Dirty { get; private set; }
    /// Goes up with every change, so views know when cached page data is stale.
    public int Version { get; private set; }
    public bool CanUndo { get { lock (Pdfium.Gate) return _undo.Count > 0; } }
    public bool CanRedo { get { lock (Pdfium.Gate) return _redo.Count > 0; } }

    private PdfDoc(string path) { Path = path; }

    public static Task<PdfDoc> OpenAsync(string path, string? password = null) => Task.Run(() =>
    {
        var bytes = File.ReadAllBytes(path);
        var d = FromBytes(bytes, path, password);
        d.FileSize = bytes.LongLength;
        return d;
    });

    /// Opens a document from memory. Path is used for naming only.
    public static PdfDoc FromBytes(byte[] bytes, string path, string? password = null)
    {
        Pdfium.EnsureInit();
        var d = new PdfDoc(path) { _password = password, FileSize = bytes.LongLength };
        lock (Pdfium.Gate)
        {
            try { d.LoadLocked(bytes); }
            catch { d.Dispose(); throw; }
        }
        d.Encrypted = password != null;
        return d;
    }

    private void LoadLocked(byte[] bytes)
    {
        var data = Marshal.AllocHGlobal(Math.Max(1, bytes.Length));
        Marshal.Copy(bytes, 0, data, bytes.Length);
        var doc = Pdfium.FPDF_LoadMemDocument64(data, (nuint)bytes.Length, _password);
        if (doc == IntPtr.Zero)
        {
            uint err = Pdfium.FPDF_GetLastError();
            Marshal.FreeHGlobal(data);
            if (err == Pdfium.ErrPassword) throw new PasswordNeededException(_password != null);
            throw new InvalidDataException(err switch
            {
                2 => "This file isn't a PDF, or it's damaged.",
                3 => "This PDF is damaged and can't be read.",
                6 => "This PDF uses a security handler ExoPdf can't open.",
                _ => "This PDF couldn't be opened.",
            });
        }
        CloseLocked();
        _data = data;
        _doc = doc;
        // Form handling: version 1 info block, no callbacks needed for field values.
        _formInfo = Marshal.AllocHGlobal(1024);
        for (int i = 0; i < 1024; i += 8) Marshal.WriteInt64(_formInfo, i, 0);
        Marshal.WriteInt32(_formInfo, 0, 1);
        _form = Pdfium.FPDFDOC_InitFormFillEnvironment(_doc, _formInfo);
        if (_form != IntPtr.Zero) Pdfium.FPDF_SetFormFieldHighlightAlpha(_form, 0);
        RefreshLocked();
    }

    private void RefreshLocked()
    {
        PageCount = Pdfium.FPDF_GetPageCount(_doc);
        var sizes = new List<(double, double)>(PageCount);
        for (int i = 0; i < PageCount; i++)
        {
            Pdfium.FPDF_GetPageSizeByIndexF(_doc, i, out var s);
            sizes.Add((s.Width, s.Height));
        }
        Sizes = sizes;
        Title = Pdfium.MetaText(_doc, "Title");
        Author = Pdfium.MetaText(_doc, "Author");
        Producer = Pdfium.MetaText(_doc, "Producer");
        // Owner restrictions: secured, opened with no password, and some right withheld.
        Restrictions = 0;
        if (_password == null && Pdfium.FPDF_GetSecurityHandlerRevision(_doc) >= 0)
        {
            uint p = Pdfium.FPDF_GetDocPermissions(_doc);
            const uint all = 4 | 8 | 16 | 32 | 256 | 1024;
            if ((p & all) != all) Restrictions = p | 0x80000000;
        }
    }

    private void CloseLocked()
    {
        ReleaseFonts();
        if (_form != IntPtr.Zero) Pdfium.FPDFDOC_ExitFormFillEnvironment(_form);
        _form = IntPtr.Zero;
        if (_formInfo != IntPtr.Zero) Marshal.FreeHGlobal(_formInfo);
        _formInfo = IntPtr.Zero;
        if (_doc != IntPtr.Zero) Pdfium.FPDF_CloseDocument(_doc);
        _doc = IntPtr.Zero;
        if (_data != IntPtr.Zero) Marshal.FreeHGlobal(_data);
        _data = IntPtr.Zero;
    }

    // ---------- Editing core ----------

    /// Runs <paramref name="work"/> on the document as one undoable change.
    public Task<T> EditAsync<T>(Func<IntPtr, T> work) => Task.Run(() =>
    {
        lock (Pdfium.Gate)
        {
            if (_disposed) throw new ObjectDisposedException(nameof(PdfDoc));
            var before = Pdfium.Save(_doc);
            T result;
            try { result = work(_doc); }
            catch
            {
                LoadLocked(before);   // leave the document exactly as it was
                throw;
            }
            PushUndo(before);
            _redo.Clear();
            Dirty = true;
            Version++;
            RefreshLocked();
            return result;
        }
    });

    public Task EditAsync(Action<IntPtr> work) => EditAsync<bool>(d => { work(d); return true; });

    /// One undoable change made on the file's bytes (for edits PDFium can't do, done with PDFsharp).
    public Task<T> EditBytesAsync<T>(Func<byte[], (byte[] Bytes, T Result)> work) => Task.Run(() =>
    {
        lock (Pdfium.Gate)
        {
            if (_disposed) throw new ObjectDisposedException(nameof(PdfDoc));
            var before = Pdfium.Save(_doc);
            var (after, result) = work(before);
            LoadLocked(after);
            PushUndo(before);
            _redo.Clear();
            Dirty = true;
            Version++;
            return result;
        }
    });

    public Task EditBytesAsync(Func<byte[], byte[]> work) => EditBytesAsync(b => (work(b), true));

    /// Lifts owner restrictions after the owner password checks out. Returns false if the password is wrong.
    public async Task<bool> UnlockAsync(string ownerPassword)
    {
        byte[] src = await BytesAsync();
        if (!await Task.Run(() => PdfTools.IsOwnerPassword(src, ownerPassword))) return false;
        await EditBytesAsync(_ => { lock (Pdfium.Gate) return Pdfium.Save(_doc, 3); });
        return true;
    }

    /// Read-only access to the document handle, off the UI thread.
    public Task<T> ReadAsync<T>(Func<IntPtr, T> work) => Task.Run(() =>
    {
        lock (Pdfium.Gate)
        {
            if (_disposed) throw new ObjectDisposedException(nameof(PdfDoc));
            return work(_doc);
        }
    });

    private void PushUndo(byte[] snap)
    {
        _undo.Add(snap);
        long total = _undo.Sum(b => (long)b.Length);
        while (_undo.Count > 1 && (_undo.Count > 60 || total > UndoBudget))
        {
            total -= _undo[0].Length;
            _undo.RemoveAt(0);
        }
    }

    public Task<bool> UndoAsync() => Task.Run(() =>
    {
        lock (Pdfium.Gate)
        {
            if (_disposed || _undo.Count == 0) return false;
            _redo.Add(Pdfium.Save(_doc));
            var snap = _undo[^1];
            _undo.RemoveAt(_undo.Count - 1);
            LoadLocked(snap);
            Dirty = true;
            Version++;
            return true;
        }
    });

    public Task<bool> RedoAsync() => Task.Run(() =>
    {
        lock (Pdfium.Gate)
        {
            if (_disposed || _redo.Count == 0) return false;
            PushUndo(Pdfium.Save(_doc));
            var snap = _redo[^1];
            _redo.RemoveAt(_redo.Count - 1);
            LoadLocked(snap);
            Dirty = true;
            Version++;
            return true;
        }
    });

    /// The document as it is now, as PDF bytes.
    public Task<byte[]> BytesAsync(uint flags = 0) => Task.Run(() =>
    {
        lock (Pdfium.Gate)
        {
            if (_disposed) throw new ObjectDisposedException(nameof(PdfDoc));
            return Pdfium.Save(_doc, flags);
        }
    });

    /// Writes the document to <paramref name="target"/> (its own path by default) safely: temp file, then swap.
    public async Task SaveAsync(string? target = null)
    {
        var bytes = await BytesAsync();
        string path = target ?? Path;
        string tmp = path + ".exo-saving";
        await File.WriteAllBytesAsync(tmp, bytes);
        File.Move(tmp, path, true);
        lock (Pdfium.Gate)
        {
            if (target == null || string.Equals(target, Path, StringComparison.OrdinalIgnoreCase))
            {
                Dirty = false;
                FileSize = bytes.LongLength;
            }
        }
    }

    // ---------- Reading ----------

    /// Renders a page at the given pixel size. Returns null if cancelled first or the doc was closed.
    public Task<PageImage?> RenderAsync(int index, int width, int height, CancellationToken ct = default) => Task.Run(() =>
    {
        if (ct.IsCancellationRequested || width <= 0 || height <= 0) return null;
        lock (Pdfium.Gate)
        {
            if (_disposed || ct.IsCancellationRequested || index >= PageCount) return null;
            return RenderLocked(index, width, height, 0, 0, width, height);
        }
    }, CancellationToken.None);

    /// Renders the page at full size <paramref name="fullW"/>×<paramref name="fullH"/>, keeping only the region given.
    internal PageImage? RenderLocked(int index, int fullW, int fullH, int rx, int ry, int rw, int rh)
    {
        var page = Pdfium.FPDF_LoadPage(_doc, index);
        if (page == IntPtr.Zero) return null;
        var bmp = Pdfium.FPDFBitmap_Create(rw, rh, 1);
        try
        {
            Pdfium.FPDFBitmap_FillRect(bmp, 0, 0, rw, rh, 0xFFFFFFFF);
            Pdfium.FPDF_RenderPageBitmap(bmp, page, -rx, -ry, fullW, fullH, 0, Pdfium.FPDF_ANNOT);
            if (_form != IntPtr.Zero)
            {
                // Form fields are drawn separately while form handling is on.
                Pdfium.FORM_OnAfterLoadPage(page, _form);
                Pdfium.FPDF_FFLDraw(_form, bmp, page, -rx, -ry, fullW, fullH, 0, Pdfium.FPDF_ANNOT);
                Pdfium.FORM_OnBeforeClosePage(page, _form);
            }
            int stride = Pdfium.FPDFBitmap_GetStride(bmp);
            var buf = Pdfium.FPDFBitmap_GetBuffer(bmp);
            var pixels = new byte[rw * rh * 4];
            for (int y = 0; y < rh; y++)
                Marshal.Copy(buf + y * stride, pixels, y * rw * 4, rw * 4);
            return new PageImage(rw, rh, pixels);
        }
        finally
        {
            Pdfium.FPDFBitmap_Destroy(bmp);
            Pdfium.FPDF_ClosePage(page);
        }
    }

    /// Plain text of one page, in reading order as PDFium finds it.
    public Task<string> PageTextAsync(int index) => Task.Run(() =>
    {
        lock (Pdfium.Gate)
        {
            if (_disposed || index >= PageCount) return "";
            return PageTextLocked(_doc, index);
        }
    });

    internal static string PageTextLocked(IntPtr doc, int index)
    {
        var page = Pdfium.FPDF_LoadPage(doc, index);
        if (page == IntPtr.Zero) return "";
        var tp = Pdfium.FPDFText_LoadPage(page);
        try
        {
            if (tp == IntPtr.Zero) return "";
            int n = Pdfium.FPDFText_CountChars(tp);
            if (n <= 0) return "";
            var buf = new ushort[n + 1];
            int got = Pdfium.FPDFText_GetText(tp, 0, n, buf);
            var chars = new char[Math.Max(0, got - 1)];
            for (int i = 0; i < chars.Length; i++) chars[i] = (char)buf[i];
            return new string(chars);
        }
        finally
        {
            if (tp != IntPtr.Zero) Pdfium.FPDFText_ClosePage(tp);
            Pdfium.FPDF_ClosePage(page);
        }
    }

    public void Dispose()
    {
        lock (Pdfium.Gate)
        {
            if (_disposed) return;
            _disposed = true;
            CloseLocked();
            _undo.Clear();
            _redo.Clear();
        }
    }
}

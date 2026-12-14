using System;
using System.Runtime.InteropServices;
using System.Text;

namespace ExoPdf.Pdf;

/// Thin P/Invoke layer over pdfium.dll (bblanchon build, Apache 2.0 / BSD).
/// PDFium is not thread safe: every call must happen while holding <see cref="Gate"/>.
internal static class Pdfium
{
    private const string Dll = "pdfium";
    public static readonly object Gate = new();
    private static bool _ready;

    public static void EnsureInit()
    {
        lock (Gate)
        {
            if (_ready) return;
            FPDF_InitLibrary();
            _ready = true;
        }
    }

    public const int ErrPassword = 4;
    public const int FPDF_ANNOT = 0x01;
    public const int FPDF_LCD_TEXT = 0x02;
    public const int FPDF_PRINTING = 0x800;

    public const int ObjText = 1, ObjPath = 2, ObjImage = 3, ObjShading = 4, ObjForm = 5;

    public const int AnnotText = 1, AnnotLink = 2, AnnotFreeText = 3, AnnotLine = 4, AnnotSquare = 5, AnnotCircle = 6,
        AnnotHighlight = 9, AnnotUnderline = 10, AnnotSquiggly = 11, AnnotStrikeout = 12, AnnotStamp = 13,
        AnnotInk = 15, AnnotPopup = 16, AnnotWidget = 20;

    public const int FieldPush = 1, FieldCheck = 2, FieldRadio = 3, FieldCombo = 4, FieldList = 5, FieldText = 6, FieldSignature = 7;

    // ---------- Document ----------
    [DllImport(Dll)] public static extern void FPDF_InitLibrary();
    [DllImport(Dll)] public static extern IntPtr FPDF_LoadMemDocument64(IntPtr data, nuint size, [MarshalAs(UnmanagedType.LPStr)] string? password);
    [DllImport(Dll)] public static extern IntPtr FPDF_CreateNewDocument();
    [DllImport(Dll)] public static extern void FPDF_CloseDocument(IntPtr doc);
    [DllImport(Dll)] public static extern uint FPDF_GetLastError();
    [DllImport(Dll)] public static extern int FPDF_GetPageCount(IntPtr doc);
    [DllImport(Dll)] public static extern int FPDF_GetPageSizeByIndexF(IntPtr doc, int index, out FsSizeF size);
    [DllImport(Dll)] public static extern IntPtr FPDF_LoadPage(IntPtr doc, int index);
    [DllImport(Dll)] public static extern void FPDF_ClosePage(IntPtr page);
    [DllImport(Dll)] public static extern float FPDF_GetPageWidthF(IntPtr page);
    [DllImport(Dll)] public static extern float FPDF_GetPageHeightF(IntPtr page);
    [DllImport(Dll)] public static extern void FPDF_RenderPageBitmap(IntPtr bitmap, IntPtr page, int startX, int startY, int sizeX, int sizeY, int rotate, int flags);
    [DllImport(Dll)] public static extern uint FPDF_GetMetaText(IntPtr doc, [MarshalAs(UnmanagedType.LPStr)] string tag, byte[]? buffer, uint length);
    [DllImport(Dll)] public static extern int FPDF_SaveAsCopy(IntPtr doc, ref FileWrite write, uint flags);
    [DllImport(Dll)] public static extern int FPDF_ImportPagesByIndex(IntPtr dest, IntPtr src, int[]? indices, uint length, int index);
    [DllImport(Dll)] public static extern int FPDF_MovePages(IntPtr doc, int[] indices, uint length, int destIndex);
    [DllImport(Dll)] public static extern int FPDF_PageToDevice(IntPtr page, int startX, int startY, int sizeX, int sizeY, int rotate, double pageX, double pageY, out int devX, out int devY);

    // ---------- Pages ----------
    [DllImport(Dll)] public static extern IntPtr FPDFPage_New(IntPtr doc, int index, double width, double height);
    [DllImport(Dll)] public static extern void FPDFPage_Delete(IntPtr doc, int index);
    [DllImport(Dll)] public static extern int FPDFPage_GetRotation(IntPtr page);
    [DllImport(Dll)] public static extern void FPDFPage_SetRotation(IntPtr page, int rotate);
    [DllImport(Dll)] public static extern int FPDFPage_GenerateContent(IntPtr page);
    [DllImport(Dll)] public static extern int FPDFPage_Flatten(IntPtr page, int flag);

    // ---------- Page objects ----------
    [DllImport(Dll)] public static extern int FPDFPage_CountObjects(IntPtr page);
    [DllImport(Dll)] public static extern IntPtr FPDFPage_GetObject(IntPtr page, int index);
    [DllImport(Dll)] public static extern void FPDFPage_InsertObject(IntPtr page, IntPtr obj);
    [DllImport(Dll)] public static extern int FPDFPage_RemoveObject(IntPtr page, IntPtr obj);
    [DllImport(Dll)] public static extern void FPDFPageObj_Destroy(IntPtr obj);
    [DllImport(Dll)] public static extern int FPDFPageObj_GetType(IntPtr obj);
    [DllImport(Dll)] public static extern int FPDFPageObj_GetBounds(IntPtr obj, out float l, out float b, out float r, out float t);
    [DllImport(Dll)] public static extern void FPDFPageObj_Transform(IntPtr obj, double a, double b, double c, double d, double e, double f);
    [DllImport(Dll)] public static extern int FPDFPageObj_GetMatrix(IntPtr obj, out FsMatrix m);
    [DllImport(Dll)] public static extern int FPDFPageObj_SetMatrix(IntPtr obj, ref FsMatrix m);
    [DllImport(Dll)] public static extern int FPDFPageObj_SetFillColor(IntPtr obj, uint r, uint g, uint b, uint a);
    [DllImport(Dll)] public static extern int FPDFPageObj_GetFillColor(IntPtr obj, out uint r, out uint g, out uint b, out uint a);
    [DllImport(Dll)] public static extern int FPDFPageObj_SetStrokeColor(IntPtr obj, uint r, uint g, uint b, uint a);
    [DllImport(Dll)] public static extern int FPDFPageObj_SetStrokeWidth(IntPtr obj, float width);
    [DllImport(Dll)] public static extern int FPDFPageObj_SetLineCap(IntPtr obj, int cap);
    [DllImport(Dll)] public static extern int FPDFPageObj_SetLineJoin(IntPtr obj, int join);
    [DllImport(Dll)] public static extern IntPtr FPDFPageObj_CreateNewPath(float x, float y);
    [DllImport(Dll)] public static extern IntPtr FPDFPageObj_CreateNewRect(float x, float y, float w, float h);
    [DllImport(Dll)] public static extern int FPDFPath_MoveTo(IntPtr path, float x, float y);
    [DllImport(Dll)] public static extern int FPDFPath_LineTo(IntPtr path, float x, float y);
    [DllImport(Dll)] public static extern int FPDFPath_BezierTo(IntPtr path, float x1, float y1, float x2, float y2, float x3, float y3);
    [DllImport(Dll)] public static extern int FPDFPath_Close(IntPtr path);
    [DllImport(Dll)] public static extern int FPDFPath_SetDrawMode(IntPtr path, int fillMode, int stroke);

    // ---------- Text objects and fonts ----------
    [DllImport(Dll)] public static extern IntPtr FPDFPageObj_NewTextObj(IntPtr doc, [MarshalAs(UnmanagedType.LPStr)] string font, float size);
    [DllImport(Dll)] public static extern IntPtr FPDFPageObj_CreateTextObj(IntPtr doc, IntPtr font, float size);
    [DllImport(Dll)] public static extern int FPDFText_SetText(IntPtr textObj, [MarshalAs(UnmanagedType.LPWStr)] string text);
    [DllImport(Dll)] public static extern uint FPDFTextObj_GetText(IntPtr textObj, IntPtr textPage, byte[]? buffer, uint length);
    [DllImport(Dll)] public static extern IntPtr FPDFTextObj_GetFont(IntPtr textObj);
    [DllImport(Dll)] public static extern int FPDFTextObj_GetFontSize(IntPtr textObj, out float size);
    [DllImport(Dll)] public static extern int FPDFTextObj_GetTextRenderMode(IntPtr textObj);
    [DllImport(Dll)] public static extern int FPDFTextObj_SetTextRenderMode(IntPtr textObj, int mode);
    [DllImport(Dll)] public static extern IntPtr FPDFText_LoadFont(IntPtr doc, byte[] data, uint size, int fontType, int cid);
    [DllImport(Dll)] public static extern void FPDFFont_Close(IntPtr font);
    [DllImport(Dll)] public static extern int FPDFFont_GetIsEmbedded(IntPtr font);
    [DllImport(Dll)] public static extern int FPDFFont_GetFlags(IntPtr font);
    [DllImport(Dll)] public static extern int FPDFFont_GetWeight(IntPtr font);
    [DllImport(Dll)] public static extern nuint FPDFFont_GetFamilyName(IntPtr font, byte[]? buffer, nuint length);

    // ---------- Images ----------
    [DllImport(Dll)] public static extern IntPtr FPDFPageObj_NewImageObj(IntPtr doc);
    [DllImport(Dll)] public static extern int FPDFImageObj_LoadJpegFileInline(IntPtr[]? pages, int count, IntPtr obj, ref FileAccess file);
    [DllImport(Dll)] public static extern int FPDFImageObj_SetMatrix(IntPtr obj, double a, double b, double c, double d, double e, double f);
    [DllImport(Dll)] public static extern int FPDFImageObj_SetBitmap(IntPtr[]? pages, int count, IntPtr obj, IntPtr bitmap);
    [DllImport(Dll)] public static extern IntPtr FPDFImageObj_GetBitmap(IntPtr obj);
    [DllImport(Dll)] public static extern IntPtr FPDFImageObj_GetRenderedBitmap(IntPtr doc, IntPtr page, IntPtr obj);
    [DllImport(Dll)] public static extern int FPDFImageObj_GetImagePixelSize(IntPtr obj, out uint w, out uint h);
    [DllImport(Dll)] public static extern uint FPDFImageObj_GetImageDataRaw(IntPtr obj, byte[]? buffer, uint length);
    [DllImport(Dll)] public static extern int FPDFImageObj_GetImageFilterCount(IntPtr obj);
    [DllImport(Dll)] public static extern uint FPDFImageObj_GetImageFilter(IntPtr obj, int index, byte[]? buffer, uint length);

    // ---------- Bitmaps ----------
    [DllImport(Dll)] public static extern IntPtr FPDFBitmap_Create(int width, int height, int alpha);
    [DllImport(Dll)] public static extern IntPtr FPDFBitmap_CreateEx(int width, int height, int format, IntPtr firstScan, int stride);
    [DllImport(Dll)] public static extern void FPDFBitmap_FillRect(IntPtr bitmap, int left, int top, int width, int height, uint color);
    [DllImport(Dll)] public static extern IntPtr FPDFBitmap_GetBuffer(IntPtr bitmap);
    [DllImport(Dll)] public static extern int FPDFBitmap_GetStride(IntPtr bitmap);
    [DllImport(Dll)] public static extern int FPDFBitmap_GetWidth(IntPtr bitmap);
    [DllImport(Dll)] public static extern int FPDFBitmap_GetHeight(IntPtr bitmap);
    [DllImport(Dll)] public static extern int FPDFBitmap_GetFormat(IntPtr bitmap);
    [DllImport(Dll)] public static extern void FPDFBitmap_Destroy(IntPtr bitmap);

    // ---------- Text page ----------
    [DllImport(Dll)] public static extern IntPtr FPDFText_LoadPage(IntPtr page);
    [DllImport(Dll)] public static extern void FPDFText_ClosePage(IntPtr textPage);
    [DllImport(Dll)] public static extern int FPDFText_CountChars(IntPtr textPage);
    [DllImport(Dll)] public static extern int FPDFText_GetText(IntPtr textPage, int start, int count, [Out] ushort[] result);
    [DllImport(Dll)] public static extern uint FPDFText_GetUnicode(IntPtr textPage, int index);
    [DllImport(Dll)] public static extern int FPDFText_GetLooseCharBox(IntPtr textPage, int index, out FsRectF rect);
    [DllImport(Dll)] public static extern int FPDFText_GetCharBox(IntPtr textPage, int index, out double l, out double r, out double b, out double t);
    [DllImport(Dll)] public static extern int FPDFText_GetCharOrigin(IntPtr textPage, int index, out double x, out double y);
    [DllImport(Dll)] public static extern double FPDFText_GetFontSize(IntPtr textPage, int index);
    [DllImport(Dll)] public static extern IntPtr FPDFText_GetTextObject(IntPtr textPage, int index);
    [DllImport(Dll)] public static extern int FPDFText_IsGenerated(IntPtr textPage, int index);
    [DllImport(Dll)] public static extern int FPDFText_GetFontWeight(IntPtr textPage, int index);
    [DllImport(Dll)] public static extern int FPDFText_GetFillColor(IntPtr textPage, int index, out uint r, out uint g, out uint b, out uint a);

    // ---------- Annotations ----------
    [DllImport(Dll)] public static extern int FPDFPage_GetAnnotCount(IntPtr page);
    [DllImport(Dll)] public static extern IntPtr FPDFPage_GetAnnot(IntPtr page, int index);
    [DllImport(Dll)] public static extern IntPtr FPDFPage_CreateAnnot(IntPtr page, int subtype);
    [DllImport(Dll)] public static extern int FPDFPage_RemoveAnnot(IntPtr page, int index);
    [DllImport(Dll)] public static extern void FPDFPage_CloseAnnot(IntPtr annot);
    [DllImport(Dll)] public static extern int FPDFAnnot_GetSubtype(IntPtr annot);
    [DllImport(Dll)] public static extern int FPDFAnnot_GetRect(IntPtr annot, out FsRectF rect);
    [DllImport(Dll)] public static extern int FPDFAnnot_SetRect(IntPtr annot, ref FsRectF rect);
    [DllImport(Dll)] public static extern int FPDFAnnot_SetColor(IntPtr annot, int type, uint r, uint g, uint b, uint a);
    [DllImport(Dll)] public static extern int FPDFAnnot_GetColor(IntPtr annot, int type, out uint r, out uint g, out uint b, out uint a);
    [DllImport(Dll)] public static extern int FPDFAnnot_AppendAttachmentPoints(IntPtr annot, ref FsQuad quad);
    [DllImport(Dll)] public static extern int FPDFAnnot_AddInkStroke(IntPtr annot, FsPointF[] points, nuint count);
    [DllImport(Dll)] public static extern int FPDFAnnot_SetBorder(IntPtr annot, float h, float v, float width);
    [DllImport(Dll)] public static extern int FPDFAnnot_SetFlags(IntPtr annot, int flags);
    [DllImport(Dll)] public static extern int FPDFAnnot_SetStringValue(IntPtr annot, [MarshalAs(UnmanagedType.LPStr)] string key, [MarshalAs(UnmanagedType.LPWStr)] string value);
    [DllImport(Dll)] public static extern uint FPDFAnnot_GetStringValue(IntPtr annot, [MarshalAs(UnmanagedType.LPStr)] string key, byte[]? buffer, uint length);

    // ---------- Forms ----------
    [DllImport(Dll)] public static extern IntPtr FPDFDOC_InitFormFillEnvironment(IntPtr doc, IntPtr info);
    [DllImport(Dll)] public static extern void FPDFDOC_ExitFormFillEnvironment(IntPtr form);
    [DllImport(Dll)] public static extern void FORM_OnAfterLoadPage(IntPtr page, IntPtr form);
    [DllImport(Dll)] public static extern void FPDF_FFLDraw(IntPtr form, IntPtr bitmap, IntPtr page, int startX, int startY, int sizeX, int sizeY, int rotate, int flags);
    [DllImport(Dll)] public static extern void FPDF_SetFormFieldHighlightAlpha(IntPtr form, byte alpha);
    [DllImport(Dll)] public static extern void FORM_OnBeforeClosePage(IntPtr page, IntPtr form);
    [DllImport(Dll)] public static extern int FORM_OnFocus(IntPtr form, IntPtr page, int modifier, double x, double y);
    [DllImport(Dll)] public static extern int FORM_OnLButtonDown(IntPtr form, IntPtr page, int modifier, double x, double y);
    [DllImport(Dll)] public static extern int FORM_OnLButtonUp(IntPtr form, IntPtr page, int modifier, double x, double y);
    [DllImport(Dll)] public static extern int FORM_SelectAllText(IntPtr form, IntPtr page);
    [DllImport(Dll)] public static extern void FORM_ReplaceSelection(IntPtr form, IntPtr page, [MarshalAs(UnmanagedType.LPWStr)] string text);
    [DllImport(Dll)] public static extern int FORM_SetIndexSelected(IntPtr form, IntPtr page, int index, int selected);
    [DllImport(Dll)] public static extern int FORM_ForceToKillFocus(IntPtr form);
    [DllImport(Dll)] public static extern int FPDFAnnot_GetFormFieldType(IntPtr form, IntPtr annot);
    [DllImport(Dll)] public static extern uint FPDFAnnot_GetFormFieldValue(IntPtr form, IntPtr annot, byte[]? buffer, uint length);
    [DllImport(Dll)] public static extern uint FPDFAnnot_GetFormFieldName(IntPtr form, IntPtr annot, byte[]? buffer, uint length);
    [DllImport(Dll)] public static extern int FPDFAnnot_IsChecked(IntPtr form, IntPtr annot);
    [DllImport(Dll)] public static extern int FPDFAnnot_GetOptionCount(IntPtr form, IntPtr annot);
    [DllImport(Dll)] public static extern uint FPDFAnnot_GetOptionLabel(IntPtr form, IntPtr annot, int index, byte[]? buffer, uint length);
    [DllImport(Dll)] public static extern int FPDFAnnot_IsOptionSelected(IntPtr form, IntPtr annot, int index);

    // ---------- Page boxes and transforms ----------
    [DllImport(Dll)] public static extern void FPDFPage_SetCropBox(IntPtr page, float l, float b, float r, float t);
    [DllImport(Dll)] public static extern void FPDFPage_SetMediaBox(IntPtr page, float l, float b, float r, float t);
    [DllImport(Dll)] public static extern int FPDFPage_GetMediaBox(IntPtr page, out float l, out float b, out float r, out float t);
    [DllImport(Dll)] public static extern int FPDFPage_GetCropBox(IntPtr page, out float l, out float b, out float r, out float t);
    [DllImport(Dll)] public static extern int FPDFPage_TransFormWithClip(IntPtr page, ref FsMatrix matrix, ref FsRectF clip);
    [DllImport(Dll)] public static extern void FPDFPage_TransformAnnots(IntPtr page, double a, double b, double c, double d, double e, double f);
    [DllImport(Dll)] public static extern int FPDFPage_InsertObjectAtIndex(IntPtr page, IntPtr obj, nuint index);

    // ---------- Annotation appearance objects and links ----------
    [DllImport(Dll)] public static extern int FPDFAnnot_AppendObject(IntPtr annot, IntPtr obj);
    [DllImport(Dll)] public static extern IntPtr FPDFAnnot_GetLink(IntPtr annot);
    [DllImport(Dll)] public static extern IntPtr FPDFLink_GetAction(IntPtr link);
    [DllImport(Dll)] public static extern IntPtr FPDFLink_GetDest(IntPtr doc, IntPtr link);
    [DllImport(Dll)] public static extern uint FPDFAction_GetType(IntPtr action);
    [DllImport(Dll)] public static extern IntPtr FPDFAction_GetDest(IntPtr doc, IntPtr action);
    [DllImport(Dll)] public static extern uint FPDFAction_GetURIPath(IntPtr doc, IntPtr action, byte[]? buffer, uint length);
    [DllImport(Dll)] public static extern int FPDFDest_GetDestPageIndex(IntPtr doc, IntPtr dest);

    // ---------- Bookmarks ----------
    [DllImport(Dll)] public static extern IntPtr FPDFBookmark_GetFirstChild(IntPtr doc, IntPtr bookmark);
    [DllImport(Dll)] public static extern IntPtr FPDFBookmark_GetNextSibling(IntPtr doc, IntPtr bookmark);
    [DllImport(Dll)] public static extern uint FPDFBookmark_GetTitle(IntPtr bookmark, byte[]? buffer, uint length);
    [DllImport(Dll)] public static extern IntPtr FPDFBookmark_GetDest(IntPtr doc, IntPtr bookmark);
    [DllImport(Dll)] public static extern IntPtr FPDFBookmark_GetAction(IntPtr bookmark);

    // ---------- Security ----------
    [DllImport(Dll)] public static extern uint FPDF_GetDocPermissions(IntPtr doc);
    [DllImport(Dll)] public static extern int FPDF_GetSecurityHandlerRevision(IntPtr doc);

    // ---------- Text in an area ----------
    [DllImport(Dll)] public static extern int FPDFText_GetBoundedText(IntPtr textPage, double left, double top, double right, double bottom, [Out] ushort[]? buffer, int length);

    public const int ActionGoTo = 1, ActionUri = 3;

    [StructLayout(LayoutKind.Sequential)] public struct FsSizeF { public float Width; public float Height; }
    [StructLayout(LayoutKind.Sequential)] public struct FsMatrix { public float A, B, C, D, E, F; }
    [StructLayout(LayoutKind.Sequential)] public struct FsRectF { public float Left, Top, Right, Bottom; }
    [StructLayout(LayoutKind.Sequential)] public struct FsPointF { public float X, Y; }
    [StructLayout(LayoutKind.Sequential)] public struct FsQuad { public float X1, Y1, X2, Y2, X3, Y3, X4, Y4; }

    [UnmanagedFunctionPointer(CallingConvention.Cdecl)] public delegate int WriteBlock(IntPtr self, IntPtr data, uint size);
    [UnmanagedFunctionPointer(CallingConvention.Cdecl)] public delegate int GetBlock(IntPtr param, uint position, IntPtr buffer, uint size);

    [StructLayout(LayoutKind.Sequential)] public struct FileWrite { public int Version; public IntPtr WriteBlock; }
    [StructLayout(LayoutKind.Sequential)] public struct FileAccess { public uint FileLen; public IntPtr GetBlock; public IntPtr Param; }

    /// Reads a metadata string such as "Title" (UTF-16LE in PDFium).
    public static string MetaText(IntPtr doc, string tag)
    {
        uint len = FPDF_GetMetaText(doc, tag, null, 0);
        if (len <= 2) return "";
        var buf = new byte[len];
        FPDF_GetMetaText(doc, tag, buf, len);
        return Encoding.Unicode.GetString(buf, 0, (int)len - 2).Trim();
    }

    /// Decodes a UTF-16LE, null-terminated PDFium buffer.
    public static string Utf16(byte[] buf, uint len) => len <= 2 ? "" : Encoding.Unicode.GetString(buf, 0, (int)len - 2);

    public static string AnnotString(IntPtr annot, string key)
    {
        uint n = FPDFAnnot_GetStringValue(annot, key, null, 0);
        if (n <= 2) return "";
        var b = new byte[n];
        FPDFAnnot_GetStringValue(annot, key, b, n);
        return Utf16(b, n);
    }

    /// Text inside a page-space rectangle (l, t, r, b with t above b).
    public static string BoundedText(IntPtr textPage, double l, double t, double r, double b)
    {
        int n = FPDFText_GetBoundedText(textPage, l, t, r, b, null, 0);
        if (n <= 0) return "";
        var buf = new ushort[n + 1];
        int got = FPDFText_GetBoundedText(textPage, l, t, r, b, buf, n + 1);
        var sb = new StringBuilder(got);
        for (int i = 0; i < Math.Min(got, buf.Length); i++) if (buf[i] != 0) sb.Append((char)buf[i]);
        return sb.ToString();
    }

    public static string TextOf(IntPtr obj, IntPtr textPage)
    {
        uint n = FPDFTextObj_GetText(obj, textPage, null, 0);
        if (n <= 2) return "";
        var b = new byte[n];
        FPDFTextObj_GetText(obj, textPage, b, n);
        return Utf16(b, n);
    }

    /// Saves a document to bytes. Flags: 0 normal, 3 remove security.
    public static byte[] Save(IntPtr doc, uint flags = 0)
    {
        var ms = new System.IO.MemoryStream();
        WriteBlock cb = (_, data, size) =>
        {
            var tmp = new byte[size];
            Marshal.Copy(data, tmp, 0, (int)size);
            ms.Write(tmp, 0, tmp.Length);
            return 1;
        };
        var fw = new FileWrite { Version = 1, WriteBlock = Marshal.GetFunctionPointerForDelegate(cb) };
        int ok = FPDF_SaveAsCopy(doc, ref fw, flags);
        GC.KeepAlive(cb);
        if (ok == 0) throw new InvalidOperationException("PDFium couldn't write the document.");
        return ms.ToArray();
    }

    /// Loads JPEG bytes into an image object.
    public static bool LoadJpeg(IntPtr obj, byte[] jpeg)
    {
        var h = GCHandle.Alloc(jpeg, GCHandleType.Pinned);
        try
        {
            IntPtr basePtr = h.AddrOfPinnedObject();
            GetBlock cb = (_, pos, buf, size) =>
            {
                if (pos + size > jpeg.Length) return 0;
                Marshal.Copy(jpeg, (int)pos, buf, (int)size);
                return 1;
            };
            var fa = new FileAccess { FileLen = (uint)jpeg.Length, GetBlock = Marshal.GetFunctionPointerForDelegate(cb), Param = basePtr };
            int ok = FPDFImageObj_LoadJpegFileInline(null, 0, obj, ref fa);
            GC.KeepAlive(cb);
            return ok != 0;
        }
        finally { h.Free(); }
    }
}

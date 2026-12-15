import Foundation
import UIKit

/// Content editing through PDFium: the PDF's own text, and pictures, stamps, page numbers and watermarks
/// written into the page itself. PDFKit shows the document; for these edits the current bytes go through
/// PDFium and come back as a new document.
enum PdfiumError: LocalizedError {
    case open, page, save, image, nothing

    var errorDescription: String? {
        switch self {
        case .open: "This PDF couldn't be opened for editing."
        case .page: "That page couldn't be loaded."
        case .save: "The change couldn't be saved."
        case .image: "That picture couldn't be read."
        case .nothing: "There's nothing to change there."
        }
    }
}

/// The look of a run of text, used when the original font can't draw the new words.
enum Face { case sans, serif, mono }

/// A line of text on a page, made of one or more PDF text objects.
struct TextRun {
    var page: Int
    var objects: [Int]
    var text: String
    /// Size as it appears on the page, in points.
    var size: CGFloat
    /// Page-space bounds.
    var bounds: CGRect
}

final class PdfiumDocument {
    private static let ready: Void = { FPDF_InitLibrary() }()

    private let handle: OpaquePointer
    private let buffer: UnsafeMutableRawPointer

    init(data: Data, password: String? = nil) throws {
        _ = Self.ready
        // PDFium reads from this memory for as long as the document is open.
        let bytes = UnsafeMutableRawPointer.allocate(byteCount: max(data.count, 1), alignment: 16)
        data.copyBytes(to: bytes.assumingMemoryBound(to: UInt8.self), count: data.count)
        let size = data.count
        let doc: OpaquePointer? = if let password {
            password.withCString { FPDF_LoadMemDocument64(bytes, size, $0) }
        } else {
            FPDF_LoadMemDocument64(bytes, size, nil)
        }
        guard let doc else {
            bytes.deallocate()
            throw PdfiumError.open
        }
        buffer = bytes
        handle = doc
    }

    deinit {
        FPDF_CloseDocument(handle)
        buffer.deallocate()
    }

    var pageCount: Int { Int(FPDF_GetPageCount(handle)) }

    // MARK: Saving

    private final class Sink { var data = Data() }

    func save() throws -> Data {
        let sink = Sink()
        let context = Unmanaged.passUnretained(sink).toOpaque()
        let ok = ExoSaveDocument(handle, context) { context, bytes, size in
            guard let context, let bytes else { return }
            let sink = Unmanaged<Sink>.fromOpaque(context).takeUnretainedValue()
            sink.data.append(bytes.assumingMemoryBound(to: UInt8.self), count: Int(size))
        }
        guard ok != 0, !sink.data.isEmpty else { throw PdfiumError.save }
        return sink.data
    }

    // MARK: Pages

    /// Runs `work` on a loaded page and rewrites its content afterwards when `generate` is set.
    @discardableResult
    func onPage<T>(_ index: Int, generate: Bool = true, _ work: (OpaquePointer) throws -> T) throws -> T {
        guard let page = FPDF_LoadPage(handle, Int32(index)) else { throw PdfiumError.page }
        defer { FPDF_ClosePage(page) }
        let result = try work(page)
        if generate { Self.regenerate(page) }
        return result
    }

    /// Rewrites the whole page content. PDFium otherwise rewrites only the streams it touched and can drop
    /// resources that untouched streams still use, which breaks the page in other viewers.
    private static func regenerate(_ page: OpaquePointer) {
        let n = FPDFPage_CountObjects(page)
        for i in 0..<n {
            if let o = FPDFPage_GetObject(page, i) { FPDFPageObj_Transform(o, 1, 0, 0, 1, 0, 0) }
        }
        FPDFPage_GenerateContent(page)
    }

    /// The visible page box and its rotation, for placing things the right way up.
    struct Frame {
        var box: CGRect
        var rotation: Int // 0, 1, 2, 3 quarter turns clockwise

        /// Maps a point given as if the page were upright (origin bottom left of the visible page) to page space.
        func toPage(_ p: CGPoint) -> CGPoint {
            // /Rotate turns the page clockwise for display; this undoes that turn.
            switch rotation {
            case 1: CGPoint(x: box.maxX - p.y, y: box.minY + p.x)
            case 2: CGPoint(x: box.maxX - p.x, y: box.maxY - p.y)
            case 3: CGPoint(x: box.minX + p.y, y: box.maxY - p.x)
            default: CGPoint(x: box.minX + p.x, y: box.minY + p.y)
            }
        }

        /// Upright size of the visible page.
        var size: CGSize { rotation % 2 == 1 ? CGSize(width: box.height, height: box.width) : box.size }

        /// Rotation (radians, counter-clockwise) that makes upright content upright on screen.
        var angle: CGFloat { CGFloat(rotation) * .pi / 2 }
    }

    private static func frame(_ page: OpaquePointer) -> Frame {
        var l: Float = 0, b: Float = 0, r: Float = 0, t: Float = 0
        if FPDFPage_GetCropBox(page, &l, &b, &r, &t) == 0 {
            if FPDFPage_GetMediaBox(page, &l, &b, &r, &t) == 0 {
                l = 0; b = 0
                r = FPDF_GetPageWidthF(page); t = FPDF_GetPageHeightF(page)
            }
        }
        let box = CGRect(x: CGFloat(min(l, r)), y: CGFloat(min(b, t)), width: CGFloat(abs(r - l)), height: CGFloat(abs(t - b)))
        return Frame(box: box, rotation: Int(FPDFPage_GetRotation(page)) & 3)
    }

    // MARK: Text runs

    private static func isText(_ o: OpaquePointer) -> Bool { FPDFPageObj_GetType(o) == FPDF_PAGEOBJ_TEXT }

    private static func bounds(_ o: OpaquePointer) -> CGRect {
        var l: Float = 0, b: Float = 0, r: Float = 0, t: Float = 0
        FPDFPageObj_GetBounds(o, &l, &b, &r, &t)
        return CGRect(x: CGFloat(l), y: CGFloat(b), width: CGFloat(r - l), height: CGFloat(t - b))
    }

    private static func matrix(_ o: OpaquePointer) -> FS_MATRIX {
        var m = FS_MATRIX(a: 1, b: 0, c: 0, d: 1, e: 0, f: 0)
        FPDFPageObj_GetMatrix(o, &m)
        return m
    }

    /// Font size as drawn on the page.
    private static func size(_ o: OpaquePointer) -> CGFloat {
        var fs: Float = 0
        FPDFTextObj_GetFontSize(o, &fs)
        let m = matrix(o)
        let scale = sqrt(abs(Double(m.a * m.d - m.b * m.c)))
        return CGFloat(Double(fs) * (scale > 0 ? scale : 1))
    }

    private static func text(_ o: OpaquePointer, _ textPage: OpaquePointer) -> String {
        let bytes = FPDFTextObj_GetText(o, textPage, nil, 0)
        guard bytes > 2 else { return "" }
        var buf = [UInt16](repeating: 0, count: Int(bytes) / 2)
        FPDFTextObj_GetText(o, textPage, &buf, bytes)
        if let end = buf.firstIndex(of: 0) { buf.removeSubrange(end...) }
        return String(decoding: buf, as: UTF16.self)
    }

    /// The line of text under a page-space point, or nil when there's no text there.
    func textRun(page index: Int, at point: CGPoint) throws -> TextRun? {
        try onPage(index, generate: false) { page in
            guard let textPage = FPDFText_LoadPage(page) else { return nil }
            defer { FPDFText_ClosePage(textPage) }
            let n = Int(FPDFPage_CountObjects(page))
            var items: [(index: Int, rect: CGRect, size: CGFloat)] = []
            for i in 0..<n {
                guard let o = FPDFPage_GetObject(page, Int32(i)), Self.isText(o) else { continue }
                items.append((i, Self.bounds(o), Self.size(o)))
            }
            // The object under the finger: the smallest one whose box (with a little slack) holds the point.
            let hits = items.filter { $0.rect.insetBy(dx: -3, dy: -3).contains(point) }
            guard let hit = hits.min(by: { $0.rect.width * $0.rect.height < $1.rect.width * $1.rect.height }) else { return nil }

            // Grow along the line: same size, same height band, small gaps.
            let line = items.filter {
                abs($0.size - hit.size) < max(0.6, hit.size * 0.08)
                    && abs($0.rect.midY - hit.rect.midY) < hit.rect.height * 0.45
            }.sorted { $0.rect.minX < $1.rect.minX }
            guard let start = line.firstIndex(where: { $0.index == hit.index }) else { return nil }
            let gap = hit.size * 1.1
            var lo = start, hi = start
            while lo > 0, line[lo].rect.minX - line[lo - 1].rect.maxX < gap { lo -= 1 }
            while hi < line.count - 1, line[hi + 1].rect.minX - line[hi].rect.maxX < gap { hi += 1 }
            let run = Array(line[lo...hi])

            var text = ""
            var box = CGRect.null
            for (k, item) in run.enumerated() {
                guard let o = FPDFPage_GetObject(page, Int32(item.index)) else { continue }
                let piece = Self.text(o, textPage)
                if k > 0, item.rect.minX - run[k - 1].rect.maxX > hit.size * 0.15,
                   !text.hasSuffix(" "), !piece.hasPrefix(" ") {
                    text += " "
                }
                text += piece
                box = box.union(item.rect)
            }
            return TextRun(page: index, objects: run.map(\.index), text: text, size: hit.size, bounds: box)
        }
    }

    // MARK: Changing text

    private static let winAnsiExtra = Set("€‚ƒ„…†‡ˆ‰Š‹ŒŽ‘’“”•–—˜™š›œžŸ")

    /// Characters the standard PDF fonts can draw without embedding anything.
    static func isWinAnsi(_ s: String) -> Bool {
        s.allSatisfy { c in
            guard let v = c.unicodeScalars.first?.value, c.unicodeScalars.count == 1 else { return false }
            return (v >= 0x20 && v < 0x7F) || (v >= 0xA0 && v <= 0xFF) || winAnsiExtra.contains(c)
        }
    }

    private static func style(_ font: OpaquePointer?) -> (Face, Bool, Bool) {
        guard let font else { return (.sans, false, false) }
        let flags = FPDFFont_GetFlags(font)
        let weight = FPDFFont_GetWeight(font)
        var name = ""
        let n = FPDFFont_GetFamilyName(font, nil, 0)
        if n > 1 {
            var buf = [CChar](repeating: 0, count: Int(n))
            FPDFFont_GetFamilyName(font, &buf, n)
            name = String(cString: buf).lowercased()
        }
        let bold = weight >= 600 || ["bold", "black", "heavy", "semibold"].contains { name.contains($0) }
        let italic = flags & 64 != 0 || name.contains("italic") || name.contains("oblique")
        let face: Face = flags & 1 != 0 || ["mono", "courier", "consol"].contains { name.contains($0) } ? .mono
            : flags & 2 != 0 || name.contains("times") || (name.contains("serif") && !name.contains("sans"))
                || name.contains("georgia") || name.contains("garamond") ? .serif
            : .sans
        return (face, bold, italic)
    }

    private static func standardFont(_ face: Face, bold: Bool, italic: Bool) -> String {
        switch face {
        case .serif: bold && italic ? "Times-BoldItalic" : bold ? "Times-Bold" : italic ? "Times-Italic" : "Times-Roman"
        case .mono: bold && italic ? "Courier-BoldOblique" : bold ? "Courier-Bold" : italic ? "Courier-Oblique" : "Courier"
        case .sans: bold && italic ? "Helvetica-BoldOblique" : bold ? "Helvetica-Bold" : italic ? "Helvetica-Oblique" : "Helvetica"
        }
    }

    private static func setText(_ o: OpaquePointer, _ text: String) {
        var units = Array(text.utf16)
        units.append(0)
        _ = units.withUnsafeBufferPointer { FPDFText_SetText(o, $0.baseAddress) }
    }

    /// True when every character of `text` already appears in this font on the page,
    /// so an embedded (often subset) font can draw it.
    private static func fontHasGlyphs(_ page: OpaquePointer, _ font: OpaquePointer?, _ text: String) -> Bool {
        guard let font else { return false }
        if FPDFFont_GetIsEmbedded(font) == 0 { return isWinAnsi(text) }
        guard let tp = FPDFText_LoadPage(page) else { return false }
        defer { FPDFText_ClosePage(tp) }
        var have = Set<UInt32>()
        let n = FPDFText_CountChars(tp)
        for i in 0..<n {
            if let o = FPDFText_GetTextObject(tp, i), FPDFTextObj_GetFont(o) == font {
                have.insert(FPDFText_GetUnicode(tp, i))
            }
        }
        return text.unicodeScalars.allSatisfy { $0 == " " || have.contains($0.value) }
    }

    /// Replaces a run's text. Keeps the original font when it can draw the new words;
    /// otherwise writes them in the closest standard font at the same size, place and colour.
    func setText(_ run: TextRun, to newText: String) throws {
        try onPage(run.page) { page in
            let handles = run.objects.compactMap { FPDFPage_GetObject(page, Int32($0)) }.filter(Self.isText)
            guard !handles.isEmpty else { throw PdfiumError.nothing }
            try Self.replace(page: page, doc: handle, objects: handles, with: newText)
        }
    }

    private static func replace(page: OpaquePointer, doc: OpaquePointer, objects: [OpaquePointer], with newText: String) throws {
        guard let first = objects.first else { return }
        let font = FPDFTextObj_GetFont(first)
        var fs: Float = 0
        FPDFTextObj_GetFontSize(first, &fs)
        let m = matrix(first)
        var r: UInt32 = 0, g: UInt32 = 0, b: UInt32 = 0, a: UInt32 = 255
        FPDFPageObj_GetFillColor(first, &r, &g, &b, &a)
        let invisible = FPDFTextObj_GetTextRenderMode(first) == FPDF_TEXTRENDERMODE_INVISIBLE

        if objects.count == 1, !invisible, !newText.isEmpty, fontHasGlyphs(page, font, newText) {
            setText(first, newText)
            return
        }
        for o in objects where FPDFPage_RemoveObject(page, o) != 0 { FPDFPageObj_Destroy(o) }
        guard !newText.isEmpty else { return }
        let (face, bold, italic) = style(font)
        // Characters outside the standard fonts fall back to the bundled sans font.
        let o: OpaquePointer?
        if isWinAnsi(newText) {
            o = FPDFPageObj_NewTextObj(doc, standardFont(face, bold: bold, italic: italic), fs > 0 ? fs : 12)
        } else {
            o = Self.uiFont(doc: doc).flatMap { FPDFPageObj_CreateTextObj(doc, $0, fs > 0 ? fs : 12) }
        }
        guard let o else { throw PdfiumError.save }
        setText(o, newText)
        var mm = m
        FPDFPageObj_SetMatrix(o, &mm)
        FPDFPageObj_SetFillColor(o, r, g, b, invisible ? 255 : a)
        FPDFPage_InsertObject(page, o)
    }

    /// The app's own font, embedded for text the standard PDF fonts can't draw.
    private static func uiFont(doc: OpaquePointer) -> OpaquePointer? {
        guard let url = Bundle.main.url(forResource: "SchibstedGrotesk", withExtension: "ttf"),
              let data = try? Data(contentsOf: url) else { return nil }
        return data.withUnsafeBytes { raw in
            FPDFText_LoadFont(doc, raw.bindMemory(to: UInt8.self).baseAddress, UInt32(data.count), FPDF_FONT_TRUETYPE, 1)
        }
    }

    /// Replaces `find` with `replacement` wherever it sits inside one text object. Returns how many objects changed.
    func replaceAll(_ find: String, with replacement: String) throws -> Int {
        guard !find.isEmpty else { return 0 }
        var changed = 0
        for index in 0..<pageCount {
            try onPage(index) { page in
                guard let textPage = FPDFText_LoadPage(page) else { return }
                var work: [(OpaquePointer, String)] = []
                let n = FPDFPage_CountObjects(page)
                for i in 0..<n {
                    guard let o = FPDFPage_GetObject(page, i), Self.isText(o) else { continue }
                    let t = Self.text(o, textPage)
                    guard t.range(of: find, options: .caseInsensitive) != nil else { continue }
                    work.append((o, t.replacingOccurrences(of: find, with: replacement, options: .caseInsensitive)))
                }
                FPDFText_ClosePage(textPage)
                for (o, t) in work {
                    try Self.replace(page: page, doc: handle, objects: [o], with: t)
                    changed += 1
                }
            }
        }
        return changed
    }

    // MARK: Pictures

    /// Places a picture in a page-space rectangle. Opaque pictures go in as JPEG; pictures with
    /// transparency (signatures, stamps) go in with their alpha so the page shows through.
    func addImage(_ image: UIImage, page index: Int, in rect: CGRect, opaque: Bool) throws {
        try onPage(index) { page in
            let turns = Self.frame(page).rotation
            guard let o = FPDFPageObj_NewImageObj(handle) else { throw PdfiumError.image }
            var ok = false
            if opaque, let jpeg = image.jpegData(compressionQuality: 0.85) {
                ok = jpeg.withUnsafeBytes { ExoLoadJpeg(o, $0.baseAddress, UInt(jpeg.count)) != 0 }
            } else if let cg = image.cgImage {
                ok = Self.setBitmap(o, cg)
            }
            guard ok else { FPDFPageObj_Destroy(o); throw PdfiumError.image }
            // `rect` is in page space; on a turned page the picture is turned against the page so it shows upright.
            let w = Float(rect.width), h = Float(rect.height)
            var m: FS_MATRIX = switch turns {
            case 1: FS_MATRIX(a: 0, b: h, c: -w, d: 0, e: Float(rect.maxX), f: Float(rect.minY))
            case 2: FS_MATRIX(a: -w, b: 0, c: 0, d: -h, e: Float(rect.maxX), f: Float(rect.maxY))
            case 3: FS_MATRIX(a: 0, b: -h, c: w, d: 0, e: Float(rect.minX), f: Float(rect.maxY))
            default: FS_MATRIX(a: w, b: 0, c: 0, d: h, e: Float(rect.minX), f: Float(rect.minY))
            }
            FPDFPageObj_SetMatrix(o, &m)
            FPDFPage_InsertObject(page, o)
        }
    }

    /// Hands PDFium straight BGRA pixels (not premultiplied), which it stores with a soft mask for the alpha.
    private static func setBitmap(_ o: OpaquePointer, _ cg: CGImage) -> Bool {
        let w = cg.width, h = cg.height, stride = w * 4
        var px = [UInt8](repeating: 0, count: stride * h)
        let info = CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
        let drew: Bool = px.withUnsafeMutableBytes { raw in
            guard let ctx = CGContext(data: raw.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: stride,
                                      space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: info) else { return false }
            ctx.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
            return true
        }
        guard drew else { return false }
        // Undo the premultiplication.
        for i in Swift.stride(from: 0, to: px.count, by: 4) {
            let a = Int(px[i + 3])
            guard a > 0, a < 255 else { continue }
            px[i] = UInt8(min(255, Int(px[i]) * 255 / a))
            px[i + 1] = UInt8(min(255, Int(px[i + 1]) * 255 / a))
            px[i + 2] = UInt8(min(255, Int(px[i + 2]) * 255 / a))
        }
        return px.withUnsafeMutableBytes { raw -> Bool in
            guard let bmp = FPDFBitmap_CreateEx(Int32(w), Int32(h), Int32(FPDFBitmap_BGRA), raw.baseAddress, Int32(stride)) else { return false }
            defer { FPDFBitmap_Destroy(bmp) }
            return FPDFImageObj_SetBitmap(nil, 0, o, bmp) != 0
        }
    }

    // MARK: Page numbers, headers, footers, watermarks

    enum Spot: String, CaseIterable, Identifiable {
        case topLeft = "Top left", topCenter = "Top centre", topRight = "Top right"
        case bottomLeft = "Bottom left", bottomCenter = "Bottom centre", bottomRight = "Bottom right"
        var id: String { rawValue }
        var top: Bool { self == .topLeft || self == .topCenter || self == .topRight }
    }

    /// Width of `text` in a standard font, in points, measured by PDFium itself.
    private func width(_ text: String, font: String, size: Float) -> CGFloat {
        guard let o = FPDFPageObj_NewTextObj(handle, font, size) else { return 0 }
        defer { FPDFPageObj_Destroy(o) }
        Self.setText(o, text)
        return Self.bounds(o).width
    }

    /// Writes one line of text at a spot on every page in `pages`. `text` gets the page number and count
    /// through the placeholders {n} and {total}.
    func stamp(text template: String, pages: Range<Int>, spot: Spot, size: CGFloat, color: UIColor,
               firstNumber: Int, margin: CGFloat = 28) throws {
        let font = "Helvetica"
        let total = pages.count + firstNumber - 1
        var (r, g, b, a): (CGFloat, CGFloat, CGFloat, CGFloat) = (0, 0, 0, 1)
        color.getRed(&r, green: &g, blue: &b, alpha: &a)
        for (k, index) in pages.enumerated() {
            let text = template
                .replacingOccurrences(of: "{n}", with: String(firstNumber + k))
                .replacingOccurrences(of: "{total}", with: String(total))
            guard Self.isWinAnsi(text), !text.isEmpty else { continue }
            let w = width(text, font: font, size: Float(size))
            try onPage(index) { page in
                let f = Self.frame(page)
                let up = f.size
                let x: CGFloat = switch spot {
                case .topLeft, .bottomLeft: margin
                case .topCenter, .bottomCenter: (up.width - w) / 2
                case .topRight, .bottomRight: up.width - margin - w
                }
                let y: CGFloat = spot.top ? up.height - margin - size * 0.75 : margin
                guard let o = FPDFPageObj_NewTextObj(handle, font, Float(size)) else { return }
                Self.setText(o, text)
                let origin = f.toPage(CGPoint(x: x, y: y))
                let c = cos(f.angle), s = sin(f.angle)
                // Turn against the page's display rotation so the text reads upright on screen.
                var m = FS_MATRIX(a: Float(c), b: Float(s), c: Float(-s), d: Float(c), e: Float(origin.x), f: Float(origin.y))
                FPDFPageObj_SetMatrix(o, &m)
                FPDFPageObj_SetFillColor(o, UInt32(r * 255), UInt32(g * 255), UInt32(b * 255), UInt32(a * 255))
                FPDFPage_InsertObject(page, o)
            }
        }
    }

    /// A large diagonal (or flat) line of see-through text across the middle of each page.
    func watermark(_ text: String, pages: Range<Int>, size: CGFloat, color: UIColor, opacity: CGFloat, diagonal: Bool) throws {
        guard Self.isWinAnsi(text), !text.isEmpty else { throw PdfiumError.nothing }
        let font = "Helvetica-Bold"
        let w = width(text, font: font, size: Float(size))
        var (r, g, b, a): (CGFloat, CGFloat, CGFloat, CGFloat) = (0, 0, 0, 1)
        color.getRed(&r, green: &g, blue: &b, alpha: &a)
        for index in pages {
            try onPage(index) { page in
                let f = Self.frame(page)
                let up = f.size
                let tilt = diagonal ? atan2(up.height, up.width) : 0
                // Centre of the text sits at the centre of the page.
                let cx = up.width / 2, cy = up.height / 2
                let dx = -w / 2, dy = -size * 0.35
                let ox = cx + dx * cos(tilt) - dy * sin(tilt)
                let oy = cy + dx * sin(tilt) + dy * cos(tilt)
                guard let o = FPDFPageObj_NewTextObj(handle, font, Float(size)) else { return }
                Self.setText(o, text)
                let origin = f.toPage(CGPoint(x: ox, y: oy))
                let angle = tilt + f.angle
                var m = FS_MATRIX(a: Float(cos(angle)), b: Float(sin(angle)), c: Float(-sin(angle)), d: Float(cos(angle)),
                                  e: Float(origin.x), f: Float(origin.y))
                FPDFPageObj_SetMatrix(o, &m)
                FPDFPageObj_SetFillColor(o, UInt32(r * 255), UInt32(g * 255), UInt32(b * 255), UInt32(max(0, min(1, opacity)) * 255))
                FPDFPage_InsertObject(page, o)
            }
        }
    }

    // MARK: Flatten

    /// Turns comments and form fields into ordinary page content, so they can't be changed any more.
    func flatten() throws {
        for index in 0..<pageCount {
            try onPage(index, generate: false) { page in
                _ = FPDFPage_Flatten(page, Int32(FLAT_NORMALDISPLAY))
            }
        }
    }
}

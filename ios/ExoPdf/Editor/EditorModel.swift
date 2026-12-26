import PDFKit
import SwiftUI
import UIKit

enum Tool: String, CaseIterable, Identifiable {
    case select, editText, draw, text, note, shape, form
    var id: String { rawValue }

    var title: String {
        switch self {
        case .select: "Select"
        case .editText: "Edit text"
        case .draw: "Draw"
        case .text: "Text box"
        case .note: "Note"
        case .shape: "Shapes"
        case .form: "Form field"
        }
    }

    var symbol: String {
        switch self {
        case .select: "hand.point.up.left"
        case .editText: "character.cursor.ibeam"
        case .draw: "pencil.tip"
        case .text: "textformat"
        case .note: "text.bubble"
        case .shape: "square.on.circle"
        case .form: "rectangle.and.pencil.and.ellipsis"
        }
    }

    /// Tools that take over touches on the page (the page doesn't scroll while they're on).
    var usesOverlay: Bool { self != .select }
}

enum ShapeKind: String, CaseIterable, Identifiable {
    case rectangle, oval, line, arrow
    var id: String { rawValue }
    var symbol: String {
        switch self {
        case .rectangle: "rectangle"
        case .oval: "circle"
        case .line: "line.diagonal"
        case .arrow: "arrow.up.right"
        }
    }
}

enum FieldKind: String, CaseIterable, Identifiable {
    case text = "Text", checkbox = "Tick box", radio = "Choice", dropdown = "List", date = "Date", signature = "Signature"
    var id: String { rawValue }
}

enum Markup { case highlight, underline, strike }

struct Protection: Equatable {
    var user: String
    var owner: String
    var allowPrinting = true
    var allowCopying = true
    var allowChanges = true
}

/// A picture waiting to be placed on the page (signature, stamp, image).
struct Placement: Identifiable {
    let id = UUID()
    var image: UIImage
    var opaque: Bool
}

/// A tap on the page waiting for text (a text box or a note).
struct PendingText: Identifiable {
    let id = UUID()
    var tool: Tool
    var page: Int
    var point: CGPoint
    var text = ""
}

/// A form field drawn on the page waiting for its name.
struct PendingField: Identifiable {
    let id = UUID()
    var kind: FieldKind
    var page: Int
    var rect: CGRect
    var name: String
}

/// Everything about one open document while it's being edited.
@MainActor
final class EditorModel: ObservableObject {
    let file: OpenDoc
    @Published private(set) var pdf: PDFDocument
    @Published private(set) var dirty = false
    @Published private(set) var canUndo = false
    @Published private(set) var canRedo = false

    @Published var tool: Tool = .select { didSet { if tool != .select { selected = nil } } }
    @Published var ink = UIColor(hex: 0x1B2236)
    @Published var markColor = UIColor(hex: 0xFFD60A)
    @Published var lineWidth: CGFloat = 2.5
    @Published var shape: ShapeKind = .rectangle
    @Published var field: FieldKind = .text
    @Published var textSize: CGFloat = 14

    @Published var selected: PDFAnnotation?
    @Published var hasSelection = false
    @Published var placing: Placement?
    @Published var editing: TextRun?
    @Published var pendingText: PendingText?
    @Published var pendingField: PendingField?
    @Published var message: String?
    @Published var busy = false
    @Published var pageIndex = 0

    /// The password the file was opened with, if it has one.
    let password: String?
    /// Password and limits written on the next save. nil saves without a password.
    @Published var protection: Protection?

    weak var view: PDFView?
    weak var canvas: CanvasView?

    private var undoStack: [Data] = []
    private var redoStack: [Data] = []
    private let undoBytes = 160_000_000

    init(file: OpenDoc) {
        self.file = file
        pdf = file.document
        password = file.password
        if let password = file.password, file.document.isEncrypted {
            protection = Protection(user: password, owner: password)
        }
    }

    var title: String { file.title }
    var pageCount: Int { pdf.pageCount }

    // MARK: Undo

    /// Remembers the document as it is now, before a change.
    private func checkpoint(_ data: Data? = nil) {
        guard let data = data ?? pdf.dataRepresentation() else { return }
        undoStack.append(data)
        var total = undoStack.reduce(0) { $0 + $1.count }
        while undoStack.count > 1, total > undoBytes || undoStack.count > 30 {
            total -= undoStack.removeFirst().count
        }
        redoStack.removeAll()
        changed()
    }

    private func changed() {
        dirty = true
        canUndo = !undoStack.isEmpty
        canRedo = !redoStack.isEmpty
    }

    func undo() {
        guard let last = undoStack.popLast(), let now = pdf.dataRepresentation() else { return }
        redoStack.append(now)
        load(last)
        changed()
    }

    func redo() {
        guard let next = redoStack.popLast(), let now = pdf.dataRepresentation() else { return }
        undoStack.append(now)
        load(next)
        changed()
    }

    /// Shows new bytes in place of the current document, on the same page.
    private func load(_ data: Data) {
        guard let doc = PDFDocument(data: data) else {
            message = "The document couldn't be reloaded."
            return
        }
        if doc.isLocked, let password { doc.unlock(withPassword: password) }
        let keep = pageIndex
        selected = nil
        pdf = doc
        if let view {
            view.document = doc
            if let page = doc.page(at: min(keep, max(0, doc.pageCount - 1))) { view.go(to: page) }
        }
    }

    /// Runs a content edit through PDFium and shows the result.
    private func withPdfium(_ work: (PdfiumDocument) throws -> Void) -> Bool {
        guard let data = pdf.dataRepresentation() else {
            message = "The document couldn't be read."
            return false
        }
        do {
            let doc = try PdfiumDocument(data: data, password: password)
            try work(doc)
            let out = try doc.save()
            checkpoint(data)
            load(out)
            return true
        } catch {
            message = error.localizedDescription
            return false
        }
    }

    // MARK: Marking up selected text

    func markup(_ kind: Markup) {
        guard let selection = view?.currentSelection else { return }
        checkpoint()
        for line in selection.selectionsByLine() {
            for page in line.pages {
                let bounds = line.bounds(for: page)
                guard bounds.width > 0.5 else { continue }
                let subtype: PDFAnnotationSubtype = switch kind {
                case .highlight: .highlight
                case .underline: .underline
                case .strike: .strikeOut
                }
                let a = PDFAnnotation(bounds: bounds, forType: subtype, withProperties: nil)
                a.color = kind == .highlight ? markColor.withAlphaComponent(0.5) : ink
                page.addAnnotation(a)
            }
        }
        view?.clearSelection()
        hasSelection = false
    }

    func copySelection() {
        if let text = view?.currentSelection?.string { UIPasteboard.general.string = text }
    }

    // MARK: Drawing and shapes

    private func border(_ width: CGFloat) -> PDFBorder {
        let b = PDFBorder()
        b.lineWidth = width
        return b
    }

    /// A freehand stroke, in page space.
    func addInk(page: PDFPage, points: [CGPoint]) {
        guard points.count > 1 else { return }
        let xs = points.map(\.x), ys = points.map(\.y)
        let pad = lineWidth * 2
        let rect = CGRect(x: xs.min()! - pad, y: ys.min()! - pad,
                          width: xs.max()! - xs.min()! + pad * 2, height: ys.max()! - ys.min()! + pad * 2)
        let path = UIBezierPath()
        path.lineCapStyle = .round
        path.lineJoinStyle = .round
        path.move(to: CGPoint(x: points[0].x - rect.minX, y: points[0].y - rect.minY))
        for p in points.dropFirst() { path.addLine(to: CGPoint(x: p.x - rect.minX, y: p.y - rect.minY)) }
        checkpoint()
        let a = PDFAnnotation(bounds: rect, forType: .ink, withProperties: nil)
        a.add(path)
        a.color = ink
        a.border = border(lineWidth)
        page.addAnnotation(a)
    }

    /// A rectangle, oval, line or arrow from `a` to `b`, in page space.
    func addShape(page: PDFPage, from a: CGPoint, to b: CGPoint) {
        guard hypot(b.x - a.x, b.y - a.y) > 4 else { return }
        checkpoint()
        let annotation: PDFAnnotation
        switch shape {
        case .rectangle, .oval:
            let rect = CGRect(x: min(a.x, b.x), y: min(a.y, b.y), width: abs(b.x - a.x), height: abs(b.y - a.y))
            annotation = PDFAnnotation(bounds: rect.insetBy(dx: -lineWidth, dy: -lineWidth),
                                       forType: shape == .rectangle ? .square : .circle, withProperties: nil)
        case .line, .arrow:
            let pad = max(12, lineWidth * 5)
            let rect = CGRect(x: min(a.x, b.x) - pad, y: min(a.y, b.y) - pad,
                              width: abs(b.x - a.x) + pad * 2, height: abs(b.y - a.y) + pad * 2)
            annotation = PDFAnnotation(bounds: rect, forType: .line, withProperties: nil)
            annotation.startPoint = CGPoint(x: a.x - rect.minX, y: a.y - rect.minY)
            annotation.endPoint = CGPoint(x: b.x - rect.minX, y: b.y - rect.minY)
            annotation.startLineStyle = .none
            annotation.endLineStyle = shape == .arrow ? .openArrow : .none
        }
        annotation.color = ink
        annotation.border = border(lineWidth)
        page.addAnnotation(annotation)
    }

    // MARK: Taps on the page

    func tapped(page: PDFPage, at point: CGPoint) {
        let index = pdf.index(for: page)
        guard index != NSNotFound else { return }
        switch tool {
        case .editText:
            findText(page: index, at: point)
        case .text, .note:
            pendingText = PendingText(tool: tool, page: index, point: point)
        default:
            break
        }
    }

    private func findText(page index: Int, at point: CGPoint) {
        guard let data = pdf.dataRepresentation() else { return }
        do {
            let doc = try PdfiumDocument(data: data, password: password)
            if let run = try doc.textRun(page: index, at: point), !run.text.trimmingCharacters(in: .whitespaces).isEmpty {
                editing = run
            } else {
                message = "There's no text there. Tap on a word to change it. Scanned pages are pictures and have no text to edit."
            }
        } catch {
            message = error.localizedDescription
        }
    }

    func applyTextEdit(_ run: TextRun, text: String) {
        editing = nil
        guard text != run.text else { return }
        _ = withPdfium { try $0.setText(run, to: text) }
    }

    func finishPendingText(_ pending: PendingText) {
        pendingText = nil
        let text = pending.text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, let page = pdf.page(at: pending.page) else { return }
        checkpoint()
        if pending.tool == .note {
            let a = PDFAnnotation(bounds: CGRect(x: pending.point.x - 10, y: pending.point.y - 10, width: 22, height: 22),
                                  forType: .text, withProperties: nil)
            a.contents = text
            a.color = markColor
            a.iconType = .comment
            page.addAnnotation(a)
        } else {
            let font = UIFont.systemFont(ofSize: textSize)
            let size = (text as NSString).boundingRect(
                with: CGSize(width: 320, height: 2000), options: [.usesLineFragmentOrigin],
                attributes: [.font: font], context: nil).size
            let rect = CGRect(x: pending.point.x, y: pending.point.y - size.height - 6,
                              width: ceil(size.width) + 10, height: ceil(size.height) + 8)
            let a = PDFAnnotation(bounds: rect, forType: .freeText, withProperties: nil)
            a.contents = text
            a.font = font
            a.fontColor = ink
            a.color = .clear
            a.border = border(0)
            page.addAnnotation(a)
            // Ready to move or resize straight away, instead of starting another text box.
            tool = .select
            selected = a
        }
    }

    // MARK: Selected comments

    func select(_ annotation: PDFAnnotation?) { selected = annotation }

    func deleteSelected() {
        guard let a = selected, let page = a.page else { return }
        checkpoint()
        page.removeAnnotation(a)
        selected = nil
    }

    func recolorSelected(_ color: UIColor) {
        guard let a = selected else { return }
        checkpoint()
        switch a.type {
        case "FreeText": a.fontColor = color
        case "Highlight": a.color = color.withAlphaComponent(0.5)
        default: a.color = color
        }
        // PDFKit redraws an annotation when it's put back.
        if let page = a.page { page.removeAnnotation(a); page.addAnnotation(a) }
    }

    func editSelectedText(_ text: String) {
        guard let a = selected else { return }
        checkpoint()
        a.contents = text
        if let page = a.page { page.removeAnnotation(a); page.addAnnotation(a) }
    }

    /// Moving a comment: checkpoint once when the drag starts, then move freely.
    func beginMove() { checkpoint() }

    func move(_ a: PDFAnnotation, by delta: CGSize) {
        a.bounds = a.bounds.offsetBy(dx: delta.width, dy: delta.height)
    }

    /// Comments whose box can be resized freely. Ink and lines keep their drawn shape, so they only move.
    static func isResizable(_ a: PDFAnnotation) -> Bool {
        ["FreeText", "Square", "Circle", "Stamp"].contains(a.type ?? "")
    }

    /// Resizing a comment: the new box in page space. Text boxes keep their font and re-wrap.
    func resize(_ a: PDFAnnotation, to rect: CGRect) {
        a.bounds = rect.standardized
    }

    /// Text size of the selected text box, if one is selected.
    var selectedTextSize: CGFloat? {
        guard let a = selected, a.type == "FreeText" else { return nil }
        return a.font?.pointSize ?? textSize
    }

    /// Makes the selected text box's text bigger or smaller. The box keeps its width and
    /// grows downwards when the text no longer fits, so nothing gets cut off.
    func stepSelectedTextSize(by step: CGFloat) {
        guard let a = selected, a.type == "FreeText" else { return }
        let old = a.font ?? .systemFont(ofSize: textSize)
        let size = min(96, max(6, (old.pointSize + step).rounded()))
        guard size != old.pointSize else { return }
        checkpoint()
        objectWillChange.send() // the size shown in the bar
        let font = old.withSize(size)
        a.font = font
        let text = (a.contents ?? "") as NSString
        let needed = text.boundingRect(
            with: CGSize(width: max(10, a.bounds.width - 10), height: 10_000),
            options: [.usesLineFragmentOrigin], attributes: [.font: font], context: nil).height + 8
        if needed > a.bounds.height {
            // Page space has y going up: keep the top edge where it is.
            var r = a.bounds
            r.origin.y = r.maxY - ceil(needed)
            r.size.height = ceil(needed)
            a.bounds = r
        }
        refresh(a)
    }

    /// PDFKit redraws an annotation reliably when it's put back on its page.
    func refresh(_ a: PDFAnnotation) {
        if let page = a.page { page.removeAnnotation(a); page.addAnnotation(a) }
    }

    // MARK: Pictures (signatures, stamps, images)

    func place(_ image: UIImage, opaque: Bool) {
        tool = .select
        placing = Placement(image: image, opaque: opaque)
    }

    func commitPlacement() {
        guard let placement = placing, let target = canvas?.placementTarget() else {
            placing = nil
            return
        }
        let index = pdf.index(for: target.page)
        placing = nil
        _ = withPdfium { try $0.addImage(placement.image, page: index, in: target.rect, opaque: placement.opaque) }
    }

    // MARK: Form fields

    func drewField(page: PDFPage, rect: CGRect) {
        guard rect.width > 6, rect.height > 6 else { return }
        let index = pdf.index(for: page)
        let count = existingFieldNames().count + 1
        pendingField = PendingField(kind: field, page: index, rect: rect, name: "\(field.rawValue.replacingOccurrences(of: " ", with: "")) \(count)")
    }

    private func existingFieldNames() -> Set<String> {
        var names = Set<String>()
        for i in 0..<pdf.pageCount {
            for a in pdf.page(at: i)?.annotations ?? [] where a.type == "Widget" {
                if let n = a.fieldName { names.insert(n) }
            }
        }
        return names
    }

    func finishField(_ f: PendingField) {
        pendingField = nil
        guard let page = pdf.page(at: f.page) else { return }
        var name = f.name.trimmingCharacters(in: .whitespaces)
        if name.isEmpty { name = f.kind.rawValue }
        checkpoint()
        var rect = f.rect
        if f.kind == .checkbox || f.kind == .radio {
            let side = min(max(min(rect.width, rect.height), 12), 24)
            rect = CGRect(x: rect.minX, y: rect.maxY - side, width: side, height: side)
        }
        let a = PDFAnnotation(bounds: rect, forType: .widget, withProperties: nil)
        a.fieldName = name
        a.backgroundColor = UIColor(hex: 0x3346F0, alpha: 0.08)
        a.border = border(1)
        a.color = UIColor(hex: 0x3346F0, alpha: 0.6)
        switch f.kind {
        case .text, .date:
            a.widgetFieldType = .text
            a.font = .systemFont(ofSize: min(12, max(8, rect.height * 0.6)))
            a.fontColor = .black
            a.widgetStringValue = ""
        case .checkbox:
            a.widgetFieldType = .button
            a.widgetControlType = .checkBoxControl
        case .radio:
            a.widgetFieldType = .button
            a.widgetControlType = .radioButtonControl
            a.buttonWidgetStateString = "Choice \(existingFieldNames().count)"
        case .dropdown:
            a.widgetFieldType = .choice
            a.choices = ["Option 1", "Option 2", "Option 3"]
            a.isListChoice = false
            a.font = .systemFont(ofSize: min(12, max(8, rect.height * 0.6)))
        case .signature:
            a.widgetFieldType = .signature
        }
        page.addAnnotation(a)
    }

    /// Every filled-in field as CSV: name, value, page.
    func formCSV() -> String {
        var rows = ["Field,Value,Page"]
        func esc(_ s: String) -> String { "\"" + s.replacingOccurrences(of: "\"", with: "\"\"") + "\"" }
        for i in 0..<pdf.pageCount {
            for a in pdf.page(at: i)?.annotations ?? [] where a.type == "Widget" {
                let value: String
                if a.widgetFieldType == .button {
                    value = a.buttonWidgetState == .onState ? (a.buttonWidgetStateString.isEmpty ? "Yes" : a.buttonWidgetStateString) : ""
                } else {
                    value = a.widgetStringValue ?? ""
                }
                rows.append("\(esc(a.fieldName ?? "")),\(esc(value)),\(i + 1)")
            }
        }
        return rows.joined(separator: "\n")
    }

    var hasForm: Bool {
        (0..<pdf.pageCount).contains { pdf.page(at: $0)?.annotations.contains { $0.type == "Widget" } == true }
    }

    func clearForm() {
        checkpoint()
        for i in 0..<pdf.pageCount {
            for a in pdf.page(at: i)?.annotations ?? [] where a.type == "Widget" {
                if a.widgetFieldType == .button { a.buttonWidgetState = .offState } else if a.widgetFieldType != .signature { a.widgetStringValue = "" }
            }
        }
    }

    // MARK: Find and replace

    func find(_ text: String) -> [PDFSelection] {
        guard !text.isEmpty else { return [] }
        return pdf.findString(text, withOptions: [.caseInsensitive])
    }

    /// Returns how many places changed.
    func replaceAll(_ find: String, with replacement: String) -> Int {
        var n = 0
        _ = withPdfium { n = try $0.replaceAll(find, with: replacement) }
        return n
    }

    // MARK: Whole-document tools

    func pageNumbers(template: String, spot: PdfiumDocument.Spot, size: CGFloat, first: Int, pages: Range<Int>) {
        _ = withPdfium { try $0.stamp(text: template, pages: pages, spot: spot, size: size, color: .black, firstNumber: first) }
    }

    func watermark(_ text: String, size: CGFloat, color: UIColor, opacity: CGFloat, diagonal: Bool) {
        _ = withPdfium { try $0.watermark(text, pages: 0..<$0.pageCount, size: size, color: color, opacity: opacity, diagonal: diagonal) }
    }

    func flatten() {
        _ = withPdfium { try $0.flatten() }
    }

    func setProtection(_ p: Protection?) {
        protection = p
        dirty = true
    }

    // MARK: Pages

    func rotate(_ indices: [Int], by degrees: Int) {
        guard !indices.isEmpty else { return }
        checkpoint()
        for i in indices { if let p = pdf.page(at: i) { p.rotation = (p.rotation + degrees + 360) % 360 } }
        refresh()
    }

    func delete(_ indices: [Int]) {
        guard !indices.isEmpty, indices.count < pdf.pageCount else {
            message = "A PDF needs at least one page, so the last page can't be deleted."
            return
        }
        checkpoint()
        for i in indices.sorted(by: >) { pdf.removePage(at: i) }
        refresh()
    }

    func duplicate(_ indices: [Int]) {
        guard !indices.isEmpty else { return }
        checkpoint()
        for i in indices.sorted(by: >) {
            if let copy = pdf.page(at: i)?.copy() as? PDFPage { pdf.insert(copy, at: i + 1) }
        }
        refresh()
    }

    func move(from: Int, to: Int) {
        guard from != to, let page = pdf.page(at: from) else { return }
        checkpoint()
        pdf.removePage(at: from)
        pdf.insert(page, at: min(to, pdf.pageCount))
        refresh()
    }

    func reverse() {
        checkpoint()
        let pages = (0..<pdf.pageCount).compactMap { pdf.page(at: $0) }
        for _ in pages.indices { pdf.removePage(at: 0) }
        for (k, p) in pages.reversed().enumerated() { pdf.insert(p, at: k) }
        refresh()
    }

    func insertBlank(after index: Int) {
        let size = pdf.page(at: max(0, index))?.bounds(for: .mediaBox).size ?? CGSize(width: 595, height: 842)
        let page = PDFPage()
        page.setBounds(CGRect(origin: .zero, size: size), for: .mediaBox)
        checkpoint()
        pdf.insert(page, at: min(index + 1, pdf.pageCount))
        refresh()
    }

    func insertPages(from url: URL, at index: Int) {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        guard let other = PDFDocument(url: url), !other.isLocked else {
            message = "That PDF couldn't be added. If it has a password, open it in ExoPdf first and remove the password."
            return
        }
        checkpoint()
        var at = min(index, pdf.pageCount)
        for i in 0..<other.pageCount {
            if let p = other.page(at: i)?.copy() as? PDFPage {
                pdf.insert(p, at: at)
                at += 1
            }
        }
        refresh()
    }

    /// The chosen pages as a new PDF file, ready to share.
    func extract(_ indices: [Int]) -> URL? {
        let out = PDFDocument()
        for (k, i) in indices.sorted().enumerated() {
            if let p = pdf.page(at: i)?.copy() as? PDFPage { out.insert(p, at: k) }
        }
        let url = Self.tempURL(name: "\(title) - pages.pdf")
        return out.write(to: url) ? url : nil
    }

    private func refresh() {
        view?.layoutDocumentView()
        objectWillChange.send()
    }

    // MARK: Saving

    private func writeOptions() -> [PDFDocumentWriteOption: Any] {
        guard let p = protection, !p.user.isEmpty || !p.owner.isEmpty else { return [:] }
        var options: [PDFDocumentWriteOption: Any] = [:]
        if !p.user.isEmpty { options[.userPasswordOption] = p.user }
        options[.ownerPasswordOption] = p.owner.isEmpty ? p.user : p.owner
        var allowed: CGPDFAccessPermissions = [.allowsLowQualityPrinting, .allowsHighQualityPrinting, .allowsContentCopying,
                                               .allowsContentAccessibility, .allowsCommenting, .allowsFormFieldEntry,
                                               .allowsDocumentChanges, .allowsDocumentAssembly]
        if !p.allowPrinting { allowed.subtract([.allowsLowQualityPrinting, .allowsHighQualityPrinting]) }
        if !p.allowCopying { allowed.remove(.allowsContentCopying) }
        if !p.allowChanges { allowed.subtract([.allowsDocumentChanges, .allowsDocumentAssembly, .allowsCommenting]) }
        options[PDFDocumentWriteOption(rawValue: kCGPDFContextAccessPermissions as String)] = NSNumber(value: allowed.rawValue)
        return options
    }

    static func tempURL(name: String) -> URL {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let safe = name.replacingOccurrences(of: "/", with: "-")
        return folder.appendingPathComponent(safe)
    }

    /// Writes the document to a new file (for Save a copy and Share).
    func exportCopy() -> URL? {
        let url = Self.tempURL(name: file.url.lastPathComponent)
        return pdf.write(to: url, withOptions: writeOptions()) ? url : nil
    }

    /// Saves over the original file. Returns false (with a message) when that isn't possible.
    @discardableResult
    func save() -> Bool {
        guard let temp = exportCopy(), let data = try? Data(contentsOf: temp) else {
            message = "ExoPdf couldn't save this file."
            return false
        }
        var error: NSError?
        var ok = false
        NSFileCoordinator().coordinate(writingItemAt: file.url, options: .forReplacing, error: &error) { url in
            ok = (try? data.write(to: url, options: .atomic)) != nil
        }
        guard ok, error == nil else {
            message = "ExoPdf can't save over this file here. Use Save a copy to keep your changes."
            return false
        }
        dirty = false
        return true
    }
}

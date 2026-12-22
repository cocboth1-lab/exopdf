import PDFKit
import SwiftUI
import UIKit

/// The page area: PDFKit's view, with a layer on top for drawing, shapes, form fields and taps,
/// and a movable picture while a signature, stamp or image is being placed.
final class CanvasView: UIView, UIGestureRecognizerDelegate {
    let pdfView = PDFView()
    private let overlay = UIView()
    private let preview = CAShapeLayer()
    private var points: [CGPoint] = []
    private var start: CGPoint?
    private weak var model: EditorModel?

    private let placementView = UIImageView()
    private var placementID: UUID?

    private var moving: PDFAnnotation?
    private var lastPagePoint: CGPoint?

    /// Frame and handles around the selected comment.
    private let selectionFrame = SelectionFrame()
    private var framed: PDFAnnotation?
    private var frameLink: CADisplayLink?
    private var resizeStart: CGRect?

    init(model: EditorModel) {
        self.model = model
        super.init(frame: .zero)
        backgroundColor = Exo.benchUI

        pdfView.document = model.pdf
        pdfView.displayDirection = .vertical
        pdfView.displayMode = .singlePageContinuous
        pdfView.displaysPageBreaks = true
        pdfView.pageBreakMargins = UIEdgeInsets(top: 10, left: 10, bottom: 10, right: 10)
        pdfView.backgroundColor = Exo.benchUI
        pdfView.autoScales = true
        addSubview(pdfView)

        overlay.backgroundColor = .clear
        overlay.isUserInteractionEnabled = false
        preview.fillColor = UIColor.clear.cgColor
        preview.lineCap = .round
        preview.lineJoin = .round
        overlay.layer.addSublayer(preview)
        addSubview(overlay)

        selectionFrame.isHidden = true
        for h in selectionFrame.handles {
            h.addGestureRecognizer(UIPanGestureRecognizer(target: self, action: #selector(resizeComment(_:))))
        }
        addSubview(selectionFrame)

        placementView.isUserInteractionEnabled = true
        placementView.contentMode = .scaleAspectFit
        placementView.layer.borderColor = UIColor(hex: 0x3346F0).cgColor
        placementView.layer.borderWidth = 1.5
        placementView.isHidden = true
        placementView.addGestureRecognizer(UIPanGestureRecognizer(target: self, action: #selector(dragPlacement(_:))))
        placementView.addGestureRecognizer(UIPinchGestureRecognizer(target: self, action: #selector(pinchPlacement(_:))))
        let handle = UIView(frame: CGRect(x: 0, y: 0, width: 28, height: 28))
        handle.backgroundColor = UIColor(hex: 0x3346F0)
        handle.layer.cornerRadius = 14
        handle.layer.borderColor = UIColor.white.cgColor
        handle.layer.borderWidth = 2
        handle.tag = 7
        handle.addGestureRecognizer(UIPanGestureRecognizer(target: self, action: #selector(resizePlacement(_:))))
        placementView.addSubview(handle)
        addSubview(placementView)

        let tap = UITapGestureRecognizer(target: self, action: #selector(tapPage(_:)))
        tap.delegate = self
        pdfView.addGestureRecognizer(tap)
        let pan = UIPanGestureRecognizer(target: self, action: #selector(panComment(_:)))
        pan.delegate = self
        pan.maximumNumberOfTouches = 1
        pdfView.addGestureRecognizer(pan)

        NotificationCenter.default.addObserver(self, selector: #selector(pageChanged), name: .PDFViewPageChanged, object: pdfView)
        NotificationCenter.default.addObserver(self, selector: #selector(selectionChanged), name: .PDFViewSelectionChanged, object: pdfView)
        model.view = pdfView
        model.canvas = self
    }

    required init?(coder: NSCoder) { fatalError("not used") }

    deinit {
        NotificationCenter.default.removeObserver(self)
        frameLink?.invalidate()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        pdfView.frame = bounds
        overlay.frame = bounds
        preview.frame = overlay.bounds
        layoutHandle()
    }

    // MARK: State from the model

    func update(tool: Tool, twoUp: Bool, placement: Placement?, selected: PDFAnnotation?) {
        overlay.isUserInteractionEnabled = tool.usesOverlay && placement == nil
        showFrame(for: tool == .select && placement == nil ? selected : nil)
        let mode: PDFDisplayMode = twoUp ? .twoUpContinuous : .singlePageContinuous
        if pdfView.displayMode != mode {
            let keep = pdfView.currentPage
            pdfView.displayMode = mode
            pdfView.autoScales = true
            if let keep { pdfView.go(to: keep) }
        }
        if let placement, placement.id != placementID {
            placementID = placement.id
            showPlacement(placement.image)
        } else if placement == nil, placementID != nil {
            placementID = nil
            placementView.isHidden = true
        }
    }

    @objc private func pageChanged() {
        guard let page = pdfView.currentPage, let doc = pdfView.document else { return }
        let index = doc.index(for: page)
        DispatchQueue.main.async { [weak self] in self?.model?.pageIndex = index }
    }

    @objc private func selectionChanged() {
        let has = !(pdfView.currentSelection?.string ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        DispatchQueue.main.async { [weak self] in
            if self?.model?.hasSelection != has { self?.model?.hasSelection = has }
        }
    }

    // MARK: Page coordinates

    private func pagePoint(_ p: CGPoint) -> (PDFPage, CGPoint)? {
        guard let page = pdfView.page(for: p, nearest: true) else { return nil }
        return (page, pdfView.convert(p, to: page))
    }

    // MARK: Drawing, shapes and form fields (overlay touches)

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard overlay.isUserInteractionEnabled, let t = touches.first, let model else { return super.touchesBegan(touches, with: event) }
        let p = t.location(in: overlay)
        start = p
        points = [p]
        preview.strokeColor = (model.tool == .form ? UIColor(hex: 0x3346F0) : model.ink).cgColor
        preview.lineWidth = model.tool == .form ? 1.5 : model.lineWidth * pdfView.scaleFactor
        preview.lineDashPattern = model.tool == .form ? [5, 4] : nil
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard overlay.isUserInteractionEnabled, let t = touches.first, let model, let start else { return }
        let p = t.location(in: overlay)
        let path = UIBezierPath()
        switch model.tool {
        case .draw:
            points.append(p)
            path.move(to: points[0])
            for q in points.dropFirst() { path.addLine(to: q) }
        case .shape:
            points = [start, p]
            switch model.shape {
            case .rectangle: path.append(UIBezierPath(rect: rect(start, p)))
            case .oval: path.append(UIBezierPath(ovalIn: rect(start, p)))
            case .line, .arrow:
                path.move(to: start)
                path.addLine(to: p)
                if model.shape == .arrow { addArrowHead(to: path, from: start, to: p) }
            }
        case .form:
            points = [start, p]
            path.append(UIBezierPath(rect: rect(start, p)))
        default:
            points = [start, p]
        }
        preview.path = path.cgPath
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard overlay.isUserInteractionEnabled, let t = touches.first, let model, let start else { return }
        let end = t.location(in: overlay)
        preview.path = nil
        defer { self.start = nil; points = [] }
        guard let hit = pagePoint(start) else { return }
        let page = hit.0, a = hit.1
        switch model.tool {
        case .draw:
            let pts = points.map { pdfView.convert($0, to: page) }
            model.addInk(page: page, points: pts)
        case .shape:
            model.addShape(page: page, from: a, to: pdfView.convert(end, to: page))
        case .form:
            let r = pdfView.convert(rect(start, end), to: page)
            model.drewField(page: page, rect: r)
        case .editText, .text, .note:
            if hypot(end.x - start.x, end.y - start.y) < 12 { model.tapped(page: page, at: a) }
        case .select:
            break
        }
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        preview.path = nil
        start = nil
        points = []
    }

    private func rect(_ a: CGPoint, _ b: CGPoint) -> CGRect {
        CGRect(x: min(a.x, b.x), y: min(a.y, b.y), width: abs(b.x - a.x), height: abs(b.y - a.y))
    }

    private func addArrowHead(to path: UIBezierPath, from a: CGPoint, to b: CGPoint) {
        let angle = atan2(b.y - a.y, b.x - a.x), len: CGFloat = 14
        path.move(to: CGPoint(x: b.x - len * cos(angle - 0.45), y: b.y - len * sin(angle - 0.45)))
        path.addLine(to: b)
        path.addLine(to: CGPoint(x: b.x - len * cos(angle + 0.45), y: b.y - len * sin(angle + 0.45)))
    }

    // MARK: Selecting and moving comments (Select tool)

    private func comment(at p: CGPoint) -> PDFAnnotation? {
        guard let hit = pagePoint(p), let a = hit.0.annotation(at: hit.1) else { return nil }
        return a.type == "Widget" || a.type == "Link" || a.type == "Popup" ? nil : a
    }

    @objc private func tapPage(_ g: UITapGestureRecognizer) {
        guard let model, model.tool == .select, model.placing == nil else { return }
        model.select(comment(at: g.location(in: pdfView)))
    }

    @objc private func panComment(_ g: UIPanGestureRecognizer) {
        guard let model else { return }
        let p = g.location(in: pdfView)
        switch g.state {
        case .began:
            guard let a = moving, let page = a.page else { return }
            model.beginMove()
            lastPagePoint = pdfView.convert(p, to: page)
        case .changed:
            guard let a = moving, let page = a.page, let last = lastPagePoint else { return }
            let q = pdfView.convert(p, to: page)
            model.move(a, by: CGSize(width: q.x - last.x, height: q.y - last.y))
            lastPagePoint = q
        default:
            if let a = moving { model.refresh(a) }
            moving = nil
            lastPagePoint = nil
        }
    }

    // MARK: Selection frame and free resizing

    private func showFrame(for a: PDFAnnotation?) {
        framed = a
        guard a != nil else {
            selectionFrame.isHidden = true
            frameLink?.invalidate()
            frameLink = nil
            return
        }
        selectionFrame.isHidden = false
        selectionFrame.showsHandles = a.map(EditorModel.isResizable) ?? false
        bringSubviewToFront(selectionFrame)
        if !placementView.isHidden { bringSubviewToFront(placementView) }
        if frameLink == nil {
            // Follows the comment while the page scrolls and zooms.
            let link = CADisplayLink(target: self, selector: #selector(placeFrame))
            link.add(to: .main, forMode: .common)
            frameLink = link
        }
        placeFrame()
    }

    @objc private func placeFrame() {
        guard let a = framed, let page = a.page else { selectionFrame.isHidden = true; return }
        let r = pdfView.convert(a.bounds, from: page)
        selectionFrame.frame = convert(r, from: pdfView).insetBy(dx: -SelectionFrame.pad, dy: -SelectionFrame.pad)
    }

    @objc private func resizeComment(_ g: UIPanGestureRecognizer) {
        guard let model, let a = framed, let page = a.page, let handle = g.view as? SelectionFrame.Handle else { return }
        switch g.state {
        case .began:
            model.beginMove()
            resizeStart = convert(pdfView.convert(a.bounds, from: page), from: pdfView)
        case .changed:
            guard let r0 = resizeStart else { return }
            let d = g.translation(in: self)
            var minX = r0.minX, minY = r0.minY, maxX = r0.maxX, maxY = r0.maxY
            if handle.edges.contains(.left) { minX += d.x }
            if handle.edges.contains(.right) { maxX += d.x }
            if handle.edges.contains(.top) { minY += d.y }
            if handle.edges.contains(.bottom) { maxY += d.y }
            let least: CGFloat = 24
            if maxX - minX < least { if handle.edges.contains(.left) { minX = maxX - least } else { maxX = minX + least } }
            if maxY - minY < least { if handle.edges.contains(.top) { minY = maxY - least } else { maxY = minY + least } }
            let screen = CGRect(x: minX, y: minY, width: maxX - minX, height: maxY - minY)
            model.resize(a, to: pdfView.convert(convert(screen, to: pdfView), to: page))
            placeFrame()
        default:
            resizeStart = nil
            model.refresh(a)
        }
    }

    override func gestureRecognizerShouldBegin(_ g: UIGestureRecognizer) -> Bool {
        guard g is UIPanGestureRecognizer, g.view === pdfView else { return true }
        // A drag that starts on a comment moves it (and selects it); anywhere else the page scrolls.
        guard let model, model.tool == .select, model.placing == nil,
              let a = comment(at: g.location(in: pdfView)) else { return false }
        moving = a
        if model.selected !== a { model.select(a) }
        return true
    }

    func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool {
        g is UITapGestureRecognizer
    }

    // MARK: Placing a picture

    private func showPlacement(_ image: UIImage) {
        let maxW = min(bounds.width * 0.6, 320)
        let aspect = image.size.height / max(image.size.width, 1)
        var w = maxW, h = maxW * aspect
        if h > bounds.height * 0.4 { h = bounds.height * 0.4; w = h / max(aspect, 0.01) }
        placementView.image = image
        placementView.frame = CGRect(x: (bounds.width - w) / 2, y: (bounds.height - h) / 2, width: w, height: h)
        placementView.isHidden = false
        bringSubviewToFront(placementView)
        layoutHandle()
    }

    private func layoutHandle() {
        guard let handle = placementView.viewWithTag(7) else { return }
        handle.center = CGPoint(x: placementView.bounds.maxX, y: placementView.bounds.maxY)
    }

    @objc private func dragPlacement(_ g: UIPanGestureRecognizer) {
        let d = g.translation(in: self)
        placementView.center = CGPoint(x: placementView.center.x + d.x, y: placementView.center.y + d.y)
        g.setTranslation(.zero, in: self)
    }

    @objc private func pinchPlacement(_ g: UIPinchGestureRecognizer) {
        scalePlacement(by: g.scale)
        g.scale = 1
    }

    @objc private func resizePlacement(_ g: UIPanGestureRecognizer) {
        let d = g.translation(in: self)
        let f = placementView.frame
        let k = max(0.2, (f.width + d.x) / max(f.width, 1))
        let newW = f.width * k
        guard newW > 30, newW < bounds.width * 1.5 else { return }
        placementView.frame = CGRect(x: f.minX, y: f.minY, width: newW, height: f.height * k)
        layoutHandle()
        g.setTranslation(.zero, in: self)
    }

    private func scalePlacement(by k: CGFloat) {
        let f = placementView.frame
        let w = f.width * k, h = f.height * k
        guard w > 30, w < bounds.width * 1.5 else { return }
        placementView.frame = CGRect(x: f.midX - w / 2, y: f.midY - h / 2, width: w, height: h)
        layoutHandle()
    }

    /// The page under the picture and the picture's rectangle on it, in page space.
    func placementTarget() -> (page: PDFPage, rect: CGRect)? {
        let frame = convert(placementView.frame, to: pdfView)
        guard let page = pdfView.page(for: CGPoint(x: frame.midX, y: frame.midY), nearest: true) else { return nil }
        return (page, pdfView.convert(frame, to: page))
    }
}

/// SwiftUI wrapper for the canvas.
struct CanvasRepresentable: UIViewRepresentable {
    @ObservedObject var model: EditorModel
    var twoUp: Bool

    func makeUIView(context: Context) -> CanvasView { CanvasView(model: model) }

    func updateUIView(_ view: CanvasView, context: Context) {
        view.update(tool: model.tool, twoUp: twoUp, placement: model.placing, selected: model.selected)
    }
}

/// A thin outline around the selected comment, with 8 handles for free resizing.
/// Only the handles take touches, so drags on the comment itself still move it.
final class SelectionFrame: UIView {
    static let pad: CGFloat = 4

    final class Handle: UIView {
        let edges: UIRectEdge
        init(edges: UIRectEdge) {
            self.edges = edges
            super.init(frame: CGRect(x: 0, y: 0, width: 32, height: 32))
            let dot = UIView(frame: CGRect(x: 9, y: 9, width: 14, height: 14))
            dot.backgroundColor = .white
            dot.layer.cornerRadius = 7
            dot.layer.borderColor = UIColor(hex: 0x3346F0).cgColor
            dot.layer.borderWidth = 2
            dot.isUserInteractionEnabled = false
            addSubview(dot)
            accessibilityLabel = "Resize"
            isAccessibilityElement = true
        }
        required init?(coder: NSCoder) { fatalError("not used") }
    }

    let handles: [Handle] = [
        Handle(edges: [.top, .left]), Handle(edges: .top), Handle(edges: [.top, .right]), Handle(edges: .right),
        Handle(edges: [.bottom, .right]), Handle(edges: .bottom), Handle(edges: [.bottom, .left]), Handle(edges: .left),
    ]
    var showsHandles = true { didSet { handles.forEach { $0.isHidden = !showsHandles } } }
    private let outline = CAShapeLayer()

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        outline.fillColor = UIColor.clear.cgColor
        outline.strokeColor = UIColor(hex: 0x3346F0).cgColor
        outline.lineWidth = 1.5
        outline.lineDashPattern = [5, 3]
        layer.addSublayer(outline)
        handles.forEach(addSubview)
    }
    required init?(coder: NSCoder) { fatalError("not used") }

    override func layoutSubviews() {
        super.layoutSubviews()
        let r = bounds.insetBy(dx: Self.pad, dy: Self.pad)
        outline.frame = bounds
        outline.path = UIBezierPath(rect: r).cgPath
        let xs = [r.minX, r.midX, r.maxX], ys = [r.minY, r.midY, r.maxY]
        let spots = [(0, 0), (1, 0), (2, 0), (2, 1), (2, 2), (1, 2), (0, 2), (0, 1)]
        for (h, (i, j)) in zip(handles, spots) { h.center = CGPoint(x: xs[i], y: ys[j]) }
    }

    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
        guard showsHandles, !isHidden else { return nil }
        for h in handles where !h.isHidden && h.frame.contains(point) { return h }
        return nil
    }

    override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        handles.contains { !$0.isHidden && $0.frame.contains(point) }
    }
}

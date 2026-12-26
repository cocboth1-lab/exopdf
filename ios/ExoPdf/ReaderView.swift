import PDFKit
import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

/// The editor: the pages, a tool strip along the bottom, and document actions at the top.
struct ReaderView: View {
    @EnvironmentObject private var library: Library
    @StateObject private var model: EditorModel
    @Environment(\.dismiss) private var dismiss

    /// nil follows the screen: two pages side by side when it is wide (iPad, iPhone Duo open, landscape).
    @State private var twoUpChoice: Bool?
    @State private var finding = false
    @State private var sheet: Sheet?
    @State private var photo: PhotosPickerItem?
    @State private var pickingPhoto = false
    @State private var confirmClose = false
    @State private var exportURL: URL?
    @State private var savedToast = false
    @State private var editingNote: String?

    enum Sheet: String, Identifiable {
        case pages, sign, stamp, numbers, watermark, protect, formData
        var id: String { rawValue }
    }

    init(doc: OpenDoc) {
        _model = StateObject(wrappedValue: EditorModel(file: doc))
    }

    var body: some View {
        GeometryReader { geo in
            let wide = geo.size.width >= 700 && geo.size.width > geo.size.height * 1.05
            VStack(spacing: 0) {
                if finding {
                    FindBar(model: model) { finding = false }
                }
                CanvasRepresentable(model: model, twoUp: twoUpChoice ?? wide)
                    .overlay(alignment: .bottom) { floatingBars }
                toolStrip
            }
        }
        .background(Exo.bench.ignoresSafeArea())
        .navigationTitle(model.title)
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(true)
        .toolbarBackground(Exo.paper, for: .navigationBar)
        .toolbarBackground(.visible, for: .navigationBar)
        .toolbar { topBar }
        .sheet(item: $sheet) { which in sheetView(which) }
        .sheet(item: $model.editing) { run in
            TextEditSheet(run: run) { model.applyTextEdit(run, text: $0) }
        }
        .sheet(item: $model.pendingText) { pending in
            PendingTextSheet(pending: pending) { model.finishPendingText($0) }
        }
        .sheet(item: $model.pendingField) { field in
            FieldNameSheet(field: field) { model.finishField($0) }
        }
        .sheet(item: Binding(get: { exportURL.map(ShareItem.init) }, set: { exportURL = $0?.url })) { item in
            ShareSheet(items: [item.url])
        }
        .photosPicker(isPresented: $pickingPhoto, selection: $photo, matching: .images)
        .onChange(of: photo) { _, item in
            guard let item else { return }
            photo = nil
            Task {
                if let image = await PhotoLoader.image(from: item) {
                    model.place(image, opaque: !PhotoLoader.hasAlpha(image))
                } else {
                    model.message = "That picture couldn't be opened."
                }
            }
        }
        .alert(model.message ?? "", isPresented: Binding(get: { model.message != nil }, set: { if !$0 { model.message = nil } })) {
            Button("OK", role: .cancel) {}
        }
        .alert("Edit note", isPresented: Binding(get: { editingNote != nil }, set: { if !$0 { editingNote = nil } })) {
            TextField("Text", text: Binding(get: { editingNote ?? "" }, set: { editingNote = $0 }))
            Button("Save") {
                if let t = editingNote { model.editSelectedText(t) }
                editingNote = nil
            }
            Button("Cancel", role: .cancel) { editingNote = nil }
        }
        .confirmationDialog("Save your changes?", isPresented: $confirmClose, titleVisibility: .visible) {
            Button("Save") { if model.save() { close() } }
            Button("Don't save", role: .destructive) { close() }
            Button("Keep editing", role: .cancel) {}
        }
        .overlay(alignment: .top) {
            if savedToast {
                Text("Saved")
                    .font(ExoType.label)
                    .foregroundStyle(.white)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 7)
                    .background(Exo.chrome.opacity(0.9), in: Capsule())
                    .padding(.top, 8)
                    .transition(.opacity)
            }
        }
        .onDisappear { library.close(model.file) }
    }

    private func close() {
        library.close(model.file)
        dismiss()
    }

    // MARK: Top bar

    @ToolbarContentBuilder
    private var topBar: some ToolbarContent {
        ToolbarItem(placement: .topBarLeading) {
            Button {
                if model.dirty { confirmClose = true } else { close() }
            } label: {
                Image(systemName: "chevron.backward")
            }
            .accessibilityLabel("Close")
        }
        ToolbarItemGroup(placement: .topBarTrailing) {
            Button { model.undo() } label: { Image(systemName: "arrow.uturn.backward") }
                .disabled(!model.canUndo)
                .accessibilityLabel("Undo")
            Button { model.redo() } label: { Image(systemName: "arrow.uturn.forward") }
                .disabled(!model.canRedo)
                .accessibilityLabel("Redo")
            Button { finding.toggle() } label: { Image(systemName: "magnifyingglass") }
                .accessibilityLabel("Find and replace")
            Button { sheet = .pages } label: { Image(systemName: "square.grid.2x2") }
                .accessibilityLabel("Pages")
            moreMenu
            if model.dirty {
                Button("Save") {
                    if model.save() {
                        withAnimation { savedToast = true }
                        DispatchQueue.main.asyncAfter(deadline: .now() + 1.4) { withAnimation { savedToast = false } }
                    }
                }
                .fontWeight(.semibold)
            }
        }
    }

    private var moreMenu: some View {
        Menu {
            Section {
                Button("Save a copy or share", systemImage: "square.and.arrow.up") { exportURL = model.exportCopy() }
            }
            Section {
                Button("Page numbers and footers", systemImage: "number") { sheet = .numbers }
                Button("Watermark", systemImage: "drop") { sheet = .watermark }
                Button("Password and limits", systemImage: "lock") { sheet = .protect }
            }
            Section {
                if model.hasForm {
                    Button("Export form answers", systemImage: "tablecells") {
                        let url = EditorModel.tempURL(name: "\(model.title) - answers.csv")
                        try? model.formCSV().write(to: url, atomically: true, encoding: .utf8)
                        exportURL = url
                    }
                    Button("Clear the form", systemImage: "eraser") { model.clearForm() }
                }
                Button("Flatten comments and fields", systemImage: "square.3.layers.3d.down.right") { model.flatten() }
            }
            Section {
                Picker("Layout", selection: Binding(get: { twoUpChoice ?? false }, set: { twoUpChoice = $0 })) {
                    Label("One page", systemImage: "doc").tag(false)
                    Label("Two pages", systemImage: "book").tag(true)
                }
            }
        } label: {
            Image(systemName: "ellipsis.circle")
        }
        .accessibilityLabel("More")
    }

    // MARK: Bottom tools

    private var toolStrip: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 2) {
                ForEach(Tool.allCases) { tool in
                    toolButton(tool.title, tool.symbol, on: model.tool == tool && model.placing == nil) {
                        model.tool = model.tool == tool && tool != .select ? .select : tool
                    }
                }
                divider
                toolButton("Sign", "signature", on: false) { model.tool = .select; sheet = .sign }
                toolButton("Stamp", "seal", on: false) { model.tool = .select; sheet = .stamp }
                toolButton("Picture", "photo", on: false) { model.tool = .select; pickingPhoto = true }
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 6)
        }
        .background(Exo.paper.ignoresSafeArea(edges: .bottom))
        .overlay(alignment: .top) { Rectangle().fill(Exo.line).frame(height: 1) }
    }

    private var divider: some View {
        Rectangle().fill(Exo.line).frame(width: 1, height: 30).padding(.horizontal, 6)
    }

    private func toolButton(_ title: String, _ symbol: String, on: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 3) {
                Image(systemName: symbol).font(.system(size: 18, weight: .regular)).frame(height: 22)
                Text(title).font(ExoFont.font(10.5, 600, style: .caption2)).lineLimit(1)
            }
            .foregroundStyle(on ? Exo.cobalt : Exo.ink2)
            .frame(minWidth: 62)
            .padding(.vertical, 6)
            .background(on ? Exo.cobaltSoft : .clear, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
    }

    // MARK: Floating bars

    @ViewBuilder
    private var floatingBars: some View {
        if model.placing != nil {
            bar {
                Text("Drag to move, pinch or use the corner to resize").font(ExoType.small).foregroundStyle(.white.opacity(0.8))
                Spacer(minLength: 8)
                Button("Cancel") { model.placing = nil }.foregroundStyle(.white)
                Button("Place") { model.commitPlacement() }.fontWeight(.bold).foregroundStyle(.white)
            }
        } else if let selected = model.selected {
            bar {
                if selected.type == "FreeText" {
                    // Text size: the box keeps its size, these change the text inside it.
                    Button { model.stepSelectedTextSize(by: -2) } label: { Image(systemName: "textformat.size.smaller") }
                        .accessibilityLabel("Smaller text")
                    Text("\(Int(model.selectedTextSize ?? 14))")
                        .font(ExoType.small).monospacedDigit()
                        .foregroundStyle(.white.opacity(0.8))
                        .frame(minWidth: 22)
                    Button { model.stepSelectedTextSize(by: 2) } label: { Image(systemName: "textformat.size.larger") }
                        .accessibilityLabel("Bigger text")
                } else {
                    Text(kindName(selected)).font(ExoType.label).foregroundStyle(.white.opacity(0.8))
                }
                Spacer(minLength: 8)
                if selected.type == "FreeText" || selected.type == "Text" {
                    Button("Edit") { editingNote = selected.contents ?? "" }.foregroundStyle(.white)
                }
                colorDots { model.recolorSelected($0) }
                Button { model.deleteSelected() } label: { Image(systemName: "trash") }
                    .foregroundStyle(.white)
                    .accessibilityLabel("Delete")
            }
        } else if model.hasSelection && model.tool == .select {
            bar {
                Button("Highlight") { model.markup(.highlight) }
                Button("Underline") { model.markup(.underline) }
                Button("Strike") { model.markup(.strike) }
                Spacer(minLength: 4)
                Button { model.copySelection() } label: { Image(systemName: "doc.on.doc") }
                    .accessibilityLabel("Copy")
            }
            .foregroundStyle(.white)
        } else {
            toolOptions
        }
    }

    @ViewBuilder
    private var toolOptions: some View {
        switch model.tool {
        case .draw:
            bar {
                colorDots { model.ink = $0 }
                Spacer(minLength: 8)
                widthPicker
            }
        case .shape:
            bar {
                ForEach(ShapeKind.allCases) { k in
                    Button { model.shape = k } label: {
                        Image(systemName: k.symbol)
                            .foregroundStyle(model.shape == k ? Color.white : Color.white.opacity(0.5))
                            .frame(width: 30)
                    }
                    .accessibilityLabel(k.rawValue)
                }
                Spacer(minLength: 8)
                colorDots { model.ink = $0 }
            }
        case .form:
            bar {
                Picker("Field", selection: $model.field) {
                    ForEach(FieldKind.allCases) { Text($0.rawValue).tag($0) }
                }
                .pickerStyle(.menu)
                .tint(.white)
                Spacer(minLength: 8)
                Text("Drag a box where it goes").font(ExoType.small).foregroundStyle(.white.opacity(0.8))
            }
        case .editText:
            hint("Tap any line of text to change it")
        case .text:
            bar {
                Text("Tap where the text goes").font(ExoType.small).foregroundStyle(.white.opacity(0.8))
                Spacer(minLength: 8)
                colorDots { model.ink = $0 }
            }
        case .note:
            hint("Tap where the note goes")
        case .select:
            pagePill
        }
    }

    private var pagePill: some View {
        Text("\(model.pageIndex + 1) of \(model.pageCount)")
            .font(ExoType.label)
            .monospacedDigit()
            .foregroundStyle(.white)
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .background(Exo.chrome.opacity(0.88), in: Capsule())
            .padding(.bottom, 12)
            .allowsHitTesting(false)
    }

    private func hint(_ text: String) -> some View {
        Text(text)
            .font(ExoType.small)
            .foregroundStyle(.white)
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .background(Exo.chrome.opacity(0.9), in: Capsule())
            .padding(.bottom, 12)
            .allowsHitTesting(false)
    }

    private func bar<Content: View>(@ViewBuilder _ content: () -> Content) -> some View {
        HStack(spacing: 14) { content() }
            .font(ExoType.bodyStrong)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .background(Exo.chrome.opacity(0.94), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .padding(.horizontal, 12)
            .padding(.bottom, 10)
            .frame(maxWidth: 620)
    }

    private static let palette: [UInt32] = [0x1B2236, 0xE5484D, 0x2D5BD3, 0x1F8A4C, 0xFFD60A]

    private func colorDots(_ pick: @escaping (UIColor) -> Void) -> some View {
        HStack(spacing: 8) {
            ForEach(Self.palette, id: \.self) { hex in
                Button { pick(UIColor(hex: hex)) } label: {
                    Circle().fill(Color(uiColor: UIColor(hex: hex)))
                        .frame(width: 22, height: 22)
                        .overlay(Circle().stroke(.white.opacity(0.7), lineWidth: 1.5))
                }
                .accessibilityLabel(colorName(hex))
            }
        }
    }

    private var widthPicker: some View {
        HStack(spacing: 10) {
            ForEach([1.5, 2.5, 5.0], id: \.self) { w in
                Button { model.lineWidth = w } label: {
                    Circle().fill(.white).frame(width: w * 2.6 + 4, height: w * 2.6 + 4)
                        .opacity(model.lineWidth == w ? 1 : 0.45)
                        .frame(width: 24, height: 24)
                }
                .accessibilityLabel(w < 2 ? "Thin" : w < 3 ? "Medium" : "Thick")
            }
        }
    }

    private func colorName(_ hex: UInt32) -> String {
        switch hex {
        case 0xE5484D: "Red"
        case 0x2D5BD3: "Blue"
        case 0x1F8A4C: "Green"
        case 0xFFD60A: "Yellow"
        default: "Black"
        }
    }

    private func kindName(_ a: PDFAnnotation) -> String {
        switch a.type {
        case "Highlight": "Highlight"
        case "Underline": "Underline"
        case "StrikeOut": "Strikethrough"
        case "Ink": "Drawing"
        case "FreeText": "Text box"
        case "Text": "Note"
        case "Square", "Circle", "Line": "Shape"
        default: "Comment"
        }
    }

    // MARK: Sheets

    @ViewBuilder
    private func sheetView(_ which: Sheet) -> some View {
        switch which {
        case .pages: PagesSheet(model: model)
        case .sign: SignatureSheet { model.place($0, opaque: false) }
        case .stamp: StampSheet { model.place($0, opaque: false) }
        case .numbers: PageNumbersSheet(model: model)
        case .watermark: WatermarkSheet(model: model)
        case .protect: ProtectSheet(model: model)
        case .formData: EmptyView()
        }
    }
}

extension TextRun: Identifiable {
    var id: String { "\(page)-\(objects.map(String.init).joined(separator: ","))" }
}

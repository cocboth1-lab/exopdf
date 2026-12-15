import PDFKit
import SwiftUI

/// Changing a line of the PDF's own text.
struct TextEditSheet: View {
    let run: TextRun
    var onDone: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var text: String
    @FocusState private var focused: Bool

    init(run: TextRun, onDone: @escaping (String) -> Void) {
        self.run = run
        self.onDone = onDone
        _text = State(initialValue: run.text)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Text", text: $text, axis: .vertical)
                        .focused($focused)
                        .lineLimit(1...4)
                } footer: {
                    Text("The new words keep the original font when it has every letter they need. Otherwise ExoPdf uses the closest standard font at the same size and colour.")
                }
            }
            .navigationTitle("Edit text")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Change") {
                        onDone(text.replacingOccurrences(of: "\n", with: " "))
                        dismiss()
                    }
                }
            }
            .onAppear { focused = true }
        }
        .presentationDetents([.medium])
    }
}

/// Typing the words of a new text box or note.
struct PendingTextSheet: View {
    @State var pending: PendingText
    var onDone: (PendingText) -> Void
    @Environment(\.dismiss) private var dismiss
    @FocusState private var focused: Bool

    var body: some View {
        NavigationStack {
            Form {
                TextField(pending.tool == .note ? "Your note" : "Text", text: $pending.text, axis: .vertical)
                    .focused($focused)
                    .lineLimit(2...8)
            }
            .navigationTitle(pending.tool == .note ? "Note" : "Text box")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Add") {
                        onDone(pending)
                        dismiss()
                    }
                    .disabled(pending.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            .onAppear { focused = true }
        }
        .presentationDetents([.medium])
    }
}

/// Naming a new form field.
struct FieldNameSheet: View {
    @State var field: PendingField
    var onDone: (PendingField) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Name", text: $field.name)
                } footer: {
                    Text(field.kind == .radio
                         ? "Choices with the same name form one group: only one of them can be picked."
                         : "The name identifies the field when answers are exported.")
                }
            }
            .navigationTitle("\(field.kind.rawValue) field")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Add") {
                        onDone(field)
                        dismiss()
                    }
                }
            }
        }
        .presentationDetents([.medium])
    }
}

/// Page numbers, Bates numbers, headers and footers.
struct PageNumbersSheet: View {
    @ObservedObject var model: EditorModel
    @Environment(\.dismiss) private var dismiss

    enum Kind: String, CaseIterable, Identifiable {
        case number = "1", page = "Page 1", pageOf = "Page 1 of 10", slash = "1 / 10", bates = "Bates number", text = "Header or footer text"
        var id: String { rawValue }
    }

    @State private var kind: Kind = .pageOf
    @State private var spot: PdfiumDocument.Spot = .bottomCenter
    @State private var start = 1
    @State private var size: Double = 10
    @State private var prefix = "EXO"
    @State private var digits = 6
    @State private var text = ""
    @State private var skipFirst = false

    private var template: String {
        switch kind {
        case .number: "{n}"
        case .page: "Page {n}"
        case .pageOf: "Page {n} of {total}"
        case .slash: "{n} / {total}"
        case .bates: prefix
        case .text: text
        }
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("What to add") {
                    Picker("Style", selection: $kind) {
                        ForEach(Kind.allCases) { Text($0.rawValue).tag($0) }
                    }
                    if kind == .bates {
                        TextField("Prefix", text: $prefix)
                        Stepper("Digits: \(digits)", value: $digits, in: 3...10)
                    }
                    if kind == .text {
                        TextField("Text, for example Confidential", text: $text)
                    }
                    if kind != .text {
                        Stepper("Start at \(start)", value: $start, in: 0...99999)
                    }
                }
                Section("Where") {
                    Picker("Position", selection: $spot) {
                        ForEach(PdfiumDocument.Spot.allCases) { Text($0.rawValue).tag($0) }
                    }
                    Toggle("Leave out the first page", isOn: $skipFirst)
                    HStack {
                        Text("Size")
                        Slider(value: $size, in: 7...24, step: 1)
                        Text("\(Int(size)) pt").monospacedDigit().foregroundStyle(Exo.mist)
                    }
                }
            }
            .navigationTitle("Page numbers")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Add") {
                        let first = skipFirst ? 1 : 0
                        if kind == .bates {
                            addBates(from: first)
                        } else {
                            model.pageNumbers(template: template, spot: spot, size: size, first: start, pages: first..<model.pageCount)
                        }
                        dismiss()
                    }
                    .disabled(kind == .text && text.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
    }

    /// Bates numbers need fixed-width padding, so each page gets its own text.
    private func addBates(from first: Int) {
        for (k, page) in (first..<model.pageCount).enumerated() {
            let n = String(start + k)
            let padded = String(repeating: "0", count: max(0, digits - n.count)) + n
            model.pageNumbers(template: prefix + padded, spot: spot, size: size, first: start, pages: page..<(page + 1))
        }
    }
}

struct WatermarkSheet: View {
    @ObservedObject var model: EditorModel
    @Environment(\.dismiss) private var dismiss
    @State private var text = "CONFIDENTIAL"
    @State private var size: Double = 60
    @State private var opacity: Double = 0.18
    @State private var diagonal = true
    @State private var color = Color(uiColor: UIColor(hex: 0xC8323A))

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Text", text: $text)
                    ColorPicker("Colour", selection: $color, supportsOpacity: false)
                    Toggle("Across the page diagonally", isOn: $diagonal)
                }
                Section {
                    HStack {
                        Text("Size")
                        Slider(value: $size, in: 20...140, step: 2)
                        Text("\(Int(size))").monospacedDigit().foregroundStyle(Exo.mist)
                    }
                    HStack {
                        Text("Strength")
                        Slider(value: $opacity, in: 0.05...0.6)
                        Text("\(Int(opacity * 100))%").monospacedDigit().foregroundStyle(Exo.mist)
                    }
                } footer: {
                    Text("Added to every page. Plain letters only (no emoji or non-Latin scripts) for now.")
                }
            }
            .navigationTitle("Watermark")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Add") {
                        model.watermark(text, size: size, color: UIColor(color), opacity: opacity, diagonal: diagonal)
                        dismiss()
                    }
                    .disabled(text.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
    }
}

struct ProtectSheet: View {
    @ObservedObject var model: EditorModel
    @Environment(\.dismiss) private var dismiss
    @State private var password = ""
    @State private var again = ""
    @State private var owner = ""
    @State private var printing = true
    @State private var copying = true
    @State private var changes = true

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    SecureField("Password to open", text: $password)
                    SecureField("Type it again", text: $again)
                } footer: {
                    if !again.isEmpty && again != password {
                        Text("The two passwords don't match.").foregroundStyle(Exo.signal)
                    } else {
                        Text("Anyone opening the PDF will need this password. ExoPdf can't recover it if it's lost.")
                    }
                }
                Section {
                    Toggle("Allow printing", isOn: $printing)
                    Toggle("Allow copying text", isOn: $copying)
                    Toggle("Allow changes", isOn: $changes)
                    SecureField("Password to change these limits", text: $owner)
                } header: {
                    Text("Limits")
                } footer: {
                    Text("Limits are honoured by most PDF apps, but not all.")
                }
                if model.protection != nil {
                    Section {
                        Button("Remove the password", role: .destructive) {
                            model.setProtection(nil)
                            dismiss()
                        }
                    } footer: {
                        Text("Takes effect when you save.")
                    }
                }
            }
            .navigationTitle("Password")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Protect") {
                        model.setProtection(Protection(user: password, owner: owner, allowPrinting: printing,
                                                       allowCopying: copying, allowChanges: changes))
                        dismiss()
                    }
                    .disabled(password.isEmpty || password != again)
                }
            }
        }
    }
}

/// Find, and replace in the PDF's own text.
struct FindBar: View {
    @ObservedObject var model: EditorModel
    var onClose: () -> Void
    @State private var query = ""
    @State private var replacement = ""
    @State private var replacing = false
    @State private var results: [PDFSelection] = []
    @State private var current = 0
    @State private var note: String?
    @FocusState private var focused: Bool

    var body: some View {
        VStack(spacing: 8) {
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass").foregroundStyle(Exo.mist)
                TextField("Find in document", text: $query)
                    .focused($focused)
                    .submitLabel(.search)
                    .onSubmit(search)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                if !results.isEmpty {
                    Text("\(current + 1) of \(results.count)")
                        .font(ExoType.label)
                        .monospacedDigit()
                        .foregroundStyle(Exo.mist)
                    Button { step(-1) } label: { Image(systemName: "chevron.up") }
                    Button { step(1) } label: { Image(systemName: "chevron.down") }
                }
                Button { replacing.toggle() } label: { Image(systemName: "arrow.2.squarepath") }
                    .accessibilityLabel("Replace")
                Button("Done", action: close)
            }
            if replacing {
                HStack(spacing: 8) {
                    Image(systemName: "arrow.turn.down.right").foregroundStyle(Exo.mist)
                    TextField("Replace with", text: $replacement)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    Button("Replace all") {
                        let n = model.replaceAll(query, with: replacement)
                        note = n == 0 ? "Nothing was replaced. Words split across separate pieces of text can't be replaced here: tap them with Edit text instead."
                            : "Replaced in \(n) place\(n == 1 ? "" : "s")."
                        search()
                    }
                    .disabled(query.isEmpty)
                }
            }
            if let note {
                Text(note).font(ExoType.small).foregroundStyle(Exo.ink2).frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .font(ExoType.body)
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(Exo.paper)
        .overlay(alignment: .bottom) { Rectangle().fill(Exo.line).frame(height: 1) }
        .onAppear { focused = true }
    }

    private func search() {
        note = nil
        results = model.find(query)
        current = 0
        model.view?.highlightedSelections = results
        if results.isEmpty, !query.isEmpty { note = "No matches." }
        show()
    }

    private func step(_ d: Int) {
        guard !results.isEmpty else { return }
        current = (current + d + results.count) % results.count
        show()
    }

    private func show() {
        guard results.indices.contains(current), let view = model.view else { return }
        let s = results[current]
        view.setCurrentSelection(s, animate: true)
        view.go(to: s)
    }

    private func close() {
        model.view?.highlightedSelections = nil
        model.view?.clearSelection()
        onClose()
    }
}

import PDFKit
import SwiftUI
import UniformTypeIdentifiers

/// All pages as thumbnails: pick some, then rotate, delete, copy, move, extract, or add pages.
struct PagesSheet: View {
    @ObservedObject var model: EditorModel
    @Environment(\.dismiss) private var dismiss
    @State private var picked: Set<Int> = []
    @State private var importing = false
    @State private var shareURL: URL?
    @State private var version = 0

    private let columns = [GridItem(.adaptive(minimum: 104), spacing: 14)]

    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVGrid(columns: columns, spacing: 16) {
                    ForEach(0..<model.pageCount, id: \.self) { i in
                        PageThumb(page: model.pdf.page(at: i), number: i + 1, picked: picked.contains(i), version: version)
                            .onTapGesture { toggle(i) }
                            .draggable(String(i))
                            .dropDestination(for: String.self) { items, _ in
                                guard let s = items.first, let from = Int(s) else { return false }
                                model.move(from: from, to: i)
                                picked = []
                                version += 1
                                return true
                            }
                    }
                }
                .padding(16)
                Text("Tap pages to pick them. Drag a page onto another to move it there.")
                    .font(ExoType.small)
                    .foregroundStyle(Exo.mist)
                    .padding(.bottom, 20)
            }
            .background(Exo.porcelain)
            .navigationTitle(picked.isEmpty ? "\(model.pageCount) pages" : "\(picked.count) picked")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(picked.count == model.pageCount ? "Pick none" : "Pick all") {
                        picked = picked.count == model.pageCount ? [] : Set(0..<model.pageCount)
                    }
                }
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
                ToolbarItemGroup(placement: .bottomBar) {
                    Button { act { model.rotate(sorted, by: -90) } } label: { Image(systemName: "rotate.left") }
                        .accessibilityLabel("Turn left").disabled(picked.isEmpty)
                    Button { act { model.rotate(sorted, by: 90) } } label: { Image(systemName: "rotate.right") }
                        .accessibilityLabel("Turn right").disabled(picked.isEmpty)
                    Button { act(clear: true) { model.duplicate(sorted) } } label: { Image(systemName: "plus.square.on.square") }
                        .accessibilityLabel("Duplicate").disabled(picked.isEmpty)
                    Button {
                        shareURL = model.extract(sorted)
                    } label: { Image(systemName: "square.and.arrow.up.on.square") }
                        .accessibilityLabel("Extract to a new PDF").disabled(picked.isEmpty)
                    Button(role: .destructive) { act(clear: true) { model.delete(sorted) } } label: { Image(systemName: "trash") }
                        .accessibilityLabel("Delete").disabled(picked.isEmpty)
                    Spacer()
                    Menu {
                        Button("Blank page", systemImage: "doc") {
                            act(clear: true) { model.insertBlank(after: sorted.last ?? model.pageCount - 1) }
                        }
                        Button("Pages from another PDF", systemImage: "doc.on.doc") { importing = true }
                        Divider()
                        Button("Reverse the order", systemImage: "arrow.up.arrow.down") { act(clear: true) { model.reverse() } }
                    } label: { Image(systemName: "plus") }
                    .accessibilityLabel("Add pages")
                }
            }
            .fileImporter(isPresented: $importing, allowedContentTypes: [.pdf], allowsMultipleSelection: true) { result in
                guard case .success(let urls) = result else { return }
                var at = (sorted.last.map { $0 + 1 }) ?? model.pageCount
                for url in urls {
                    let before = model.pageCount
                    model.insertPages(from: url, at: at)
                    at += model.pageCount - before
                }
                picked = []
                version += 1
            }
            .sheet(item: Binding(get: { shareURL.map(ShareItem.init) }, set: { shareURL = $0?.url })) { item in
                ShareSheet(items: [item.url])
            }
        }
    }

    private var sorted: [Int] { picked.sorted() }

    private func toggle(_ i: Int) {
        if picked.contains(i) { picked.remove(i) } else { picked.insert(i) }
    }

    private func act(clear: Bool = false, _ work: () -> Void) {
        work()
        if clear { picked = [] }
        version += 1
    }
}

private struct PageThumb: View {
    let page: PDFPage?
    let number: Int
    let picked: Bool
    let version: Int

    var body: some View {
        VStack(spacing: 6) {
            Group {
                if let page {
                    Image(uiImage: page.thumbnail(of: CGSize(width: 200, height: 260), for: .cropBox))
                        .resizable()
                        .scaledToFit()
                } else {
                    Color.white
                }
            }
            .frame(height: 130)
            .background(Color.white)
            .overlay(RoundedRectangle(cornerRadius: 4).stroke(picked ? Exo.cobalt : Exo.line, lineWidth: picked ? 3 : 1))
            .overlay(alignment: .topTrailing) {
                if picked {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(.white, Exo.cobalt)
                        .font(.system(size: 20))
                        .padding(4)
                }
            }
            .id(version)
            Text("\(number)")
                .font(ExoType.label)
                .foregroundStyle(picked ? Exo.cobalt : Exo.ink2)
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Page \(number)\(picked ? ", picked" : "")")
        .accessibilityAddTraits(.isButton)
    }
}

struct ShareItem: Identifiable {
    let url: URL
    var id: String { url.path }
}

/// The system share sheet.
struct ShareSheet: UIViewControllerRepresentable {
    let items: [Any]
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

import SwiftUI
import WebKit

/// An eBook or comic that is open. Holds access to the file until it is closed.
final class BookDoc: Identifiable, Hashable {
    let id = UUID()
    let url: URL
    let scoped: Bool
    var title: String { url.deletingPathExtension().lastPathComponent }

    init(url: URL, scoped: Bool) {
        self.url = url
        self.scoped = scoped
    }

    static func == (a: BookDoc, b: BookDoc) -> Bool { a.id == b.id }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }
}

/// Reads an EPUB or a comic book (CBZ, CBT), and turns it into a PDF.
struct BookReaderView: View {
    let doc: BookDoc
    @EnvironmentObject private var library: Library
    @Environment(\.dismiss) private var dismiss
    @State private var comic: ComicBook?
    @State private var epub: EpubBook?
    @State private var readingPage: URL?
    @State private var folder: URL?
    @State private var page = 0
    @State private var error: String?
    @State private var busy: String?
    @State private var share: ShareItem?
    @AppStorage("bookTextSize") private var textSize: Double = 18

    var body: some View {
        VStack(spacing: 0) {
            if let error {
                Text(error).font(ExoType.body).foregroundStyle(Exo.ink2).padding(24)
                Spacer()
            } else if let comic {
                comicView(comic)
            } else if let readingPage, let folder {
                BookWebView(page: readingPage, folder: folder, textSize: textSize)
                    .ignoresSafeArea(edges: .bottom)
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .background(comic == nil ? Exo.porcelain : Color.black)
        .navigationTitle(epub?.title ?? doc.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if epub != nil {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Button { textSize = max(12, textSize - 1) } label: { Image(systemName: "textformat.size.smaller") }
                        .accessibilityLabel("Smaller text")
                    Button { textSize = min(32, textSize + 1) } label: { Image(systemName: "textformat.size.larger") }
                        .accessibilityLabel("Bigger text")
                }
            }
            if comic != nil || epub != nil {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { Task { await toPdf() } } label: { Label("To PDF", systemImage: "doc.richtext") }
                        .disabled(busy != nil)
                }
            }
        }
        .overlay {
            if let busy {
                Text(busy).font(ExoType.bodyStrong).foregroundStyle(.white)
                    .padding(.horizontal, 18).padding(.vertical, 12)
                    .background(Exo.chrome, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            }
        }
        .sheet(item: $share) { item in ShareSheet(items: [item.url]) }
        .task { await load() }
        .onDisappear { cleanup() }
    }

    private func comicView(_ c: ComicBook) -> some View {
        ZStack(alignment: .bottom) {
            TabView(selection: $page) {
                ForEach(c.pages.indices, id: \.self) { i in
                    ComicPage(comic: c, index: i).tag(i)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            Text("\(page + 1) / \(c.pages.count)")
                .font(ExoType.small).foregroundStyle(.white)
                .padding(.horizontal, 10).padding(.vertical, 4)
                .background(.black.opacity(0.6), in: Capsule())
                .padding(.bottom, 12)
        }
    }

    private func load() async {
        do {
            switch BookFormat.detect(doc.url) {
            case .comic:
                comic = try ComicBook(url: doc.url)
            case .epub:
                let e = try EpubBook(url: doc.url)
                let dir = FileManager.default.temporaryDirectory.appendingPathComponent("book-\(doc.id.uuidString)")
                readingPage = try e.writeReadingPage(in: dir)
                folder = dir
                epub = e
            default:
                throw BookError.notABook
            }
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func toPdf() async {
        busy = "Making the PDF…"
        defer { busy = nil }
        do {
            let data: Data
            if let comic {
                data = try BookToPdf.comic(comic) { busy = $0 }
            } else if let readingPage, let folder {
                data = try await BookToPdf.epub(readingPage: readingPage, folder: folder)
            } else { return }
            let name = (epub?.title ?? doc.title).replacingOccurrences(of: "/", with: "-")
            let out = FileManager.default.temporaryDirectory.appendingPathComponent("\(name).pdf")
            try data.write(to: out, options: .atomic)
            share = ShareItem(url: out)
        } catch {
            library.message = "Couldn't make the PDF: \(error.localizedDescription)"
        }
    }

    private func cleanup() {
        if let folder { try? FileManager.default.removeItem(at: folder) }
        library.closeBook(doc)
    }
}

/// One comic page, fitted to the screen; double-tap or pinch to zoom.
private struct ComicPage: View {
    let comic: ComicBook
    let index: Int
    @State private var image: UIImage?
    @State private var zoom: CGFloat = 1
    @State private var base: CGFloat = 1

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFit()
                    .scaleEffect(zoom)
                    .gesture(MagnificationGesture()
                        .onChanged { zoom = max(1, min(5, base * $0)) }
                        .onEnded { _ in base = zoom })
                    .onTapGesture(count: 2) {
                        withAnimation { zoom = zoom > 1 ? 1 : 2.5; base = zoom }
                    }
                    .accessibilityLabel("Page \(index + 1)")
            } else {
                ProgressView().tint(.white)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .task(id: index) {
            let c = comic, i = index
            image = await Task.detached { c.read(i).flatMap(UIImage.init(data:)) }.value
        }
    }
}

/// The book's reading page in WebKit, with the text size applied.
private struct BookWebView: UIViewRepresentable {
    let page: URL
    let folder: URL
    let textSize: Double

    func makeUIView(context: Context) -> WKWebView {
        let web = WKWebView()
        web.navigationDelegate = context.coordinator
        web.isOpaque = false
        web.loadFileURL(page, allowingReadAccessTo: folder)
        return web
    }

    func updateUIView(_ web: WKWebView, context: Context) {
        context.coordinator.size = textSize
        context.coordinator.apply(web)
    }

    func makeCoordinator() -> Coordinator { Coordinator(size: textSize) }

    @MainActor
    final class Coordinator: NSObject, WKNavigationDelegate {
        var size: Double
        init(size: Double) { self.size = size }

        func apply(_ web: WKWebView) {
            web.evaluateJavaScript("document.documentElement.style.setProperty('--exo-size','\(Int(size))px')")
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) { apply(webView) }

        // Links to the web open in Safari.
        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction) async -> WKNavigationActionPolicy {
            if let url = navigationAction.request.url, url.scheme == "http" || url.scheme == "https" {
                await UIApplication.shared.open(url)
                return .cancel
            }
            return .allow
        }
    }
}

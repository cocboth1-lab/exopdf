import PDFKit
import SwiftUI

struct ReaderView: View {
    @EnvironmentObject private var library: Library
    let doc: OpenDoc
    @State private var page = 0
    /// nil follows the screen: two pages side by side when it is wide (iPad, iPhone Duo open, landscape).
    @State private var twoUpChoice: Bool?

    var body: some View {
        GeometryReader { geo in
            let wide = geo.size.width >= 700 && geo.size.width > geo.size.height * 1.05
            let twoUp = twoUpChoice ?? wide
            PDFKitView(document: doc.document, twoUp: twoUp, page: $page)
                .ignoresSafeArea(edges: .bottom)
                .overlay(alignment: .bottom) { pagePill }
                .toolbar {
                    ToolbarItemGroup(placement: .topBarTrailing) {
                        Menu {
                            Picker("Layout", selection: Binding(
                                get: { twoUp },
                                set: { twoUpChoice = $0 }
                            )) {
                                Label("One page", systemImage: "doc").tag(false)
                                Label("Two pages", systemImage: "book").tag(true)
                            }
                        } label: {
                            Image(systemName: twoUp ? "book" : "doc")
                        }
                        .accessibilityLabel("Page layout")
                        ShareLink(item: doc.url) {
                            Image(systemName: "square.and.arrow.up")
                        }
                        .accessibilityLabel("Share")
                    }
                }
        }
        .background(Exo.bench.ignoresSafeArea())
        .navigationTitle(doc.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(Exo.paper, for: .navigationBar)
        .toolbarBackground(.visible, for: .navigationBar)
        .onDisappear { library.close(doc) }
    }

    private var pagePill: some View {
        Text("\(page + 1) of \(doc.document.pageCount)")
            .font(ExoType.label)
            .monospacedDigit()
            .foregroundStyle(.white)
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .background(Exo.chrome.opacity(0.88), in: Capsule())
            .padding(.bottom, 14)
            .allowsHitTesting(false)
            .accessibilityLabel("Page \(page + 1) of \(doc.document.pageCount)")
    }
}

/// PDFKit's page view: scrolling, pinch zoom, text selection and links come from the system.
struct PDFKitView: UIViewRepresentable {
    let document: PDFDocument
    var twoUp: Bool
    @Binding var page: Int

    func makeCoordinator() -> Coordinator { Coordinator(page: $page) }

    func makeUIView(context: Context) -> PDFView {
        let view = PDFView()
        view.document = document
        view.displayDirection = .vertical
        view.displayMode = twoUp ? .twoUpContinuous : .singlePageContinuous
        view.displaysPageBreaks = true
        view.pageBreakMargins = UIEdgeInsets(top: 10, left: 10, bottom: 10, right: 10)
        view.backgroundColor = Exo.benchUI
        view.autoScales = true
        NotificationCenter.default.addObserver(
            context.coordinator,
            selector: #selector(Coordinator.pageChanged(_:)),
            name: .PDFViewPageChanged,
            object: view
        )
        return view
    }

    func updateUIView(_ view: PDFView, context: Context) {
        context.coordinator.page = $page
        let mode: PDFDisplayMode = twoUp ? .twoUpContinuous : .singlePageContinuous
        if view.displayMode != mode {
            let keep = view.currentPage
            view.displayMode = mode
            view.autoScales = true
            if let keep { view.go(to: keep) }
        }
    }

    static func dismantleUIView(_ view: PDFView, coordinator: Coordinator) {
        NotificationCenter.default.removeObserver(coordinator)
    }

    final class Coordinator: NSObject {
        var page: Binding<Int>

        init(page: Binding<Int>) {
            self.page = page
        }

        @objc func pageChanged(_ note: Notification) {
            guard let view = note.object as? PDFView,
                  let current = view.currentPage,
                  let document = view.document else { return }
            let index = document.index(for: current)
            DispatchQueue.main.async { self.page.wrappedValue = index }
        }
    }
}

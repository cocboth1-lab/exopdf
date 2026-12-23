import Foundation
import PDFKit
import SwiftUI

/// A PDF that is open in the reader. Holds access to the file until it is closed.
final class OpenDoc: Identifiable, Hashable {
    let id = UUID()
    let url: URL
    let document: PDFDocument
    let scoped: Bool
    /// The password it was opened with, kept so edits and saves can open it again.
    var password: String?
    var released = false

    init(url: URL, document: PDFDocument, scoped: Bool) {
        self.url = url
        self.document = document
        self.scoped = scoped
    }

    var title: String { url.deletingPathExtension().lastPathComponent }

    static func == (a: OpenDoc, b: OpenDoc) -> Bool { a.id == b.id }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }
}

/// A file in the Recent list. The bookmark finds the file again in Files, wherever it lives.
struct Recent: Codable, Identifiable, Hashable {
    var id = UUID()
    var name: String
    var bookmark: Data
    var opened: Date
    var pages: Int
}

@MainActor
final class Library: ObservableObject {
    @Published private(set) var recents: [Recent] = []
    /// The document shown in the reader.
    @Published var current: OpenDoc?
    /// A password-protected document waiting for its password.
    @Published private(set) var locked: OpenDoc?
    @Published var message: String?
    /// The eBook or comic shown in the book reader.
    @Published var book: BookDoc?

    private let key = "recents.v1"
    private let maxRecents = 30

    init() {
        if let data = UserDefaults.standard.data(forKey: key),
           let list = try? JSONDecoder().decode([Recent].self, from: data) {
            recents = list
        }
    }

    // MARK: Opening

    func open(_ url: URL) {
        let scoped = url.startAccessingSecurityScopedResource()
        // eBooks and comics open in the book reader.
        if BookFormat.isBookName(url) || (BookFormat.detect(url).map { $0 == .epub || $0 == .comic } ?? false) {
            remember(url, pages: 0)
            book = BookDoc(url: url, scoped: scoped)
            return
        }
        guard let pdf = PDFDocument(url: url) else {
            if scoped { url.stopAccessingSecurityScopedResource() }
            message = "ExoPdf couldn't open this file. It may not be a PDF, or it may be damaged."
            return
        }
        let doc = OpenDoc(url: url, document: pdf, scoped: scoped)
        remember(url, pages: pdf.pageCount)
        if pdf.isLocked {
            locked = doc
        } else {
            current = doc
        }
    }

    func open(_ recent: Recent) {
        var stale = false
        guard let url = try? URL(resolvingBookmarkData: recent.bookmark, bookmarkDataIsStale: &stale) else {
            remove(recent)
            message = "ExoPdf can't find \(recent.name) any more. It may have been moved or deleted."
            return
        }
        open(url)
    }

    /// Returns false when the password is wrong.
    func unlock(password: String) -> Bool {
        guard let doc = locked, doc.document.unlock(withPassword: password) else { return false }
        doc.password = password
        locked = nil
        current = doc
        return true
    }

    func cancelLocked() {
        if let doc = locked { release(doc) }
        locked = nil
    }

    func closeBook(_ doc: BookDoc) {
        if doc.scoped { doc.url.stopAccessingSecurityScopedResource() }
        if book == doc { book = nil }
    }

    func close(_ doc: OpenDoc) {
        release(doc)
        if current == doc { current = nil }
    }

    private func release(_ doc: OpenDoc) {
        guard !doc.released else { return }
        doc.released = true
        if doc.scoped { doc.url.stopAccessingSecurityScopedResource() }
    }

    // MARK: Recent list

    private func remember(_ url: URL, pages: Int) {
        guard let bookmark = try? url.bookmarkData(options: [], includingResourceValuesForKeys: nil, relativeTo: nil) else { return }
        let name = url.lastPathComponent
        // One entry per file: the same name and the same bookmark target replace the old entry.
        recents.removeAll { $0.name == name && resolves($0.bookmark, to: url) }
        recents.insert(Recent(name: name, bookmark: bookmark, opened: Date(), pages: pages), at: 0)
        if recents.count > maxRecents { recents.removeLast(recents.count - maxRecents) }
        save()
    }

    private func resolves(_ bookmark: Data, to url: URL) -> Bool {
        var stale = false
        guard let other = try? URL(resolvingBookmarkData: bookmark, bookmarkDataIsStale: &stale) else { return false }
        return other.standardizedFileURL.path == url.standardizedFileURL.path
    }

    func remove(_ recent: Recent) {
        recents.removeAll { $0.id == recent.id }
        save()
    }

    func clearRecents() {
        recents = []
        save()
    }

    private func save() {
        if let data = try? JSONEncoder().encode(recents) {
            UserDefaults.standard.set(data, forKey: key)
        }
    }

    // MARK: Demo (App Store screenshots on the build Mac)

    /// With the launch arguments `-ExoDemo YES -ExoScreen home|reader`, fills the Recent list
    /// with sample files and optionally opens one. Never used in normal launches.
    func runDemoIfAsked() {
        let defaults = UserDefaults.standard
        guard defaults.bool(forKey: "ExoDemo") else { return }
        let files = DemoFiles.make()
        recents = []
        for url in files.reversed() {
            if let pdf = PDFDocument(url: url) { remember(url, pages: pdf.pageCount) }
        }
        // Make the list look lived-in: spread the "opened" times out.
        let offsets: [TimeInterval] = [-600, -3 * 3600, -26 * 3600, -4 * 86400]
        for i in recents.indices where i < offsets.count {
            recents[i].opened = Date().addingTimeInterval(offsets[i])
        }
        save()
        if defaults.string(forKey: "ExoScreen") == "reader", let first = files.first {
            open(first)
        }
    }
}

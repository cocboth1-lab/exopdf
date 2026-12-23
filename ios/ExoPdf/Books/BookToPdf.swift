import PDFKit
import UIKit
import WebKit

/// Turns comics and EPUBs into PDF files.
@MainActor
enum BookToPdf {

    /// One page per picture, each page the picture's own size.
    static func comic(_ c: ComicBook, progress: (String) -> Void = { _ in }) throws -> Data {
        let doc = PDFDocument()
        for i in c.pages.indices {
            progress("Page \(i + 1) of \(c.pages.count)")
            guard let data = c.read(i), let image = UIImage(data: data), let page = PDFPage(image: image) else { continue }
            doc.insert(page, at: doc.pageCount)
        }
        guard doc.pageCount > 0, let out = doc.dataRepresentation() else { throw BookError.damaged("none of the pages could be read") }
        return out
    }

    /// Lays the reading page out on A5 paper with WebKit's print renderer.
    static func epub(readingPage: URL, folder: URL) async throws -> Data {
        let printer = EpubPrinter()
        return try await printer.print(readingPage, folder: folder)
    }
}

@MainActor
private final class EpubPrinter: NSObject, WKNavigationDelegate {
    private var web: WKWebView?
    private var loaded: CheckedContinuation<Void, Error>?

    func print(_ page: URL, folder: URL) async throws -> Data {
        let paper = CGRect(x: 0, y: 0, width: 420, height: 595)   // A5, in points
        let web = WKWebView(frame: paper)
        self.web = web
        web.navigationDelegate = self
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
            loaded = c
            web.loadFileURL(page, allowingReadAccessTo: folder)
        }
        // Let pictures finish decoding before the layout is measured.
        try? await Task.sleep(nanoseconds: 300_000_000)
        let renderer = UIPrintPageRenderer()
        renderer.addPrintFormatter(web.viewPrintFormatter(), startingAtPageAt: 0)
        renderer.setValue(NSValue(cgRect: paper), forKey: "paperRect")
        renderer.setValue(NSValue(cgRect: paper.insetBy(dx: 40, dy: 44)), forKey: "printableRect")
        let data = NSMutableData()
        UIGraphicsBeginPDFContextToData(data, paper, nil)
        renderer.prepare(forDrawingPages: NSRange(location: 0, length: renderer.numberOfPages))
        for i in 0..<renderer.numberOfPages {
            UIGraphicsBeginPDFPage()
            renderer.drawPage(at: i, in: UIGraphicsGetPDFContextBounds())
        }
        UIGraphicsEndPDFContext()
        self.web = nil
        if renderer.numberOfPages == 0 { throw BookError.damaged("nothing to print") }
        return data as Data
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        loaded?.resume(); loaded = nil
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        loaded?.resume(throwing: error); loaded = nil
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        loaded?.resume(throwing: error); loaded = nil
    }
}

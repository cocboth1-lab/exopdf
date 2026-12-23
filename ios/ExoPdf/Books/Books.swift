import Compression
import Foundation

/// What a file is, by its content first and its name second.
enum BookFormat {
    case pdf, epub, comic

    static let bookExtensions: Set<String> = ["epub", "cbz", "cbr", "cb7", "cbt"]

    static func isBookName(_ url: URL) -> Bool { bookExtensions.contains(url.pathExtension.lowercased()) }

    static func detect(_ url: URL) -> BookFormat? {
        guard let h = try? FileHandle(forReadingFrom: url) else { return nil }
        defer { try? h.close() }
        let head = (try? h.read(upToCount: 300)) ?? Data()
        func sig(_ bytes: [UInt8], at: Int = 0) -> Bool {
            head.count >= at + bytes.count && bytes.enumerated().allSatisfy { head[head.startIndex + at + $0.offset] == $0.element }
        }
        let ext = url.pathExtension.lowercased()
        if sig([0x25, 0x50, 0x44, 0x46]) { return .pdf }
        if sig([0x50, 0x4B, 0x03, 0x04]) {
            if ext == "epub" { return .epub }
            if let z = try? ZipReader(url: url), z.names.contains("META-INF/container.xml") { return .epub }
            return .comic
        }
        if sig(Array("Rar!".utf8)) || sig([0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C]) || sig(Array("ustar".utf8), at: 257) { return .comic }
        switch ext {
        case "pdf": return .pdf
        case "epub": return .epub
        case "cbz", "cbr", "cb7", "cbt": return .comic
        default: return nil
        }
    }
}

enum BookError: LocalizedError {
    case notABook, unsupportedArchive, damaged(String)
    var errorDescription: String? {
        switch self {
        case .notABook: return "This file isn't an eBook or comic ExoPdf can read."
        case .unsupportedArchive: return "This comic is a RAR or 7z archive, which ExoPdf can't open on iPhone and iPad yet. Re-save it as CBZ, or open it in ExoPdf for Android or Windows."
        case .damaged(let why): return "This file seems damaged: \(why)"
        }
    }
}

/// "p2" before "p10", ignoring case.
func naturalLess(_ a: String, _ b: String) -> Bool {
    a.compare(b, options: [.numeric, .caseInsensitive]) == .orderedAscending
}

private let imageExtensions: Set<String> = ["jpg", "jpeg", "png", "webp", "gif", "bmp", "heic"]

private func isPage(_ name: String) -> Bool {
    let n = name.replacingOccurrences(of: "\\", with: "/")
    if n.hasSuffix("/") || n.hasPrefix("__MACOSX/") || (n.split(separator: "/").last?.hasPrefix(".") ?? false) { return false }
    return imageExtensions.contains((n as NSString).pathExtension.lowercased())
}

// MARK: - Zip

/// Reads stored and deflated entries of a zip file (what EPUBs and CBZs use), with Apple's Compression framework.
final class ZipReader {
    private struct Entry { let method: UInt16; let compressed: Int; let size: Int; let offset: Int }
    private let data: Data
    private var entries: [String: Entry] = [:]
    var names: [String] { Array(entries.keys) }

    init(url: URL) throws {
        data = try Data(contentsOf: url, options: .mappedIfSafe)
        try readDirectory()
    }

    private func u16(_ at: Int) -> Int { Int(data[data.startIndex + at]) | Int(data[data.startIndex + at + 1]) << 8 }
    private func u32(_ at: Int) -> Int { u16(at) | u16(at + 2) << 16 }

    private func readDirectory() throws {
        // End of central directory: signature 0x06054b50, within the last 64 KB.
        let n = data.count
        guard n >= 22 else { throw BookError.damaged("too short to be a zip") }
        var eocd = -1
        var i = n - 22
        let stop = max(0, n - 65_557)
        while i >= stop {
            if u32(i) == 0x0605_4B50 { eocd = i; break }
            i -= 1
        }
        guard eocd >= 0 else { throw BookError.damaged("no zip directory") }
        let count = u16(eocd + 10)
        var p = u32(eocd + 16)
        for _ in 0..<count {
            guard p + 46 <= n, u32(p) == 0x0201_4B50 else { throw BookError.damaged("broken zip directory") }
            let method = UInt16(u16(p + 10))
            let compressed = u32(p + 20), size = u32(p + 24)
            let nameLen = u16(p + 28), extraLen = u16(p + 30), commentLen = u16(p + 32)
            let offset = u32(p + 42)
            let nameData = data.subdata(in: data.startIndex + p + 46 ..< data.startIndex + p + 46 + nameLen)
            let name = String(data: nameData, encoding: .utf8) ?? String(decoding: nameData, as: UTF8.self)
            entries[name] = Entry(method: method, compressed: compressed, size: size, offset: offset)
            p += 46 + nameLen + extraLen + commentLen
        }
    }

    func read(_ name: String) -> Data? {
        guard let e = entries[name] else { return nil }
        let h = e.offset
        guard h + 30 <= data.count, u32(h) == 0x0403_4B50 else { return nil }
        let start = h + 30 + u16(h + 26) + u16(h + 28)
        guard start + e.compressed <= data.count else { return nil }
        let raw = data.subdata(in: data.startIndex + start ..< data.startIndex + start + e.compressed)
        switch e.method {
        case 0: return raw
        case 8:
            if e.size == 0 { return Data() }
            var out = Data(count: e.size)
            let written = out.withUnsafeMutableBytes { dst in
                raw.withUnsafeBytes { src in
                    compression_decode_buffer(dst.bindMemory(to: UInt8.self).baseAddress!, e.size,
                                              src.bindMemory(to: UInt8.self).baseAddress!, raw.count, nil, COMPRESSION_ZLIB)
                }
            }
            return written == e.size ? out : nil
        default: return nil
        }
    }
}

// MARK: - Tar

/// Reads a plain tar archive (CBT).
final class TarReader {
    private let data: Data
    private(set) var entries: [String: Range<Int>] = [:]

    init(url: URL) throws {
        data = try Data(contentsOf: url, options: .mappedIfSafe)
        var p = 0
        while p + 512 <= data.count {
            let header = data.subdata(in: data.startIndex + p ..< data.startIndex + p + 512)
            if header.allSatisfy({ $0 == 0 }) { break }
            func field(_ a: Int, _ b: Int) -> String {
                let bytes = header[header.startIndex + a ..< header.startIndex + b].prefix { $0 != 0 }
                return String(decoding: bytes, as: UTF8.self)
            }
            var name = field(0, 100)
            let prefix = field(345, 500)
            if !prefix.isEmpty { name = prefix + "/" + name }
            let size = Int(field(124, 136).trimmingCharacters(in: .whitespaces), radix: 8) ?? 0
            let type = header[header.startIndex + 156]
            let start = p + 512
            if type == 0x30 || type == 0 { entries[name] = start ..< min(start + size, data.count) }
            p = start + ((size + 511) / 512) * 512
        }
    }

    func read(_ name: String) -> Data? {
        guard let r = entries[name] else { return nil }
        return data.subdata(in: data.startIndex + r.lowerBound ..< data.startIndex + r.upperBound)
    }
}

// MARK: - Comics

/// The page pictures of a CBZ or CBT, in reading order.
final class ComicBook {
    let pages: [String]
    private let reader: (String) -> Data?

    init(url: URL) throws {
        guard let h = try? FileHandle(forReadingFrom: url) else { throw BookError.notABook }
        let head = (try? h.read(upToCount: 300)) ?? Data()
        try? h.close()
        let bytes = [UInt8](head)
        if bytes.starts(with: [0x50, 0x4B, 0x03, 0x04]) {
            let z = try ZipReader(url: url)
            pages = z.names.filter(isPage).sorted(by: naturalLess)
            reader = { z.read($0) }
        } else if bytes.count > 262, String(decoding: bytes[257..<262], as: UTF8.self) == "ustar" {
            let t = try TarReader(url: url)
            pages = t.entries.keys.filter(isPage).sorted(by: naturalLess)
            reader = { t.read($0) }
        } else if bytes.starts(with: Array("Rar!".utf8)) || bytes.starts(with: [0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C]) {
            throw BookError.unsupportedArchive
        } else {
            throw BookError.notABook
        }
        if pages.isEmpty { throw BookError.damaged("no page pictures inside") }
    }

    func read(_ index: Int) -> Data? { reader(pages[index]) }
}

// MARK: - EPUB

/// A DRM-free EPUB: title, author, chapters in reading order, and its files.
final class EpubBook {
    let title: String?
    let author: String?
    let chapters: [String]
    private let zip: ZipReader

    init(url: URL) throws {
        zip = try ZipReader(url: url)
        guard let container = zip.read("META-INF/container.xml") else { throw BookError.damaged("no container.xml") }
        let c = XMLScan(container)
        guard let opfPath = c.elements.first(where: { $0.name == "rootfile" })?.attributes["full-path"],
              let opfData = zip.read(opfPath) else { throw BookError.damaged("no package file") }
        let opf = XMLScan(opfData)
        title = opf.text["title"]
        author = opf.text["creator"]
        var manifest: [String: (href: String, type: String)] = [:]
        for e in opf.elements where e.name == "item" {
            if let id = e.attributes["id"], let href = e.attributes["href"] {
                manifest[id] = (EpubBook.resolve(from: opfPath, href: href), e.attributes["media-type"] ?? "")
            }
        }
        chapters = opf.elements.filter { $0.name == "itemref" && $0.attributes["linear"] != "no" }
            .compactMap { $0.attributes["idref"].flatMap { manifest[$0] } }
            .filter { $0.type.contains("html") }
            .map { $0.href }
    }

    func resource(_ path: String) -> Data? { zip.read(path) }
    func text(_ path: String) -> String { resource(path).map { String(decoding: $0, as: UTF8.self) } ?? "" }

    /// `href` as written in `from`, as a path inside the archive.
    static func resolve(from: String, href: String) -> String {
        let cut = href.split(separator: "#", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? href
        let clean = (cut.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? cut).removingPercentEncoding ?? cut
        if clean.hasPrefix("/") { return String(clean.drop { $0 == "/" }) }
        var parts = from.split(separator: "/").dropLast().map(String.init)
        for p in clean.split(separator: "/", omittingEmptySubsequences: false).map(String.init) {
            switch p {
            case "", ".": continue
            case "..": if !parts.isEmpty { parts.removeLast() }
            default: parts.append(p)
            }
        }
        return parts.joined(separator: "/")
    }

    /// Unpacks the book into `dir` and writes one page with every chapter in reading order.
    func writeReadingPage(in dir: URL) throws -> URL {
        let fm = FileManager.default
        try fm.createDirectory(at: dir, withIntermediateDirectories: true)
        let root = dir.standardizedFileURL.path + "/"
        for name in zip.names where !name.hasSuffix("/") {
            let target = dir.appendingPathComponent(name).standardizedFileURL
            guard target.path.hasPrefix(root), let d = zip.read(name) else { continue }   // nothing outside the folder
            try fm.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
            try d.write(to: target)
        }
        func esc(_ s: String) -> String {
            s.replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "<", with: "&lt;").replacingOccurrences(of: ">", with: "&gt;")
        }
        func urlPath(_ p: String) -> String {
            p.split(separator: "/").map { String($0).addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? String($0) }.joined(separator: "/")
        }
        var css: [String] = []
        var body = "<section class=\"exo-title\"><h1>\(esc(title ?? "Untitled"))</h1>"
        if let a = author { body += "<p>\(esc(a))</p>" }
        body += "</section>"
        let linkRe = try NSRegularExpression(pattern: "<link[^>]+href=\"([^\"]+\\.css)\"", options: .caseInsensitive)
        let bodyRe = try NSRegularExpression(pattern: "<body[^>]*>(.*)</body>", options: [.caseInsensitive, .dotMatchesLineSeparators])
        let scriptRe = try NSRegularExpression(pattern: "<script\\b.*?</script>", options: [.caseInsensitive, .dotMatchesLineSeparators])
        let attrRe = try NSRegularExpression(pattern: "\\b(src|href|xlink:href)=\"([^\"]*)\"", options: .caseInsensitive)
        for ch in chapters {
            let html = text(ch) as NSString
            for m in linkRe.matches(in: html as String, range: NSRange(location: 0, length: html.length)) {
                let c = EpubBook.resolve(from: ch, href: html.substring(with: m.range(at: 1)))
                if !css.contains(c) { css.append(c) }
            }
            var inner = html as String
            if let m = bodyRe.firstMatch(in: html as String, range: NSRange(location: 0, length: html.length)) { inner = html.substring(with: m.range(at: 1)) }
            inner = scriptRe.stringByReplacingMatches(in: inner, range: NSRange(location: 0, length: (inner as NSString).length), withTemplate: "")
            let ns = inner as NSString
            var out = ""
            var last = 0
            for m in attrRe.matches(in: inner, range: NSRange(location: 0, length: ns.length)) {
                out += ns.substring(with: NSRange(location: last, length: m.range.location - last))
                let attr = ns.substring(with: m.range(at: 1)), v = ns.substring(with: m.range(at: 2))
                let isExternal = v.isEmpty || v.hasPrefix("#") || v.range(of: "^[a-zA-Z][a-zA-Z0-9+.-]*:", options: .regularExpression) != nil
                out += isExternal ? ns.substring(with: m.range) : "\(attr)=\"\(urlPath(EpubBook.resolve(from: ch, href: v)))\""
                last = m.range.location + m.range.length
            }
            out += ns.substring(from: last)
            body += "<section class=\"exo-chapter\">\(out)</section>"
        }
        var page = "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><title>\(esc(title ?? "Book"))</title>"
        for c in css { page += "<link rel=\"stylesheet\" href=\"\(urlPath(c))\">" }
        page += "<style>html{font-size:var(--exo-size,18px)}body{max-width:40em;margin:0 auto;padding:1.5em 1.2em;font-family:Georgia,'Times New Roman',serif;line-height:1.55;color:#1b1d22;background:#fff;-webkit-text-size-adjust:none}"
        page += "img,svg{max-width:100%;height:auto}.exo-title{text-align:center;padding:30vh 0 2em}.exo-chapter{page-break-before:always;break-before:page;margin-top:2em}"
        page += "@media print{html{font-size:11pt}body{max-width:none;padding:0}.exo-title{padding-top:35%}}</style></head><body>\(body)</body></html>"
        let file = dir.appendingPathComponent("__exopdf_reading.html")
        try page.write(to: file, atomically: true, encoding: .utf8)
        return file
    }
}

/// A small XML scan: every element with its attributes (by local name), and the text of each element.
private final class XMLScan: NSObject, XMLParserDelegate {
    struct Element { let name: String; let attributes: [String: String] }
    private(set) var elements: [Element] = []
    private(set) var text: [String: String] = [:]
    private var current = ""
    private var buffer = ""

    init(_ data: Data) {
        super.init()
        let p = XMLParser(data: data)
        p.shouldProcessNamespaces = true
        p.delegate = self
        p.parse()
    }

    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]) {
        var attrs: [String: String] = [:]
        for (k, v) in attributeDict { attrs[k.split(separator: ":").last.map(String.init) ?? k] = v }
        elements.append(Element(name: elementName, attributes: attrs))
        current = elementName
        buffer = ""
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) { buffer += string }

    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
        let t = buffer.trimmingCharacters(in: .whitespacesAndNewlines)
        if !t.isEmpty, text[elementName] == nil { text[elementName] = t }
        buffer = ""
    }
}

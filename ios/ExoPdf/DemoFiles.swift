import PDFKit
import UIKit

/// Sample PDFs for App Store screenshots, drawn on the fly. Only used with the -ExoDemo launch argument.
enum DemoFiles {
    private static let page = CGRect(x: 0, y: 0, width: 612, height: 792)
    private static let margin: CGFloat = 56
    private static let navy = UIColor(hex: 0x1B2236)
    private static let grey = UIColor(hex: 0x4A536B)
    private static let accent = UIColor(hex: 0x3346F0)

    static func make() -> [URL] {
        let folder = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Samples", isDirectory: true)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let files: [(String, (UIGraphicsPDFRendererContext) -> Void)] = [
            ("Harbour Cafe - Quarterly report.pdf", report),
            ("Lease agreement - Flat 4B.pdf", lease),
            ("Invoice 2041.pdf", invoice),
            ("Conference programme.pdf", programme),
        ]
        let urls = files.map { name, draw in
            let url = folder.appendingPathComponent(name)
            let renderer = UIGraphicsPDFRenderer(bounds: page)
            try? renderer.writePDF(to: url, withActions: draw)
            return url
        }
        if let first = urls.first { markUp(first) }
        return urls
    }

    /// Gives the report some edits, so the editor screenshot shows them: a highlight, a text box and a stamp.
    private static func markUp(_ url: URL) {
        guard let doc = PDFDocument(url: url), let page = doc.page(at: 0) else { return }
        for phrase in ["Sales grew 14 percent", "eleven weeks"] {
            for sel in doc.findString(phrase, withOptions: []) {
                for line in sel.selectionsByLine() {
                    let a = PDFAnnotation(bounds: line.bounds(for: page), forType: .highlight, withProperties: nil)
                    a.color = UIColor(hex: 0xFFD60A, alpha: 0.5)
                    page.addAnnotation(a)
                }
            }
        }
        let note = PDFAnnotation(bounds: CGRect(x: 360, y: 610, width: 190, height: 24), forType: .freeText, withProperties: nil)
        note.contents = "Great quarter, well done!"
        note.font = .systemFont(ofSize: 14, weight: .semibold)
        note.fontColor = UIColor(hex: 0xE5484D)
        note.color = .clear
        let border = PDFBorder()
        border.lineWidth = 0
        note.border = border
        page.addAnnotation(note)
        doc.write(to: url)
        // The stamp goes into the page itself, as the app does.
        if let data = try? Data(contentsOf: url), let pdfium = try? PdfiumDocument(data: data) {
            let stamp = StampRender.image("APPROVED", color: UIColor(hex: 0x1F8A4C), dated: true)
            let w: CGFloat = 150, h = w * stamp.size.height / stamp.size.width
            try? pdfium.addImage(stamp, page: 0, in: CGRect(x: 612 - 56 - w, y: 56, width: w, height: h), opaque: false)
            if let out = try? pdfium.save() { try? out.write(to: url) }
        }
    }

    // MARK: Documents

    private static func report(_ ctx: UIGraphicsPDFRendererContext) {
        ctx.beginPage()
        var y = banner("Quarterly report", "Harbour Cafe, July to September")
        y = heading("Summary", y)
        y = paragraph("Sales grew 14 percent on the same quarter last year, helped by the new breakfast menu and longer weekend opening hours. Costs stayed close to plan; the new coffee machine paid for itself in eleven weeks.", y)
        y = heading("Sales by month", y)
        y = bars([("July", 0.62), ("August", 0.81), ("September", 0.74)], y)
        y = heading("Next quarter", y)
        _ = paragraph("We will trial an evening menu on Fridays and Saturdays, hire one more barista for the mornings, and move the supplier contract to a twelve-month term to lock in prices before winter.", y)
        footer(1, 3)

        ctx.beginPage()
        y = margin
        y = heading("Costs", y)
        y = table([["", "Plan", "Actual"], ["Staff", "$41,200", "$40,850"], ["Food and drink", "$28,500", "$29,940"], ["Rent", "$12,000", "$12,000"], ["Energy", "$3,100", "$2,780"]], y)
        y = heading("Customers", y)
        y = paragraph("Average spend rose from $11.40 to $12.10. Weekday mornings remain the busiest time; Sunday afternoons grew fastest after the garden seating opened.", y)
        _ = paragraph("Reviews averaged 4.7 stars across 312 ratings. The most common request was more seating near the window.", y)
        footer(2, 3)

        ctx.beginPage()
        y = margin
        y = heading("Approval", y)
        y = paragraph("Approved by the owners for the board meeting.", y)
        signatureLine(y + 30)
        footer(3, 3)
    }

    private static func lease(_ ctx: UIGraphicsPDFRendererContext) {
        ctx.beginPage()
        var y = banner("Residential lease", "Flat 4B, 18 Marine Parade")
        y = heading("1. The parties", y)
        y = paragraph("This agreement is between the landlord, Coastline Homes Ltd, and the tenant named below. It starts on 1 February and runs for twelve months.", y)
        y = heading("2. Rent", y)
        y = paragraph("The rent is $1,450 a month, paid on the first day of each month by bank transfer. A deposit of one month's rent is held in a protected scheme.", y)
        y = heading("3. Repairs", y)
        y = paragraph("The landlord keeps the structure, heating and plumbing in good repair. The tenant reports any damage within seven days.", y)
        signatureLine(y + 30)
        footer(1, 2)
        ctx.beginPage()
        y = heading("4. Ending the lease", margin)
        _ = paragraph("Either side may end the lease after six months with two months' written notice.", y)
        footer(2, 2)
    }

    private static func invoice(_ ctx: UIGraphicsPDFRendererContext) {
        ctx.beginPage()
        var y = banner("Invoice 2041", "Northlight Studio")
        y = table([["Item", "Qty", "Amount"], ["Brand workshop", "1", "$1,200.00"], ["Logo design", "1", "$2,400.00"], ["Print files", "3", "$360.00"], ["Total", "", "$3,960.00"]], y)
        _ = paragraph("Please pay within 30 days. Thank you for your business.", y)
        footer(1, 1)
    }

    private static func programme(_ ctx: UIGraphicsPDFRendererContext) {
        for n in 1...6 {
            ctx.beginPage()
            var y = n == 1 ? banner("Design Days", "Conference programme") : margin
            y = heading("Day \(n)", y)
            _ = paragraph("Morning talks, an afternoon workshop and an evening social. Rooms open at 8:30.", y)
            footer(n, 6)
        }
    }

    // MARK: Drawing

    private static func font(_ size: CGFloat, _ weight: UIFont.Weight) -> UIFont {
        UIFont.systemFont(ofSize: size, weight: weight)
    }

    private static func banner(_ title: String, _ subtitle: String) -> CGFloat {
        accent.setFill()
        UIRectFill(CGRect(x: 0, y: 0, width: page.width, height: 8))
        draw(title, font(28, .bold), navy, at: margin + 4)
        draw(subtitle, font(13, .regular), grey, at: margin + 42)
        return margin + 84
    }

    private static func heading(_ text: String, _ y: CGFloat) -> CGFloat {
        draw(text, font(15, .semibold), navy, at: y)
        return y + 26
    }

    private static func paragraph(_ text: String, _ y: CGFloat) -> CGFloat {
        let style = NSMutableParagraphStyle()
        style.lineSpacing = 4
        let attributed = NSAttributedString(string: text, attributes: [.font: font(11.5, .regular), .foregroundColor: grey, .paragraphStyle: style])
        let width = page.width - margin * 2
        let height = attributed.boundingRect(with: CGSize(width: width, height: .greatestFiniteMagnitude), options: [.usesLineFragmentOrigin], context: nil).height
        attributed.draw(with: CGRect(x: margin, y: y, width: width, height: height + 2), options: [.usesLineFragmentOrigin], context: nil)
        return y + ceil(height) + 18
    }

    private static func bars(_ rows: [(String, CGFloat)], _ y: CGFloat) -> CGFloat {
        var y = y
        let full = page.width - margin * 2 - 90
        for (label, value) in rows {
            draw(label, font(11, .regular), grey, at: y + 3)
            accent.withAlphaComponent(0.85).setFill()
            UIBezierPath(roundedRect: CGRect(x: margin + 90, y: y, width: full * value, height: 18), cornerRadius: 4).fill()
            y += 28
        }
        return y + 12
    }

    private static func table(_ rows: [[String]], _ y: CGFloat) -> CGFloat {
        var y = y
        let width = page.width - margin * 2
        let columns: [CGFloat] = [0, width * 0.55, width * 0.78]
        for (i, row) in rows.enumerated() {
            let bold = i == 0 || i == rows.count - 1 && row[0] == "Total"
            for (c, cell) in row.enumerated() {
                draw(cell, font(11.5, bold ? .semibold : .regular), bold ? navy : grey, at: y + 6, x: margin + columns[c])
            }
            UIColor(hex: 0xDCE1EA).setFill()
            UIRectFill(CGRect(x: margin, y: y + 26, width: width, height: 1))
            y += 28
        }
        return y + 18
    }

    private static func signatureLine(_ y: CGFloat) {
        UIColor(hex: 0x8A93AB).setFill()
        UIRectFill(CGRect(x: margin, y: y, width: 200, height: 1))
        draw("Signature", font(10, .regular), grey, at: y + 6)
        UIRectFill(CGRect(x: margin + 260, y: y, width: 140, height: 1))
        draw("Date", font(10, .regular), grey, at: y + 6, x: margin + 260)
    }

    private static func footer(_ n: Int, _ total: Int) {
        draw("Page \(n) of \(total)", font(9, .regular), UIColor(hex: 0x8A93AB), at: page.height - 40)
    }

    private static func draw(_ text: String, _ font: UIFont, _ color: UIColor, at y: CGFloat, x: CGFloat? = nil) {
        (text as NSString).draw(at: CGPoint(x: x ?? margin, y: y), withAttributes: [.font: font, .foregroundColor: color])
    }
}

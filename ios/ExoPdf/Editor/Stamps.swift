import PhotosUI
import SwiftUI
import UIKit

/// Rubber stamps drawn as transparent pictures, placed like a signature.
enum StampRender {
    static let presets: [(String, UInt32)] = [
        ("APPROVED", 0x1F8A4C), ("PAID", 0x1F8A4C), ("RECEIVED", 0x2D5BD3), ("FINAL", 0x2D5BD3),
        ("DRAFT", 0x5C6478), ("COPY", 0x5C6478), ("CONFIDENTIAL", 0xC8323A), ("REJECTED", 0xC8323A), ("VOID", 0xC8323A),
    ]

    static func image(_ text: String, color: UIColor, dated: Bool) -> UIImage {
        let title = text.uppercased()
        let font = UIFont.systemFont(ofSize: 30, weight: .black)
        let small = UIFont.systemFont(ofSize: 13, weight: .semibold)
        let date = dated ? DateFormatter.localizedString(from: Date(), dateStyle: .medium, timeStyle: .none) : nil
        let titleSize = (title as NSString).size(withAttributes: [.font: font, .kern: 2])
        let dateSize = date.map { ($0 as NSString).size(withAttributes: [.font: small]) } ?? .zero
        let w = max(titleSize.width, dateSize.width) + 40
        let h = titleSize.height + (date == nil ? 0 : dateSize.height + 2) + 22
        let format = UIGraphicsImageRendererFormat()
        format.scale = 3
        format.opaque = false
        return UIGraphicsImageRenderer(size: CGSize(width: w, height: h), format: format).image { _ in
            let box = CGRect(x: 3, y: 3, width: w - 6, height: h - 6)
            let outline = UIBezierPath(roundedRect: box, cornerRadius: 9)
            outline.lineWidth = 4
            color.withAlphaComponent(0.06).setFill()
            outline.fill()
            color.setStroke()
            outline.stroke()
            (title as NSString).draw(at: CGPoint(x: (w - titleSize.width) / 2, y: 11),
                                     withAttributes: [.font: font, .foregroundColor: color, .kern: 2])
            if let date {
                (date as NSString).draw(at: CGPoint(x: (w - dateSize.width) / 2, y: 11 + titleSize.height),
                                        withAttributes: [.font: small, .foregroundColor: color])
            }
        }
    }
}

struct StampSheet: View {
    var onPick: (UIImage) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var custom = ""
    @State private var color = Color(uiColor: UIColor(hex: 0x2D5BD3))
    @State private var dated = true

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Toggle("Add today's date", isOn: $dated)
                }
                Section("Stamps") {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 140), spacing: 10)], spacing: 10) {
                        ForEach(StampRender.presets, id: \.0) { name, hex in
                            let image = StampRender.image(name, color: UIColor(hex: hex), dated: dated)
                            Button {
                                onPick(image)
                                dismiss()
                            } label: {
                                Image(uiImage: image)
                                    .resizable()
                                    .scaledToFit()
                                    .frame(height: 46)
                                    .frame(maxWidth: .infinity)
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(name)
                        }
                    }
                    .padding(.vertical, 6)
                }
                Section("Your own") {
                    TextField("Words on the stamp", text: $custom)
                        .textInputAutocapitalization(.characters)
                    ColorPicker("Colour", selection: $color, supportsOpacity: false)
                    Button("Use this stamp") {
                        onPick(StampRender.image(custom, color: UIColor(color), dated: dated))
                        dismiss()
                    }
                    .disabled(custom.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            .navigationTitle("Stamp")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
    }
}

/// Loads a picked photo, shrinking very large ones so the PDF stays a sensible size.
enum PhotoLoader {
    static func image(from item: PhotosPickerItem) async -> UIImage? {
        guard let data = try? await item.loadTransferable(type: Data.self), let image = UIImage(data: data) else { return nil }
        return downsized(image, maxSide: 2200)
    }

    static func downsized(_ image: UIImage, maxSide: CGFloat) -> UIImage {
        let side = max(image.size.width, image.size.height) * image.scale
        guard side > maxSide else { return normalized(image) }
        let k = maxSide / side
        let size = CGSize(width: image.size.width * image.scale * k, height: image.size.height * image.scale * k)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: size, format: format).image { _ in image.draw(in: CGRect(origin: .zero, size: size)) }
    }

    /// Bakes in the photo's orientation so it isn't placed sideways.
    private static func normalized(_ image: UIImage) -> UIImage {
        guard image.imageOrientation != .up else { return image }
        let format = UIGraphicsImageRendererFormat()
        format.scale = image.scale
        return UIGraphicsImageRenderer(size: image.size, format: format).image { _ in image.draw(at: .zero) }
    }

    /// True when the picture has see-through parts worth keeping.
    static func hasAlpha(_ image: UIImage) -> Bool {
        guard let info = image.cgImage?.alphaInfo else { return false }
        return info != .none && info != .noneSkipFirst && info != .noneSkipLast
    }
}

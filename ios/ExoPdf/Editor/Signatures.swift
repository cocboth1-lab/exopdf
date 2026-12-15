import SwiftUI
import UIKit

/// Saved signatures, kept as transparent PNGs in the app's own storage (never uploaded).
enum SignatureStore {
    static var folder: URL {
        let url = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Signatures", isDirectory: true)
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    static func all() -> [URL] {
        let files = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.creationDateKey])) ?? []
        return files.filter { $0.pathExtension == "png" }.sorted { $0.lastPathComponent > $1.lastPathComponent }
    }

    static func save(_ image: UIImage) {
        guard let png = image.pngData() else { return }
        let name = "\(Int(Date().timeIntervalSince1970 * 1000)).png"
        try? png.write(to: folder.appendingPathComponent(name))
    }

    static func delete(_ url: URL) { try? FileManager.default.removeItem(at: url) }
}

/// Draws strokes into a trimmed, transparent picture.
enum InkRender {
    static func image(strokes: [[CGPoint]], color: UIColor, width: CGFloat, scale: CGFloat = 3) -> UIImage? {
        let all = strokes.flatMap { $0 }
        guard let minX = all.map(\.x).min(), let maxX = all.map(\.x).max(),
              let minY = all.map(\.y).min(), let maxY = all.map(\.y).max() else { return nil }
        let pad = width * 2
        let box = CGRect(x: minX - pad, y: minY - pad, width: maxX - minX + pad * 2, height: maxY - minY + pad * 2)
        let format = UIGraphicsImageRendererFormat()
        format.scale = scale
        format.opaque = false
        return UIGraphicsImageRenderer(size: box.size, format: format).image { _ in
            color.setStroke()
            for s in strokes where !s.isEmpty {
                let path = UIBezierPath()
                path.lineWidth = width
                path.lineCapStyle = .round
                path.lineJoinStyle = .round
                path.move(to: CGPoint(x: s[0].x - box.minX, y: s[0].y - box.minY))
                if s.count == 1 { path.addLine(to: CGPoint(x: s[0].x - box.minX + 0.1, y: s[0].y - box.minY)) }
                for p in s.dropFirst() { path.addLine(to: CGPoint(x: p.x - box.minX, y: p.y - box.minY)) }
                path.stroke()
            }
        }
    }
}

struct SignatureSheet: View {
    var onPick: (UIImage) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var saved = SignatureStore.all()
    @State private var drawing = false

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Button {
                        drawing = true
                    } label: {
                        Label("New signature", systemImage: "signature")
                    }
                }
                if !saved.isEmpty {
                    Section("Saved on this device") {
                        ForEach(saved, id: \.self) { url in
                            if let image = UIImage(contentsOfFile: url.path) {
                                Button {
                                    onPick(image)
                                    dismiss()
                                } label: {
                                    Image(uiImage: image)
                                        .resizable()
                                        .scaledToFit()
                                        .frame(maxWidth: .infinity, maxHeight: 70)
                                        .padding(.vertical, 6)
                                }
                                .swipeActions {
                                    Button("Delete", role: .destructive) {
                                        SignatureStore.delete(url)
                                        saved = SignatureStore.all()
                                    }
                                }
                            }
                        }
                    }
                }
            }
            .navigationTitle("Sign")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .sheet(isPresented: $drawing) {
                SignaturePad { image in
                    SignatureStore.save(image)
                    saved = SignatureStore.all()
                    onPick(image)
                    dismiss()
                }
            }
        }
    }
}

/// A pad to draw a signature with a finger or Apple Pencil.
struct SignaturePad: View {
    var onDone: (UIImage) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var strokes: [[CGPoint]] = []
    @State private var blue = false

    private var color: UIColor { blue ? UIColor(hex: 0x1F3FBF) : UIColor(hex: 0x111111) }

    var body: some View {
        NavigationStack {
            VStack(spacing: 14) {
                ZStack {
                    RoundedRectangle(cornerRadius: 14).fill(Color.white)
                    RoundedRectangle(cornerRadius: 14).stroke(Exo.line, lineWidth: 1)
                    Rectangle().fill(Exo.line).frame(height: 1).padding(.horizontal, 24).offset(y: 40)
                    Canvas { ctx, _ in
                        for s in strokes where !s.isEmpty {
                            var p = Path()
                            p.move(to: s[0])
                            for q in s.dropFirst() { p.addLine(to: q) }
                            ctx.stroke(p, with: .color(Color(uiColor: color)), style: StrokeStyle(lineWidth: 3, lineCap: .round, lineJoin: .round))
                        }
                    }
                    .gesture(
                        DragGesture(minimumDistance: 0)
                            .onChanged { v in
                                if v.translation == .zero || strokes.isEmpty { strokes.append([v.location]) } else { strokes[strokes.count - 1].append(v.location) }
                            }
                            .onEnded { _ in strokes.append([]) }
                    )
                    if strokes.allSatisfy(\.isEmpty) {
                        Text("Sign here")
                            .font(ExoType.body)
                            .foregroundStyle(Exo.mist)
                            .allowsHitTesting(false)
                    }
                }
                .frame(height: 240)
                HStack {
                    Picker("Ink", selection: $blue) {
                        Text("Black").tag(false)
                        Text("Blue").tag(true)
                    }
                    .pickerStyle(.segmented)
                    .frame(maxWidth: 200)
                    Spacer()
                    Button("Clear") { strokes = [] }
                }
                Spacer()
            }
            .padding(20)
            .navigationTitle("New signature")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Use") {
                        if let image = InkRender.image(strokes: strokes.filter { !$0.isEmpty }, color: color, width: 3) {
                            onDone(image)
                            dismiss()
                        }
                    }
                    .disabled(strokes.allSatisfy(\.isEmpty))
                }
            }
        }
    }
}

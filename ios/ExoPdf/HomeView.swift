import SwiftUI
import UniformTypeIdentifiers

struct HomeView: View {
    /// PDFs, EPUBs and comic book archives.
    static let openTypes: [UTType] = [.pdf, .epub]
        + ["com.exopdf.cbz", "com.exopdf.cbr", "com.exopdf.cb7", "com.exopdf.cbt"].compactMap { UTType($0) }
    @EnvironmentObject private var library: Library
    @State private var importing = false
    @State private var askPassword = false
    @State private var password = ""
    @State private var wrongPassword = false
    @State private var showNotices = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 28) {
                header
                openButton
                recentSection
                footer
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 24)
            .frame(maxWidth: 640)
            .frame(maxWidth: .infinity)
        }
        .background(Exo.porcelain.ignoresSafeArea())
        .toolbar(.hidden, for: .navigationBar)
        .fileImporter(isPresented: $importing, allowedContentTypes: Self.openTypes) { result in
            if case .success(let url) = result { library.open(url) }
        }
        .onChange(of: library.locked?.id) { _, id in
            wrongPassword = false
            askPassword = id != nil
        }
        .alert("This PDF has a password", isPresented: $askPassword) {
            SecureField("Password", text: $password)
            Button("Open") { tryPassword() }
            Button("Cancel", role: .cancel) {
                password = ""
                library.cancelLocked()
            }
        } message: {
            Text(wrongPassword ? "That password didn't work. Try again." : "Enter its password to open it.")
        }
        .alert(library.message ?? "", isPresented: Binding(
            get: { library.message != nil },
            set: { if !$0 { library.message = nil } }
        )) {
            Button("OK", role: .cancel) {}
        }
    }

    private func tryPassword() {
        let ok = library.unlock(password: password)
        password = ""
        if !ok {
            wrongPassword = true
            // The alert closes itself after a button press; show it again for another try.
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { askPassword = true }
        }
    }

    // MARK: Parts

    private var header: some View {
        HStack(spacing: 12) {
            Image("Logo")
                .resizable()
                .scaledToFit()
                .frame(width: 40, height: 40)
                .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
            VStack(alignment: .leading, spacing: 1) {
                Text("ExoPdf")
                    .font(ExoType.brand)
                    .foregroundStyle(Exo.ink)
                Text("Edit any PDF, on your device")
                    .font(ExoType.small)
                    .foregroundStyle(Exo.mist)
            }
        }
        .accessibilityElement(children: .combine)
    }

    private var openButton: some View {
        Button {
            importing = true
        } label: {
            Label("Open a PDF", systemImage: "doc.badge.plus")
                .font(ExoType.bodyStrong)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 14)
                .foregroundStyle(.white)
                .background(Exo.cobalt, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    @ViewBuilder
    private var recentSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Recent")
                    .font(ExoType.section)
                    .foregroundStyle(Exo.ink)
                Spacer()
                if !library.recents.isEmpty {
                    Menu {
                        Button("Clear the list", role: .destructive) { library.clearRecents() }
                    } label: {
                        Image(systemName: "ellipsis")
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundStyle(Exo.mist)
                            .frame(width: 32, height: 28)
                    }
                    .accessibilityLabel("Recent list options")
                }
            }
            if library.recents.isEmpty {
                Text("Files you open show up here, so you can pick up where you left off.")
                    .font(ExoType.small)
                    .foregroundStyle(Exo.mist)
                    .padding(.vertical, 6)
            } else {
                VStack(spacing: 0) {
                    ForEach(Array(library.recents.enumerated()), id: \.element.id) { index, recent in
                        if index > 0 { Divider().overlay(Exo.line).padding(.leading, 62) }
                        RecentRow(recent: recent) { library.open(recent) }
                            .contextMenu {
                                Button("Remove from list", systemImage: "minus.circle") { library.remove(recent) }
                            }
                    }
                }
                .background(Exo.paper, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(Exo.line, lineWidth: 1))
            }
        }
    }

    private var footer: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("ExoPdf \(AppInfo.version) public beta. Works offline: your files never leave this device.")
            Button("Open-source licences") { showNotices = true }
                .foregroundStyle(Exo.cobalt)
        }
        .font(ExoType.small)
        .foregroundStyle(Exo.mist)
        .sheet(isPresented: $showNotices) { NoticesView() }
    }
}

/// The licences of the open-source parts ExoPdf is built on.
private struct NoticesView: View {
    @Environment(\.dismiss) private var dismiss
    private let text: String = {
        guard let url = Bundle.main.url(forResource: "open_source_notices", withExtension: "txt"),
              let s = try? String(contentsOf: url, encoding: .utf8) else { return "" }
        return s
    }()

    var body: some View {
        NavigationStack {
            ScrollView {
                Text(text)
                    .font(.system(size: 12, design: .monospaced))
                    .foregroundStyle(Exo.ink2)
                    .textSelection(.enabled)
                    .padding(16)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .navigationTitle("Open-source licences")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
    }
}

private struct RecentRow: View {
    let recent: Recent
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 14) {
                Image(systemName: "doc.text")
                    .font(.system(size: 17, weight: .medium))
                    .foregroundStyle(Exo.cobalt)
                    .frame(width: 34, height: 34)
                    .background(Exo.cobaltSoft, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                VStack(alignment: .leading, spacing: 2) {
                    Text(recent.name)
                        .font(ExoType.bodyStrong)
                        .foregroundStyle(Exo.ink)
                        .lineLimit(1)
                        .truncationMode(.middle)
                    Text(detail)
                        .font(ExoType.small)
                        .foregroundStyle(Exo.mist)
                }
                Spacer(minLength: 8)
                Image(systemName: "chevron.right")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(Exo.mist)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 11)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private var detail: String {
        let pages = recent.pages == 1 ? "1 page" : "\(recent.pages) pages"
        let when = RelativeDateTimeFormatter().localizedString(for: recent.opened, relativeTo: Date())
        return "\(pages), opened \(when)"
    }
}

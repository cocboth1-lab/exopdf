import SwiftUI

@main
struct ExoPdfApp: App {
    @StateObject private var library = Library()

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(library)
        }
    }
}

struct RootView: View {
    @EnvironmentObject private var library: Library

    var body: some View {
        NavigationStack {
            HomeView()
                .navigationDestination(item: $library.current) { doc in
                    ReaderView(doc: doc)
                }
                .navigationDestination(item: $library.book) { doc in
                    BookReaderView(doc: doc)
                }
        }
        .tint(Exo.cobalt)
        .onOpenURL { url in library.open(url) }
        .task { library.runDemoIfAsked() }
    }
}

enum AppInfo {
    /// The version as people see it, for example 0.1.0b.
    static var version: String {
        let v = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0"
        return v + "b"
    }
}

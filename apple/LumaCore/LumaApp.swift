import SwiftUI

@main
@MainActor
struct LumaApp: App {
    @StateObject private var library = LibraryStore()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            LibraryHome()
                .environmentObject(library)
                .preferredColorScheme(.dark)
                .onAppear { library.startIfNeeded() }
                .onChange(of: phase) { if $0 == .active { library.activate() } }
        }
    }
}

struct PlaybackRequest: Identifiable {
    let id = UUID()
    let file: LibraryFile
    let language: String
}

struct LibraryHome: View {
    @EnvironmentObject private var library: LibraryStore
    @State private var tab = 0
    @State private var playing: PlaybackRequest?
    @State private var sourceDraft: SourceDraft?

    var body: some View {
        TabView(selection: $tab) {
            NavigationStack {
                PosterWall(openSources: { tab = 3 }, play: play)
                    .navigationTitle("海报墙")
            }.tabItem { Label("海报墙", systemImage: "rectangle.grid.3x2.fill") }.tag(0)
            NavigationStack {
                List(library.sources) { source in
                    NavigationLink { DirectoryScreen(source: source, path: [], play: play) } label: {
                        Label(source.name, systemImage: "folder")
                    }
                }
                .overlay { if library.sources.isEmpty { Button("添加片源") { tab = 3 } } }
                .navigationTitle("目录")
            }.tabItem { Label("目录", systemImage: "folder") }.tag(1)
            NavigationStack {
                List(library.history) { file in
                    Button { play(file, file.originalLanguage ?? "") } label: {
                        VStack(alignment: .leading) {
                            Text(file.name).lineLimit(2)
                            Text("\(library.sourceName(file)) · \(positionText(library.marks[file.id]))")
                                .font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
                .overlay { if library.history.isEmpty { Text("暂无观看记录").foregroundStyle(.secondary) } }
                .navigationTitle("观看历史")
            }.tabItem { Label("历史", systemImage: "clock") }.tag(2)
            NavigationStack { SourceScreen(draft: $sourceDraft) }
                .tabItem { Label("片源", systemImage: "externaldrive") }.tag(3)
        }
        .onOpenURL { url in
            guard url.scheme?.lowercased() == "lumacore", url.host == "add",
                  let fields = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems else { return }
            let address = fields.first { $0.name == "url" }?.value ?? ""
            guard CatalogURL.network(URL(string: address)) != nil else { library.notice = CatalogError.address.localizedDescription; return }
            let raw = fields.first { $0.name == "kind" }?.value ?? ""
            let kind = SourceKind(rawValue: raw) ?? .stream
            guard kind != .files else { return }
            tab = 3
            sourceDraft = SourceDraft(kind: kind, name: fields.first { $0.name == "name" }?.value ?? "", address: address)
        }
        .sheet(item: $sourceDraft) { draft in SourceEditor(draft: draft) }
        .fullScreenCover(item: $playing) { request in PlayerScreen(request: request) }
        .alert("流光", isPresented: Binding(get: { library.notice != nil }, set: { if !$0 { library.notice = nil } })) {
            Button("好") { library.notice = nil }
        } message: { Text(library.notice ?? "") }
    }

    private func play(_ file: LibraryFile, _ language: String) {
        playing = PlaybackRequest(file: file, language: language.nilIfBlank ?? library.language(file))
    }
    private func positionText(_ mark: WatchMark?) -> String {
        guard let mark else { return "" }
        return mark.finished ? "已看完" : "已播放 \(Int(mark.position / 60)) 分钟"
    }
}

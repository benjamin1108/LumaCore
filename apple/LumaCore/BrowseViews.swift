import SwiftUI

private extension View {
    @ViewBuilder func posterButton() -> some View {
        #if os(tvOS)
        self.buttonStyle(.card)
        #else
        self.buttonStyle(.plain)
        #endif
    }
}

private enum Layout {
    #if os(tvOS)
    static let card: CGFloat = 220, hero: CGFloat = 366, margin: CGFloat = 60
    #else
    static let card: CGFloat = 140, hero: CGFloat = 285, margin: CGFloat = 24
    #endif
}

private struct Artwork: View {
    let url: URL?
    let symbol: String
    var body: some View {
        GeometryReader { geometry in
            ZStack {
                LinearGradient(colors: [Color(red: 0.14, green: 0.18, blue: 0.20), Color(white: 0.055)],
                               startPoint: .topLeading, endPoint: .bottomTrailing)
                if let url {
                    AsyncImage(url: url) { phase in
                        if let image = phase.image { image.resizable().scaledToFill() }
                        else { Image(systemName: symbol).font(.largeTitle).foregroundStyle(.secondary) }
                    }
                } else { Image(systemName: symbol).font(.largeTitle).foregroundStyle(.secondary) }
            }.frame(width: geometry.size.width, height: geometry.size.height).clipped()
        }.accessibilityHidden(true)
    }
}

struct PosterWall: View {
    @EnvironmentObject private var library: LibraryStore
    let openSources: () -> Void
    let play: (LibraryFile, String) -> Void
    @State private var category = 0
    private var films: [Film] { library.films.filter { category == 0 || ($0.name.isSeries ? category == 2 : category == 1) } }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                if let first = films.first {
                    NavigationLink { FilmScreen(filmID: first.id, anchor: first.editions.first?.id, play: play) } label: {
                        ZStack(alignment: .bottomLeading) {
                            Artwork(url: first.info?.backdrop ?? first.poster, symbol: "film")
                            LinearGradient(colors: [.clear, .black.opacity(0.88)], startPoint: .center, endPoint: .bottom)
                            VStack(alignment: .leading, spacing: 6) {
                                if first.newest != .distantPast {
                                    Text("最近添加 · \(first.newest.formatted(date: .abbreviated, time: .omitted))").font(.caption)
                                }
                                Text(first.title).font(.largeTitle.bold()).lineLimit(2)
                                if let overview = first.info?.overview, !overview.isEmpty { Text(overview).lineLimit(2).font(.body) }
                            }.frame(maxWidth: .infinity, alignment: .leading).padding(24)
                        }.frame(height: Layout.hero).clipShape(RoundedRectangle(cornerRadius: 14))
                    }.posterButton()
                }
                HStack {
                    ForEach(Array(["最近添加", "电影", "剧集"].enumerated()), id: \.offset) { index, title in
                        Button { category = index } label: {
                            Text(title).fontWeight(category == index ? .bold : .regular)
                                .foregroundStyle(category == index ? Color.primary : Color.secondary)
                        }
                        .accessibilityAddTraits(category == index ? .isSelected : [])
                    }
                    Spacer()
                    if library.syncing { ProgressView().accessibilityLabel("正在同步") }
                }
                if films.isEmpty {
                    VStack(alignment: .leading, spacing: 12) {
                        Text(library.sources.isEmpty ? "从你的片源建立海报墙" : "当前分类暂无影片").font(.title2.bold())
                        if library.sources.isEmpty { Button("添加片源", action: openSources) }
                        else { Button("查看片源状态", action: openSources) }
                    }.frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 35)
                } else {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: Layout.card), spacing: 20)], alignment: .leading, spacing: 28) {
                        ForEach(films) { film in
                            NavigationLink { FilmScreen(filmID: film.id, anchor: film.editions.first?.id, play: play) } label: {
                                VStack(alignment: .leading, spacing: 7) {
                                    Artwork(url: film.poster, symbol: film.name.isSeries ? "tv" : "film")
                                        .aspectRatio(2.0/3.0, contentMode: .fit).clipShape(RoundedRectangle(cornerRadius: 9))
                                    Text(film.title).font(.headline).lineLimit(2)
                                    Text([film.year, film.editions.count > 1 ? "\(film.editions.count) 个片源文件" : ""]
                                        .filter { !$0.isEmpty }.joined(separator: " · ")).font(.caption).foregroundStyle(.secondary)
                                }.frame(maxWidth: .infinity, alignment: .leading)
                            }.posterButton().accessibilityLabel(film.title)
                        }
                    }
                }
            }.padding(.horizontal, Layout.margin).padding(.vertical, 15)
        }
    }
}

struct FilmScreen: View {
    @EnvironmentObject private var library: LibraryStore
    let filmID: String
    let anchor: String?
    let play: (LibraryFile, String) -> Void
    var body: some View {
        ScrollView {
            if let film = library.films.first(where: { $0.id == filmID || $0.editions.contains { $0.id == anchor } }) {
                VStack(alignment: .leading, spacing: 18) {
                    Artwork(url: film.info?.backdrop ?? film.poster, symbol: "film").frame(height: Layout.hero)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                    Text(film.title).font(.largeTitle.bold())
                    if !film.year.isEmpty { Text(film.year).foregroundStyle(.secondary) }
                    if let overview = film.info?.overview, !overview.isEmpty { Text(overview) }
                    Text(film.name.isSeries ? "剧集与版本" : "播放版本").font(.title2.bold())
                    ForEach(film.editions) { file in
                        Button { play(file, film.info?.language ?? file.originalLanguage ?? "") } label: {
                            HStack {
                                Image(systemName: "play.circle.fill")
                                VStack(alignment: .leading) {
                                    Text(file.name).lineLimit(2)
                                    Text(library.sourceName(file)).font(.caption).foregroundStyle(.secondary)
                                }
                                Spacer()
                                if let size = file.size, size > 0 {
                                    Text(ByteCountFormatter.string(fromByteCount: size, countStyle: .file)).font(.caption)
                                }
                            }
                        }.accessibilityIdentifier("playEdition")
                    }
                }.padding(.horizontal, Layout.margin).padding(.vertical)
            } else { Text("片库已更新，请返回海报墙重新选择。") }
        }
    }
}

struct DirectoryScreen: View {
    @EnvironmentObject private var library: LibraryStore
    let source: MediaSource
    let path: [String]
    let play: (LibraryFile, String) -> Void
    @AppStorage("directory.newestFirst") private var newest = true
    private var children: [LibraryFile] {
        let all = library.rows(source)
        var rows = all.filter { $0.path == path }
        var folders = Set(rows.filter(\.directory).map(\.name))
        // Playlist groups imply folders even when the source has no explicit directory record.
        let descendants = all.filter { $0.path.count > path.count && $0.path.starts(with: path) }
        let grouped = Dictionary(grouping: descendants) { $0.path[path.count] }
        for (name, group) in grouped where folders.insert(name).inserted {
            rows.append(LibraryFile(sourceID: source.id, locator: "folder:" + (path + [name]).joined(separator: "/"),
                                    path: path, name: name, directory: true, added: group.compactMap(\.added).max()))
        }
        return rows.sorted { lhs, rhs in
            if lhs.directory != rhs.directory { return lhs.directory }
            if newest, lhs.added != rhs.added { return (lhs.added ?? .distantPast) > (rhs.added ?? .distantPast) }
            return lhs.name.localizedStandardCompare(rhs.name) == .orderedAscending
        }
    }
    var body: some View {
        List {
            Button(newest ? "排序 · 按新增时间" : "排序 · 按名称") { newest.toggle() }
            ForEach(children) { row in
                if row.directory {
                    NavigationLink {
                        DirectoryScreen(source: source, path: path + [row.name], play: play)
                    } label: { label(row, icon: "folder") }
                } else if row.stream || MediaName.videoExtensions.contains((row.name as NSString).pathExtension.lowercased()) {
                    Button {
                        let info = library.films.first { $0.editions.contains { $0.id == row.id } }?.info
                        play(row, info?.language ?? row.originalLanguage ?? "")
                    } label: { label(row, icon: "play.rectangle") }
                } else { label(row, icon: "doc").foregroundStyle(.secondary) }
            }
        }.navigationTitle(path.last ?? source.name)
    }
    private func label(_ row: LibraryFile, icon: String) -> some View {
        HStack {
            Image(systemName: icon)
            Text(row.name).lineLimit(2)
            Spacer()
            if newest, let date = row.added { Text(date.formatted(date: .numeric, time: .omitted)).font(.caption).foregroundStyle(.secondary) }
        }
    }
}

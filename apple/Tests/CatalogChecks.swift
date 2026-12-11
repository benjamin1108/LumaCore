import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

struct CheckFailure: LocalizedError {
    var message: String
    var errorDescription: String? { message }
}
func check(_ condition: @autoclosure () -> Bool, _ message: String) throws {
    if !condition() { throw CheckFailure(message: message) }
}

@main
enum CatalogChecks {
    static func main() async throws {
        let base = URL(string: CommandLine.arguments.dropFirst().first ?? "http://127.0.0.1:8898")!
        let dav = MediaSource(name: "测试目录", kind: .webDAV, address: base.appendingPathComponent("dav/"))
        let playlist = MediaSource(name: "测试片单", kind: .playlist, address: base.appendingPathComponent("movies.m3u"))
        let folders = try await SourceReader.read(dav), list = try await SourceReader.read(playlist)
        try check(folders.count == 4 && folders.filter(\.directory).map(\.name) == ["Films"], "WebDAV recursion")
        try check(list.count == 3 && list.allSatisfy { $0.originalLanguage == "en" }, "extended M3U language and entries")
        try check(list.contains { !$0.inWall && $0.name.contains("Sample") }, "samples retained in directories")
        let combined = Film.group(folders + list, metadata: [:])
        try check(combined.count == 1 && combined[0].editions.count == 4 && combined[0].name.year == "2024",
                  "one work with both versions from both sources")
        let media = try await URLSession.shared.data(from: list[0].resource!)
        try check(media.0.count > 100 && String(decoding: media.0[4..<8], as: UTF8.self) == "ftyp", "real playable MP4 endpoint")
        let initial = Date(timeIntervalSince1970: 10_000), later = initial.addingTimeInterval(600)
        var cache = CachedLibrary()
        cache.replaceComplete(source: playlist.id, rows: list, now: initial)
        cache.replaceComplete(source: dav.id, rows: folders, now: initial)
        cache.replaceComplete(source: playlist.id, rows: Array(list.prefix(1)), now: later)
        try check(cache.files[playlist.id]?.first?.added == initial && cache.files[dav.id]?.count == 4, "stable addition date and isolated source deletion")
        cache.replaceComplete(source: playlist.id, rows: [], now: later)
        try check(cache.files[playlist.id]?.isEmpty == true && cache.files[dav.id]?.count == 4, "empty successful source")
        let invalid = Data(#"<d:multistatus xmlns:d="DAV:"><d:response><d:href>/dav/</d:href><d:status>HTTP/1.1 403 Forbidden</d:status></d:response></d:multistatus>"#.utf8)
        do { _ = try DAVCatalog.children(invalid, folder: dav.address!, root: dav.address!); throw CheckFailure(message: "partial source accepted") }
        catch CatalogError.incomplete {}
        do { _ = try PlaylistCatalog.parse(Data("<html>sign in</html>".utf8), source: playlist, address: base); throw CheckFailure(message: "HTML accepted as empty playlist") }
        catch CatalogError.invalidList {}
        do { _ = try PlaylistCatalog.parse(Data("#EXTM3U\n#EXTINF:-1,".utf8), source: playlist, address: base); throw CheckFailure(message: "truncated playlist accepted") }
        catch CatalogError.incomplete {}
        let simple = try PlaylistCatalog.parse(Data("Films/Feature.mp4\nFilms/Second.mp4".utf8), source: playlist, address: base)
        try check(simple.count == 2 && simple[0].resource?.lastPathComponent == "Feature.mp4", "plain M3U")
        let hls = try PlaylistCatalog.parse(Data("#EXTM3U\n#EXT-X-TARGETDURATION:8\nsegment.ts".utf8), source: playlist, address: base)
        try check(hls.count == 1 && hls[0].resource == base, "HLS segments appear as one stream")
        let episode = LibraryFile(sourceID: dav.id, locator: "ep", path: ["Drama", "Season 1"], name: "S01E02.1080p.mp4")
        try check(MediaName(episode).title == "Drama" && MediaName(episode).episode == 2, "series name from folder")
        let disc = LibraryFile(sourceID: dav.id, locator: "part", path: ["Movie", "BDMV", "STREAM"], name: "00001.m2ts")
        try check(!disc.inWall, "disc transport segments stay out of the wall")
        func file(_ name: String, in path: [String] = []) -> LibraryFile {
            LibraryFile(sourceID: dav.id, locator: (path + [name]).joined(separator: "/"), path: path, name: name)
        }
        let numbered = [1, 2, 3, 9].map { file("【example.org】(\($0)).mp4") }
        let episodes = [1, 2, 3].map { file("【example.org】(\($0)).mp4", in: ["剧名", "Season 2"]) }
        let clips = Film.group(numbered + episodes, metadata: [:]).flatMap(\.editions)
        try check(clips.count == 4 && clips.contains(numbered[3]), "only consecutive anonymous non-series clips are hidden")
        try check(file("The.Extra.Man.2010.mp4").inWall && !file("本店提供大量高清片库代拷.mp4").inWall, "film titles and supplier ads")
        let bilingual = file("死侍与金刚狼.Deadpool.and.Wolverine.2024.2160p.mkv")
        let info = try await MovieDatabase.lookup(bilingual, token: "fixture", api: base.appendingPathComponent("metadata/"))
        try check(info?.tmdbID == 533535 && info?.language == "en", "bilingual title and original audio language from metadata")
        let imported = try SourceReader.decodeProviderToken(Data(#"{"tmdbToken":"fixture","omdbKey":"unused"}"#.utf8))
        try check(imported == "fixture", "same profile field as the Android restore format")
        do { _ = try SourceReader.decodeProviderToken(Data(#"{"tmdbToken":""}"#.utf8)); throw CheckFailure(message: "invalid profile accepted") }
        catch CatalogError.profile {}
        do { _ = try await SourceReader.providerToken(dav); throw CheckFailure(message: "insecure provider profile accepted") }
        catch CatalogError.address {}
        try await checkLibraryEntries(base: base, dav: dav)
        print("PASS WebDAV, M3U, playback endpoint, grouping, filtering, bilingual metadata, settings, startup/manual sync and saved audio")
    }
}

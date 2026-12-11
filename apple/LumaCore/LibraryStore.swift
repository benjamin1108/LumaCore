import Foundation
#if canImport(Combine)
import Combine
#endif

private struct MetadataSettings: Codable {
    let token: String
    let sourceID: UUID?
}

@MainActor
final class LibraryStore: ObservableObject {
    @Published private(set) var sources: [MediaSource] = []
    @Published private(set) var films: [Film] = []
    @Published private(set) var marks: [String: WatchMark] = [:]
    @Published private(set) var syncing = false
    @Published var notice: String?
    @Published private(set) var status: [UUID: String] = [:]
    @Published private(set) var hasTMDB = false
    @Published private(set) var profileSourceID: UUID?
    @Published private(set) var profileStatus = ""
    private var cache = CachedLibrary()
    private var token = ""
    private var repeatSync = false
    private var started = false
    private var vaultReady = false
    private var metadataTask: Task<Void, Never>?
    private let storageDirectory: URL?

    private func location(_ name: String, cache: Bool) throws -> URL {
        #if os(tvOS)
        let directory: FileManager.SearchPathDirectory = .cachesDirectory
        #else
        let directory: FileManager.SearchPathDirectory = cache ? .cachesDirectory : .applicationSupportDirectory
        #endif
        let root = try storageDirectory ?? FileManager.default.url(for: directory, in: .userDomainMask, appropriateFor: nil, create: true)
            .appendingPathComponent("LumaCore", isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        return root.appendingPathComponent(name)
    }
    init(storageDirectory: URL? = nil) {
        self.storageDirectory = storageDirectory
        loadVault()
        if let url = try? location("library-v1.json", cache: true), let data = try? Data(contentsOf: url),
           let saved = try? JSONDecoder().decode(CachedLibrary.self, from: data) { cache = saved }
        if let url = try? location("history-v1.json", cache: false), let data = try? Data(contentsOf: url),
           let saved = try? JSONDecoder().decode([String: WatchMark].self, from: data) { marks = saved }
        rebuild()
    }

    private func loadVault() {
        do {
            if let data = try Vault.read("sources") { sources = try JSONDecoder().decode([MediaSource].self, from: data) }
            if let data = try Vault.read("metadata") {
                let settings = try JSONDecoder().decode(MetadataSettings.self, from: data)
                token = settings.token
                profileSourceID = sources.first { $0.id == settings.sourceID && $0.canSyncProfile }?.id
            }
            hasTMDB = !token.isEmpty
            vaultReady = true
        } catch { notice = error.localizedDescription }
    }
    func activate() {
        if !vaultReady { loadVault() }
        started = true
        sync(again: false)
    }
    func startIfNeeded() { if !started { activate() } }

    func saveToken(_ input: String) throws {
        let local = input.isEmpty ? "" : try SourceReader.validatedToken(input)
        try writeSettings(local, sourceID: nil)
        profileStatus = ""
        enrich()
    }

    private func writeSettings(_ value: String, sourceID: UUID?) throws {
        guard vaultReady else { throw CatalogError.access }
        let settings = MetadataSettings(token: value, sourceID: sourceID)
        try Vault.write(try JSONEncoder().encode(settings), "metadata")
        if token != value { cache.missing.removeAll() }
        token = value
        hasTMDB = !value.isEmpty
        profileSourceID = sourceID
    }

    func selectProfile(_ sourceID: UUID?) throws {
        if let sourceID, !sources.contains(where: { $0.id == sourceID && $0.canSyncProfile }) { throw CatalogError.address }
        try writeSettings(token, sourceID: sourceID)
        profileStatus = ""
        if sourceID != nil { sync(again: true) }
    }

    private func refreshProfile() async {
        guard let source = sources.first(where: { $0.id == profileSourceID }) else { return }
        do {
            let value = try await SourceReader.providerToken(source)
            guard source.id == profileSourceID, sources.contains(source) else { return }
            if token != value { try writeSettings(value, sourceID: source.id) }
            profileStatus = "已从\(source.name)同步 TMDB 凭据"
        } catch {
            if source.id == profileSourceID { profileStatus = "\(source.name)资料配置读取失败。\(error.localizedDescription)" }
        }
    }

    func add(_ source: MediaSource) throws {
        guard vaultReady else { throw CatalogError.access }
        let updated = sources + [source]
        try Vault.write(try JSONEncoder().encode(updated), "sources")
        sources = updated
        sync(again: true)
    }
    func remove(_ source: MediaSource) throws {
        guard vaultReady else { throw CatalogError.access }
        let updated = sources.filter { $0.id != source.id }
        try Vault.write(try JSONEncoder().encode(updated), "sources")
        sources = updated
        cache.files.removeValue(forKey: source.id)
        status.removeValue(forKey: source.id)
        marks = marks.filter { !$0.key.hasPrefix(source.id.uuidString + "/") }
        rebuild()
        saveCache()
        saveMarks()
        if profileSourceID == source.id { try selectProfile(nil) }
    }
    func sync(again: Bool) {
        guard vaultReady else { return }
        if syncing { repeatSync = repeatSync || again; return }
        syncing = true
        Task {
            repeat {
                repeatSync = false
                await refreshProfile()
                for source in sources {
                    status[source.id] = "正在同步"
                    do {
                        let rows = try await SourceReader.read(source)
                        guard sources.contains(source) else { continue }
                        replace(source, rows)
                        status[source.id] = "已同步 · \(rows.filter { !$0.directory }.count) 个文件"
                    } catch {
                        if sources.contains(source) { status[source.id] = error.localizedDescription }
                    }
                }
            } while repeatSync
            syncing = false
            enrich()
        }
    }
    private func replace(_ source: MediaSource, _ rows: [LibraryFile]) {
        cache.replaceComplete(source: source.id, rows: rows)
        rebuild()
        saveCache()
    }
    private func saveCache() {
        do { try JSONEncoder().encode(cache).write(to: location("library-v1.json", cache: true), options: .atomic) }
        catch { notice = "无法保存片库缓存。\(error.localizedDescription)" }
    }
    private func saveMarks() {
        do { try JSONEncoder().encode(marks).write(to: location("history-v1.json", cache: false), options: .atomic) }
        catch { notice = "无法保存观看进度。\(error.localizedDescription)" }
    }
    private func rebuild() {
        films = Film.group(sources.flatMap { cache.files[$0.id] ?? [] }, metadata: cache.metadata)
    }
    private func enrich() {
        metadataTask?.cancel()
        guard !token.isEmpty else { return }
        let access = token
        let candidates = films.compactMap { $0.editions.first }
        metadataTask = Task {
            var changed = 0
            defer { if changed > 0 { rebuild(); saveCache() } }
            for file in candidates {
                if Task.isCancelled { return }
                let key = Film.queryKey(file, MediaName(file))
                if cache.metadata[key] != nil || (cache.missing[key] ?? .distantPast) > Date() { continue }
                do {
                    let info = try await MovieDatabase.lookup(file, token: access)
                    if Task.isCancelled { return }
                    if let info { cache.metadata[key] = info }
                    else { cache.missing[key] = Date().addingTimeInterval(7 * 86400) }
                    changed += 1
                    if changed >= 8 { rebuild(); saveCache(); changed = 0 }
                } catch {
                    if !Task.isCancelled { notice = "影片资料暂时无法更新。\(error.localizedDescription)" }
                    return
                }
            }
        }
    }

    func rows(_ source: MediaSource) -> [LibraryFile] { cache.files[source.id] ?? [] }
    func sourceName(_ file: LibraryFile) -> String { sources.first { $0.id == file.sourceID }?.name ?? "" }
    func language(_ file: LibraryFile) -> String {
        cache.metadata[Film.queryKey(file, MediaName(file))]?.language ?? file.originalLanguage ?? ""
    }
    var history: [LibraryFile] {
        sources.flatMap { rows($0) }.filter { marks[$0.id]?.updated != nil }
            .sorted { (marks[$0.id]?.updated ?? .distantPast) > (marks[$1.id]?.updated ?? .distantPast) }
    }
    func record(_ id: String, position: Double, duration: Double, audio: AudioChoice?) {
        guard position.isFinite, position >= 0 else { return }
        var mark = marks[id] ?? WatchMark()
        mark.position = position
        if duration.isFinite, duration > 0 { mark.duration = duration }
        mark.updated = Date()
        if let audio { mark.audio = audio }
        marks[id] = mark
        saveMarks()
    }

    func resolve(_ file: LibraryFile) async throws -> (URL, MediaSource, URL?) {
        guard let source = sources.first(where: { $0.id == file.sourceID }) else { throw CatalogError.removed }
        if source.kind == .files {
            #if os(iOS)
            let root = try SourceReader.fileRoot(source)
            let scope = root.startAccessingSecurityScopedResource()
            let url = file.locator == "." ? root : root.appendingPathComponent(file.locator)
            guard FileManager.default.fileExists(atPath: url.path) else {
                if scope { root.stopAccessingSecurityScopedResource() }
                throw CatalogError.access
            }
            return (url, source, scope ? root : nil)
            #else
            throw CatalogError.access
            #endif
        }
        if source.kind == .playlist {
            let updated = try await SourceReader.read(source)
            guard sources.contains(source) else { throw CatalogError.removed }
            guard let current = updated.first(where: { $0.id == file.id }), let url = current.resource else {
                sync(again: true)
                throw CatalogError.removed
            }
            return (url, source, nil)
        }
        guard let active = rows(source).first(where: { $0.id == file.id }), let url = CatalogURL.network(active.resource) else {
            throw CatalogError.removed
        }
        return (url, source, nil)
    }
}

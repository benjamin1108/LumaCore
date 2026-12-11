import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

private final class RedirectPolicy: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        guard let old = task.originalRequest, let start = old.url, let next = CatalogURL.network(request.url),
              !(start.scheme == "https" && next.scheme != "https") else { completionHandler(nil); return }
        let hasAPIKey = URLComponents(url: start, resolvingAgainstBaseURL: true)?.queryItems?.contains { $0.name == "api_key" } == true
        if old.value(forHTTPHeaderField: "Authorization") != nil || old.httpMethod == "PROPFIND" || hasAPIKey {
            guard CatalogURL.sameOrigin(start, next) else { completionHandler(nil); return }
            var redirected = old
            redirected.url = next
            completionHandler(redirected)
        } else { completionHandler(request) }
    }
}

enum SourceReader {
    static let http: URLSession = {
        let settings = URLSessionConfiguration.ephemeral
        settings.timeoutIntervalForRequest = 25
        settings.timeoutIntervalForResource = 75
        settings.httpShouldSetCookies = false
        settings.urlCredentialStorage = nil
        return URLSession(configuration: settings, delegate: RedirectPolicy(), delegateQueue: nil)
    }()

    static func read(_ source: MediaSource) async throws -> [LibraryFile] {
        if source.kind == .files {
            #if os(iOS)
            return try await Task.detached(priority: .utility) { try localFiles(source) }.value
            #else
            throw CatalogError.access
            #endif
        }
        guard let url = CatalogURL.network(source.address) else { throw CatalogError.address }
        switch source.kind {
        case .stream:
            let name = url.lastPathComponent.nilIfBlank ?? source.name
            return [LibraryFile(sourceID: source.id, locator: "stream", path: [], name: name, title: source.name, stream: true, resource: url)]
        case .playlist:
            let (data, response) = try await http.data(from: url)
            try check(response)
            return try PlaylistCatalog.parse(data, source: source, address: response.url ?? url)
        case .webDAV:
            guard url.query == nil, url.fragment == nil, source.username.isEmpty && source.password.isEmpty || url.scheme == "https" else {
                throw CatalogError.address
            }
            let root = url.hasDirectoryPath ? url : url.appendingPathComponent("", isDirectory: true)
            var queue = [root], cursor = 0, visited = Set<String>(), entries: [LibraryFile] = []
            while cursor < queue.count {
                try Task.checkCancellation()
                let folder = queue[cursor]
                cursor += 1
                var request = try davRequest(folder, source: source)
                request.httpMethod = "PROPFIND"
                request.setValue("1", forHTTPHeaderField: "Depth")
                request.setValue("application/xml; charset=utf-8", forHTTPHeaderField: "Content-Type")
                request.httpBody = Data(#"<?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:creationdate/><d:getlastmodified/><d:getcontentlength/></d:prop></d:propfind>"#.utf8)
                let (data, response) = try await http.data(for: request)
                try check(response)
                guard data.count <= 16 * 1024 * 1024 else { throw CatalogError.tooLarge }
                for row in try DAVCatalog.children(data, folder: folder, root: root) {
                    let locator = row.path.joined(separator: "/")
                    guard visited.insert(locator).inserted, let name = row.path.last else { continue }
                    entries.append(LibraryFile(sourceID: source.id, locator: locator, path: Array(row.path.dropLast()), name: name,
                                               directory: row.directory, added: row.date, size: row.size, resource: row.url))
                    if row.directory { queue.append(row.url) }
                }
                if entries.count > 100_000 || queue.count > 10_000 { throw CatalogError.tooLarge }
            }
            return entries
        case .files: throw CatalogError.access
        }
    }

    static func check(_ response: URLResponse) throws {
        guard let http = response as? HTTPURLResponse else { throw CatalogError.invalidList }
        guard (200..<300).contains(http.statusCode) else { throw CatalogError.response(http.statusCode) }
    }

    private static func davRequest(_ url: URL, source: MediaSource) throws -> URLRequest {
        guard let base = CatalogURL.network(source.address), CatalogURL.sameOrigin(base, url) else { throw CatalogError.address }
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        if !source.username.isEmpty || !source.password.isEmpty {
            guard url.scheme?.lowercased() == "https" else { throw CatalogError.address }
            let credential = Data("\(source.username):\(source.password)".utf8).base64EncodedString()
            request.setValue("Basic \(credential)", forHTTPHeaderField: "Authorization")
        }
        return request
    }

    static func providerToken(_ source: MediaSource) async throws -> String {
        guard source.canSyncProfile, let root = CatalogURL.network(source.address) else { throw CatalogError.address }
        let request = try davRequest(root.appendingPathComponent("poster-providers.json"), source: source)
        let (data, response) = try await http.data(for: request)
        try check(response)
        guard let end = response.url, CatalogURL.sameOrigin(root, end) else { throw CatalogError.address }
        return try decodeProviderToken(data)
    }

    static func decodeProviderToken(_ data: Data) throws -> String {
        struct Profile: Decodable { let tmdbToken: String }
        guard data.count <= 32_768, let profile = try? JSONDecoder().decode(Profile.self, from: data) else { throw CatalogError.profile }
        return try validatedToken(profile.tmdbToken)
    }

    static func validatedToken(_ input: String) throws -> String {
        let value = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (1...4096).contains(value.utf8.count), value.utf8.allSatisfy({ (33...126).contains($0) }) else { throw CatalogError.profile }
        return value
    }

    #if os(iOS)
    static func fileRoot(_ source: MediaSource) throws -> URL {
        guard let bookmark = source.bookmark else { throw CatalogError.access }
        var stale = false
        return try URL(resolvingBookmarkData: bookmark, options: [], relativeTo: nil, bookmarkDataIsStale: &stale)
    }

    static func localFiles(_ source: MediaSource) throws -> [LibraryFile] {
        let root = try fileRoot(source), access = root.startAccessingSecurityScopedResource()
        defer { if access { root.stopAccessingSecurityScopedResource() } }
        let keys: Set<URLResourceKey> = [.isDirectoryKey, .isSymbolicLinkKey, .creationDateKey, .contentModificationDateKey, .fileSizeKey]
        let rootData = try root.resourceValues(forKeys: keys)
        if rootData.isDirectory != true {
            return [LibraryFile(sourceID: source.id, locator: ".", path: [], name: root.lastPathComponent,
                                added: rootData.creationDate ?? rootData.contentModificationDate, size: rootData.fileSize.map { Int64($0) })]
        }
        var failed = false
        guard let it = FileManager.default.enumerator(at: root, includingPropertiesForKeys: Array(keys),
                  options: [.skipsHiddenFiles, .skipsPackageDescendants], errorHandler: { _, _ in failed = true; return false }) else {
            throw CatalogError.access
        }
        var files: [LibraryFile] = []
        for case let url as URL in it {
            try Task.checkCancellation()
            let data = try url.resourceValues(forKeys: keys)
            if data.isSymbolicLink == true { it.skipDescendants(); continue }
            let parts = Array(url.pathComponents.dropFirst(root.pathComponents.count))
            guard let name = parts.last else { continue }
            files.append(LibraryFile(sourceID: source.id, locator: parts.joined(separator: "/"), path: Array(parts.dropLast()),
                                     name: name, directory: data.isDirectory == true, added: data.creationDate ?? data.contentModificationDate,
                                     size: data.fileSize.map { Int64($0) }))
            if files.count > 100_000 { throw CatalogError.tooLarge }
        }
        if failed { throw CatalogError.incomplete }
        return files
    }
    #endif
}

enum MovieDatabase {
    static func lookup(_ file: LibraryFile, token: String,
                       api: URL = URL(string: "https://api.themoviedb.org/3/")!) async throws -> FilmInfo? {
        let name = MediaName(file), series = name.isSeries
        let type = series ? "tv" : "movie"
        let display = series ? "name" : "title", original = series ? "original_name" : "original_title"
        let date = series ? "first_air_date" : "release_date"
        func fetch(_ path: String, _ query: [URLQueryItem]) async throws -> [String: Any] {
            var address = URLComponents(url: api.appendingPathComponent(path), resolvingAgainstBaseURL: true)!
            address.queryItems = query + [URLQueryItem(name: "language", value: "zh-CN")]
            let apiKey = token.count == 32 && token.allSatisfy(\.isHexDigit)
            if apiKey { address.queryItems?.append(URLQueryItem(name: "api_key", value: token)) }
            var request = URLRequest(url: address.url!)
            if !apiKey { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
            let (data, response) = try await SourceReader.http.data(for: request)
            try SourceReader.check(response)
            guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw CatalogError.invalidList }
            return json
        }
        let row: [String: Any]
        if let id = file.tmdbID, id > 0 {
            row = try await fetch("\(type)/\(id)", [])
        } else {
            let titles = name.searchTitles
            let aliases = Set(titles.map(MediaName.normalized))
            var matching: [Int: [String: Any]] = [:]
            for title in titles {
                var query = [URLQueryItem(name: "query", value: title)]
                if !name.year.isEmpty { query.append(URLQueryItem(name: series ? "first_air_date_year" : "year", value: name.year)) }
                let data = try await fetch("search/" + type, query)
                if name.year.isEmpty && (data["total_pages"] as? Int ?? 0) > 1 { continue }
                for candidate in data["results"] as? [[String: Any]] ?? [] {
                    let names = Set([display, original].compactMap { candidate[$0] as? String }.map(MediaName.normalized))
                    if !aliases.isDisjoint(with: names), let id = candidate["id"] as? Int,
                       name.year.isEmpty || (candidate[date] as? String ?? "").hasPrefix(name.year) {
                        matching[id] = candidate
                    }
                }
                if matching.count > 1 { return nil }
            }
            guard let exact = matching.values.first else { return nil }
            row = exact
        }
        guard let id = row["id"] as? Int, let title = row[display] as? String else { return nil }
        func image(_ key: String, _ width: String) -> URL? {
            guard let path = row[key] as? String, path.hasPrefix("/") else { return nil }
            return URL(string: "https://image.tmdb.org/t/p/" + width + path)
        }
        return FilmInfo(tmdbID: id, series: series, title: title, year: String((row[date] as? String ?? "").prefix(4)),
                        overview: row["overview"] as? String ?? "", language: row["original_language"] as? String ?? "",
                        poster: image("poster_path", "w500"), backdrop: image("backdrop_path", "w1280"))
    }
}

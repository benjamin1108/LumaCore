import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
#if canImport(FoundationXML)
import FoundationXML
#endif

enum CatalogError: LocalizedError {
    case address, response(Int), invalidList, incomplete, tooLarge, access, profile, removed

    var errorDescription: String? {
        switch self {
        case .address: return "请输入有效的媒体或片源地址。带密码的片源需要 HTTPS。"
        case .response(let status): return "片源返回 HTTP \(status)，请检查地址和授权。"
        case .invalidList: return "片源没有返回有效的媒体列表。"
        case .incomplete: return "目录未完整读取，保留上次同步的内容。"
        case .tooLarge: return "目录超过本次同步容量，建议选择较小的子目录。"
        case .access: return "文件授权已失效，请重新选择文件或文件夹。"
        case .profile: return "资料配置需要有效的 TMDB 凭据（tmdbToken）。"
        case .removed: return "此文件已从片源移除，请重新选择播放版本。"
        }
    }
}

enum CatalogURL {
    static func network(_ value: URL?) -> URL? {
        guard let url = value?.absoluteURL, let host = url.host, !host.isEmpty,
              ["https", "http"].contains(url.scheme?.lowercased()), url.user == nil, url.password == nil else { return nil }
        return url
    }

    static func sameOrigin(_ a: URL, _ b: URL) -> Bool {
        func port(_ u: URL) -> Int { u.port ?? (u.scheme?.lowercased() == "https" ? 443 : 80) }
        return a.scheme?.lowercased() == b.scheme?.lowercased() && a.host?.lowercased() == b.host?.lowercased() && port(a) == port(b)
    }
}

enum PlaylistCatalog {
    private static let attribute = try! NSRegularExpression(pattern: #"([\w-]+)\s*=\s*"([^"]*)""#)

    static func parse(_ data: Data, source: MediaSource, address: URL) throws -> [LibraryFile] {
        guard data.count <= 16 * 1024 * 1024, let raw = String(data: data, encoding: .utf8) else { throw CatalogError.invalidList }
        let lines = raw.trimmingCharacters(in: CharacterSet(charactersIn: "\u{feff}"))
            .components(separatedBy: .newlines).map { $0.trimmingCharacters(in: .whitespaces) }
        guard let first = lines.first(where: { !$0.isEmpty }) else { throw CatalogError.invalidList }
        let extended = first.split(whereSeparator: \.isWhitespace).first?.uppercased() == "#EXTM3U"
        if !extended {
            let links = lines.filter { !$0.isEmpty && !$0.hasPrefix("#") }
            guard !links.isEmpty, links.allSatisfy({ line in
                guard !line.contains("<"), !line.contains(">"), let url = URL(string: line, relativeTo: address),
                      CatalogURL.network(url) != nil else { return false }
                return CatalogURL.network(URL(string: line)) != nil || MediaName.videoExtensions.contains(url.pathExtension.lowercased())
            }) else { throw CatalogError.invalidList }
        }
        if lines.contains(where: { $0.hasPrefix("#EXT-X-") }) {
            return [LibraryFile(sourceID: source.id, locator: "stream", path: [], name: source.name, title: source.name, stream: true, resource: address)]
        }
        var rows: [LibraryFile] = [], seen = Set<String>()
        var title: String?, fields: [String: String] = [:]
        var awaitingLink = false
        for line in lines where !line.isEmpty {
            if line.hasPrefix("#EXTINF:") {
                guard !awaitingLink else { throw CatalogError.incomplete }
                awaitingLink = true
                fields = [:]
                var quoted = false
                let comma = line.firstIndex { ch in
                    if ch == "\"" { quoted.toggle() }
                    return ch == "," && !quoted
                }
                let header = comma.map { String(line[..<$0]) } ?? line
                title = comma.flatMap { String(line[line.index(after: $0)...]).nilIfBlank }
                let ns = header as NSString
                for match in attribute.matches(in: header, range: NSRange(location: 0, length: ns.length)) {
                    fields[ns.substring(with: match.range(at: 1)).lowercased()] = ns.substring(with: match.range(at: 2))
                }
            } else if !line.hasPrefix("#") {
                defer { title = nil; fields = [:]; awaitingLink = false }
                guard let link = CatalogURL.network(URL(string: line, relativeTo: address)) else { throw CatalogError.incomplete }
                let fileName = link.lastPathComponent.nilIfBlank ?? title ?? source.name
                var parts = URLComponents(url: link, resolvingAgainstBaseURL: true)
                let ephemeral: Set<String> = ["expires", "signature", "x-amz-signature", "x-amz-date", "x-amz-expires", "x-amz-credential", "x-amz-security-token"]
                let stable = parts?.queryItems?.filter { !ephemeral.contains($0.name.lowercased()) }
                parts?.queryItems = stable?.isEmpty == false ? stable : nil
                let key = (parts?.string ?? link.absoluteString) + "|" + (fields["tvg-id"] ?? "")
                if !seen.insert(key).inserted { continue }
                let group = (fields["group-title"] ?? "").split(separator: "/").map(String.init)
                rows.append(LibraryFile(sourceID: source.id, locator: key, path: group, name: fileName,
                                        added: fields["added-at"].flatMap { ISO8601DateFormatter().date(from: $0) },
                                        title: title ?? fields["tvg-name"],
                                        artwork: fields["tvg-logo"].flatMap { CatalogURL.network(URL(string: $0, relativeTo: address)) },
                                        tmdbID: fields["tmdb-id"].flatMap(Int.init), originalLanguage: fields["original-language"],
                                        stream: true, resource: link))
            }
        }
        if awaitingLink { throw CatalogError.incomplete }
        return rows
    }
}

struct DAVRow {
    var url: URL
    var path: [String]
    var directory: Bool
    var date: Date?
    var size: Int64?
}

private final class DAVXML: NSObject, XMLParserDelegate {
    struct Properties {
        var directory = false
        var hasType = false
        var created = "", modified = "", size = ""
    }
    struct Response {
        var href = "", status = ""
        var properties: Properties?
    }
    var rows: [Response] = []
    var valid = false
    private var response: Response?
    private var current: Properties?
    private var propertyStatus = ""
    private var text = ""

    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?,
                qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]) {
        text = ""
        guard namespaceURI == "DAV:" else { return }
        switch elementName {
        case "multistatus": valid = true
        case "response": response = Response()
        case "propstat": current = Properties(); propertyStatus = ""
        case "resourcetype": current?.hasType = true
        case "collection": current?.directory = true
        default: break
        }
    }
    func parser(_ parser: XMLParser, foundCharacters string: String) { text += string }
    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
        guard namespaceURI == "DAV:" else { return }
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        switch elementName {
        case "href" where current == nil: response?.href = value
        case "status":
            if current != nil { propertyStatus = value } else { response?.status = value }
        case "creationdate": current?.created = value
        case "getlastmodified": current?.modified = value
        case "getcontentlength": current?.size = value
        case "propstat":
            if propertyStatus.split(separator: " ").dropFirst().first?.hasPrefix("2") == true, let current {
                var p = response?.properties ?? Properties()
                p.hasType = p.hasType || current.hasType
                p.directory = p.directory || current.directory
                if !current.created.isEmpty { p.created = current.created }
                if !current.modified.isEmpty { p.modified = current.modified }
                if !current.size.isEmpty { p.size = current.size }
                response?.properties = p
            }
            current = nil
        case "response":
            if let response { rows.append(response) }
            response = nil
        default: break
        }
        text = ""
    }
}

enum DAVCatalog {
    static func children(_ data: Data, folder: URL, root: URL) throws -> [DAVRow] {
        let xml = DAVXML(), parser = XMLParser(data: data)
        parser.shouldProcessNamespaces = true
        parser.shouldResolveExternalEntities = false
        parser.delegate = xml
        guard parser.parse(), xml.valid else { throw CatalogError.invalidList }
        let rootParts = root.standardized.pathComponents, folderParts = folder.standardized.pathComponents
        let iso = ISO8601DateFormatter(), fraction = ISO8601DateFormatter(), http = DateFormatter()
        fraction.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        http.locale = Locale(identifier: "en_US_POSIX")
        http.dateFormat = "EEE, dd MMM yyyy HH:mm:ss zzz"
        var foundFolder = false, rows: [DAVRow] = []
        for r in xml.rows {
            guard !r.href.isEmpty, let url = CatalogURL.network(URL(string: r.href, relativeTo: folder)),
                  CatalogURL.sameOrigin(url, root) else { throw CatalogError.incomplete }
            let parts = url.standardized.pathComponents
            guard parts.starts(with: rootParts), let p = r.properties, p.hasType,
                  r.status.isEmpty || r.status.split(separator: " ").dropFirst().first?.hasPrefix("2") == true else {
                throw CatalogError.incomplete
            }
            if parts == folderParts { foundFolder = p.directory; continue }
            guard parts.count == folderParts.count + 1, parts.starts(with: folderParts) else { throw CatalogError.incomplete }
            let date = iso.date(from: p.created) ?? fraction.date(from: p.created) ?? http.date(from: p.modified)
            let address = p.directory && !url.hasDirectoryPath ? url.appendingPathComponent("", isDirectory: true) : url
            rows.append(DAVRow(url: address, path: Array(parts.dropFirst(rootParts.count)), directory: p.directory,
                               date: date, size: Int64(p.size)))
        }
        guard foundFolder else { throw CatalogError.incomplete }
        return rows
    }
}

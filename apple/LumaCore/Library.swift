import Foundation

enum SourceKind: String, Codable, CaseIterable {
    case webDAV, playlist, stream, files

    var label: String {
        switch self {
        case .webDAV: return "WebDAV"
        case .playlist: return "M3U 片单"
        case .stream: return "视频地址"
        case .files: return "文件"
        }
    }
}

struct MediaSource: Codable, Identifiable, Equatable {
    var id = UUID()
    var name: String
    var kind: SourceKind
    var address: URL?
    var username = ""
    var password = ""
    var bookmark: Data?
    var canSyncProfile: Bool { kind == .webDAV && address?.scheme?.lowercased() == "https" }
}

struct LibraryFile: Codable, Identifiable, Hashable {
    let sourceID: UUID
    let locator: String
    var path: [String]
    var name: String
    var directory = false
    var added: Date?
    var size: Int64?
    var title: String?
    var artwork: URL?
    var tmdbID: Int?
    var originalLanguage: String?
    var stream = false
    var resource: URL?

    var id: String { sourceID.uuidString + "/" + locator }
    var inWall: Bool {
        !directory && (stream || MediaName.videoExtensions.contains((name as NSString).pathExtension.lowercased()))
            && !MediaName.isExtra(name: name, path: path)
            && !(title.map { MediaName.isExtra(name: $0, path: []) } ?? false)
    }
}

struct MediaName {
    static let videoExtensions: Set<String> = ["mp4", "m4v", "mov", "mkv", "avi", "webm", "ts", "m2ts", "mts", "mpg", "mpeg", "m3u8"]
    let title: String
    let year: String
    let season: Int?
    let episode: Int?
    var isSeries: Bool { episode != nil }

    private static let episodePattern = try! NSRegularExpression(pattern: #"(?i)(?:^|[ ._\-\[])(?:S(\d{1,2})[ ._-]*E(\d{1,3})|(\d{1,2})x(\d{1,3}))(?=$|[^0-9])|第\s*(\d{1,3})\s*[集话話]"#)
    private static let years = try! NSRegularExpression(pattern: #"(?:^|[ ._\[(（-])((?:19|20)\d{2})(?=$|[ ._\])）-])"#)
    private static let release = try! NSRegularExpression(pattern: #"(?i)(?:^|[ ._\[(（-])(?:2160p|1080[pi]|720p|480p|4k|uhd|blu[ ._-]?ray|bd(?:rip|remux)|remux|web[ ._-]?(?:dl|rip)|x26[45]|h[ .]?26[45]|hevc|dovi|hdr10\+?|dolby[ .]vision)\b"#)
    private static let extra = try! NSRegularExpression(pattern: #"(?i)(?:^|[ ._\-()\[\]])(?:samples?|trailers?|teasers?|promos?|featurettes?|extras?|behind[ ._-]the[ ._-]scenes)(?:[ ._\-()\[\]]*(?:v?\d{1,2}|2160p|1080[pi]|720p|4k|web[ ._-]?dl|bluray|hdr|x26[45]|official|eng|chs|cht))*[ ._\-()\[\]]*$|[预預]告片|[预預]告版|花絮|[宣推][传傳广廣]片|[样樣]片"#)
    private static let promotion = try! NSRegularExpression(pattern: #"(?i)^(?:.{0,18}更多.{0,12}(?:电影|電影|[剧劇]集|[藍蓝]光原[盘盤]|[影片]源).{0,15}(?:[访訪][问問]|登[录錄]|前往).{0,10}[a-z0-9-]+\.[a-z]{2,}.*|本店.{0,10}(?:片[库庫]|影[视視][资資]源).{0,8}代[拷錄录]|[a-z0-9.-]+\.[a-z]+.{0,8}[发發]布.{0,6}最快.{0,6}[资資]源最[全多])$"#)
    private static let bilingualBreak = try! NSRegularExpression(pattern: #"(?<=[\p{Han}）])[\s/|·：:（）()-]+(?=[A-Za-z])|(?<=[A-Za-z0-9])[\s/|·：:（）()-]+(?=\p{Han})"#)
    private static let trim = CharacterSet(charactersIn: " ._-[({【（")

    init(_ file: LibraryFile) {
        let ns = file.name as NSString
        let stem = MediaName.videoExtensions.contains(ns.pathExtension.lowercased()) ? ns.deletingPathExtension : file.name
        func parse(_ value: String) -> (String, String, Int?, Int?) {
            let text = value as NSString
            let all = NSRange(location: 0, length: text.length)
            let ep = Self.episodePattern.firstMatch(in: value, range: all)
            func number(_ i: Int) -> Int? {
                guard let range = ep?.range(at: i), range.location != NSNotFound else { return nil }
                return Int(text.substring(with: range))
            }
            let date = Self.years.matches(in: value, range: all).first { $0.range.location > 0 }
            let stop = [ep?.range.location, date?.range.location, Self.release.firstMatch(in: value, range: all)?.range.location]
                .compactMap { $0 }.min() ?? text.length
            let base = text.substring(to: stop).replacingOccurrences(of: #"[._]+"#, with: " ", options: .regularExpression)
                .trimmingCharacters(in: Self.trim)
            return (base, date.map { text.substring(with: $0.range(at: 1)) } ?? "",
                    number(1) ?? number(3), number(2) ?? number(4) ?? number(5))
        }
        let filename = parse(stem)
        let label = file.title?.nilIfBlank.map { text in
            let value = text as NSString
            return parse(Self.videoExtensions.contains(value.pathExtension.lowercased()) ? value.deletingPathExtension : text)
        }
        season = filename.2 ?? label?.2
        episode = filename.3 ?? label?.3
        year = filename.1.nilIfBlank ?? label?.1 ?? ""
        let folder = file.path.reversed().first {
            $0.range(of: #"(?i)^(season[ ._-]*\d+|S\d+|第.+季)$"#, options: .regularExpression) == nil
        }
        title = label?.0.nilIfBlank ?? filename.0.nilIfBlank ?? (episode == nil ? nil : folder) ?? stem
    }

    static func isExtra(name: String, path: [String]) -> Bool {
        let lower = name.lowercased()
        if lower.hasSuffix(".iso") || path.contains(where: { ["bdmv", "certificate", "video_ts"].contains($0.lowercased()) }) { return true }
        if lower.range(of: #"^\d{4,6}\.(?:m2?ts|ts)$"#, options: .regularExpression) != nil { return true }
        let ns = name as NSString
        let stem = videoExtensions.contains(ns.pathExtension.lowercased()) ? ns.deletingPathExtension : name
        if promotion.firstMatch(in: stem, range: NSRange(stem.startIndex..., in: stem)) != nil { return true }
        return (path + [stem]).contains {
            extra.firstMatch(in: $0, range: NSRange($0.startIndex..., in: $0)) != nil
        }
    }

    var searchTitles: [String] {
        let ns = title as NSString
        let cuts = Self.bilingualBreak.matches(in: title, range: NSRange(location: 0, length: ns.length))
        guard cuts.count == 1, let cut = cuts.first?.range else { return [title] }
        let trim = CharacterSet.whitespaces.union(CharacterSet(charactersIn: "()（）"))
        let parts = [ns.substring(to: cut.location), ns.substring(from: NSMaxRange(cut))].map { $0.trimmingCharacters(in: trim) }
        guard parts.allSatisfy({ Self.normalized($0).count >= 2 }) else { return [title] }
        return [title] + parts
    }

    static func normalized(_ title: String) -> String {
        title.folding(options: [.diacriticInsensitive, .caseInsensitive, .widthInsensitive], locale: Locale(identifier: "en_US_POSIX"))
            .replacingOccurrences(of: "&", with: " and ")
            .components(separatedBy: CharacterSet.alphanumerics.inverted).joined()
    }

    static func numberedClips(in files: [LibraryFile]) -> Set<String> {
        struct Group: Hashable { let source: UUID; let path: [String]; let site: String }
        var groups: [Group: [Int: [String]]] = [:]
        for file in files where file.name.hasPrefix("【") || file.name.hasPrefix("[") || file.name.hasPrefix("［") {
            let folded = file.name.precomposedStringWithCompatibilityMapping.lowercased()
            let ns = folded as NSString
            guard let m = stamp.firstMatch(in: folded, range: NSRange(location: 0, length: ns.length)),
                  let n = Int(ns.substring(with: m.range(at: 2))), !MediaName(file).isSeries,
                  !file.path.contains(where: { $0.range(of: #"(?i)\b(?:season[ ._-]*\d+|S\d{1,2})\b|第.+季|全\s*\d+\s*集"#, options: .regularExpression) != nil }) else { continue }
            let key = Group(source: file.sourceID, path: file.path, site: ns.substring(with: m.range(at: 1)))
            groups[key, default: [:]][n, default: []].append(file.id)
        }
        var hidden = Set<String>()
        for group in groups.values {
            for n in group.keys {
                if let second = group[n + 1], let third = group[n + 2] {
                    hidden.formUnion(group[n] ?? [])
                    hidden.formUnion(second)
                    hidden.formUnion(third)
                }
            }
        }
        return hidden
    }
    private static let stamp = try! NSRegularExpression(pattern: #"^[【\[]((?:[a-z0-9-]+\.)+[a-z]{2,24})[】\]]\s*\(\s*(\d{1,3})\s*\)\.(?:mp4|mkv|mov|m4v|avi|webm)$"#)
}

struct FilmInfo: Codable, Hashable {
    var tmdbID: Int
    var series: Bool
    var title: String
    var year: String
    var overview: String
    var language: String
    var poster: URL?
    var backdrop: URL?
}

struct Film: Identifiable {
    let id: String
    var name: MediaName
    var info: FilmInfo?
    var editions: [LibraryFile]
    var title: String { info?.title.nilIfBlank ?? name.title }
    var year: String { info?.year.nilIfBlank ?? name.year }
    var poster: URL? { info?.poster ?? editions.compactMap(\.artwork).first }
    var newest: Date { editions.compactMap(\.added).max() ?? .distantPast }

    static func queryKey(_ file: LibraryFile, _ name: MediaName) -> String {
        let type = name.isSeries ? "tv" : "movie"
        if let id = file.tmdbID, id > 0 { return "\(type)/id/\(id)" }
        return "\(type)/\(MediaName.normalized(name.title))/\(name.year)"
    }

    static func group(_ files: [LibraryFile], metadata: [String: FilmInfo]) -> [Film] {
        let candidates = files.filter(\.inWall)
        let clips = MediaName.numberedClips(in: candidates)
        let rows = candidates.filter { !clips.contains($0.id) }.map { file in (file, MediaName(file)) }
        func fallback(_ name: MediaName) -> String { "\(name.isSeries ? "tv" : "movie")/\(MediaName.normalized(name.title))/\(name.year)" }
        var identities: [String: Set<Int>] = [:]
        for (file, name) in rows where !name.year.isEmpty {
            if let id = metadata[queryKey(file, name)]?.tmdbID ?? file.tmdbID {
                identities[fallback(name), default: []].insert(id)
            }
        }
        var result: [String: Film] = [:]
        for (file, name) in rows {
            let query = queryKey(file, name)
            let info = metadata[query]
            let known = identities[fallback(name)]
            let matched = info?.tmdbID ?? file.tmdbID ?? (known?.count == 1 ? known?.first : nil)
            let id = matched.map { "\(name.isSeries ? "tv" : "movie")/id/\($0)" } ?? query
            if result[id] == nil { result[id] = Film(id: id, name: name, info: info, editions: []) }
            if let info, result[id]?.info == nil { result[id]?.info = info }
            result[id]?.editions.append(file)
        }
        return result.values.map { film in
            var sorted = film
            sorted.editions.sort { lhs, rhs in
                let a = MediaName(lhs), b = MediaName(rhs)
                if a.season != b.season { return (a.season ?? 0) < (b.season ?? 0) }
                if a.episode != b.episode { return (a.episode ?? 0) < (b.episode ?? 0) }
                return lhs.name == rhs.name ? lhs.id < rhs.id : lhs.name.localizedStandardCompare(rhs.name) == .orderedAscending
            }
            return sorted
        }.sorted { $0.newest == $1.newest ? $0.id < $1.id : $0.newest > $1.newest }
    }
}

struct WatchMark: Codable {
    var position: Double = 0
    var duration: Double = 0
    var updated: Date?
    var audio: AudioChoice?
    var finished: Bool { duration > 0 && position / duration >= 0.95 }
}

struct AudioChoice: Codable, Equatable {
    let language: String
    let label: String
    let propertyList: Data?
}

struct CachedLibrary: Codable {
    var files: [UUID: [LibraryFile]] = [:]
    var metadata: [String: FilmInfo] = [:]
    var missing: [String: Date] = [:]

    mutating func replaceComplete(source: UUID, rows: [LibraryFile], now: Date = Date()) {
        let previous = Dictionary((files[source] ?? []).map { ($0.id, $0.added) }, uniquingKeysWith: { a, _ in a })
        files[source] = rows.map { row in
            var copy = row
            copy.added = row.added ?? (previous[row.id] ?? nil) ?? now
            return copy
        }
    }
}

extension String {
    var nilIfBlank: String? { trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : self }
}

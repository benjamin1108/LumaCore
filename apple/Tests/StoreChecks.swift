import Foundation

// The command-line check links a temporary credential store. Apple app targets link Vault.swift.
@MainActor
enum Vault {
    private static var items: [String: Data] = [:]
    static func read(_ account: String) throws -> Data? { items[account] }
    static func write(_ data: Data, _ account: String) throws { items[account] = data }
}

#if !canImport(Combine)
protocol ObservableObject: AnyObject {}
@propertyWrapper struct Published<Value> { var wrappedValue: Value }
#endif

@MainActor
func checkLibraryEntries(base: URL, dav: MediaSource) async throws {
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
    defer { try? FileManager.default.removeItem(at: directory) }
    func waitForSync(_ store: LibraryStore) async throws {
        let deadline = Date().addingTimeInterval(30)
        while store.syncing && Date() < deadline { try await Task.sleep(nanoseconds: 10_000_000) }
        try check(!store.syncing && store.notice == nil, "library synchronization completed")
    }

    let store = LibraryStore(storageDirectory: directory)
    store.startIfNeeded()
    try store.add(dav)
    try await waitForSync(store)
    let source = MediaSource(name: "Changes", kind: .playlist, address: base.appendingPathComponent("changing.m3u"))
    try store.add(source)
    try await waitForSync(store)
    let editions = store.films.first?.editions ?? []
    try check(store.films.count == 1 && editions.count == 4, "home wall and detail versions after adding sources")
    guard let removed = editions.first(where: { $0.sourceID == source.id && $0.name.contains("720p") }),
          let retained = editions.first(where: { $0.sourceID == dav.id }) else { throw CheckFailure(message: "missing edition") }
    let track = AudioChoice(language: "it", label: "Italian", propertyList: Data([1, 2, 3]))
    store.record(retained.id, position: 19, duration: 60, audio: track)
    store.sync(again: true)
    try await waitForSync(store)
    try check(store.status[source.id]?.contains("503") == true && store.films[0].editions.count == 4,
              "a failed manual refresh preserves the complete catalog")

    let relaunched = LibraryStore(storageDirectory: directory)
    try check(relaunched.marks[retained.id]?.audio == track && relaunched.marks[retained.id]?.position == 19,
              "saved audio and resume position reload from disk")
    relaunched.startIfNeeded()
    try await waitForSync(relaunched)
    try check(relaunched.rows(source).count == 1 && relaunched.films[0].editions.count == 3, "launch removes only the missing version")
    do { _ = try await relaunched.resolve(removed); throw CheckFailure(message: "deleted playlist version was playable") }
    catch CatalogError.removed {}
    try await waitForSync(relaunched)
    let (url, _, _) = try await relaunched.resolve(retained)
    try check(url.lastPathComponent == retained.name && relaunched.history.first?.id == retained.id, "retained version resolves from history")
    try relaunched.remove(dav)
    try check(relaunched.films.first?.editions.count == 1 && relaunched.history.isEmpty, "removing a source keeps the other edition")
}

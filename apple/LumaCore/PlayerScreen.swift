import AVFoundation
import AVKit
import SwiftUI

private final class MediaCredential: NSObject, AVAssetResourceLoaderDelegate {
    let source: MediaSource
    init(_ source: MediaSource) { self.source = source }
    func resourceLoader(_ resourceLoader: AVAssetResourceLoader, shouldWaitForResponseTo challenge: URLAuthenticationChallenge) -> Bool {
        let space = challenge.protectionSpace
        guard let address = source.address, address.scheme == "https", space.protocol == "https",
              space.host.lowercased() == address.host?.lowercased(), space.port == (address.port ?? 443),
              challenge.previousFailureCount == 0,
              [NSURLAuthenticationMethodHTTPBasic, NSURLAuthenticationMethodHTTPDigest].contains(space.authenticationMethod) else { return false }
        challenge.sender?.use(URLCredential(user: source.username, password: source.password, persistence: .forSession), for: challenge)
        return true
    }
}

@MainActor
private final class PlaybackSession: ObservableObject {
    let player = AVPlayer()
    @Published var error: String?
    @Published var ready = false
    private var library: LibraryStore?
    private var request: PlaybackRequest?
    private var scope: URL?
    private var credential: MediaCredential?
    private var status: NSKeyValueObservation?
    private var ended: NSObjectProtocol?
    private var failed: NSObjectProtocol?
    private var tracks: NSObjectProtocol?
    private var tick: Any?
    private var audioGroup: AVMediaSelectionGroup?
    private var previousAudio: AVMediaSelectionOption?
    private var selectedAudio: AudioChoice?
    private var preparing = false
    private var generation = UUID()

    func open(_ request: PlaybackRequest, library: LibraryStore) async {
        stop()
        let opening = generation
        self.request = request
        self.library = library
        error = nil
        do {
            let (url, source, access) = try await library.resolve(request.file)
            guard generation == opening, !Task.isCancelled else {
                #if os(iOS)
                access?.stopAccessingSecurityScopedResource()
                #endif
                return
            }
            scope = access
            try AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
            try AVAudioSession.sharedInstance().setActive(true)
            let asset = AVURLAsset(url: url)
            if source.kind == .webDAV && (!source.username.isEmpty || !source.password.isEmpty) {
                let auth = MediaCredential(source)
                credential = auth
                asset.resourceLoader.setDelegate(auth, queue: .main)
            }
            let item = AVPlayerItem(asset: asset)
            player.replaceCurrentItem(with: item)
            status = item.observe(\.status, options: [.initial, .new]) { [weak self] item, _ in
                Task { @MainActor in
                    guard let self, self.generation == opening else { return }
                    if item.status == .failed { self.error = item.error?.localizedDescription ?? "系统播放器无法读取这个版本。" }
                    if item.status == .readyToPlay && !self.preparing && !self.ready {
                        self.preparing = true
                        let mark = library.marks[request.file.id]
                        let group = try? await asset.loadMediaSelectionGroup(for: .audible)
                        guard self.generation == opening else { return }
                        if let group {
                            self.audioGroup = group
                            let saved = mark?.audio.flatMap { self.restore($0, in: group) }
                            let preferred = Self.baseLanguage(request.language)
                            let original = group.options.first {
                                !preferred.isEmpty && self.language($0) == preferred && !$0.hasMediaCharacteristic(.describesVideoForAccessibility)
                                    && $0.displayName.range(of: "commentary|评论|評論", options: [.regularExpression, .caseInsensitive]) == nil
                            }
                            if let chosen = saved ?? original { item.select(chosen, in: group) }
                            self.previousAudio = item.currentMediaSelection.selectedMediaOption(in: group)
                        }
                        if let mark, !mark.finished, mark.position > 2 {
                            await self.player.seek(to: CMTime(seconds: mark.position, preferredTimescale: 600))
                        }
                        guard self.generation == opening else { return }
                        self.preparing = false
                        self.ready = true
                        self.player.play()
                    }
                }
            }
            tick = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 10, preferredTimescale: 1), queue: .main) { [weak self] _ in
                Task { @MainActor in self?.save() }
            }
            ended = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main) { [weak self] _ in
                Task { @MainActor in self?.save(finished: true) }
            }
            failed = NotificationCenter.default.addObserver(forName: .AVPlayerItemFailedToPlayToEndTime, object: item, queue: .main) { [weak self] note in
                let message = (note.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error)?.localizedDescription
                Task { @MainActor in self?.error = message ?? "读取媒体中断，请重试。" }
            }
            tracks = NotificationCenter.default.addObserver(forName: AVPlayerItem.mediaSelectionDidChangeNotification,
                                                            object: item, queue: .main) { [weak self] _ in
                Task { @MainActor in self?.save() }
            }
        } catch { if generation == opening { self.error = error.localizedDescription } }
    }
    private static func baseLanguage(_ tag: String) -> String {
        let base = tag.lowercased().replacingOccurrences(of: "_", with: "-").split(separator: "-").first.map(String.init) ?? ""
        let aliases = ["eng": "en", "cmn": "zh", "zho": "zh", "chi": "zh", "ita": "it", "jpn": "ja", "kor": "ko",
                       "deu": "de", "ger": "de", "fre": "fr", "fra": "fr", "spa": "es", "cn": "yue"]
        return aliases[base] ?? base
    }
    private func language(_ option: AVMediaSelectionOption) -> String {
        Self.baseLanguage(option.extendedLanguageTag ?? option.locale?.identifier ?? "")
    }
    private func restore(_ choice: AudioChoice, in group: AVMediaSelectionGroup) -> AVMediaSelectionOption? {
        if let data = choice.propertyList,
           let plist = try? PropertyListSerialization.propertyList(from: data, options: [], format: nil),
           let exact = group.mediaSelectionOption(withPropertyList: plist) { return exact }
        let matches = group.options.filter { language($0) == choice.language }
        return matches.first { $0.displayName == choice.label } ?? (matches.count == 1 ? matches.first : nil)
    }
    func save(finished: Bool = false) {
        guard ready, let item = player.currentItem, let file = request?.file else { return }
        if let group = audioGroup, let option = item.currentMediaSelection.selectedMediaOption(in: group), option != previousAudio {
            previousAudio = option
            let plist = try? PropertyListSerialization.data(fromPropertyList: option.propertyList(), format: .binary, options: 0)
            selectedAudio = AudioChoice(language: language(option), label: option.displayName, propertyList: plist)
        }
        let time = player.currentTime().seconds, duration = item.duration.seconds
        guard finished || time > 0 || selectedAudio != nil else { return }
        library?.record(file.id, position: finished && duration.isFinite ? duration : time, duration: duration, audio: selectedAudio)
    }
    func stop() {
        generation = UUID()
        save()
        player.pause()
        if let tick { player.removeTimeObserver(tick) }
        if let ended { NotificationCenter.default.removeObserver(ended) }
        if let failed { NotificationCenter.default.removeObserver(failed) }
        if let tracks { NotificationCenter.default.removeObserver(tracks) }
        tick = nil; ended = nil; failed = nil; tracks = nil; status = nil
        player.replaceCurrentItem(with: nil)
        #if os(iOS)
        scope?.stopAccessingSecurityScopedResource()
        #endif
        scope = nil; credential = nil; audioGroup = nil; previousAudio = nil; selectedAudio = nil
        ready = false; preparing = false
    }
}

private struct SystemPlayer: UIViewControllerRepresentable {
    let player: AVPlayer
    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let view = AVPlayerViewController()
        view.player = player
        #if os(tvOS)
        view.appliesPreferredDisplayCriteriaAutomatically = true
        #endif
        return view
    }
    func updateUIViewController(_ view: AVPlayerViewController, context: Context) {}
}

@MainActor
struct PlayerScreen: View {
    let request: PlaybackRequest
    @EnvironmentObject private var library: LibraryStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @StateObject private var session = PlaybackSession()
    @State private var attempt = 0
    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            SystemPlayer(player: session.player).ignoresSafeArea()
            if let error = session.error {
                VStack(spacing: 16) {
                    Text("此版本暂时无法播放").font(.title2.bold())
                    Text(error).multilineTextAlignment(.center)
                    HStack {
                        Button("重试") { attempt += 1 }
                        Button("返回") { dismiss() }
                    }
                }.padding(30).background(.regularMaterial).clipShape(RoundedRectangle(cornerRadius: 14))
            } else if !session.ready { ProgressView("正在打开视频") }
        }
        #if os(iOS)
        .overlay(alignment: .topTrailing) {
            Button { dismiss() } label: { Image(systemName: "xmark.circle.fill").font(.title).padding() }
                .accessibilityLabel("关闭播放器")
        }
        #else
        .onExitCommand { dismiss() }
        #endif
        .accessibilityIdentifier("playerScreen")
        .task(id: attempt) { await session.open(request, library: library) }
        .onChange(of: phase) { if $0 != .active { session.save() } }
        .onDisappear { session.stop() }
    }
}

import SwiftUI
#if os(iOS)
import UniformTypeIdentifiers
#endif

struct SourceDraft: Identifiable {
    let id = UUID()
    var kind: SourceKind
    var name = ""
    var address = ""
}

struct SourceScreen: View {
    @EnvironmentObject private var library: LibraryStore
    @Binding var draft: SourceDraft?
    @State private var deleting: MediaSource?
    @State private var editToken = false
    #if os(iOS)
    @State private var picking = false
    #endif

    var body: some View {
        List {
            Section("我的片源") {
                ForEach(library.sources) { source in
                    HStack {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(source.name)
                            Text([source.kind.label, library.status[source.id] ?? ""].filter { !$0.isEmpty }.joined(separator: " · "))
                                .font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                        Button("移除") { deleting = source }
                    }
                }
                Button(library.syncing ? "同步中 · 完成后再检查一次" : "立即同步") { library.sync(again: true) }
                    .disabled(library.sources.isEmpty)
            }
            Section("添加片源") {
                ForEach([SourceKind.webDAV, .playlist, .stream], id: \.self) { kind in
                    Button { draft = SourceDraft(kind: kind) } label: { Label(kind.label, systemImage: "plus") }
                }
                #if os(iOS)
                Button { picking = true } label: { Label("选择文件或文件夹", systemImage: "folder.badge.plus") }
                #endif
            }
            Section("影片资料") {
                Button(library.hasTMDB ? "更新 TMDB 读取令牌" : "添加 TMDB 读取令牌") { editToken = true }
                ForEach(library.sources.filter(\.canSyncProfile)) { source in
                    Button {
                        do { try library.selectProfile(library.profileSourceID == source.id ? nil : source.id) }
                        catch { library.notice = error.localizedDescription }
                    } label: {
                        Label(library.profileSourceID == source.id ? "停止从\(source.name)同步资料配置" : "从\(source.name)同步资料配置",
                              systemImage: library.profileSourceID == source.id ? "checkmark.circle.fill" : "arrow.triangle.2.circlepath")
                    }
                }
                if !library.profileStatus.isEmpty { Text(library.profileStatus).font(.caption) }
                VStack(alignment: .leading, spacing: 6) {
                    Image("TMDBMark").resizable().scaledToFit().frame(width: 136, height: 18)
                        .accessibilityLabel("The Movie Database")
                    Text("This product uses the TMDB API but is not endorsed or certified by TMDB.")
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
        }
        .navigationTitle("片源与设置")
        .alert("移除片源？", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } })) {
            Button("取消", role: .cancel) { deleting = nil }
            Button("移除", role: .destructive) {
                if let source = deleting { do { try library.remove(source) } catch { library.notice = error.localizedDescription } }
                deleting = nil
            }
        } message: { Text("从这台设备的片库移除「\(deleting?.name ?? "")」和对应观看记录。") }
        .sheet(isPresented: $editToken) { TokenEditor() }
        #if os(iOS)
        .fileImporter(isPresented: $picking, allowedContentTypes: [.folder, .movie, .audiovisualContent, .data], allowsMultipleSelection: true) { result in
            do {
                for url in try result.get() {
                    let access = url.startAccessingSecurityScopedResource()
                    defer { if access { url.stopAccessingSecurityScopedResource() } }
                    let bookmark = try url.bookmarkData(options: .minimalBookmark, includingResourceValuesForKeys: nil, relativeTo: nil)
                    try library.add(MediaSource(name: url.lastPathComponent, kind: .files, bookmark: bookmark))
                }
            } catch let error as NSError where error.domain == NSCocoaErrorDomain && error.code == NSUserCancelledError {
            } catch { library.notice = error.localizedDescription }
        }
        #endif
    }
}

struct SourceEditor: View {
    @EnvironmentObject private var library: LibraryStore
    @Environment(\.dismiss) private var dismiss
    @State private var name: String
    @State private var address: String
    @State private var username = ""
    @State private var password = ""
    @State private var error = ""
    private let kind: SourceKind
    init(draft: SourceDraft) {
        kind = draft.kind
        _name = State(initialValue: draft.name)
        _address = State(initialValue: draft.address)
    }
    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    TextField("名称", text: $name).accessibilityIdentifier("sourceName")
                    TextField(kind == .webDAV ? "WebDAV 目录地址" : "媒体地址", text: $address)
                        .accessibilityIdentifier("sourceAddress")
                        #if os(iOS)
                        .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                        #endif
                    if kind == .webDAV {
                        TextField("用户名（可选）", text: $username)
                            #if os(iOS)
                            .textInputAutocapitalization(.never).autocorrectionDisabled()
                            #endif
                        SecureField("密码（可选）", text: $password)
                    }
                    if !error.isEmpty { Text(error).foregroundStyle(.red) }
                    HStack {
                        Button("添加并同步", action: save).accessibilityIdentifier("saveSource")
                        Button("取消") { dismiss() }
                    }
                }.padding(35)
            }.navigationTitle("添加\(kind.label)")
        }
    }
    private func save() {
        let raw = address.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = CatalogURL.network(URL(string: raw)),
              kind != .webDAV || (url.query == nil && url.fragment == nil && ((username.isEmpty && password.isEmpty) || url.scheme == "https")) else {
            error = CatalogError.address.localizedDescription; return
        }
        do {
            let label = name.trimmingCharacters(in: .whitespacesAndNewlines).nilIfBlank ?? url.lastPathComponent.nilIfBlank ?? url.host ?? kind.label
            try library.add(MediaSource(name: label, kind: kind, address: url, username: username, password: password))
            dismiss()
        } catch { self.error = error.localizedDescription }
    }
}

private struct TokenEditor: View {
    @EnvironmentObject private var library: LibraryStore
    @Environment(\.dismiss) private var dismiss
    @State private var input = ""
    @State private var error = ""
    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 18) {
                SecureField("TMDB Read Access Token 或 API Key", text: $input)
                Text(library.profileSourceID == nil ? "凭据保存在这台设备的系统钥匙串中。" : "手动保存后将使用本机凭据并停止共享配置同步。").font(.caption)
                if !error.isEmpty { Text(error).foregroundStyle(.red) }
                HStack {
                    Button("保存") { save(input) }.disabled(input.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    if library.hasTMDB { Button("移除令牌", role: .destructive) { save("") } }
                    Button("取消") { dismiss() }
                }
                Spacer()
            }.padding(35).navigationTitle("TMDB 影片资料")
        }
    }
    private func save(_ value: String) {
        do { try library.saveToken(value); dismiss() } catch { self.error = error.localizedDescription }
    }
}

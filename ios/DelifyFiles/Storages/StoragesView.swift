import SwiftUI

struct StoragesView: View {
    let store: ConnectionStore
    var autoOpenAddFlow: Bool = false
    @State private var sheet: StorageSheet?
    @State private var deleteTarget: Connection?
    @State private var didAutoOpen = false

    var body: some View {
        NavigationStack {
            Group {
                if store.connections.isEmpty {
                    emptyState
                } else {
                    List {
                        Section {
                            ForEach(store.connections) { connection in
                                NavigationLink {
                                    RemoteBrowserView(connection: connection)
                                } label: {
                                    ConnectionRow(connection: connection)
                                }
                                .listRowBackground(AppTheme.surface)
                                .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                                    Button(role: .destructive) {
                                        deleteTarget = connection
                                    } label: {
                                        Label("Xoá", systemImage: "trash")
                                    }
                                    Button {
                                        sheet = .edit(connection)
                                    } label: {
                                        Label("Sửa", systemImage: "pencil")
                                    }
                                    .tint(AppTheme.primaryDim)
                                }
                                .contextMenu {
                                    Button {
                                        sheet = .edit(connection)
                                    } label: {
                                        Label("Sửa kết nối", systemImage: "pencil")
                                    }
                                    Button {
                                        sheet = .test(connection)
                                    } label: {
                                        Label("Kiểm tra kết nối", systemImage: "bolt.horizontal.circle")
                                    }
                                    Button(role: .destructive) {
                                        deleteTarget = connection
                                    } label: {
                                        Label("Xoá kết nối", systemImage: "trash")
                                    }
                                }
                            }
                        } header: {
                            Text(store.connections.count == 1 ? "1 kết nối" : "\(store.connections.count) kết nối")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(AppTheme.muted)
                        } footer: {
                            Text("Thông tin đăng nhập được lưu cục bộ trong Application Support (dạng JSON, không mã hoá). Chỉ dùng cho thiết bị cá nhân.")
                                .font(.caption2)
                                .foregroundStyle(AppTheme.muted)
                        }
                    }
                    .listStyle(.insetGrouped)
                    .scrollContentBackground(.hidden)
                }
            }
            .background(AppTheme.background.ignoresSafeArea())
            .navigationTitle("Máy chủ")
            .task {
                guard autoOpenAddFlow, !didAutoOpen else { return }
                didAutoOpen = true
                try? await Task.sleep(for: .milliseconds(250))
                if sheet == nil { sheet = .add }
            }
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        sheet = .add
                    } label: {
                        Image(systemName: "plus.circle.fill")
                            .font(.title3)
                    }
                    .accessibilityLabel("Thêm kết nối")
                }
            }
            .sheet(item: $sheet) { route in
                switch route {
                case .add:
                    AddStorageFlow(store: store)
                case .edit(let connection):
                    ConnectionEditorView(
                        connection: connection,
                        preset: ProviderPresets.byId(connection.presetId),
                        store: store
                    )
                case .test(let connection):
                    ConnectionTestSheet(connection: connection)
                }
            }
            .confirmationDialog(
                "Xoá \(deleteTarget?.name ?? "kết nối")?",
                isPresented: Binding(
                    get: { deleteTarget != nil },
                    set: { if !$0 { deleteTarget = nil } }
                ),
                titleVisibility: .visible
            ) {
                Button("Xoá", role: .destructive) {
                    if let target = deleteTarget {
                        store.delete(id: target.id)
                        PassphraseCache.shared.forget(target.id)
                    }
                    deleteTarget = nil
                }
                Button("Huỷ", role: .cancel) { deleteTarget = nil }
            } message: {
                Text("Thông tin đăng nhập của kết nối này sẽ bị xoá khỏi thiết bị.")
            }
        }
        .tint(AppTheme.primary)
    }

    private var emptyState: some View {
        VStack(spacing: 18) {
            ZStack {
                Circle().fill(AppTheme.primary.opacity(0.14)).frame(width: 96, height: 96)
                Image(systemName: "externaldrive.connected.to.line.below")
                    .font(.system(size: 38, weight: .light))
                    .foregroundStyle(AppTheme.primary)
            }
            Text("Chưa có kết nối")
                .font(.title3.weight(.semibold))
                .foregroundStyle(.white)
            Text("Thêm S3 hoặc WebDAV để duyệt, tải lên và tải xuống tệp từ xa.")
                .font(.subheadline)
                .foregroundStyle(AppTheme.muted)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 36)
            Button {
                sheet = .add
            } label: {
                Label("Thêm kết nối", systemImage: "plus")
                    .padding(.horizontal, 6)
            }
            .buttonStyle(.borderedProminent)
            .padding(.top, 4)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

private enum StorageSheet: Identifiable {
    case add
    case edit(Connection)
    case test(Connection)

    var id: String {
        switch self {
        case .add: return "add"
        case .edit(let connection): return "edit-\(connection.id)"
        case .test(let connection): return "test-\(connection.id)"
        }
    }
}

struct ConnectionRow: View {
    let connection: Connection

    var body: some View {
        HStack(spacing: 12) {
            ConnectionLogo(connection: connection, size: 52)
            VStack(alignment: .leading, spacing: 4) {
                Text(connection.name)
                    .font(.body.weight(.semibold))
                    .foregroundStyle(.white)
                    .lineLimit(1)
                Text(subtitle)
                    .font(.caption)
                    .foregroundStyle(AppTheme.muted)
                    .lineLimit(1)
                    .truncationMode(.middle)
                if connection.encryptUploads {
                    Label("Mã hoá khi tải lên", systemImage: "lock.fill")
                        .font(.caption2.weight(.medium))
                        .foregroundStyle(AppTheme.warning)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 4)
        .contentShape(Rectangle())
    }

    private var subtitle: String {
        var parts: [String] = [connection.type.shortName]
        if !connection.endpoint.isEmpty { parts.append(connection.endpoint) }
        return parts.joined(separator: " · ")
    }
}

struct AddStorageFlow: View {
    let store: ConnectionStore
    @Environment(\.dismiss) private var dismiss
    @State private var selectedPreset: StoragePreset?

    var body: some View {
        NavigationStack {
            if let preset = selectedPreset {
                ConnectionEditorView(
                    connection: preset.makeConnection(),
                    preset: preset,
                    store: store,
                    isNew: true,
                    onSaved: { dismiss() }
                )
            } else {
                ProviderPickerView { preset in
                    selectedPreset = preset
                }
                .toolbar {
                    ToolbarItem(placement: .topBarLeading) {
                        Button("Đóng") { dismiss() }
                    }
                }
            }
        }
        .tint(AppTheme.primary)
    }
}

struct ProviderPickerView: View {
    var onSelect: (StoragePreset) -> Void
    @State private var query = ""
    @State private var unsupportedPreset: StoragePreset?

    private var matched: [StoragePreset] {
        let normalized = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !normalized.isEmpty else { return ProviderPresets.all }
        return ProviderPresets.all.filter {
            $0.title.lowercased().contains(normalized)
                || $0.id.lowercased().contains(normalized)
                || $0.category.lowercased().contains(normalized)
        }
    }

    private var sections: [(String, [StoragePreset])] {
        ProviderPresets.categories.compactMap { category in
            let items = matched.filter { $0.category == category }
            return items.isEmpty ? nil : (category, items)
        }
    }

    var body: some View {
        ScrollView {
            if sections.isEmpty {
                VStack(spacing: 12) {
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 32, weight: .light))
                        .foregroundStyle(AppTheme.muted)
                    Text("Không tìm thấy nhà cung cấp")
                        .font(.subheadline)
                        .foregroundStyle(AppTheme.muted)
                }
                .padding(.top, 80)
            } else {
                LazyVStack(alignment: .leading, spacing: 14) {
                    ForEach(sections, id: \.0) { category, presets in
                        VStack(alignment: .leading, spacing: 8) {
                            Text(category)
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(AppTheme.muted)
                                .padding(.horizontal, 4)
                            LazyVGrid(
                                columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 4),
                                spacing: 10
                            ) {
                                ForEach(presets) { preset in
                                    PresetTile(preset: preset) {
                                        if preset.isSupported {
                                            onSelect(preset)
                                        } else {
                                            unsupportedPreset = preset
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 32)
            }
        }
        .background(AppTheme.background.ignoresSafeArea())
        .navigationTitle("Thêm bộ lưu trữ")
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Tìm nhà cung cấp")
        .alert(
            "Chưa hỗ trợ trên iOS",
            isPresented: Binding(
                get: { unsupportedPreset != nil },
                set: { if !$0 { unsupportedPreset = nil } }
            )
        ) {
            Button("OK", role: .cancel) { unsupportedPreset = nil }
        } message: {
            Text("Telegram cần TDLib native và chưa được tích hợp trong bản iOS này. Các kết nối S3 và WebDAV hoạt động đầy đủ.")
        }
    }
}

private struct PresetTile: View {
    let preset: StoragePreset
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(spacing: 7) {
                ZStack(alignment: .topTrailing) {
                    PresetLogo(preset: preset, size: 54)
                    if !preset.isSupported {
                        Image(systemName: "lock.fill")
                            .font(.system(size: 8, weight: .bold))
                            .foregroundStyle(AppTheme.background)
                            .padding(4)
                            .background(AppTheme.warning, in: Circle())
                            .offset(x: 2, y: -2)
                    }
                }
                Text(preset.title)
                    .font(.caption2.weight(.medium))
                    .foregroundStyle(.white)
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
                    .frame(height: 24, alignment: .top)
            }
            .frame(maxWidth: .infinity)
        }
        .buttonStyle(.plain)
    }
}

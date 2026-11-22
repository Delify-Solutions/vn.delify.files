import SwiftUI
import UniformTypeIdentifiers

struct RemoteBrowserView: View {
    let connection: Connection

    @State private var model: RemoteBrowserModel
    @State private var sheet: RemoteSheet?
    @State private var previewEntry: RemoteEntry?
    @State private var deleteTarget: RemoteEntry?
    @State private var showNewFolder = false
    @State private var newFolderName = ""
    @State private var showImporter = false
    @State private var downloadedFile: URL?
    @State private var passphrases = PassphraseCache.shared

    init(connection: Connection) {
        self.connection = connection
        _model = State(initialValue: RemoteBrowserModel(connection: connection))
    }

    var body: some View {
        Group {
            if model.isLoading && model.entries.isEmpty {
                loadingState
            } else if model.entries.isEmpty {
                emptyState
            } else {
                entryList
            }
        }
        .background(AppTheme.background.ignoresSafeArea())
        .navigationTitle(connection.name)
        .navigationBarTitleDisplayMode(.inline)
        .safeAreaInset(edge: .top, spacing: 0) { breadcrumbBar }
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Button {
                        newFolderName = ""
                        showNewFolder = true
                    } label: {
                        Label("Thư mục mới", systemImage: "folder.badge.plus")
                    }
                    Button {
                        showImporter = true
                    } label: {
                        Label("Tải tệp lên", systemImage: "arrow.up.doc")
                    }
                    Button {
                        Task { await model.load(prefix: model.prefix) }
                    } label: {
                        Label("Làm mới", systemImage: "arrow.clockwise")
                    }
                } label: {
                    Image(systemName: "ellipsis.circle.fill")
                        .font(.title3)
                }
                .accessibilityLabel("Tuỳ chọn thư mục")
            }
        }
        .overlay { busyOverlay }
        .overlay(alignment: .bottom) { downloadBanner }
        .task {
            if model.entries.isEmpty && !model.isLoading {
                await model.load()
            }
        }
        .refreshable { await model.load(prefix: model.prefix) }
        .fileImporter(
            isPresented: $showImporter,
            allowedContentTypes: [.data],
            allowsMultipleSelection: false
        ) { result in
            switch result {
            case .success(let urls):
                guard let url = urls.first else { return }
                let scoped = url.startAccessingSecurityScopedResource()
                defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                // Copy out of the provider's security scope while access is active;
                // encryption/hash/upload then run on an app-owned temporary file.
                let localCopy = LocalPaths.temporaryFile(named: url.lastPathComponent)
                do {
                    try FileManager.default.copyItem(at: url, to: localCopy)
                    sheet = .upload(UploadRequest(url: localCopy, isTemporary: true))
                } catch {
                    model.errorMessage = "Không sao chép được tệp: \(Formatters.humanError(error))"
                }
            case .failure(let error):
                model.errorMessage = "Không chọn được tệp: \(Formatters.humanError(error))"
            }
        }
        .sheet(item: $sheet) { route in
            switch route {
            case .upload(let request):
                UploadOptionsView(
                    connection: connection,
                    fileURL: request.url,
                    defaultEncrypt: connection.encryptUploads,
                    cachedPassphrase: passphrases.passphrase(for: connection.id)
                ) { encrypt, passphrase in
                    sheet = nil
                    if encrypt, !passphrase.isEmpty {
                        passphrases.remember(passphrase, for: connection.id)
                    }
                    Task {
                        _ = await model.upload(
                            localURL: request.url,
                            encrypt: encrypt,
                            passphrase: passphrase
                        )
                        if request.isTemporary {
                            try? FileManager.default.removeItem(at: request.url)
                        }
                    }
                }
            case .download(let entry):
                if let client = model.client {
                    DownloadPassphraseView(
                        connection: connection,
                        entry: entry,
                        client: client
                    ) { passphrase in
                        passphrases.remember(passphrase, for: connection.id)
                        sheet = nil
                        startDownload(entry, passphrase: passphrase)
                    }
                } else {
                    Text(model.initError ?? "Chưa cấu hình kết nối")
                        .padding()
                }
            }
        }
        .fullScreenCover(item: $previewEntry) { entry in
            if let client = model.client {
                RemotePreviewView(
                    connection: connection,
                    client: client,
                    entry: entry,
                    cachedPassphrase: passphrases.passphrase(for: connection.id)
                )
            }
        }
        .alert("Thư mục mới", isPresented: $showNewFolder) {
            TextField("Tên thư mục", text: $newFolderName)
            Button("Huỷ", role: .cancel) {}
            Button("Tạo") {
                Task { _ = await model.createFolder(named: newFolderName) }
            }
        } message: {
            Text("Tạo trong \(model.currentFolderName).")
        }
        .confirmationDialog(
            "Xoá \(deleteTarget?.displayName ?? "mục")?",
            isPresented: Binding(
                get: { deleteTarget != nil },
                set: { if !$0 { deleteTarget = nil } }
            ),
            titleVisibility: .visible
        ) {
            Button("Xoá", role: .destructive) {
                if let target = deleteTarget {
                    Task { _ = await model.delete(entry: target) }
                }
                deleteTarget = nil
            }
            Button("Huỷ", role: .cancel) { deleteTarget = nil }
        } message: {
            Text("Hành động này không thể hoàn tác.")
        }
        .alert("Lỗi", isPresented: Binding(
            get: { model.errorMessage != nil },
            set: { if !$0 { model.errorMessage = nil } }
        )) {
            Button("OK", role: .cancel) { model.errorMessage = nil }
        } message: {
            Text(model.errorMessage ?? "")
        }
    }

    private var entryList: some View {
        List {
            Section {
                ForEach(model.entries) { entry in
                    Button {
                        open(entry)
                    } label: {
                        RemoteRow(entry: entry)
                    }
                    .buttonStyle(.plain)
                    .listRowBackground(AppTheme.surface)
                    .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                        Button(role: .destructive) {
                            deleteTarget = entry
                        } label: {
                            Label("Xoá", systemImage: "trash")
                        }
                        if !entry.isDir {
                            Button {
                                requestDownload(entry)
                            } label: {
                                Label("Tải xuống", systemImage: "arrow.down.circle")
                            }
                            .tint(AppTheme.secondary)
                        }
                    }
                    .contextMenu {
                        if entry.isDir {
                            Button {
                                open(entry)
                            } label: {
                                Label("Mở", systemImage: "folder")
                            }
                            Button(role: .destructive) {
                                deleteTarget = entry
                            } label: {
                                Label("Xoá thư mục", systemImage: "trash")
                            }
                        } else {
                            Button {
                                openPreview(entry)
                            } label: {
                                Label("Xem trước", systemImage: "eye")
                            }
                            Button {
                                requestDownload(entry)
                            } label: {
                                Label(entry.isEncrypted ? "Giải mã & tải xuống" : "Tải xuống", systemImage: "arrow.down.circle")
                            }
                            Button(role: .destructive) {
                                deleteTarget = entry
                            } label: {
                                Label("Xoá", systemImage: "trash")
                            }
                        }
                    }
                }
            } footer: {
                if model.truncated {
                    Text("Danh sách bị giới hạn ở 10 trang (10.000 mục).")
                        .font(.caption2)
                        .foregroundStyle(AppTheme.warning)
                }
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
    }

    private var loadingState: some View {
        VStack(spacing: 12) {
            ProgressView().tint(AppTheme.primary)
            Text("Đang tải…")
                .font(.subheadline)
                .foregroundStyle(AppTheme.muted)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var emptyState: some View {
        VStack(spacing: 14) {
            Image(systemName: "tray")
                .font(.system(size: 44, weight: .light))
                .foregroundStyle(AppTheme.primary)
            Text("Không có tệp")
                .font(.headline)
                .foregroundStyle(.white)
            Text("Thư mục này đang trống. Tải tệp lên hoặc tạo thư mục mới.")
                .font(.subheadline)
                .foregroundStyle(AppTheme.muted)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 32)
            HStack(spacing: 10) {
                Button {
                    showImporter = true
                } label: {
                    Label("Tải tệp lên", systemImage: "arrow.up.doc")
                }
                .buttonStyle(.borderedProminent)
                Button {
                    newFolderName = ""
                    showNewFolder = true
                } label: {
                    Label("Thư mục", systemImage: "folder.badge.plus")
                }
                .buttonStyle(.bordered)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var breadcrumbBar: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                if !model.prefix.isEmpty {
                    Button {
                        Task { await model.goUp() }
                    } label: {
                        Image(systemName: "chevron.left")
                            .font(.caption.weight(.bold))
                            .foregroundStyle(AppTheme.primary)
                            .padding(.trailing, 2)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Lên thư mục cha")
                }
                ForEach(Array(model.breadcrumbs.enumerated()), id: \.offset) { pair in
                    let (index, crumb) = pair
                    if index > 0 {
                        Text("/")
                            .font(.caption)
                            .foregroundStyle(AppTheme.outline)
                    }
                    Button {
                        Task { await model.load(prefix: crumb.prefix) }
                    } label: {
                        Text(crumb.title)
                            .font(.caption.weight(index == model.breadcrumbs.count - 1 ? .semibold : .regular))
                            .foregroundStyle(index == model.breadcrumbs.count - 1 ? .white : AppTheme.muted)
                            .lineLimit(1)
                    }
                    .buttonStyle(.plain)
                }
                if model.isLoading && !model.entries.isEmpty {
                    ProgressView().controlSize(.mini).tint(AppTheme.primary)
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
        }
        .background(AppTheme.surface)
        .overlay(alignment: .bottom) {
            Rectangle().fill(AppTheme.outlineSoft).frame(height: 0.5)
        }
    }

    @ViewBuilder
    private var busyOverlay: some View {
        if model.isBusy {
            ZStack {
                Color.black.opacity(0.45).ignoresSafeArea()
                VStack(spacing: 12) {
                    ProgressView().tint(AppTheme.primary)
                    Text(model.busyLabel.isEmpty ? "Đang xử lý…" : model.busyLabel)
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(.white)
                        .multilineTextAlignment(.center)
                }
                .padding(.horizontal, 24)
                .padding(.vertical, 20)
                .background(AppTheme.surfaceHigh, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            }
            .transition(.opacity)
        }
    }

    @ViewBuilder
    private var downloadBanner: some View {
        if let downloadedFile {
            HStack(spacing: 12) {
                Image(systemName: "arrow.down.circle.fill")
                    .font(.title3)
                    .foregroundStyle(AppTheme.success)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Đã tải xuống")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(AppTheme.muted)
                    Text(downloadedFile.lastPathComponent)
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(.white)
                        .lineLimit(1)
                        .truncationMode(.middle)
                }
                Spacer(minLength: 0)
                ShareLink(item: downloadedFile) {
                    Image(systemName: "square.and.arrow.up")
                        .foregroundStyle(AppTheme.primary)
                }
                Button {
                    withAnimation { self.downloadedFile = nil }
                } label: {
                    Image(systemName: "xmark")
                        .font(.caption.weight(.bold))
                        .foregroundStyle(AppTheme.muted)
                }
                .buttonStyle(.plain)
            }
            .padding(12)
            .background(AppTheme.surfaceHigh, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .strokeBorder(AppTheme.outlineSoft, lineWidth: 1)
            )
            .padding(.horizontal, 14)
            .padding(.bottom, 10)
            .transition(.move(edge: .bottom).combined(with: .opacity))
        }
    }

    private func open(_ entry: RemoteEntry) {
        if entry.isDir {
            Task { await model.load(prefix: entry.key) }
        } else {
            openPreview(entry)
        }
    }

    private func openPreview(_ entry: RemoteEntry) {
        guard model.client != nil else {
            model.errorMessage = model.initError ?? "Chưa cấu hình kết nối"
            return
        }
        previewEntry = entry
    }

    private func requestDownload(_ entry: RemoteEntry) {
        guard let client = model.client else {
            model.errorMessage = model.initError ?? "Chưa cấu hình kết nối"
            return
        }
        if !entry.isEncrypted {
            startDownload(entry, passphrase: nil)
            return
        }
        if let cached = passphrases.passphrase(for: connection.id) {
            Task {
                let ok = (try? await EncFile.checkPassphrase(
                    remote: client,
                    key: entry.key,
                    passphrase: cached
                )) ?? false
                if ok {
                    startDownload(entry, passphrase: cached)
                } else {
                    passphrases.forget(connection.id)
                    sheet = .download(entry)
                }
            }
        } else {
            sheet = .download(entry)
        }
    }

    private func startDownload(_ entry: RemoteEntry, passphrase: String?) {
        Task {
            if let url = await model.download(entry: entry, passphrase: passphrase) {
                withAnimation { downloadedFile = url }
            }
        }
    }
}

private struct UploadRequest: Identifiable {
    let id = UUID()
    let url: URL
    var isTemporary = false
}

private enum RemoteSheet: Identifiable {
    case upload(UploadRequest)
    case download(RemoteEntry)

    var id: String {
        switch self {
        case .upload(let request): return "upload-\(request.id.uuidString)"
        case .download(let entry): return "download-\(entry.key)"
        }
    }
}

struct RemoteRow: View {
    let entry: RemoteEntry

    var body: some View {
        HStack(spacing: 12) {
            ZStack {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(tint.opacity(0.16))
                Image(systemName: icon)
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(tint)
            }
            .frame(width: 40, height: 40)

            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 5) {
                    Text(entry.displayName)
                        .font(.body.weight(.medium))
                        .foregroundStyle(.white)
                        .lineLimit(1)
                        .truncationMode(.middle)
                    if entry.isEncrypted {
                        Image(systemName: "lock.fill")
                            .font(.caption2)
                            .foregroundStyle(AppTheme.warning)
                    }
                }
                Text(subtitle)
                    .font(.caption)
                    .foregroundStyle(AppTheme.muted)
                    .lineLimit(1)
            }
            Spacer(minLength: 0)
            if entry.isDir {
                Image(systemName: "chevron.right")
                    .font(.caption.weight(.bold))
                    .foregroundStyle(AppTheme.outline)
            }
        }
        .padding(.vertical, 3)
        .contentShape(Rectangle())
    }

    private var subtitle: String {
        if entry.isDir { return "Thư mục" }
        var parts: [String] = []
        if entry.isEncrypted { parts.append("Mã hoá") }
        parts.append(Formatters.bytes(entry.size))
        let date = Formatters.date(epochMillis: entry.lastModified)
        if date != "—" { parts.append(date) }
        return parts.joined(separator: " · ")
    }

    private var icon: String {
        if entry.isDir { return "folder.fill" }
        if entry.isEncrypted { return "lock.doc.fill" }
        return FileKinds.iconName(entry.displayName, isDirectory: false)
    }

    private var tint: Color {
        if entry.isDir { return AppTheme.primary }
        if entry.isEncrypted { return AppTheme.warning }
        if FileKinds.isImage(entry.displayName) { return AppTheme.secondary }
        if FileKinds.isVideo(entry.displayName) || FileKinds.isAudio(entry.displayName) {
            return AppTheme.primaryDim
        }
        return AppTheme.muted
    }
}

struct UploadOptionsView: View {
    let connection: Connection
    let fileURL: URL
    let defaultEncrypt: Bool
    let cachedPassphrase: String?
    let onUpload: (Bool, String) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var encrypt: Bool
    @State private var passphrase: String
    @State private var showPassphrase = false

    init(
        connection: Connection,
        fileURL: URL,
        defaultEncrypt: Bool,
        cachedPassphrase: String?,
        onUpload: @escaping (Bool, String) -> Void
    ) {
        self.connection = connection
        self.fileURL = fileURL
        self.defaultEncrypt = defaultEncrypt
        self.cachedPassphrase = cachedPassphrase
        self.onUpload = onUpload
        _encrypt = State(initialValue: defaultEncrypt)
        _passphrase = State(initialValue: cachedPassphrase ?? "")
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(fileURL.lastPathComponent)
                            .font(.body.weight(.semibold))
                            .foregroundStyle(.white)
                            .lineLimit(2)
                        if let size = try? fileURL.resourceValues(forKeys: [.fileSizeKey]).fileSize {
                            Text(Formatters.bytes(Int64(size)))
                                .font(.caption)
                                .foregroundStyle(AppTheme.muted)
                        }
                    }
                    .padding(.vertical, 2)

                    Toggle("Mã hoá tệp (.enc)", isOn: $encrypt)
                    if encrypt {
                        HStack(spacing: 6) {
                            Group {
                                if showPassphrase {
                                    TextField("Mã khoá", text: $passphrase)
                                } else {
                                    SecureField("Mã khoá", text: $passphrase)
                                }
                            }
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            Button {
                                showPassphrase.toggle()
                            } label: {
                                Image(systemName: showPassphrase ? "eye.slash" : "eye")
                                    .foregroundStyle(AppTheme.muted)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                } header: {
                    Text("Tải lên \(connection.name)")
                } footer: {
                    Text(encrypt
                        ? "Tệp được mã hoá bằng EncFile (AES-GCM, PBKDF2 150.000 vòng) và lưu với hậu tố .enc. Tên hiển thị trong ứng dụng sẽ không có .enc."
                        : "Tệp được tải lên nguyên bản, không mã hoá.")
                }
                .listRowBackground(AppTheme.surface)
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .background(AppTheme.background.ignoresSafeArea())
            .navigationTitle("Tuỳ chọn tải lên")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Huỷ") { dismiss() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Tải lên") {
                        onUpload(encrypt, passphrase)
                        dismiss()
                    }
                    .fontWeight(.semibold)
                    .disabled(encrypt && passphrase.isEmpty)
                }
            }
        }
        .tint(AppTheme.primary)
        .presentationDetents([.medium, .large])
    }
}

struct DownloadPassphraseView: View {
    let connection: Connection
    let entry: RemoteEntry
    let client: RemoteClient
    let onUnlocked: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var passphrase = ""
    @State private var isChecking = false
    @State private var error: String?

    var body: some View {
        NavigationStack {
            List {
                Section {
                    VStack(alignment: .leading, spacing: 8) {
                        Label {
                            Text(entry.displayName)
                                .font(.body.weight(.semibold))
                                .foregroundStyle(.white)
                        } icon: {
                            Image(systemName: "lock.doc.fill")
                                .foregroundStyle(AppTheme.warning)
                        }
                        Text("Tệp này được mã hoá bằng EncFile. Nhập mã khoá để giải mã và tải xuống.")
                            .font(.caption)
                            .foregroundStyle(AppTheme.muted)
                    }
                    .padding(.vertical, 4)

                    HStack(spacing: 6) {
                        SecureField("Mã khoá", text: $passphrase)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                    }
                    if let error {
                        Text(error)
                            .font(.caption)
                            .foregroundStyle(AppTheme.error)
                    }
                } header: {
                    Text("Giải mã \(connection.name)")
                }
                .listRowBackground(AppTheme.surface)
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .background(AppTheme.background.ignoresSafeArea())
            .navigationTitle("Mã khoá")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Huỷ") { dismiss() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        unlock()
                    } label: {
                        if isChecking {
                            ProgressView().controlSize(.small)
                        } else {
                            Text("Mở khoá")
                        }
                    }
                    .fontWeight(.semibold)
                    .disabled(passphrase.isEmpty || isChecking)
                }
            }
        }
        .tint(AppTheme.primary)
        .presentationDetents([.medium])
        .interactiveDismissDisabled(isChecking)
    }

    private func unlock() {
        let value = passphrase
        isChecking = true
        error = nil
        Task {
            do {
                let ok = try await EncFile.checkPassphrase(
                    remote: client,
                    key: entry.key,
                    passphrase: value
                )
                if ok {
                    dismiss()
                    onUnlocked(value)
                } else {
                    error = "Sai mã khoá"
                }
            } catch {
                self.error = Formatters.humanError(error)
            }
            isChecking = false
        }
    }
}

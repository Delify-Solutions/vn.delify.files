import SwiftUI

struct ConnectionEditorView: View {
    let connection: Connection
    let preset: StoragePreset?
    let store: ConnectionStore
    let isNew: Bool
    var onSaved: (() -> Void)?

    @Environment(\.dismiss) private var dismiss

    @State private var name: String
    @State private var endpoint: String
    @State private var bucket: String
    @State private var accessKey: String
    @State private var secretKey: String
    @State private var sessionToken: String
    @State private var region: String
    @State private var basePath: String
    @State private var pathStyle: Bool
    @State private var encryptUploads: Bool
    @State private var showSecret = false
    @State private var saveError: String?

    init(
        connection: Connection,
        preset: StoragePreset?,
        store: ConnectionStore,
        isNew: Bool = false,
        onSaved: (() -> Void)? = nil
    ) {
        self.connection = connection
        self.preset = preset
        self.store = store
        self.isNew = isNew
        self.onSaved = onSaved
        _name = State(initialValue: connection.name)
        _endpoint = State(initialValue: connection.endpoint)
        _bucket = State(initialValue: connection.bucket)
        _accessKey = State(initialValue: connection.accessKey)
        _secretKey = State(initialValue: connection.secretKey)
        _sessionToken = State(initialValue: connection.sessionToken)
        _region = State(initialValue: connection.region)
        _basePath = State(initialValue: connection.basePath)
        _pathStyle = State(initialValue: connection.pathStyle)
        _encryptUploads = State(initialValue: connection.encryptUploads)
    }

    private var isS3: Bool { connection.type == .s3 }

    private var draft: Connection {
        Connection(
            id: connection.id,
            name: name.trimmingCharacters(in: .whitespacesAndNewlines),
            type: connection.type,
            endpoint: endpoint.trimmingCharacters(in: .whitespacesAndNewlines),
            bucket: bucket.trimmingCharacters(in: .whitespacesAndNewlines),
            accessKey: accessKey.trimmingCharacters(in: .whitespacesAndNewlines),
            secretKey: secretKey,
            sessionToken: sessionToken.trimmingCharacters(in: .whitespacesAndNewlines),
            region: region.trimmingCharacters(in: .whitespacesAndNewlines),
            basePath: basePath.trimmingCharacters(in: CharacterSet(charactersIn: " /")),
            pathStyle: pathStyle,
            encryptUploads: encryptUploads,
            presetId: connection.presetId
        )
    }

    private func validationError(_ value: Connection) -> String? {
        if value.name.isEmpty || value.endpoint.isEmpty {
            return "Nhập đủ tên, điểm cuối và thông tin đăng nhập"
        }
        guard let url = URL(string: value.endpoint),
              let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https",
              url.host?.isEmpty == false else {
            return "Điểm cuối không hợp lệ (cần http:// hoặc https://)"
        }
        if value.type == .s3 && (value.bucket.isEmpty || value.accessKey.isEmpty || value.secretKey.isEmpty) {
            return "Nhập đủ tên, điểm cuối và thông tin đăng nhập"
        }
        return nil
    }

    var body: some View {
        NavigationStack {
            List {
                headerSection
                detailsSection
                if isS3 {
                    s3Section
                } else {
                    webdavSection
                }
                optionsSection
                testSection
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .background(AppTheme.background.ignoresSafeArea())
            .navigationTitle(isNew ? "Thêm kết nối" : "Sửa kết nối")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Huỷ") { dismiss() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Lưu") { save() }
                        .fontWeight(.semibold)
                }
            }
            .alert("Không lưu được", isPresented: Binding(
                get: { saveError != nil },
                set: { if !$0 { saveError = nil } }
            )) {
                Button("OK", role: .cancel) { saveError = nil }
            } message: {
                Text(saveError ?? "")
            }
        }
        .tint(AppTheme.primary)
    }

    private var headerSection: some View {
        Section {
            HStack(spacing: 14) {
                if let preset {
                    PresetLogo(preset: preset, size: 64)
                } else {
                    ConnectionLogo(connection: draft, size: 64)
                }
                VStack(alignment: .leading, spacing: 4) {
                    Text(preset?.title ?? connection.type.displayName)
                        .font(.headline)
                        .foregroundStyle(.white)
                    Text(connection.type.displayName)
                        .font(.caption)
                        .foregroundStyle(AppTheme.muted)
                    if let hint = preset?.hint, !hint.isEmpty {
                        Text(hint)
                            .font(.caption2)
                            .foregroundStyle(AppTheme.muted)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
            .padding(.vertical, 4)
            .listRowBackground(AppTheme.surface)
        }
    }

    private var detailsSection: some View {
        Section {
            LabeledContent("Tên") {
                TextField("Tên kết nối", text: $name)
                    .multilineTextAlignment(.trailing)
                    .textInputAutocapitalization(.words)
            }
            VStack(alignment: .leading, spacing: 6) {
                Text("Điểm cuối")
                    .font(.caption)
                    .foregroundStyle(AppTheme.muted)
                TextField("https://…", text: $endpoint)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .font(.callout.monospaced())
            }
            .padding(.vertical, 2)
        } header: {
            Text("Kết nối")
        }
        .listRowBackground(AppTheme.surface)
    }

    private var s3Section: some View {
        Section {
            LabeledContent("Bucket") {
                TextField("tên-bucket", text: $bucket)
                    .multilineTextAlignment(.trailing)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
            }
            LabeledContent("Access key") {
                TextField("AKIA…", text: $accessKey)
                    .multilineTextAlignment(.trailing)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .font(.callout.monospaced())
            }
            LabeledContent("Secret key") {
                HStack(spacing: 6) {
                    Group {
                        if showSecret {
                            TextField("Secret", text: $secretKey)
                        } else {
                            SecureField("Secret", text: $secretKey)
                        }
                    }
                    .multilineTextAlignment(.trailing)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    Button {
                        showSecret.toggle()
                    } label: {
                        Image(systemName: showSecret ? "eye.slash" : "eye")
                            .foregroundStyle(AppTheme.muted)
                    }
                    .buttonStyle(.plain)
                }
            }
            LabeledContent("Session token") {
                TextField("Tuỳ chọn", text: $sessionToken)
                    .multilineTextAlignment(.trailing)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
            }
            LabeledContent("Region") {
                TextField("us-east-1", text: $region)
                    .multilineTextAlignment(.trailing)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
            }
            Toggle("Dùng path-style", isOn: $pathStyle)
        } header: {
            Text("S3")
        } footer: {
            Text("Bật path-style cho MinIO/Backblaze nếu endpoint không hỗ trợ virtual-host.")
        }
        .listRowBackground(AppTheme.surface)
    }

    private var webdavSection: some View {
        Section {
            LabeledContent("Tên đăng nhập") {
                TextField("user", text: $accessKey)
                    .multilineTextAlignment(.trailing)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
            }
            LabeledContent("Mật khẩu") {
                HStack(spacing: 6) {
                    Group {
                        if showSecret {
                            TextField("password", text: $secretKey)
                        } else {
                            SecureField("password", text: $secretKey)
                        }
                    }
                    .multilineTextAlignment(.trailing)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    Button {
                        showSecret.toggle()
                    } label: {
                        Image(systemName: showSecret ? "eye.slash" : "eye")
                            .foregroundStyle(AppTheme.muted)
                    }
                    .buttonStyle(.plain)
                }
            }
        } header: {
            Text("WebDAV")
        } footer: {
            Text("Dùng mật khẩu ứng dụng nếu nhà cung cấp yêu cầu (Nextcloud, Koofr…).")
        }
        .listRowBackground(AppTheme.surface)
    }

    private var optionsSection: some View {
        Section {
            LabeledContent("Đường dẫn mặc định") {
                TextField("/thư-mục", text: $basePath)
                    .multilineTextAlignment(.trailing)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
            }
            Toggle("Mã hoá tệp khi tải lên", isOn: $encryptUploads)
        } header: {
            Text("Tuỳ chọn")
        } footer: {
            Text("Khi bật, tệp tải lên được mã hoá bằng EncFile tương thích với bản Android (.enc, AES-GCM, PBKDF2 150.000 vòng).")
        }
        .listRowBackground(AppTheme.surface)
    }

    private var testSection: some View {
        Section {
            ConnectionTestPanel(connection: { draft })
        } header: {
            Text("Kiểm tra")
        }
        .listRowBackground(AppTheme.surface)
    }

    private func save() {
        let value = draft
        if let error = validationError(value) {
            saveError = error
            return
        }
        store.save(value)
        onSaved?()
        dismiss()
    }
}

struct ConnectionTestSheet: View {
    let connection: Connection
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                ConnectionTestPanel(connection: { connection })
                    .padding(16)
            }
            .background(AppTheme.background.ignoresSafeArea())
            .navigationTitle(connection.name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Đóng") { dismiss() }
                }
            }
        }
        .tint(AppTheme.primary)
    }
}

struct ConnectionTestPanel: View {
    let connection: () -> Connection

    @State private var isRunning = false
    @State private var success: Bool?
    @State private var lines: [String] = []
    @State private var failure: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Button(action: run) {
                HStack(spacing: 8) {
                    if isRunning {
                        ProgressView().controlSize(.small).tint(AppTheme.primary)
                    } else {
                        Image(systemName: "bolt.horizontal.circle.fill")
                    }
                    Text(isRunning ? "Đang kiểm tra…" : "Kiểm tra kết nối")
                        .fontWeight(.semibold)
                }
                .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .disabled(isRunning)

            if let success {
                Label(
                    success ? "Kết nối thành công" : "Kiểm tra thất bại",
                    systemImage: success ? "checkmark.seal.fill" : "exclamationmark.triangle.fill"
                )
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(success ? AppTheme.success : AppTheme.error)
            }

            if let failure {
                Text(failure)
                    .font(.caption)
                    .foregroundStyle(AppTheme.error)
            }

            if !lines.isEmpty {
                VStack(alignment: .leading, spacing: 5) {
                    ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
                        HStack(alignment: .top, spacing: 6) {
                            Image(systemName: line.contains("lỗi") ? "xmark.circle.fill" : "checkmark.circle.fill")
                                .font(.caption)
                                .foregroundStyle(line.contains("lỗi") ? AppTheme.error : AppTheme.success)
                            Text(line)
                                .font(.caption.monospaced())
                                .foregroundStyle(AppTheme.muted)
                                .fixedSize(horizontal: false, vertical: true)
                            Spacer(minLength: 0)
                        }
                    }
                }
                .padding(10)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(AppTheme.background, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            }
        }
        .foregroundStyle(.white)
    }

    private func run() {
        let value = connection()
        isRunning = true
        success = nil
        failure = nil
        lines = []
        Task {
            do {
                let client = try RemoteFactory.make(value)
                let result = await client.test()
                success = result.ok
                lines = result.lines
            } catch {
                success = false
                failure = Formatters.humanError(error)
            }
            isRunning = false
        }
    }
}

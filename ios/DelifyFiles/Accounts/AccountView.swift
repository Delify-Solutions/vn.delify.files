import SwiftUI
import Observation

struct AccountView: View {
    @Bindable var account: AccountStore

    @State private var email = ""
    @State private var password = ""
    @State private var registerNew = false
    @State private var setupPassphrase = ""
    @State private var setupConfirmation = ""
    @State private var unlockPassphrase = ""
    @State private var showLogout = false
    @State private var hasAppliedLaunchPrefill = false

    var body: some View {
        NavigationStack {
            List {
                serverSection
                if account.isLoggedIn {
                    signedInSection
                    if account.vault.isUnlocked {
                        syncSection
                        vaultSection
                    } else {
                        vaultSection
                        syncSection
                    }
                } else {
                    credentialsSection
                    providersSection
                }
                if let error = account.errorMessage {
                    Section {
                        Text(error)
                            .font(.footnote)
                            .foregroundStyle(AppTheme.error)
                        Button("Đóng thông báo") { account.clearMessages() }
                            .font(.footnote)
                    }
                }
                if let info = account.infoMessage {
                    Section {
                        Text(info)
                            .font(.footnote)
                            .foregroundStyle(AppTheme.secondary)
                    }
                }
                noteSection
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .background(AppTheme.background.ignoresSafeArea())
            .navigationTitle("Tài khoản")
            .refreshable {
                await account.refreshSession()
            }
            .task {
                applyLaunchPrefillIfNeeded()
                await account.loadProviders(silent: true)
                if account.isLoggedIn {
                    await account.vault.refreshState()
                }
                #if DEBUG
                await account.runQALaunchFlowIfRequested()
                #endif
            }
            .confirmationDialog(
                "Đăng xuất khỏi tài khoản này?",
                isPresented: $showLogout,
                titleVisibility: .visible
            ) {
                Button("Đăng xuất", role: .destructive) {
                    account.logout()
                    setupPassphrase = ""
                    setupConfirmation = ""
                    unlockPassphrase = ""
                }
                Button("Huỷ", role: .cancel) {}
            } message: {
                Text("Token sẽ bị xoá khỏi Keychain và cụm mật khẩu vault bị xoá khỏi bộ nhớ.")
            }
        }
    }

    // MARK: - Server and credentials

    private var serverSection: some View {
        Section {
            TextField("http://127.0.0.1:8787", text: $account.serverURL)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .keyboardType(.URL)
                .disabled(account.isLoggedIn || account.isAuthenticating)
                .foregroundStyle(account.isLoggedIn ? AppTheme.muted : .white)
            if account.isLoggedIn {
                Text("Đang dùng máy chủ này cho tài khoản hiện tại.")
                    .font(.caption)
                    .foregroundStyle(AppTheme.muted)
            }
        } header: {
            Text("Máy chủ đồng bộ")
        } footer: {
            if !account.isLoggedIn {
                Text("Mặc định là http://127.0.0.1:8787 khi chạy máy chủ trên máy Mac này. Muốn đổi máy chủ, hãy đăng xuất trước.")
            }
        }
    }

    private var credentialsSection: some View {
        Section {
            Picker("Chế độ", selection: $registerNew) {
                Text("Đăng nhập").tag(false)
                Text("Tạo tài khoản").tag(true)
            }
            .pickerStyle(.segmented)
            .disabled(account.isAuthenticating)

            TextField("Email", text: $email)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .keyboardType(.emailAddress)
                .textContentType(.username)
            SecureField("Mật khẩu tài khoản", text: $password)
                .textContentType(.password)
                .submitLabel(.go)
                .onSubmit { submitCredentials() }

            Button {
                submitCredentials()
            } label: {
                HStack {
                    if account.isAuthenticating {
                        ProgressView().tint(AppTheme.onPrimary)
                    }
                    Text(registerNew ? "Tạo tài khoản" : "Đăng nhập")
                        .fontWeight(.semibold)
                }
                .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .disabled(account.isAuthenticating)
        } header: {
            Text("Email và mật khẩu")
        } footer: {
            Text("Mật khẩu tài khoản chỉ dùng để đăng nhập. Vault mã hoá có cụm mật khẩu riêng.")
        }
    }

    private var providersSection: some View {
        Section {
            if account.isLoadingProviders && account.providers.isEmpty {
                HStack(spacing: 10) {
                    ProgressView()
                    Text("Đang tải nhà cung cấp đăng nhập…")
                        .foregroundStyle(AppTheme.muted)
                }
            } else if account.providers.isEmpty {
                Text("Máy chủ chưa cấu hình Google, Outlook, Discord hoặc Telegram. Đặt GOOGLE_CLIENT_ID/GOOGLE_CLIENT_SECRET… rồi khởi động lại máy chủ.")
                    .font(.footnote)
                    .foregroundStyle(AppTheme.muted)
            } else {
                ForEach(account.providers) { provider in
                    Button {
                        Task { await account.signIn(provider: provider) }
                    } label: {
                        HStack(spacing: 12) {
                            ProviderBadge(provider: provider)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(providerTitle(provider))
                                    .foregroundStyle(.white)
                                Text("Đăng nhập bằng \(providerTitle(provider))")
                                    .font(.caption)
                                    .foregroundStyle(AppTheme.muted)
                            }
                            Spacer()
                            if account.isAuthenticating {
                                ProgressView()
                            } else {
                                Image(systemName: "arrow.up.right")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(AppTheme.muted)
                            }
                        }
                    }
                    .disabled(account.isAuthenticating)
                }
            }
            Button {
                Task { await account.loadProviders() }
            } label: {
                Label("Tải lại nhà cung cấp", systemImage: "arrow.clockwise")
                    .font(.footnote)
            }
            .disabled(account.isLoadingProviders)
        } header: {
            Text("Đăng nhập bằng nhà cung cấp")
        } footer: {
            Text("Mở trình duyệt hệ thống với PKCE S256 và callback delifyfiles://auth/callback. Nút chỉ xuất hiện khi máy chủ đã cấu hình client ID/secret.")
        }
    }

    // MARK: - Signed-in sections

    private var signedInSection: some View {
        Section {
            HStack(spacing: 14) {
                ZStack {
                    Circle().fill(AppTheme.primary.opacity(0.18))
                    Image(systemName: "person.fill")
                        .foregroundStyle(AppTheme.primary)
                }
                .frame(width: 46, height: 46)
                VStack(alignment: .leading, spacing: 3) {
                    Text(account.user?.displayName?.isEmpty == false
                        ? account.user!.displayName!
                        : account.accountLabel)
                        .font(.headline)
                        .foregroundStyle(.white)
                    if let user = account.user {
                        if let displayName = user.displayName,
                           !displayName.isEmpty,
                           displayName != user.email {
                            Text(user.email)
                                .font(.subheadline)
                                .foregroundStyle(AppTheme.muted)
                        }
                        Text("User ID: \(user.id)")
                            .font(.caption2)
                            .foregroundStyle(AppTheme.muted)
                            .lineLimit(1)
                            .truncationMode(.middle)
                    }
                }
            }
            .padding(.vertical, 4)

            Button(role: .destructive) {
                showLogout = true
            } label: {
                Label("Đăng xuất", systemImage: "rectangle.portrait.and.arrow.right")
            }
        } header: {
            Text("Tài khoản")
        }
    }

    @ViewBuilder
    private var vaultSection: some View {
        Section {
            let vault = account.vault
            if vault.isUnlocked {
                Label {
                    Text("Vault đã mở khoá trong bộ nhớ")
                        .foregroundStyle(.white)
                } icon: {
                    Image(systemName: "lock.open.fill").foregroundStyle(AppTheme.success)
                }
                Button {
                    vault.lock()
                    unlockPassphrase = ""
                    setupPassphrase = ""
                    setupConfirmation = ""
                } label: {
                    Label("Khoá vault", systemImage: "lock.fill")
                }
            } else if vault.isLoadingState {
                HStack(spacing: 10) {
                    ProgressView()
                    Text("Đang kiểm tra vault…").foregroundStyle(AppTheme.muted)
                }
            } else if vault.needsSetup {
                Text("Thiết lập cụm mật khẩu vault cho tài khoản mới")
                    .font(.headline)
                    .foregroundStyle(.white)
                SecureField("Cụm mật khẩu vault (tối thiểu 8 ký tự)", text: $setupPassphrase)
                    .textContentType(.newPassword)
                SecureField("Nhập lại cụm mật khẩu", text: $setupConfirmation)
                    .textContentType(.newPassword)
                Text("CẢNH BÁO: Cụm mật khẩu này không thể khôi phục. Nếu quên, dữ liệu đã mã hoá trên máy chủ sẽ vĩnh viễn không đọc được — Delify không giữ bản sao.")
                    .font(.footnote)
                    .foregroundStyle(AppTheme.error)
                Button {
                    Task {
                        await vault.setup(
                            passphrase: setupPassphrase,
                            confirmation: setupConfirmation
                        )
                        if vault.isUnlocked {
                            setupPassphrase = ""
                            setupConfirmation = ""
                        }
                    }
                } label: {
                    Label("Tạo vault và đồng bộ", systemImage: "lock.shield.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .disabled(vault.isSyncing || vault.isLoadingState)
            } else if vault.state?.vaultSalt != nil || (vault.state?.revision ?? 0) > 0 {
                Text("Mở khoá vault bằng cụm mật khẩu đã tạo trên thiết bị khác")
                    .font(.headline)
                    .foregroundStyle(.white)
                SecureField("Cụm mật khẩu vault", text: $unlockPassphrase)
                    .textContentType(.password)
                    .submitLabel(.go)
                    .onSubmit { unlock() }
                Button {
                    unlock()
                } label: {
                    Label("Mở khoá", systemImage: "lock.open.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .disabled(vault.isLoadingState)
            } else {
                Text("Chưa tải được trạng thái vault từ máy chủ.")
                    .foregroundStyle(AppTheme.muted)
                Button {
                    Task { await vault.refreshState() }
                } label: {
                    Label("Kiểm tra lại", systemImage: "arrow.clockwise")
                }
                .disabled(vault.isLoadingState)
            }
            if let error = vault.lastError {
                Text(error)
                    .font(.footnote)
                    .foregroundStyle(AppTheme.error)
            }
        } header: {
            Label("Vault mã hoá", systemImage: "lock.shield")
        } footer: {
            Text("Cụm mật khẩu chỉ nằm trong bộ nhớ, không lưu vào Keychain hay tệp. Thoát ứng dụng sẽ khoá vault.")
        }
    }

    private var syncSection: some View {
        Section {
            if let state = account.vault.state {
                LabeledContent("Revision", value: "\(state.revision)")
                LabeledContent("Dung lượng", value: "\(Formatters.bytes(state.usedBytes)) / \(Formatters.bytes(state.quotaBytes))")
            } else {
                LabeledContent("Revision", value: "—")
                LabeledContent("Dung lượng", value: "—")
            }
            LabeledContent(
                "Đồng bộ lần cuối",
                value: account.vault.lastSync.map(Formatters.date) ?? "Chưa đồng bộ"
            )

            if account.vault.isSyncing, let progress = account.vault.progress {
                VStack(alignment: .leading, spacing: 6) {
                    if let fraction = progress.fraction {
                        ProgressView(value: fraction)
                            .tint(AppTheme.primary)
                    } else {
                        ProgressView()
                    }
                    Text(progress.message)
                        .font(.caption)
                        .foregroundStyle(AppTheme.muted)
                }
            }

            Button {
                Task { await account.vault.sync() }
            } label: {
                HStack {
                    if account.vault.isSyncing {
                        ProgressView().tint(AppTheme.primary)
                    } else {
                        Image(systemName: "arrow.triangle.2.circlepath")
                    }
                    Text(account.vault.isSyncing ? "Đang đồng bộ…" : "Đồng bộ ngay")
                        .fontWeight(.semibold)
                }
                .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .disabled(!account.vault.canSync)

            if let status = account.vault.statusMessage {
                Text(status)
                    .font(.footnote)
                    .foregroundStyle(AppTheme.secondary)
            }
        } header: {
            Label("Đồng bộ vault", systemImage: "arrow.triangle.2.circlepath")
        } footer: {
            Text(account.vault.isUnlocked
                ? "Tệp được mã hoá EncFile trước khi tải lên. Object chỉ chứa ciphertext; manifest được AES-256-GCM bảo vệ bằng khoá PBKDF2 210.000 vòng."
                : "Mở khoá vault để bật đồng bộ.")
        }
    }

    private var noteSection: some View {
        Section {
            Label {
                Text("Kết nối S3/WebDAV trong tab Máy chủ chỉ lưu cục bộ trên thiết bị này và **không** được đồng bộ lên vault. Chỉ cây thư mục Documents trong tab Tệp được đồng bộ.")
                    .font(.footnote)
                    .foregroundStyle(AppTheme.muted)
            } icon: {
                Image(systemName: "info.circle").foregroundStyle(AppTheme.primary)
            }
            Label {
                Text("Máy chủ chỉ thấy ciphertext: tên tệp, kích thước và nội dung đều được mã hoá phía máy khách.")
                    .font(.footnote)
                    .foregroundStyle(AppTheme.muted)
            } icon: {
                Image(systemName: "eye.slash.fill").foregroundStyle(AppTheme.secondary)
            }
        }
    }

    // MARK: - Actions

    private func submitCredentials() {
        let emailValue = email
        let passwordValue = password
        let register = registerNew
        Task {
            await account.signIn(email: emailValue, password: passwordValue, register: register)
            if account.isLoggedIn {
                password = ""
            }
        }
    }

    private func unlock() {
        let candidate = unlockPassphrase
        Task {
            let ok = await account.vault.unlock(passphrase: candidate)
            if ok { unlockPassphrase = "" }
        }
    }

    private func providerTitle(_ provider: SyncProvider) -> String {
        switch provider.id {
        case "google": return "Google"
        case "microsoft": return "Outlook / Microsoft"
        case "discord": return "Discord"
        case "telegram": return "Telegram"
        default: return provider.displayName.isEmpty ? provider.id : provider.displayName
        }
    }

    private func applyLaunchPrefillIfNeeded() {
        guard !hasAppliedLaunchPrefill else { return }
        hasAppliedLaunchPrefill = true
        #if DEBUG
        let arguments = ProcessInfo.processInfo.arguments
        if let value = Self.launchValue("-delify-account-email", in: arguments) {
            email = value
        }
        if let value = Self.launchValue("-delify-account-password", in: arguments) {
            password = value
        }
        if arguments.contains("-delify-account-register") {
            registerNew = true
        }
        #endif
    }

    private static func launchValue(_ name: String, in arguments: [String]) -> String? {
        guard let index = arguments.firstIndex(of: name), index + 1 < arguments.count else {
            return nil
        }
        return arguments[index + 1]
    }
}

private struct ProviderBadge: View {
    let provider: SyncProvider

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 11, style: .continuous)
                .fill(color.opacity(0.22))
            Image(systemName: symbol)
                .font(.system(size: 18, weight: .semibold))
                .foregroundStyle(color)
        }
        .frame(width: 38, height: 38)
    }

    private var symbol: String {
        switch provider.id {
        case "google": return "g.circle.fill"
        case "microsoft": return "envelope.fill"
        case "discord": return "gamecontroller.fill"
        case "telegram": return "paperplane.fill"
        default: return "person.crop.circle"
        }
    }

    private var color: Color {
        switch provider.id {
        case "google": return Color(hex: 0xEA4335)
        case "microsoft": return Color(hex: 0x0F6CBD)
        case "discord": return Color(hex: 0x5865F2)
        case "telegram": return Color(hex: 0x2AABEE)
        default: return AppTheme.primary
        }
    }
}

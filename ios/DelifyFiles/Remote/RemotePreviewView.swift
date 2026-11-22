import SwiftUI
import AVKit
import AVFoundation

struct RemotePreviewView: View {
    let connection: Connection
    let client: RemoteClient
    let entry: RemoteEntry
    let cachedPassphrase: String?

    @Environment(\.dismiss) private var dismiss
    @State private var passphrase: String
    @State private var gateError: String?
    @State private var isChecking = false
    @State private var isLoading = false
    @State private var localURL: URL?
    @State private var loadError: String?
    @State private var plainSize: Int64 = 0

    init(
        connection: Connection,
        client: RemoteClient,
        entry: RemoteEntry,
        cachedPassphrase: String?
    ) {
        self.connection = connection
        self.client = client
        self.entry = entry
        self.cachedPassphrase = cachedPassphrase
        _passphrase = State(initialValue: cachedPassphrase ?? "")
    }

    private var requiresPassphrase: Bool { entry.isEncrypted && passphrase.isEmpty }

    var body: some View {
        NavigationStack {
            Group {
                if requiresPassphrase {
                    gate
                } else if let localURL {
                    preview(url: localURL)
                } else if let loadError {
                    errorState(loadError)
                } else {
                    loadingState
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(AppTheme.background.ignoresSafeArea())
            .navigationTitle(entry.displayName)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Đóng") { dismiss() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    if let localURL {
                        ShareLink(item: localURL) {
                            Image(systemName: "square.and.arrow.up")
                        }
                    }
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                HStack(spacing: 8) {
                    Text(Formatters.bytes(plainSize))
                    if entry.isEncrypted {
                        Text("·")
                        Label("EncFile", systemImage: "lock.fill")
                            .foregroundStyle(AppTheme.warning)
                    }
                    Spacer(minLength: 0)
                    Text(connection.name)
                        .lineLimit(1)
                }
                .font(.caption)
                .foregroundStyle(AppTheme.muted)
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
                .background(AppTheme.surface)
                .overlay(alignment: .top) {
                    Rectangle().fill(AppTheme.outlineSoft).frame(height: 0.5)
                }
            }
        }
        .tint(AppTheme.primary)
        .task(id: passphrase) {
            guard !requiresPassphrase, localURL == nil, loadError == nil, !isLoading else { return }
            await load()
        }
    }

    // MARK: - Gate

    private var gate: some View {
        ScrollView {
            VStack(spacing: 18) {
                ZStack {
                    Circle().fill(AppTheme.warning.opacity(0.14)).frame(width: 92, height: 92)
                    Image(systemName: "lock.doc.fill")
                        .font(.system(size: 36, weight: .light))
                        .foregroundStyle(AppTheme.warning)
                }
                .padding(.top, 32)
                Text("Tệp được mã hoá")
                    .font(.title3.weight(.semibold))
                    .foregroundStyle(.white)
                Text("Nhập mã khoá EncFile để xem trước “\(entry.displayName)”. Mã khoá chỉ được giữ trong bộ nhớ của phiên chạy này.")
                    .font(.subheadline)
                    .foregroundStyle(AppTheme.muted)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 28)

                HStack(spacing: 8) {
                    SecureField("Mã khoá", text: $passphrase)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .padding(12)
                        .background(AppTheme.surfaceHigh, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    Button {
                        unlock()
                    } label: {
                        if isChecking {
                            ProgressView().controlSize(.small).tint(AppTheme.background)
                        } else {
                            Text("Mở khoá").fontWeight(.semibold)
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(passphrase.isEmpty || isChecking)
                }
                .padding(.horizontal, 24)

                if let gateError {
                    Label(gateError, systemImage: "exclamationmark.triangle.fill")
                        .font(.caption)
                        .foregroundStyle(AppTheme.error)
                }
                Spacer(minLength: 0)
            }
        }
    }

    private func unlock() {
        let value = passphrase
        isChecking = true
        gateError = nil
        Task {
            do {
                let ok = try await EncFile.checkPassphrase(
                    remote: client,
                    key: entry.key,
                    passphrase: value
                )
                if ok {
                    PassphraseCache.shared.remember(value, for: connection.id)
                    passphrase = value
                } else {
                    gateError = "Sai mã khoá"
                }
            } catch {
                gateError = Formatters.humanError(error)
            }
            isChecking = false
        }
    }

    // MARK: - States

    private var loadingState: some View {
        VStack(spacing: 14) {
            ProgressView().tint(AppTheme.primary)
            Text(entry.isEncrypted ? "Đang tải và giải mã…" : "Đang tải…")
                .font(.subheadline)
                .foregroundStyle(AppTheme.muted)
        }
    }

    private func errorState(_ message: String) -> some View {
        VStack(spacing: 14) {
            Image(systemName: "exclamationmark.triangle")
                .font(.system(size: 40, weight: .light))
                .foregroundStyle(AppTheme.error)
            Text("Không mở được tệp")
                .font(.headline)
                .foregroundStyle(.white)
            Text(message)
                .font(.subheadline)
                .foregroundStyle(AppTheme.muted)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 32)
            Button {
                loadError = nil
                if entry.isEncrypted && passphrase.isEmpty {
                    gateError = nil
                } else {
                    Task { await load() }
                }
            } label: {
                Label("Thử lại", systemImage: "arrow.clockwise")
            }
            .buttonStyle(.bordered)
        }
    }

    // MARK: - Preview content

    @ViewBuilder
    private func preview(url: URL) -> some View {
        if FileKinds.isImage(entry.displayName) {
            imagePreview(url: url)
        } else if FileKinds.isVideo(entry.displayName) {
            VideoPreviewView(url: url)
        } else if FileKinds.isAudio(entry.displayName) {
            AudioPreviewView(url: url, title: entry.displayName)
        } else if FileKinds.isText(entry.displayName) {
            TextPreviewView(url: url)
        } else {
            unsupportedPreview(url: url)
        }
    }

    private func imagePreview(url: URL) -> some View {
        ScrollView([.horizontal, .vertical]) {
            if let image = UIImage(contentsOfFile: url.path) {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFit()
                    .frame(maxWidth: .infinity)
                    .padding(12)
            } else {
                ContentUnavailableView(
                    "Không đọc được ảnh",
                    systemImage: "photo.badge.exclamationmark",
                    description: Text("Định dạng ảnh này chưa được giải mã bởi UIKit.")
                )
            }
        }
    }

    private func unsupportedPreview(url: URL) -> some View {
        VStack(spacing: 16) {
            Image(systemName: FileKinds.iconName(entry.displayName, isDirectory: false))
                .font(.system(size: 54, weight: .light))
                .foregroundStyle(AppTheme.primary)
            Text("Chưa hỗ trợ xem trước")
                .font(.headline)
                .foregroundStyle(.white)
            Text("Tệp đã được tải về bộ nhớ tạm. Dùng Chia sẻ để mở bằng ứng dụng khác.")
                .font(.subheadline)
                .foregroundStyle(AppTheme.muted)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 28)
            ShareLink(item: url) {
                Label("Chia sẻ tệp", systemImage: "square.and.arrow.up")
            }
            .buttonStyle(.borderedProminent)
        }
    }

    // MARK: - Load

    private func load() async {
        guard localURL == nil, !isLoading else { return }
        isLoading = true
        loadError = nil
        let destination = LocalPaths.temporaryFile(named: entry.displayName)
        do {
            if entry.isEncrypted {
                let (header, _) = try await EncFile.readHeader(remote: client, key: entry.key)
                plainSize = header.plainSize
                try await EncFile.decryptRemote(
                    remote: client,
                    key: entry.key,
                    passphrase: passphrase,
                    destination: destination
                )
            } else {
                plainSize = entry.size
                try await client.download(key: entry.key, to: destination)
            }
            localURL = destination
        } catch EncFileError.wrongPassphrase {
            gateError = "Sai mã khoá"
            passphrase = ""
            try? FileManager.default.removeItem(at: destination)
        } catch {
            loadError = Formatters.humanError(error)
            try? FileManager.default.removeItem(at: destination)
        }
        isLoading = false
    }
}

struct VideoPreviewView: View {
    let url: URL
    @State private var player: AVPlayer?

    var body: some View {
        VStack {
            VideoPlayer(player: player)
                .aspectRatio(16 / 9, contentMode: .fit)
                .background(Color.black)
        }
        .frame(maxHeight: .infinity, alignment: .center)
        .onAppear {
            let newPlayer = AVPlayer(url: url)
            player = newPlayer
            newPlayer.play()
        }
        .onDisappear {
            player?.pause()
        }
    }
}

struct AudioPreviewView: View {
    let url: URL
    let title: String

    @State private var player = AVPlayer()
    @State private var isPlaying = false
    @State private var current: Double = 0
    @State private var duration: Double = 0

    var body: some View {
        VStack(spacing: 22) {
            ZStack {
                Circle().fill(AppTheme.primary.opacity(0.15)).frame(width: 168, height: 168)
                Image(systemName: "waveform")
                    .font(.system(size: 64, weight: .light))
                    .foregroundStyle(AppTheme.primary)
            }
            Text(title)
                .font(.headline)
                .foregroundStyle(.white)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 28)

            VStack(spacing: 6) {
                Slider(
                    value: Binding(
                        get: { current },
                        set: { value in
                            current = value
                            player.seek(to: CMTime(seconds: value, preferredTimescale: 600))
                        }
                    ),
                    in: 0...max(duration, 1)
                )
                .tint(AppTheme.primary)
                .disabled(duration <= 0)
                HStack {
                    Text(Formatters.duration(current))
                    Spacer()
                    Text(Formatters.duration(duration))
                }
                .font(.caption.monospacedDigit())
                .foregroundStyle(AppTheme.muted)
            }
            .padding(.horizontal, 32)

            Button {
                if isPlaying {
                    player.pause()
                    isPlaying = false
                } else {
                    if duration > 0 && current >= duration - 0.3 {
                        player.seek(to: .zero)
                    }
                    player.play()
                    isPlaying = true
                }
            } label: {
                Image(systemName: isPlaying ? "pause.circle.fill" : "play.circle.fill")
                    .font(.system(size: 58))
                    .foregroundStyle(AppTheme.primary)
            }
            .buttonStyle(.plain)
        }
        .onAppear {
            player.replaceCurrentItem(with: AVPlayerItem(url: url))
            player.play()
            isPlaying = true
        }
        .onDisappear {
            player.pause()
        }
        .onReceive(Timer.publish(every: 0.4, on: .main, in: .common).autoconnect()) { _ in
            current = player.currentTime().seconds
            if let seconds = player.currentItem?.duration.seconds, seconds.isFinite, seconds > 0 {
                duration = seconds
            }
        }
    }
}

struct TextPreviewView: View {
    let url: URL
    @State private var text: String?
    @State private var truncated = false

    var body: some View {
        Group {
            if let text {
                ScrollView {
                    VStack(alignment: .leading, spacing: 10) {
                        if truncated {
                            Text("Chỉ hiển thị 512 KB đầu tiên.")
                                .font(.caption)
                                .foregroundStyle(AppTheme.warning)
                        }
                        Text(text)
                            .font(.system(.caption, design: .monospaced))
                            .foregroundStyle(.white)
                            .textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .padding(16)
                }
            } else {
                ProgressView().tint(AppTheme.primary)
            }
        }
        .task {
            let handle = try? FileHandle(forReadingFrom: url)
            let data = (try? handle?.read(upToCount: 512 * 1024)) ?? Data()
            try? handle?.close()
            if let string = String(data: data, encoding: .utf8) {
                text = string
                truncated = data.count == 512 * 1024
            } else {
                text = "(Không đọc được tệp dưới dạng UTF-8)"
            }
        }
    }
}

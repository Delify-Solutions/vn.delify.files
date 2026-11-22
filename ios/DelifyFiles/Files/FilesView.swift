import SwiftUI
import Observation
import QuickLook
import QuickLookThumbnailing
import ImageIO
import UniformTypeIdentifiers

struct LocalFileItem: Identifiable, Hashable {
    let url: URL
    let name: String
    let isDirectory: Bool
    let size: Int64
    let modified: Date?

    var id: URL { url }
    var isImage: Bool { !isDirectory && FileKinds.isImage(name) }
    var isVideo: Bool { !isDirectory && FileKinds.isVideo(name) }

    var subtitle: String {
        if isDirectory { return "Thư mục" }
        let date = modified.map { Formatters.date($0) } ?? "—"
        return "\(Formatters.bytes(size)) · \(date)"
    }

    init(url: URL) {
        self.url = url
        let values = try? url.resourceValues(forKeys: [
            .isDirectoryKey, .fileSizeKey, .contentModificationDateKey, .nameKey,
        ])
        self.name = values?.name ?? url.lastPathComponent
        self.isDirectory = values?.isDirectory ?? false
        self.size = Int64(values?.fileSize ?? 0)
        self.modified = values?.contentModificationDate
    }
}

struct VolumeInfo {
    let free: Int64
    let total: Int64

    var usedFraction: Double {
        guard total > 0 else { return 0 }
        return min(1, max(0, Double(total - free) / Double(total)))
    }

    static func load() -> VolumeInfo? {
        let url = LocalPaths.documents
        let values = try? url.resourceValues(forKeys: [
            .volumeAvailableCapacityForImportantUsageKey,
            .volumeAvailableCapacityKey,
            .volumeTotalCapacityKey,
        ])
        let total = Int64(values?.volumeTotalCapacity ?? 0)
        guard total > 0 else { return nil }
        let free = values?.volumeAvailableCapacityForImportantUsage
            ?? Int64(values?.volumeAvailableCapacity ?? 0)
        return VolumeInfo(free: max(0, free), total: total)
    }
}

@MainActor
@Observable
final class DirectoryModel {
    let directory: URL
    private(set) var items: [LocalFileItem] = []
    var errorMessage: String?

    init(directory: URL) {
        self.directory = directory
        reload()
    }

    func reload() {
        do {
            let urls = try FileManager.default.contentsOfDirectory(
                at: directory,
                includingPropertiesForKeys: [
                    .isDirectoryKey, .fileSizeKey, .contentModificationDateKey, .nameKey,
                ],
                options: [.skipsHiddenFiles]
            )
            let mapped = urls
                .filter { $0.lastPathComponent != ".DS_Store" }
                .map(LocalFileItem.init(url:))
            items = mapped.sorted {
                if $0.isDirectory != $1.isDirectory { return $0.isDirectory }
                return $0.name.localizedStandardCompare($1.name) == .orderedAscending
            }
            errorMessage = nil
        } catch {
            items = []
            errorMessage = "Không đọc được thư mục: \(Formatters.humanError(error))"
        }
    }

    @discardableResult
    func createFolder(named rawName: String) -> Bool {
        let name = KeyUtils.safeName(rawName)
        guard !name.isEmpty else {
            errorMessage = "Tên thư mục không được để trống"
            return false
        }
        let url = directory.appendingPathComponent(name, isDirectory: true)
        guard !FileManager.default.fileExists(atPath: url.path) else {
            errorMessage = "Đã tồn tại mục có tên “\(name)”"
            return false
        }
        do {
            try FileManager.default.createDirectory(at: url, withIntermediateDirectories: false)
            reload()
            return true
        } catch {
            errorMessage = "Không tạo được thư mục: \(Formatters.humanError(error))"
            return false
        }
    }

    @discardableResult
    func rename(_ item: LocalFileItem, to rawName: String) -> Bool {
        let name = KeyUtils.safeName(rawName)
        guard !name.isEmpty else {
            errorMessage = "Tên không được để trống"
            return false
        }
        guard name != item.name else { return true }
        let destination = directory.appendingPathComponent(name, isDirectory: item.isDirectory)
        guard !FileManager.default.fileExists(atPath: destination.path) else {
            errorMessage = "Đã tồn tại mục có tên “\(name)”"
            return false
        }
        do {
            try FileManager.default.moveItem(at: item.url, to: destination)
            reload()
            return true
        } catch {
            errorMessage = "Không đổi tên được: \(Formatters.humanError(error))"
            return false
        }
    }

    @discardableResult
    func delete(_ item: LocalFileItem) -> Bool {
        do {
            try FileManager.default.removeItem(at: item.url)
            reload()
            return true
        } catch {
            errorMessage = "Không xoá được: \(Formatters.humanError(error))"
            return false
        }
    }

    /// Copies picked files into this directory. Returns human-readable failures.
    func importFiles(_ urls: [URL]) -> [String] {
        var failures: [String] = []
        for source in urls {
            let scoped = source.startAccessingSecurityScopedResource()
            defer { if scoped { source.stopAccessingSecurityScopedResource() } }
            let name = KeyUtils.uniqueFileName(
                KeyUtils.safeName(source.lastPathComponent),
                in: directory
            )
            let destination = directory.appendingPathComponent(name)
            do {
                try FileManager.default.copyItem(at: source, to: destination)
            } catch {
                failures.append("\(source.lastPathComponent): \(Formatters.humanError(error))")
            }
        }
        reload()
        return failures
    }
}

@MainActor
final class ThumbnailCache {
    static let shared = ThumbnailCache()
    private let cache: NSCache<NSString, UIImage> = {
        let cache = NSCache<NSString, UIImage>()
        cache.countLimit = 200
        return cache
    }()

    func image(for item: LocalFileItem) async -> UIImage? {
        guard !item.isDirectory, item.isImage || item.isVideo else { return nil }
        let key = item.url.path + "|\(item.modified?.timeIntervalSince1970 ?? 0)"
        if let cached = cache.object(forKey: key as NSString) { return cached }

        if item.isImage, let image = Self.downsample(item.url, maxPixel: 240) {
            cache.setObject(image, forKey: key as NSString)
            return image
        }

        // Videos (and any image ImageIO could not decode) use Quick Look.
        let request = QLThumbnailGenerator.Request(
            fileAt: item.url,
            size: CGSize(width: 120, height: 120),
            scale: 2,
            representationTypes: .thumbnail
        )
        guard let representation = try? await QLThumbnailGenerator.shared
            .generateBestRepresentation(for: request) else {
            return nil
        }
        let image = representation.uiImage
        cache.setObject(image, forKey: key as NSString)
        return image
    }

    private static func downsample(_ url: URL, maxPixel: Int) -> UIImage? {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixel,
        ]
        guard let image = CGImageSourceCreateThumbnailAtIndex(
            source,
            0,
            options as CFDictionary
        ) else {
            return nil
        }
        return UIImage(cgImage: image)
    }
}

struct FileThumbnailView: View {
    let item: LocalFileItem
    @State private var image: UIImage?

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 11, style: .continuous)
                .fill(tint.opacity(0.16))
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFill()
                    .clipShape(RoundedRectangle(cornerRadius: 11, style: .continuous))
            } else {
                Image(systemName: FileKinds.iconName(item.name, isDirectory: item.isDirectory))
                    .font(.system(size: 18, weight: .semibold))
                    .foregroundStyle(tint)
            }
        }
        .frame(width: 42, height: 42)
        .task(id: item.id) {
            image = await ThumbnailCache.shared.image(for: item)
        }
    }

    private var tint: Color {
        if item.isDirectory { return AppTheme.primary }
        if item.isImage { return AppTheme.secondary }
        if item.isVideo { return AppTheme.warning }
        return AppTheme.muted
    }
}

struct FilesTab: View {
    var body: some View {
        NavigationStack {
            FileBrowserView(directory: LocalPaths.documents, isRoot: true)
        }
        .tint(AppTheme.primary)
    }
}

struct FileBrowserView: View {
    let directory: URL
    let isRoot: Bool

    @State private var model: DirectoryModel
    @State private var showImporter = false
    @State private var showNewFolder = false
    @State private var newFolderName = ""
    @State private var renameTarget: LocalFileItem?
    @State private var renameText = ""
    @State private var deleteTarget: LocalFileItem?
    @State private var previewURL: URL?
    @State private var volume: VolumeInfo?

    init(directory: URL, isRoot: Bool) {
        self.directory = directory
        self.isRoot = isRoot
        _model = State(initialValue: DirectoryModel(directory: directory))
    }

    var body: some View {
        List {
            if isRoot {
                storageSection
            }
            if model.items.isEmpty {
                Section {
                    emptyState
                        .listRowBackground(Color.clear)
                        .listRowInsets(EdgeInsets(top: 24, leading: 16, bottom: 24, trailing: 16))
                }
            } else {
                Section {
                    ForEach(model.items) { item in
                        row(for: item)
                            .listRowBackground(AppTheme.surface)
                    }
                } header: {
                    Text(model.items.count == 1 ? "1 mục" : "\(model.items.count) mục")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(AppTheme.muted)
                }
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .background(AppTheme.background.ignoresSafeArea())
        .navigationTitle(isRoot ? "Tệp" : directory.lastPathComponent)
        .navigationBarTitleDisplayMode(isRoot ? .large : .inline)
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
                        Label("Nhập tệp", systemImage: "square.and.arrow.down")
                    }
                } label: {
                    Image(systemName: "plus.circle.fill")
                        .font(.title3)
                }
                .accessibilityLabel("Thêm mục")
            }
            if isRoot {
                ToolbarItem(placement: .topBarLeading) {
                    Button {
                        showImporter = true
                    } label: {
                        Image(systemName: "square.and.arrow.down")
                    }
                    .accessibilityLabel("Nhập tệp")
                }
            }
        }
        .refreshable { model.reload() }
        .onAppear {
            model.reload()
            if isRoot { volume = VolumeInfo.load() }
        }
        .fileImporter(
            isPresented: $showImporter,
            allowedContentTypes: [.item],
            allowsMultipleSelection: true
        ) { result in
            switch result {
            case .success(let urls):
                let failures = model.importFiles(urls)
                if !failures.isEmpty {
                    model.errorMessage = "Không nhập được:\n" + failures.joined(separator: "\n")
                }
            case .failure(let error):
                model.errorMessage = "Không chọn được tệp: \(Formatters.humanError(error))"
            }
        }
        .alert("Thư mục mới", isPresented: $showNewFolder) {
            TextField("Tên thư mục", text: $newFolderName)
            Button("Huỷ", role: .cancel) {}
            Button("Tạo") {
                _ = model.createFolder(named: newFolderName)
            }
        } message: {
            Text("Thư mục sẽ được tạo trong \(isRoot ? "Bộ nhớ trong" : directory.lastPathComponent).")
        }
        .alert("Đổi tên", isPresented: Binding(
            get: { renameTarget != nil },
            set: { if !$0 { renameTarget = nil } }
        )) {
            TextField("Tên mới", text: $renameText)
            Button("Huỷ", role: .cancel) { renameTarget = nil }
            Button("Đổi tên") {
                if let target = renameTarget {
                    _ = model.rename(target, to: renameText)
                }
                renameTarget = nil
            }
        }
        .confirmationDialog(
            "Xoá \(deleteTarget?.name ?? "mục")?",
            isPresented: Binding(
                get: { deleteTarget != nil },
                set: { if !$0 { deleteTarget = nil } }
            ),
            titleVisibility: .visible
        ) {
            Button("Xoá", role: .destructive) {
                if let target = deleteTarget { _ = model.delete(target) }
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
        .quickLookPreview($previewURL)
    }

    private var storageSection: some View {
        Section {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 14) {
                    ZStack {
                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                            .fill(AppTheme.primary.opacity(0.18))
                        Image(systemName: "internaldrive.fill")
                            .font(.system(size: 22, weight: .semibold))
                            .foregroundStyle(AppTheme.primary)
                    }
                    .frame(width: 50, height: 50)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Bộ nhớ trong")
                            .font(.headline)
                            .foregroundStyle(.white)
                        if let volume {
                            Text("\(Formatters.bytes(volume.free)) trống / \(Formatters.bytes(volume.total))")
                                .font(.subheadline)
                                .foregroundStyle(AppTheme.muted)
                        } else {
                            Text("Thư mục Documents của ứng dụng")
                                .font(.subheadline)
                                .foregroundStyle(AppTheme.muted)
                        }
                    }
                    Spacer(minLength: 0)
                }
                if let volume {
                    GeometryReader { proxy in
                        ZStack(alignment: .leading) {
                            Capsule().fill(AppTheme.outlineSoft)
                            Capsule()
                                .fill(LinearGradient(
                                    colors: [AppTheme.primary, AppTheme.secondary],
                                    startPoint: .leading,
                                    endPoint: .trailing
                                ))
                                .frame(width: max(4, proxy.size.width * volume.usedFraction))
                        }
                    }
                    .frame(height: 5)
                }
            }
            .padding(.vertical, 4)
            .listRowBackground(AppTheme.surface)
        }
    }

    private var emptyState: some View {
        VStack(spacing: 14) {
            Image(systemName: "folder")
                .font(.system(size: 44, weight: .light))
                .foregroundStyle(AppTheme.primary)
            Text("Thư mục trống")
                .font(.headline)
                .foregroundStyle(.white)
            Text("Nhập tệp từ ứng dụng khác hoặc tạo thư mục để bắt đầu.")
                .font(.subheadline)
                .foregroundStyle(AppTheme.muted)
                .multilineTextAlignment(.center)
            HStack(spacing: 10) {
                Button {
                    showImporter = true
                } label: {
                    Label("Nhập tệp", systemImage: "square.and.arrow.down")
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
        .frame(maxWidth: .infinity)
        .padding(.vertical, 20)
    }

    @ViewBuilder
    private func row(for item: LocalFileItem) -> some View {
        if item.isDirectory {
            NavigationLink {
                FileBrowserView(directory: item.url, isRoot: false)
            } label: {
                FileRow(item: item)
            }
            .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                Button(role: .destructive) {
                    deleteTarget = item
                } label: {
                    Label("Xoá", systemImage: "trash")
                }
                Button {
                    renameText = item.name
                    renameTarget = item
                } label: {
                    Label("Đổi tên", systemImage: "pencil")
                }
                .tint(AppTheme.primaryDim)
            }
            .contextMenu {
                Button {
                    renameText = item.name
                    renameTarget = item
                } label: {
                    Label("Đổi tên", systemImage: "pencil")
                }
                ShareLink(item: item.url) {
                    Label("Chia sẻ", systemImage: "square.and.arrow.up")
                }
                Button(role: .destructive) {
                    deleteTarget = item
                } label: {
                    Label("Xoá", systemImage: "trash")
                }
            }
        } else {
            Button {
                previewURL = item.url
            } label: {
                FileRow(item: item)
            }
            .buttonStyle(.plain)
            .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                Button(role: .destructive) {
                    deleteTarget = item
                } label: {
                    Label("Xoá", systemImage: "trash")
                }
                Button {
                    renameText = item.name
                    renameTarget = item
                } label: {
                    Label("Đổi tên", systemImage: "pencil")
                }
                .tint(AppTheme.primaryDim)
            }
            .swipeActions(edge: .leading, allowsFullSwipe: true) {
                ShareLink(item: item.url) {
                    Label("Chia sẻ", systemImage: "square.and.arrow.up")
                }
                .tint(AppTheme.secondary)
            }
            .contextMenu {
                Button {
                    previewURL = item.url
                } label: {
                    Label("Mở", systemImage: "eye")
                }
                ShareLink(item: item.url) {
                    Label("Chia sẻ", systemImage: "square.and.arrow.up")
                }
                Button {
                    renameText = item.name
                    renameTarget = item
                } label: {
                    Label("Đổi tên", systemImage: "pencil")
                }
                Button(role: .destructive) {
                    deleteTarget = item
                } label: {
                    Label("Xoá", systemImage: "trash")
                }
            }
        }
    }
}

private struct FileRow: View {
    let item: LocalFileItem

    var body: some View {
        HStack(spacing: 12) {
            FileThumbnailView(item: item)
            VStack(alignment: .leading, spacing: 3) {
                Text(item.name)
                    .font(.body.weight(.medium))
                    .foregroundStyle(.white)
                    .lineLimit(1)
                    .truncationMode(.middle)
                Text(item.subtitle)
                    .font(.caption)
                    .foregroundStyle(AppTheme.muted)
                    .lineLimit(1)
            }
            Spacer(minLength: 0)
            if item.isDirectory {
                Image(systemName: "chevron.right")
                    .font(.caption.weight(.bold))
                    .foregroundStyle(AppTheme.outline)
            }
        }
        .padding(.vertical, 3)
        .contentShape(Rectangle())
    }
}

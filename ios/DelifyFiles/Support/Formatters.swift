import Foundation
import UniformTypeIdentifiers

enum Formatters {
    static func bytes(_ value: Int64) -> String {
        if value < 0 { return "—" }
        if value < 1024 { return "\(value) B" }
        let units = ["KB", "MB", "GB", "TB"]
        var number = Double(value)
        var unit = -1
        while number >= 1024 && unit < units.count - 1 {
            number /= 1024
            unit += 1
        }
        return String(format: number >= 100 ? "%.0f %@" : "%.1f %@", number, units[unit])
    }

    private static let dateFormatter: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "dd/MM/yyyy HH:mm"
        f.locale = Locale(identifier: "vi_VN")
        return f
    }()

    static func date(epochMillis: Int64) -> String {
        guard epochMillis > 0 else { return "—" }
        return dateFormatter.string(from: Date(timeIntervalSince1970: Double(epochMillis) / 1000))
    }

    static func date(_ date: Date) -> String {
        dateFormatter.string(from: date)
    }

    static func duration(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds > 0 else { return "0:00" }
        let total = Int(seconds.rounded())
        let h = total / 3600
        let m = (total % 3600) / 60
        let s = total % 60
        return h > 0 ? String(format: "%d:%02d:%02d", h, m, s) : String(format: "%d:%02d", m, s)
    }

    static func humanError(_ error: Error) -> String {
        if let localized = error as? LocalizedError, let description = localized.errorDescription {
            return description
        }
        let ns = error as NSError
        if !ns.localizedDescription.isEmpty { return ns.localizedDescription }
        return String(describing: type(of: error))
    }
}

enum FileKinds {
    private static let imageExt: Set<String> = [
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif", "tiff",
    ]
    private static let videoExt: Set<String> = [
        "mp4", "m4v", "mov", "mkv", "webm", "avi", "3gp", "ts", "m2ts",
    ]
    private static let audioExt: Set<String> = [
        "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "caf", "aiff",
    ]
    private static let textExt: Set<String> = [
        "txt", "md", "markdown", "csv", "json", "xml", "yaml", "yml", "html",
        "htm", "css", "js", "ts", "swift", "kt", "java", "log", "ini", "conf", "sh",
    ]

    static func ext(_ name: String) -> String {
        (name as NSString).pathExtension.lowercased()
    }

    static func isImage(_ name: String) -> Bool { imageExt.contains(ext(name)) }
    static func isVideo(_ name: String) -> Bool { videoExt.contains(ext(name)) }
    static func isAudio(_ name: String) -> Bool { audioExt.contains(ext(name)) }
    static func isText(_ name: String) -> Bool { textExt.contains(ext(name)) }

    static func iconName(_ name: String, isDirectory: Bool) -> String {
        if isDirectory { return "folder.fill" }
        let ext = ext(name)
        if isImage(name) { return "photo.fill" }
        if isVideo(name) { return "play.rectangle.fill" }
        if isAudio(name) { return "waveform" }
        if ext == "pdf" { return "doc.richtext.fill" }
        if ext == "zip" || ext == "gz" || ext == "tar" || ext == "7z" || ext == "rar" {
            return "archivebox.fill"
        }
        if isText(name) { return "doc.text.fill" }
        if ext == "enc" { return "lock.doc.fill" }
        return "doc.fill"
    }

    static func mimeType(_ name: String) -> String {
        let ext = ext(name)
        guard !ext.isEmpty else { return "application/octet-stream" }
        if let type = UTType(filenameExtension: ext)?.preferredMIMEType { return type }
        return "application/octet-stream"
    }
}


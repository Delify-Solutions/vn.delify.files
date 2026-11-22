import SwiftUI

enum AppTheme {
    static let background = Color(hex: 0x0F0D13)
    static let surface = Color(hex: 0x1A1720)
    static let surfaceHigh = Color(hex: 0x241F2E)
    static let primary = Color(hex: 0xB9A5E3)
    static let primaryDim = Color(hex: 0x8E7CC3)
    static let onPrimary = Color(hex: 0x241A3A)
    static let secondary = Color(hex: 0x8FD3C7)
    static let outline = Color(hex: 0x4A4458)
    static let outlineSoft = Color(hex: 0x3A3446)
    static let muted = Color(hex: 0x9A93A8)
    static let error = Color(hex: 0xFFB4AB)
    static let warning = Color(hex: 0xF7B32B)
    static let success = Color(hex: 0x7BD88F)
}

extension Color {
    init(hex: UInt32, opacity: Double = 1) {
        let r = Double((hex >> 16) & 0xFF) / 255
        let g = Double((hex >> 8) & 0xFF) / 255
        let b = Double(hex & 0xFF) / 255
        self.init(.sRGB, red: r, green: g, blue: b, opacity: opacity)
    }
}

extension StoragePreset {
    var accent: Color { Color(hex: colorArgb) }
    var logoAssetName: String { "logo_\(id)" }
    var hasLogo: Bool { ProviderPresets.logoIds.contains(id) }
}

/// Brand tile used by the provider picker and connection rows.
struct PresetLogo: View {
    let preset: StoragePreset
    var size: CGFloat = 56

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: size * 0.32, style: .continuous)
                .fill(preset.accent.opacity(0.32))
            RoundedRectangle(cornerRadius: size * 0.32, style: .continuous)
                .strokeBorder(preset.accent.opacity(0.55), lineWidth: 1)
            if preset.hasLogo {
                Image(preset.logoAssetName)
                    .resizable()
                    .scaledToFit()
                    .padding(size * 0.2)
            } else {
                Text(preset.iconText)
                    .font(.system(size: size * 0.34, weight: .bold, design: .rounded))
                    .foregroundStyle(AppTheme.primary)
                    .minimumScaleFactor(0.5)
                    .lineLimit(1)
            }
        }
        .frame(width: size, height: size)
        .accessibilityLabel(preset.title)
    }
}

/// Fallback tile for a stored connection whose preset is unknown.
struct ConnectionLogo: View {
    let connection: Connection
    var size: CGFloat = 56

    private var preset: StoragePreset? {
        if let byId = ProviderPresets.byId(connection.presetId) { return byId }
        if !connection.endpoint.isEmpty {
            return ProviderPresets.all.first {
                !$0.endpoint.isEmpty && connection.endpoint.hasPrefix($0.endpoint)
            }
        }
        return ProviderPresets.all.first {
            $0.type == connection.type && $0.type == .webdav && $0.id == "webdav_custom"
        }
    }

    var body: some View {
        if let preset {
            PresetLogo(preset: preset, size: size)
        } else {
            let accent = connection.type == .s3 ? Color(hex: 0x8E7CC3) : Color(hex: 0x6D7A8A)
            ZStack {
                RoundedRectangle(cornerRadius: size * 0.32, style: .continuous)
                    .fill(accent.opacity(0.32))
                RoundedRectangle(cornerRadius: size * 0.32, style: .continuous)
                    .strokeBorder(accent.opacity(0.55), lineWidth: 1)
                Text(connection.type == .s3 ? "S3" : "DAV")
                    .font(.system(size: size * 0.3, weight: .bold, design: .rounded))
                    .foregroundStyle(AppTheme.primary)
            }
            .frame(width: size, height: size)
        }
    }
}

extension View {
    func appBackground() -> some View {
        self.background(AppTheme.background.ignoresSafeArea())
    }
}

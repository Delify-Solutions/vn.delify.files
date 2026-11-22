import Foundation
import CryptoKit

/// Direct port of `core/src/main/kotlin/vn/delify/files/data/remote/SigV4.kt`.
///
/// Only the `host`, `x-amz-content-sha256`, `x-amz-date` and optional
/// `x-amz-security-token` headers are signed. The URL's query is canonicalised
/// the same way as the Kotlin implementation (existing %XX escapes preserved,
/// names and values encoded with AWS rules, then sorted).
enum SigV4 {
    static let emptySHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    private static let algorithm = "AWS4-HMAC-SHA256"
    private static let hexDigits = Array("0123456789abcdef")

    static func sign(
        method: String,
        url: URL,
        region: String,
        service: String,
        accessKey: String,
        secretKey: String,
        sessionToken: String? = nil,
        payloadHash: String,
        now: Date = Date()
    ) -> [String: String] {
        let (amzDate, dateStamp) = timestamps(now)
        let payload = payloadHash.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()

        var headers: [String: String] = [
            "host": hostHeader(url),
            "x-amz-content-sha256": payload,
            "x-amz-date": amzDate,
        ]
        if let token = sessionToken, !token.trimmingCharacters(in: .whitespaces).isEmpty {
            headers["x-amz-security-token"] = token
        }

        let sortedNames = headers.keys.sorted()
        let canonicalHeaders = sortedNames
            .map { "\($0):\(headers[$0]!.trimmingCharacters(in: .whitespaces))\n" }
            .joined()
        let signedHeaders = sortedNames.joined(separator: ";")

        let canonicalRequest = [
            method.uppercased(),
            canonicalURI(url),
            canonicalQuery(url),
            canonicalHeaders + "\n" + signedHeaders,
            payload,
        ].joined(separator: "\n")

        let scope = "\(dateStamp)/\(region)/\(service)/aws4_request"
        let stringToSign = [
            algorithm,
            amzDate,
            scope,
            sha256Hex(canonicalRequest),
        ].joined(separator: "\n")

        let signature = hex(
            hmacSHA256(
                key: signingKey(secretKey: secretKey, dateStamp: dateStamp, region: region, service: service),
                data: Data(stringToSign.utf8)
            )
        )

        let authorization = "\(algorithm) Credential=\(accessKey)/\(scope), " +
            "SignedHeaders=\(signedHeaders), Signature=\(signature)"

        var result: [String: String] = [
            "x-amz-content-sha256": payload,
            "x-amz-date": amzDate,
        ]
        if let token = headers["x-amz-security-token"] { result["x-amz-security-token"] = token }
        result["Authorization"] = authorization
        return result
    }

    static func sha256Hex(_ bytes: Data) -> String {
        hex(Data(SHA256.hash(data: bytes)))
    }

    static func sha256Hex(_ string: String) -> String {
        sha256Hex(Data(string.utf8))
    }

    static func hmacSHA256(key: Data, data: Data) -> Data {
        let mac = HMAC<SHA256>.authenticationCode(for: data, using: SymmetricKey(data: key))
        return Data(mac)
    }

    private static func signingKey(secretKey: String, dateStamp: String, region: String, service: String) -> Data {
        var key = Data(("AWS4" + secretKey).utf8)
        key = hmacSHA256(key: key, data: Data(dateStamp.utf8))
        key = hmacSHA256(key: key, data: Data(region.utf8))
        key = hmacSHA256(key: key, data: Data(service.utf8))
        return hmacSHA256(key: key, data: Data("aws4_request".utf8))
    }

    private static func timestamps(_ date: Date) -> (String, String) {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "yyyyMMdd'T'HHmmss'Z'"
        let amzDate = formatter.string(from: date)
        formatter.dateFormat = "yyyyMMdd"
        return (amzDate, formatter.string(from: date))
    }

    private static func canonicalQuery(_ url: URL) -> String {
        guard let raw = URLComponents(url: url, resolvingAgainstBaseURL: false)?.percentEncodedQuery,
              !raw.isEmpty else { return "" }
        var parts: [String] = []
        for component in raw.split(separator: "&", omittingEmptySubsequences: true) {
            let text = String(component)
            if let eq = text.firstIndex(of: "=") {
                let name = String(text[text.startIndex..<eq])
                let value = String(text[text.index(after: eq)...])
                parts.append(encodeRawQueryComponent(name) + "=" + encodeRawQueryComponent(value))
            } else {
                parts.append(encodeRawQueryComponent(text))
            }
        }
        parts.sort()
        return parts.joined(separator: "&")
    }

    private static func canonicalURI(_ url: URL) -> String {
        let rawPath = url.path(percentEncoded: true)
        if rawPath.isEmpty { return "/" }
        return rawPath
            .split(separator: "/", omittingEmptySubsequences: false)
            .map { awsURIEncode(percentDecode(String($0))) }
            .joined(separator: "/")
    }

    /// Encodes a raw query component while preserving existing %XX escapes.
    private static func encodeRawQueryComponent(_ raw: String) -> String {
        var out = ""
        out.reserveCapacity(raw.count)
        var index = raw.startIndex
        while index < raw.endIndex {
            let char = raw[index]
            if char == "%", raw.index(index, offsetBy: 2, limitedBy: raw.endIndex) != nil {
                let next1 = raw.index(after: index)
                let next2 = raw.index(after: next1)
                if next2 < raw.endIndex, isHex(raw[next1]), isHex(raw[next2]) {
                    out.append("%")
                    out.append(contentsOf: String(raw[next1]).uppercased())
                    out.append(contentsOf: String(raw[next2]).uppercased())
                    index = raw.index(after: next2)
                    continue
                }
            }
            out.append(awsURIEncode(String(char)))
            index = raw.index(after: index)
        }
        return out
    }

    /// Percent-encodes everything except RFC 3986 unreserved characters.
    static func awsURIEncode(_ value: String) -> String {
        let bytes = Array(value.utf8)
        var out = ""
        out.reserveCapacity(bytes.count)
        for byte in bytes {
            let c = Int(byte)
            let unreserved = (c >= 0x41 && c <= 0x5A) ||
                (c >= 0x61 && c <= 0x7A) ||
                (c >= 0x30 && c <= 0x39) ||
                c == 0x2D || c == 0x5F || c == 0x2E || c == 0x7E
            if unreserved {
                out.append(Character(UnicodeScalar(byte)))
            } else {
                out.append("%")
                out.append(hexDigits[c >> 4])
                out.append(hexDigits[c & 0x0F])
            }
        }
        return out
    }

    /// Decodes %XX escapes as UTF-8; `+` stays a literal plus.
    static func percentDecode(_ value: String) -> String {
        var out = ""
        var buffer = [UInt8]()
        buffer.reserveCapacity(4)

        func flush() {
            guard !buffer.isEmpty else { return }
            out += String(decoding: buffer, as: UTF8.self)
            buffer.removeAll(keepingCapacity: true)
        }

        var index = value.startIndex
        while index < value.endIndex {
            let char = value[index]
            if char == "%" {
                let next1 = value.index(after: index)
                if next1 < value.endIndex {
                    let next2 = value.index(after: next1)
                    if next2 < value.endIndex, isHex(value[next1]), isHex(value[next2]) {
                        let byte = UInt8((hexValue(value[next1]) << 4) | hexValue(value[next2]))
                        buffer.append(byte)
                        index = value.index(after: next2)
                        continue
                    }
                }
            }
            flush()
            out.append(char)
            index = value.index(after: index)
        }
        flush()
        return out
    }

    private static func isHex(_ c: Character) -> Bool { hexValue(c) >= 0 }

    private static func hexValue(_ c: Character) -> Int {
        guard let scalar = c.unicodeScalars.first else { return -1 }
        switch scalar.value {
        case 48...57: return Int(scalar.value - 48)
        case 97...102: return Int(scalar.value - 97 + 10)
        case 65...70: return Int(scalar.value - 65 + 10)
        default: return -1
        }
    }

    private static func hostHeader(_ url: URL) -> String {
        let host = url.host ?? ""
        let defaultPort = url.scheme?.lowercased() == "https" ? 443 : 80
        if let port = url.port, port != defaultPort {
            return "\(host):\(port)"
        }
        return host
    }

    private static func hex(_ data: Data) -> String {
        var out = ""
        out.reserveCapacity(data.count * 2)
        for byte in data {
            out.append(hexDigits[Int(byte) >> 4])
            out.append(hexDigits[Int(byte) & 0x0F])
        }
        return out
    }
}

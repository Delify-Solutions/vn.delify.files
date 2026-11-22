import Foundation
import CryptoKit

/// Port of `S3Client.kt`: ListObjectsV2 (delimiter `/`), HEAD, Range GET,
/// signed PUT/DELETE, and the list/write/delete connection test.
struct S3Client: RemoteClient {
    let connection: Connection

    private let bucket: String
    private let region: String
    private let basePath: String
    private let root: URL?

    init(connection: Connection) {
        self.connection = connection
        self.bucket = connection.bucket.trimmingCharacters(in: CharacterSet(charactersIn: " /"))
        let explicitRegion = connection.region.trimmingCharacters(in: .whitespaces)
        let endpoint = Self.normalizeEndpoint(connection.endpoint)
        if !explicitRegion.isEmpty {
            self.region = explicitRegion
        } else if let host = endpoint?.host {
            if let match = host.range(of: #"^s3\.([a-z0-9-]+)\.backblazeb2\.com$"#, options: .regularExpression) {
                self.region = String(host[match]).split(separator: ".")[1].description
            } else if host.hasSuffix("r2.cloudflarestorage.com") {
                self.region = "auto"
            } else {
                self.region = "us-east-1"
            }
        } else {
            self.region = "us-east-1"
        }

        let trimmedBase = connection.basePath.trimmingCharacters(in: CharacterSet(charactersIn: " /"))
        self.basePath = trimmedBase.isEmpty ? "" : trimmedBase + "/"
        if let endpoint {
            self.root = Self.buildRoot(
                endpoint: endpoint,
                bucket: bucket,
                pathStyle: connection.pathStyle
            )
        } else {
            self.root = nil
        }
    }

    // MARK: - RemoteClient

    func list(prefix: String) async throws -> RemoteListing {
        let fullPrefix = fullKey(prefix)
        var entries: [RemoteEntry] = []
        var token: String?
        var more = false
        var pages = 0

        repeat {
            var query = "list-type=2"
            query += "&prefix=" + SigV4.awsURIEncode(fullPrefix)
            query += "&delimiter=%2F&max-keys=1000"
            if let token {
                query += "&continuation-token=" + SigV4.awsURIEncode(token)
            }
            let url = try makeURL(fullKey: "", query: query)
            let request = try signedRequest(method: "GET", url: url, payloadHash: SigV4.emptySHA256)
            let (data, http) = try await HTTP.data(for: request)
            guard (200..<300).contains(http.statusCode) else {
                throw s3Error(data: data, response: http)
            }
            let page = try S3ListParser.parse(
                data: data,
                fullPrefix: fullPrefix,
                basePath: basePath
            )
            entries.append(contentsOf: page.entries)
            more = page.truncated
            token = page.nextToken
            pages += 1
        } while token != nil && pages < 10

        return RemoteListing(entries: entries, truncated: more && token != nil)
    }

    func head(key: String) async throws -> Int64 {
        let url = try makeURL(fullKey: fullKey(key))
        let request = try signedRequest(method: "HEAD", url: url, payloadHash: SigV4.emptySHA256)
        let (data, http) = try await HTTP.data(for: request)
        guard (200..<300).contains(http.statusCode) else {
            throw s3Error(data: data, response: http)
        }
        if let length = http.value(forHTTPHeaderField: "Content-Length"), let value = Int64(length) {
            return value
        }
        return Int64(http.expectedContentLength)
    }

    func getRange(key: String, start: Int64, endInclusive: Int64) async throws -> Data {
        guard start >= 0, endInclusive >= start else {
            throw RemoteError(message: "Khoảng byte không hợp lệ: \(start)-\(endInclusive)")
        }
        let url = try makeURL(fullKey: fullKey(key))
        var request = try signedRequest(method: "GET", url: url, payloadHash: SigV4.emptySHA256)
        request.setValue("bytes=\(start)-\(endInclusive)", forHTTPHeaderField: "Range")
        let (data, http) = try await HTTP.data(for: request)
        guard http.statusCode == 200 || http.statusCode == 206 else {
            throw s3Error(data: data, response: http)
        }
        return data
    }

    func put(fileURL: URL, key: String, sha256Hex: String?) async throws {
        let hash: String
        if let sha256Hex, !sha256Hex.trimmingCharacters(in: .whitespaces).isEmpty {
            hash = sha256Hex.lowercased()
        } else {
            hash = try Self.sha256OfFile(fileURL)
        }
        let url = try makeURL(fullKey: fullKey(key))
        var request = try signedRequest(method: "PUT", url: url, payloadHash: hash)
        request.setValue(
            FileKinds.mimeType(key.split(separator: "/").last.map(String.init) ?? key),
            forHTTPHeaderField: "Content-Type"
        )
        request.timeoutInterval = 300
        let (data, http) = try await HTTP.upload(request, fromFile: fileURL)
        guard (200..<300).contains(http.statusCode) else {
            throw s3Error(data: data, response: http)
        }
    }

    func download(key: String, to destination: URL) async throws {
        let url = try makeURL(fullKey: fullKey(key))
        var request = try signedRequest(method: "GET", url: url, payloadHash: SigV4.emptySHA256)
        request.timeoutInterval = 300
        let http = try await HTTP.download(request, to: destination)
        guard (200..<300).contains(http.statusCode) else {
            throw RemoteError(status: http.statusCode, message: "Tải xuống thất bại")
        }
    }

    func delete(key: String) async throws {
        let url = try makeURL(fullKey: fullKey(key))
        let request = try signedRequest(method: "DELETE", url: url, payloadHash: SigV4.emptySHA256)
        let (data, http) = try await HTTP.data(for: request)
        guard (200..<300).contains(http.statusCode) else {
            throw s3Error(data: data, response: http)
        }
    }

    func mkdir(prefix: String) async throws {
        var key = fullKey(prefix)
        guard !key.isEmpty else { return }
        if !key.hasSuffix("/") { key += "/" }
        try await putData(key: key, data: Data())
    }

    func test() async -> TestResult {
        var lines: [String] = []
        var ok = true

        do {
            _ = try await list(prefix: "")
            lines.append("Đọc danh sách: OK")
        } catch {
            ok = false
            lines.append("Đọc danh sách: lỗi \(Formatters.humanError(error))")
        }

        let probe = "_zipfiles_probe_\(Int(Date().timeIntervalSince1970 * 1000))"
        var created = false
        do {
            try await putData(key: fullKey(probe), data: Data())
            created = true
            lines.append("Ghi thử: OK")
        } catch {
            ok = false
            lines.append("Ghi thử: lỗi \(Formatters.humanError(error))")
        }

        do {
            try await delete(key: probe)
            created = false
            lines.append("Xoá thử: OK")
        } catch {
            ok = false
            lines.append("Xoá thử: lỗi \(Formatters.humanError(error))")
        }

        if created {
            try? await delete(key: probe)
        }
        return TestResult(ok: ok, lines: lines)
    }

    // MARK: - Internals

    private func putData(key: String, data: Data) async throws {
        let url = try makeURL(fullKey: key)
        var request = try signedRequest(
            method: "PUT",
            url: url,
            payloadHash: SigV4.sha256Hex(data)
        )
        request.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        request.httpBody = data
        let (body, http) = try await HTTP.data(for: request)
        guard (200..<300).contains(http.statusCode) else {
            throw s3Error(data: body, response: http)
        }
    }

    private func signedRequest(
        method: String,
        url: URL,
        payloadHash: String
    ) throws -> URLRequest {
        let headers = SigV4.sign(
            method: method,
            url: url,
            region: region,
            service: "s3",
            accessKey: connection.accessKey,
            secretKey: connection.secretKey,
            sessionToken: connection.sessionToken.isEmpty ? nil : connection.sessionToken,
            payloadHash: payloadHash
        )
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.timeoutInterval = 120
        request.cachePolicy = .reloadIgnoringLocalCacheData
        for (name, value) in headers {
            request.setValue(value, forHTTPHeaderField: name)
        }
        return request
    }

    private func fullKey(_ key: String) -> String {
        // Preserve a trailing slash: S3 folder markers and ListObjectsV2 prefixes
        // depend on it. Only the leading slash is normalised.
        var relative = key
        while relative.hasPrefix("/") { relative.removeFirst() }
        return basePath + relative
    }


    private func makeURL(fullKey: String, query: String? = nil) throws -> URL {
        guard let root else {
            throw RemoteError(message: "Endpoint không hợp lệ: \(connection.endpoint)")
        }
        var text = root.absoluteString
        var key = fullKey
        while key.hasPrefix("/") { key.removeFirst() }
        if !key.isEmpty {
            if text.hasSuffix("/") { text.removeLast() }
            let encoded = key
                .split(separator: "/", omittingEmptySubsequences: false)
                .map { SigV4.awsURIEncode(String($0)) }
                .joined(separator: "/")
            text += "/" + encoded
        }
        if let query, !query.isEmpty {
            text += "?" + query
        }
        guard let url = URL(string: text) else {
            throw RemoteError(message: "URL không hợp lệ")
        }
        return url
    }

    private func s3Error(data: Data, response: HTTPURLResponse) -> RemoteError {
        let parsed = S3ErrorParser.parse(data)
        let base = parsed.message?.isEmpty == false
            ? parsed.message!
            : (HTTPURLResponse.localizedString(forStatusCode: response.statusCode))
        var text = base
        if let requestId = parsed.requestId, !requestId.isEmpty {
            text += " [RequestId: \(requestId)]"
        }
        let code = parsed.code
        let normalized = code?.lowercased()
        switch true {
        case normalized == "signaturedoesnotmatch" || normalized == "invalidaccesskeyid":
            text += " - Sai Access key hoặc Secret key (chữ ký không khớp)"
        case response.statusCode == 401:
            text += " - Key không hợp lệ hoặc là master key (B2 không hỗ trợ master key cho S3 API)"
        case response.statusCode == 403 && normalized == "accessdenied":
            text += " - Thiếu quyền (listFiles/readFiles/writeFiles/deleteFiles)"
        case response.statusCode == 403:
            text += " - Bị từ chối (kiểm tra quyền bucket/prefix của key)"
        case response.statusCode == 404:
            text += " - Không tìm thấy bucket hoặc object"
        default:
            break
        }
        return RemoteError(status: response.statusCode, code: code, message: text)
    }

    // MARK: - Static helpers

    static func normalizeEndpoint(_ raw: String) -> URL? {
        var value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.isEmpty else { return nil }
        let lower = value.lowercased()
        if !lower.hasPrefix("http://") && !lower.hasPrefix("https://") {
            guard !value.contains("://") else { return nil }
            value = "https://" + value
        }
        guard var components = URLComponents(string: value),
              let scheme = components.scheme?.lowercased(),
              scheme == "http" || scheme == "https",
              components.host?.isEmpty == false else {
            return nil
        }
        components.query = nil
        components.fragment = nil
        if components.path == "/" { components.path = "" }
        while components.path.hasSuffix("/") { components.path.removeLast() }
        return components.url
    }

    static func buildRoot(endpoint: URL, bucket: String, pathStyle: Bool) -> URL? {
        guard !bucket.isEmpty else { return endpoint }
        if pathStyle {
            return endpoint.appendingPathComponent(bucket)
        }
        guard var components = URLComponents(url: endpoint, resolvingAgainstBaseURL: false),
              let host = components.host else {
            return endpoint
        }
        components.host = "\(bucket).\(host)"
        return components.url
    }

    static func sha256OfFile(_ url: URL) throws -> String {
        guard let handle = try? FileHandle(forReadingFrom: url) else {
            throw EncFileError.missingData
        }
        defer { try? handle.close() }
        var hasher = SHA256()
        while let part = try handle.read(upToCount: 1 << 20), !part.isEmpty {
            hasher.update(data: part)
        }
        return hasher.finalize().map { String(format: "%02x", $0) }.joined()
    }
}

// MARK: - XML parsing

private struct S3Page {
    let entries: [RemoteEntry]
    let truncated: Bool
    let nextToken: String?
}

private final class S3ListParser: NSObject, XMLParserDelegate {
    private let fullPrefix: String
    private let basePath: String
    private var entries: [RemoteEntry] = []
    private var truncated = false
    private var nextToken: String?
    private var inCommonPrefixes = false
    private var inContents = false
    private var commonPrefix: String?
    private var fileKey: String?
    private var fileSize: Int64 = 0
    private var fileModified: Int64 = 0
    private var text = ""

    init(fullPrefix: String, basePath: String) {
        self.fullPrefix = fullPrefix
        self.basePath = basePath
    }

    static func parse(data: Data, fullPrefix: String, basePath: String) throws -> S3Page {
        let delegate = S3ListParser(fullPrefix: fullPrefix, basePath: basePath)
        let parser = XMLParser(data: data)
        parser.delegate = delegate
        parser.shouldProcessNamespaces = false
        guard parser.parse() else {
            throw RemoteError(message: "Không đọc được phản hồi S3")
        }
        return S3Page(entries: delegate.entries, truncated: delegate.truncated, nextToken: delegate.nextToken)
    }

    func parser(
        _ parser: XMLParser,
        didStartElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?,
        attributes attributeDict: [String: String] = [:]
    ) {
        text = ""
        switch local(elementName) {
        case "commonprefixes":
            inCommonPrefixes = true
            commonPrefix = nil
        case "contents":
            inContents = true
            fileKey = nil
            fileSize = 0
            fileModified = 0
        default:
            break
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        text += string
    }

    func parser(
        _ parser: XMLParser,
        didEndElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?
    ) {
        let name = local(elementName)
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        switch name {
        case "prefix" where inCommonPrefixes:
            commonPrefix = value
        case "key" where inContents:
            fileKey = value
        case "size" where inContents:
            fileSize = Int64(value) ?? 0
        case "lastmodified" where inContents:
            fileModified = HTTPDate.epochMillis(value)
        case "istruncated":
            truncated = value.lowercased() == "true"
        case "nextcontinuationtoken":
            nextToken = value.isEmpty ? nil : value
        case "commonprefixes":
            inCommonPrefixes = false
            if let prefix = commonPrefix, !prefix.isEmpty, prefix != fullPrefix {
                let relative = relative(prefix)
                if !relative.isEmpty {
                    entries.append(RemoteEntry(
                        key: relative,
                        name: KeyUtils.nameFromKey(relative),
                        isDir: true,
                        size: 0,
                        lastModified: 0
                    ))
                }
            }
        case "contents":
            inContents = false
            if let key = fileKey, !key.isEmpty, key != fullPrefix {
                let relative = relative(key)
                if !relative.isEmpty {
                    entries.append(RemoteEntry(
                        key: relative,
                        name: KeyUtils.nameFromKey(relative),
                        isDir: false,
                        size: fileSize,
                        lastModified: fileModified
                    ))
                }
            }
        default:
            break
        }
        text = ""
    }

    private func relative(_ key: String) -> String {
        if !basePath.isEmpty, key.hasPrefix(basePath) {
            return String(key.dropFirst(basePath.count))
        }
        return key
    }

    private func local(_ name: String) -> String {
        (name.split(separator: ":").last.map(String.init) ?? name).lowercased()
    }
}

private struct S3ErrorParts {
    var code: String?
    var message: String?
    var requestId: String?
}

private final class S3ErrorParser: NSObject, XMLParserDelegate {
    private var code: String?
    private var message: String?
    private var requestId: String?
    private var current = ""
    private var text = ""

    static func parse(_ data: Data) -> S3ErrorParts {
        guard !data.isEmpty else {
            return S3ErrorParts(code: nil, message: nil, requestId: nil)
        }
        let delegate = S3ErrorParser()
        let parser = XMLParser(data: data)
        parser.delegate = delegate
        _ = parser.parse()
        return S3ErrorParts(
            code: delegate.code,
            message: delegate.message,
            requestId: delegate.requestId
        )
    }

    func parser(
        _ parser: XMLParser,
        didStartElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?,
        attributes attributeDict: [String: String] = [:]
    ) {
        current = (elementName.split(separator: ":").last.map(String.init) ?? elementName).lowercased()
        text = ""
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        text += string
    }

    func parser(
        _ parser: XMLParser,
        didEndElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?
    ) {
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        switch current {
        case "code": if !value.isEmpty { code = value }
        case "message": if !value.isEmpty { message = value }
        case "requestid": if !value.isEmpty { requestId = value }
        default: break
        }
        text = ""
    }
}

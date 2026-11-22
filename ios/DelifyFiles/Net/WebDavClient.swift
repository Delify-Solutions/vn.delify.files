import Foundation

/// Port of `WebDavClient.kt`: PROPFIND Depth 1 listing (namespace-agnostic XML
/// parsing), HEAD/Range GET, PUT/DELETE/MKCOL and Basic auth.
struct WebDavClient: RemoteClient {
    let connection: Connection

    private let baseString: String?
    private let baseNoSlash: String?
    private let basePathDecoded: String

    init(connection: Connection) {
        self.connection = connection
        guard var endpoint = S3Client.normalizeEndpoint(connection.endpoint) else {
            self.baseString = nil
            self.baseNoSlash = nil
            self.basePathDecoded = "/"
            return
        }
        var text = endpoint.absoluteString
        while text.hasSuffix("/") { text.removeLast() }
        let basePath = connection.basePath.trimmingCharacters(in: CharacterSet(charactersIn: " /"))
        if !basePath.isEmpty {
            let encoded = basePath
                .split(separator: "/", omittingEmptySubsequences: true)
                .map { SigV4.awsURIEncode(String($0)) }
                .joined(separator: "/")
            text += "/" + encoded
        }
        endpoint = URL(string: text + "/") ?? endpoint
        self.baseString = text + "/"
        self.baseNoSlash = text
        let decoded = SigV4.percentDecode(endpoint.path(percentEncoded: true))
        self.basePathDecoded = decoded.hasSuffix("/") ? decoded : decoded + "/"
    }

    // MARK: - RemoteClient

    func list(prefix: String) async throws -> RemoteListing {
        let url = try urlFor(key: prefix)
        var request = baseRequest(url: url)
        request.httpMethod = "PROPFIND"
        request.setValue("1", forHTTPHeaderField: "Depth")
        request.setValue("application/xml; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.httpBody = Data(Self.propfindBody.utf8)
        let (data, http) = try await HTTP.data(for: request)
        guard http.statusCode == 207 || (200..<300).contains(http.statusCode) else {
            throw webdavError(data: data, response: http)
        }
        return try WebDavMultistatusParser.parse(
            data: data,
            requestURL: url,
            basePathDecoded: basePathDecoded
        )
    }

    func head(key: String) async throws -> Int64 {
        let url = try urlFor(key: key)
        var request = baseRequest(url: url)
        request.httpMethod = "HEAD"
        let (data, http) = try await HTTP.data(for: request)
        guard (200..<300).contains(http.statusCode) else {
            throw webdavError(data: data, response: http)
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
        let url = try urlFor(key: key)
        var request = baseRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("bytes=\(start)-\(endInclusive)", forHTTPHeaderField: "Range")
        let (data, http) = try await HTTP.data(for: request)
        guard http.statusCode == 200 || http.statusCode == 206 else {
            throw webdavError(data: data, response: http)
        }
        return data
    }

    func put(fileURL: URL, key: String, sha256Hex: String?) async throws {
        let url = try urlFor(key: key)
        var request = baseRequest(url: url)
        request.httpMethod = "PUT"
        request.timeoutInterval = 300
        request.setValue(
            FileKinds.mimeType(key.split(separator: "/").last.map(String.init) ?? key),
            forHTTPHeaderField: "Content-Type"
        )
        let (data, http) = try await HTTP.upload(request, fromFile: fileURL)
        guard (200..<300).contains(http.statusCode) else {
            throw webdavError(data: data, response: http)
        }
    }

    func download(key: String, to destination: URL) async throws {
        let url = try urlFor(key: key)
        var request = baseRequest(url: url)
        request.httpMethod = "GET"
        request.timeoutInterval = 300
        let http = try await HTTP.download(request, to: destination)
        guard (200..<300).contains(http.statusCode) else {
            throw RemoteError(status: http.statusCode, message: "Tải xuống thất bại")
        }
    }

    func delete(key: String) async throws {
        let url = try urlFor(key: key)
        var request = baseRequest(url: url)
        request.httpMethod = "DELETE"
        let (data, http) = try await HTTP.data(for: request)
        guard (200..<300).contains(http.statusCode) else {
            throw webdavError(data: data, response: http)
        }
    }

    func mkdir(prefix: String) async throws {
        guard !(prefix.isEmpty && basePathDecoded == "/") else { return }
        let url = try urlFor(key: prefix.hasSuffix("/") ? prefix : prefix + "/")
        var request = baseRequest(url: url)
        request.httpMethod = "MKCOL"
        request.httpBody = Data()
        let (data, http) = try await HTTP.data(for: request)
        if http.statusCode == 405 { return }
        guard (200..<300).contains(http.statusCode) else {
            throw webdavError(data: data, response: http)
        }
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
            try await putData(key: probe, data: Data())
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
        let url = try urlFor(key: key)
        var request = baseRequest(url: url)
        request.httpMethod = "PUT"
        request.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        request.httpBody = data
        let (body, http) = try await HTTP.data(for: request)
        guard (200..<300).contains(http.statusCode) else {
            throw webdavError(data: body, response: http)
        }
    }

    private func baseRequest(url: URL) -> URLRequest {
        var request = URLRequest(url: url)
        request.timeoutInterval = 120
        request.cachePolicy = .reloadIgnoringLocalCacheData
        request.setValue("Basic \(basicAuth)", forHTTPHeaderField: "Authorization")
        return request
    }

    private var basicAuth: String {
        Data("\(connection.accessKey):\(connection.secretKey)".utf8).base64EncodedString()
    }

    private func urlFor(key: String) throws -> URL {
        guard let baseString, let baseNoSlash else {
            throw RemoteError(message: "Endpoint không hợp lệ: \(connection.endpoint)")
        }
        let relative = key.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        if relative.isEmpty { return URL(string: baseString) ?? URL(fileURLWithPath: "/") }
        let encoded = relative
            .split(separator: "/", omittingEmptySubsequences: false)
            .map { SigV4.awsURIEncode(String($0)) }
            .joined(separator: "/")
        var text = baseNoSlash + "/" + encoded
        if key.hasSuffix("/"), !text.hasSuffix("/") { text += "/" }
        guard let url = URL(string: text) else {
            throw RemoteError(message: "URL không hợp lệ")
        }
        return url
    }

    private func webdavError(data: Data, response: HTTPURLResponse) -> RemoteError {
        let fallback = HTTPURLResponse.localizedString(forStatusCode: response.statusCode)
        var message = fallback
        if let text = String(data: data.prefix(400), encoding: .utf8) {
            let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmed.isEmpty, !trimmed.hasPrefix("<") {
                message = trimmed
            }
        }
        if message.isEmpty { message = "HTTP \(response.statusCode)" }
        return RemoteError(status: response.statusCode, message: message)
    }

    private static let propfindBody =
        "<?xml version=\"1.0\"?><d:propfind xmlns:d=\"DAV:\"><d:prop><d:displayname/>" +
        "<d:getcontentlength/><d:getlastmodified/><d:resourcetype/></d:prop></d:propfind>"
}

// MARK: - PROPFIND parser

private final class WebDavMultistatusParser: NSObject, XMLParserDelegate {
    private let requestURL: URL
    private let basePathDecoded: String
    private var entries: [RemoteEntry] = []

    private var inResponse = false
    private var href: String?
    private var displayName: String?
    private var contentLength: Int64 = 0
    private var lastModified: Int64 = 0
    private var isCollection = false
    private var text = ""

    init(requestURL: URL, basePathDecoded: String) {
        self.requestURL = requestURL
        self.basePathDecoded = basePathDecoded
    }

    static func parse(
        data: Data,
        requestURL: URL,
        basePathDecoded: String
    ) throws -> RemoteListing {
        let delegate = WebDavMultistatusParser(
            requestURL: requestURL,
            basePathDecoded: basePathDecoded
        )
        let parser = XMLParser(data: data)
        parser.delegate = delegate
        parser.shouldProcessNamespaces = false
        guard parser.parse() else {
            throw RemoteError(message: "Không đọc được phản hồi WebDAV")
        }
        return RemoteListing(entries: delegate.entries, truncated: false)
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
        case "response":
            inResponse = true
            href = nil
            displayName = nil
            contentLength = 0
            lastModified = 0
            isCollection = false
        case "collection":
            if inResponse { isCollection = true }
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
        if inResponse {
            switch name {
            case "href" where href == nil:
                href = value
            case "displayname":
                displayName = value
            case "getcontentlength":
                contentLength = Int64(value) ?? 0
            case "getlastmodified":
                lastModified = HTTPDate.epochMillis(value)
            case "response":
                finishResponse()
            default:
                break
            }
        }
        text = ""
    }

    private func finishResponse() {
        inResponse = false
        guard let href, !href.isEmpty else { return }
        let resolved = URL(string: href, relativeTo: requestURL)?.absoluteURL
        let path = resolved?.path(percentEncoded: true) ?? href
        let decodedPath = SigV4.percentDecode(path)
        let selfPath = SigV4.percentDecode(requestURL.path(percentEncoded: true))
        let selfTrimmed = selfPath.hasSuffix("/") ? String(selfPath.dropLast()) : selfPath
        let candidate = decodedPath.hasSuffix("/") ? String(decodedPath.dropLast()) : decodedPath
        guard candidate != selfTrimmed else { return }

        var relative: String
        if decodedPath.hasPrefix(basePathDecoded) {
            relative = String(decodedPath.dropFirst(basePathDecoded.count))
        } else {
            relative = decodedPath.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        }
        if isCollection && !relative.isEmpty && !relative.hasSuffix("/") {
            relative += "/"
        }
        guard !relative.isEmpty else { return }
        let name = displayName?.trimmingCharacters(in: .whitespaces)
        entries.append(RemoteEntry(
            key: relative,
            name: (name?.isEmpty == false ? name! : KeyUtils.nameFromKey(relative)),
            isDir: isCollection || relative.hasSuffix("/"),
            size: contentLength,
            lastModified: lastModified
        ))
    }

    private func local(_ name: String) -> String {
        (name.split(separator: ":").last.map(String.init) ?? name).lowercased()
    }
}

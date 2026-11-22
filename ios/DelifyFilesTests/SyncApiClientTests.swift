import XCTest
@testable import DelifyFiles

struct MockHTTPResponse: Sendable {
    var status: Int = 200
    var headers: [String: String] = [:]
    var body: Data = Data()
}

final class MockURLProtocol: URLProtocol {
    nonisolated(unsafe) private static var queue: [MockHTTPResponse] = []
    nonisolated(unsafe) private static var captured: [URLRequest] = []
    private static let lock = NSLock()

    static func reset() {
        lock.lock()
        queue = []
        captured = []
        lock.unlock()
    }

    static func enqueue(_ response: MockHTTPResponse) {
        lock.lock()
        queue.append(response)
        lock.unlock()
    }

    static func requests() -> [URLRequest] {
        lock.lock()
        defer { lock.unlock() }
        return captured
    }

    fileprivate static func next(for request: URLRequest) throws -> MockHTTPResponse {
        lock.lock()
        defer { lock.unlock() }
        captured.append(request)
        guard !queue.isEmpty else {
            throw NSError(domain: "MockURLProtocol", code: 1, userInfo: [
                NSLocalizedDescriptionKey: "No mock response queued for \(request.url?.path ?? "")",
            ])
        }
        return queue.removeFirst()
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        do {
            let response = try Self.next(for: request)
            guard let url = request.url,
                  let http = HTTPURLResponse(
                    url: url,
                    statusCode: response.status,
                    httpVersion: "HTTP/1.1",
                    headerFields: response.headers
                  ) else {
                throw NSError(domain: "MockURLProtocol", code: 2)
            }
            client?.urlProtocol(self, didReceive: http, cacheStoragePolicy: .notAllowed)
            if !response.body.isEmpty {
                client?.urlProtocol(self, didLoad: response.body)
            }
            client?.urlProtocolDidFinishLoading(self)
        } catch {
            client?.urlProtocol(self, didFailWithError: error)
        }
    }

    override func stopLoading() {}
}

final class SyncApiClientTests: XCTestCase {
    private var client: SyncApiClient!
    private var session: URLSession!

    override func setUp() async throws {
        MockURLProtocol.reset()
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [MockURLProtocol.self]
        session = URLSession(configuration: configuration)
        client = SyncApiClient(baseURL: "https://sync.example", session: session)
    }

    override func tearDown() async throws {
        client = nil
        session.invalidateAndCancel()
        session = nil
        MockURLProtocol.reset()
    }

    func testRegisterAndLoginRememberTokenAndSendCredentials() async throws {
        MockURLProtocol.enqueue(json(#"{"token":"jwt-register","user":{"id":"u1","email":"a@b.c"}}"#))
        let registered = try await client.register(email: "a@b.c", password: "secret-pass", deviceName: "Pixel")

        XCTAssertEqual(registered.token, "jwt-register")
        XCTAssertEqual(registered.user.id, "u1")
        let registerToken = await client.token
        XCTAssertEqual(registerToken, "jwt-register")

        var requests = MockURLProtocol.requests()
        XCTAssertEqual(requests.count, 1)
        XCTAssertEqual(requests[0].httpMethod, "POST")
        XCTAssertEqual(requests[0].url?.path, "/auth/register")
        XCTAssertNil(requests[0].value(forHTTPHeaderField: "Authorization"))
        let registerBody = try XCTUnwrap(bodyData(requests[0]))
        let registerJSON = try XCTUnwrap(
            JSONSerialization.jsonObject(with: registerBody) as? [String: Any]
        )
        XCTAssertEqual(registerJSON["email"] as? String, "a@b.c")
        XCTAssertEqual(registerJSON["password"] as? String, "secret-pass")
        XCTAssertEqual(registerJSON["deviceName"] as? String, "Pixel")

        MockURLProtocol.enqueue(json(#"{"token":"jwt-login","user":{"id":"u1","email":"a@b.c"}}"#))
        let loggedIn = try await client.login(email: "a@b.c", password: "secret-pass", deviceName: "Pixel")
        XCTAssertEqual(loggedIn.token, "jwt-login")
        let loginToken = await client.token
        XCTAssertEqual(loginToken, "jwt-login")

        requests = MockURLProtocol.requests()
        XCTAssertEqual(requests.last?.url?.path, "/auth/login")
    }

    func testProvidersArePublicAndMeUsesBearerToken() async throws {
        MockURLProtocol.enqueue(json(
            #"{"providers":[{"id":"google","displayName":"Google","clientId":"cid","authorizationEndpoint":"https://accounts.google.com/o/oauth2/v2/auth","scopes":["openid","email"],"redirectUris":["delifyfiles://auth/callback"],"extraParams":{"prompt":"consent"}}]}"#
        ))
        let providers = try await client.providers()

        XCTAssertEqual(providers.count, 1)
        XCTAssertEqual(providers[0].id, "google")
        XCTAssertEqual(providers[0].scopes, ["openid", "email"])
        XCTAssertEqual(providers[0].extraParams["prompt"], "consent")
        var requests = MockURLProtocol.requests()
        XCTAssertEqual(requests[0].url?.path, "/auth/providers")
        XCTAssertNil(requests[0].value(forHTTPHeaderField: "Authorization"))

        await client.setToken("jwt-me")
        MockURLProtocol.enqueue(json(#"{"user":{"id":"u1","email":"a@b.c"}}"#))
        let me = try await client.me()
        XCTAssertEqual(me.id, "u1")

        requests = MockURLProtocol.requests()
        XCTAssertEqual(requests.last?.url?.path, "/auth/me")
        XCTAssertEqual(requests.last?.value(forHTTPHeaderField: "Authorization"), "Bearer jwt-me")
    }

    func testOAuthSendsPKCEVerifierAndRemembersToken() async throws {
        MockURLProtocol.enqueue(json(#"{"token":"jwt-oauth","user":{"id":"u2","email":"o@auth"}}"#))
        let verifier = String(repeating: "a", count: 64)
        let result = try await client.oauth(
            provider: "google",
            code: "auth-code",
            codeVerifier: verifier,
            redirectUri: "delifyfiles://auth/callback",
            deviceName: "MacBook"
        )

        XCTAssertEqual(result.token, "jwt-oauth")
        let oauthToken = await client.token
        XCTAssertEqual(oauthToken, "jwt-oauth")

        let request = try XCTUnwrap(MockURLProtocol.requests().last)
        XCTAssertEqual(request.url?.path, "/auth/oauth/google")
        XCTAssertNil(request.value(forHTTPHeaderField: "Authorization"))
        let body = try XCTUnwrap(bodyData(request))
        let object = try XCTUnwrap(JSONSerialization.jsonObject(with: body) as? [String: Any])
        XCTAssertEqual(object["code"] as? String, "auth-code")
        XCTAssertEqual(object["codeVerifier"] as? String, verifier)
        XCTAssertEqual(object["redirectUri"] as? String, "delifyfiles://auth/callback")
        XCTAssertEqual(object["deviceName"] as? String, "MacBook")
    }

    func testStateAndManifestParseRevisionAndHandleFirstPush() async throws {
        await client.setToken("jwt")
        MockURLProtocol.enqueue(json(
            #"{"revision":7,"vaultSalt":"c2FsdHktc2FsdA==","updatedAt":123,"quotaBytes":1000,"usedBytes":10}"#
        ))
        let state = try await client.state()
        XCTAssertEqual(state.revision, 7)
        XCTAssertEqual(state.vaultSalt, "c2FsdHktc2FsdA==")
        XCTAssertEqual(state.quotaBytes, 1000)
        XCTAssertEqual(state.usedBytes, 10)

        var request = try XCTUnwrap(MockURLProtocol.requests().last)
        XCTAssertEqual(request.url?.path, "/sync/state")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer jwt")

        let ciphertext = Data([1, 2, 3, 4])
        MockURLProtocol.enqueue(MockHTTPResponse(headers: ["ETag": "\"7\""], body: ciphertext))
        let manifest = try await client.getManifest()
        XCTAssertEqual(manifest, ciphertext)
        let revisionAfterPull = await client.lastManifestRevision
        XCTAssertEqual(revisionAfterPull, 7)

        request = try XCTUnwrap(MockURLProtocol.requests().last)
        XCTAssertEqual(request.url?.path, "/sync/manifest")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer jwt")

        MockURLProtocol.enqueue(MockHTTPResponse(status: 404))
        let missing = try await client.getManifest()
        XCTAssertTrue(missing.isEmpty)
        let revisionAfterMissing = await client.lastManifestRevision
        XCTAssertEqual(revisionAfterMissing, 0)
    }

    func testPutManifestSendsIfMatchAndSurfacesConflictRevision() async throws {
        let salt = Data((0..<16).map(UInt8.init)).base64EncodedString()
        let bytes = Data([9, 8, 7])
        MockURLProtocol.enqueue(json(#"{"revision":8}"#))

        let revision = try await client.putManifest(
            bytes: bytes,
            expectedRevision: 7,
            vaultSalt: salt
        )
        XCTAssertEqual(revision, 8)

        let push = try XCTUnwrap(MockURLProtocol.requests().last)
        XCTAssertEqual(push.httpMethod, "PUT")
        XCTAssertEqual(push.url?.path, "/sync/manifest")
        XCTAssertEqual(push.value(forHTTPHeaderField: "If-Match"), "\"7\"")
        XCTAssertEqual(push.value(forHTTPHeaderField: "X-Vault-Salt"), salt)
        XCTAssertTrue(push.value(forHTTPHeaderField: "Content-Type")?.hasPrefix("application/octet-stream") == true)
        XCTAssertEqual(bodyData(push), bytes)

        MockURLProtocol.enqueue(MockHTTPResponse(
            status: 409,
            headers: ["ETag": "\"9\""],
            body: Data(#"{"error":"revision_conflict","revision":9}"#.utf8)
        ))
        do {
            _ = try await client.putManifest(bytes: bytes, expectedRevision: 7, vaultSalt: salt)
            XCTFail("Expected 409")
        } catch let error as SyncHttpError {
            XCTAssertEqual(error.status, 409)
            XCTAssertEqual(error.revision, 9)
            XCTAssertEqual(error.code, "revision_conflict")
        }
    }

    func testObjectsAreContentAddressedAndDownloadedVerbatim() async throws {
        let payload = Data("encrypted-blob".utf8)
        let id = SigV4.sha256Hex(payload)
        await client.setToken("jwt")

        MockURLProtocol.enqueue(json(#"{"id":"\#(id)","size":\#(payload.count)}"#))
        let returnedId = try await client.putObject(bytes: payload)
        XCTAssertEqual(returnedId, id)

        let put = try XCTUnwrap(MockURLProtocol.requests().last)
        XCTAssertEqual(put.httpMethod, "PUT")
        XCTAssertEqual(put.url?.path, "/sync/objects/\(id)")
        XCTAssertEqual(put.value(forHTTPHeaderField: "Authorization"), "Bearer jwt")
        XCTAssertEqual(bodyData(put), payload)

        MockURLProtocol.enqueue(MockHTTPResponse(body: payload))
        let downloaded = try await client.getObject(id: id)
        XCTAssertEqual(downloaded, payload)
        XCTAssertEqual(MockURLProtocol.requests().last?.url?.path, "/sync/objects/\(id)")
    }

    func testHTTPErrorIsTyped() async throws {
        MockURLProtocol.enqueue(MockHTTPResponse(
            status: 401,
            body: Data(#"{"error":"unauthorized","message":"Token expired"}"#.utf8)
        ))
        do {
            _ = try await client.state()
            XCTFail("Expected typed error")
        } catch let error as SyncHttpError {
            XCTAssertEqual(error.status, 401)
            XCTAssertEqual(error.code, "unauthorized")
            XCTAssertEqual(error.message, "Token expired")
            XCTAssertFalse(error.isConflict)
        }
    }

    // MARK: - Helpers

    private func json(_ text: String, status: Int = 200) -> MockHTTPResponse {
        MockHTTPResponse(
            status: status,
            headers: ["Content-Type": "application/json"],
            body: Data(text.utf8)
        )
    }

    private func bodyData(_ request: URLRequest) -> Data? {
        if let body = request.httpBody { return body }
        guard let stream = request.httpBodyStream else { return nil }
        stream.open()
        defer { stream.close() }
        var data = Data()
        var buffer = [UInt8](repeating: 0, count: 4096)
        while stream.hasBytesAvailable {
            let read = stream.read(&buffer, maxLength: buffer.count)
            if read <= 0 { break }
            data.append(buffer, count: read)
        }
        return data
    }
}

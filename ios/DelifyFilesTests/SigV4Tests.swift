import XCTest
@testable import DelifyFiles

final class SigV4Tests: XCTestCase {
    private let fixedDate = Date(timeIntervalSince1970: 1_369_353_600) // 2013-05-24T00:00:00Z
    private let accessKey = "AKIAIOSFODNN7EXAMPLE"
    private let secretKey = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY"

    func testKnownVectorMatchesKotlin() throws {
        let url = try XCTUnwrap(URL(string: "https://examplebucket.s3.amazonaws.com/test.txt"))
        let headers = SigV4.sign(
            method: "GET",
            url: url,
            region: "us-east-1",
            service: "s3",
            accessKey: accessKey,
            secretKey: secretKey,
            sessionToken: nil,
            payloadHash: SigV4.emptySHA256,
            now: fixedDate
        )

        XCTAssertEqual(headers["x-amz-date"], "20130524T000000Z")
        XCTAssertEqual(headers["x-amz-content-sha256"], SigV4.emptySHA256)
        XCTAssertNil(headers["x-amz-security-token"])
        XCTAssertEqual(
            headers["Authorization"],
            "AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request, " +
                "SignedHeaders=host;x-amz-content-sha256;x-amz-date, " +
                "Signature=14f6a0997b2b70a86f4726658a6575b5109092ccb5fd328f51b369c44b4ac958"
        )
    }

    func testSessionTokenIsSigned() throws {
        let url = try XCTUnwrap(URL(string: "https://examplebucket.s3.amazonaws.com/test.txt"))
        let headers = SigV4.sign(
            method: "GET",
            url: url,
            region: "us-east-1",
            service: "s3",
            accessKey: accessKey,
            secretKey: secretKey,
            sessionToken: "token",
            payloadHash: SigV4.emptySHA256,
            now: fixedDate
        )

        XCTAssertEqual(headers["x-amz-security-token"], "token")
        let authorization = try XCTUnwrap(headers["Authorization"])
        XCTAssertTrue(authorization.contains(
            "SignedHeaders=host;x-amz-content-sha256;x-amz-date;x-amz-security-token"
        ))
    }

    func testURIEscapingRules() {
        XCTAssertEqual(SigV4.awsURIEncode("a b/c"), "a%20b%2fc")
        XCTAssertEqual(SigV4.awsURIEncode("tệp"), "t%e1%bb%87p")
        XCTAssertEqual(SigV4.percentDecode("t%E1%BB%87p"), "tệp")
        XCTAssertEqual(SigV4.percentDecode("a+b"), "a+b")
    }
}

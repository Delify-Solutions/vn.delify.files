package vn.delify.files

import vn.delify.files.data.remote.SigV4
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

/** Deterministic (no-network) checks for the SigV4 signer. */
class SigV4Test {

    // Fixed clock: 2013-05-24T00:00:00Z.
    private val fixedNow = Instant.parse("2013-05-24T00:00:00Z").toEpochMilli()

    @Test
    fun signatureIsStableForKnownRequest() {
        val headers = SigV4.sign(
            method = "GET",
            url = "https://examplebucket.s3.amazonaws.com/test.txt".toHttpUrl(),
            region = "us-east-1",
            service = "s3",
            accessKey = "AKIAIOSFODNN7EXAMPLE",
            secretKey = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY",
            sessionToken = null,
            payloadHash = SigV4.EMPTY_SHA256,
            now = fixedNow,
        )

        assertEquals("20130524T000000Z", headers["x-amz-date"])
        assertEquals(SigV4.EMPTY_SHA256, headers["x-amz-content-sha256"])
        assertNull(headers["x-amz-security-token"])
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request, " +
                "SignedHeaders=host;x-amz-content-sha256;x-amz-date, " +
                "Signature=14f6a0997b2b70a86f4726658a6575b5109092ccb5fd328f51b369c44b4ac958",
            headers["Authorization"],
        )
    }

    @Test
    fun sessionTokenIsSignedWhenPresent() {
        val headers = SigV4.sign(
            method = "GET",
            url = "https://examplebucket.s3.amazonaws.com/test.txt".toHttpUrl(),
            region = "us-east-1",
            service = "s3",
            accessKey = "AKIAIOSFODNN7EXAMPLE",
            secretKey = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY",
            sessionToken = "token",
            payloadHash = SigV4.EMPTY_SHA256,
            now = fixedNow,
        )

        assertEquals("token", headers["x-amz-security-token"])
        val authorization = headers.getValue("Authorization")
        assertEquals(
            true,
            authorization.contains("SignedHeaders=host;x-amz-content-sha256;x-amz-date;x-amz-security-token"),
        )
    }
}

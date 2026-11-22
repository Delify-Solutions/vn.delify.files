package vn.delify.files.server

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AuthTest {
    @Test
    fun registerAndLogin() = serverTest { client ->
        val registered = client.register("User@Example.com")
        val token = assertNotNull(registered.string("token"))
        val user = assertNotNull(registered["user"]?.jsonObject)
        assertEquals("user@example.com", user.string("email"))
        assertNotNull(user.string("id"))

        val me = client.get("/auth/me") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, me.status)
        val meUser = parseJson(me.bodyAsText())["user"]!!.jsonObject
        assertEquals(user.string("id"), meUser.string("id"))

        val login = client.postJson(
            "/auth/login",
            """{"email":"USER@example.com","password":"correct horse battery","deviceName":"laptop"}""",
        )
        assertEquals(HttpStatusCode.OK, login.status)
        val loginBody = parseJson(login.bodyAsText())
        assertNotNull(loginBody.string("token"))
        assertEquals(user.string("id"), loginBody["user"]!!.jsonObject.string("id"))
    }

    @Test
    fun badPasswordIsGeneric() = serverTest { client ->
        client.register("known@example.com")

        val wrongPassword = client.postJson(
            "/auth/login",
            """{"email":"known@example.com","password":"definitely-wrong"}""",
        )
        val unknownAccount = client.postJson(
            "/auth/login",
            """{"email":"nobody@example.com","password":"definitely-wrong"}""",
        )

        assertEquals(HttpStatusCode.Unauthorized, wrongPassword.status)
        assertEquals(HttpStatusCode.Unauthorized, unknownAccount.status)
        val wrongBody = wrongPassword.bodyAsText()
        assertEquals(wrongBody, unknownAccount.bodyAsText())
        assertFalse(wrongBody.contains("not found", ignoreCase = true))
        assertFalse(wrongBody.contains("known@example.com"))
        assertEquals("invalid_credentials", parseJson(wrongBody).string("error"))
    }

    @Test
    fun shortPasswordRejected() = serverTest { client ->
        val response = client.postJson(
            "/auth/register",
            """{"email":"short@example.com","password":"short"}""",
        )
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("invalid_password", parseJson(response.bodyAsText()).string("error"))
    }

    @Test
    fun duplicateEmailRejected() = serverTest { client ->
        client.register("duplicate@example.com")
        val response = client.postJson(
            "/auth/register",
            """{"email":"DUPLICATE@example.com","password":"correct horse battery"}""",
        )
        assertEquals(HttpStatusCode.Conflict, response.status)
        assertEquals("email_taken", parseJson(response.bodyAsText()).string("error"))
    }

    @Test
    fun authenticationRequired() = serverTest { client ->
        val state = client.get("/sync/state")
        assertEquals(HttpStatusCode.Unauthorized, state.status)

        val me = client.get("/auth/me")
        assertEquals(HttpStatusCode.Unauthorized, me.status)

        val badToken = client.get("/sync/state") {
            header(HttpHeaders.Authorization, "Bearer not-a-real-token")
        }
        assertEquals(HttpStatusCode.Unauthorized, badToken.status)
    }

    @Test
    fun providersOmittedWhenUnconfigured() = serverTest { client ->
        val response = client.get("/auth/providers")
        assertEquals(HttpStatusCode.OK, response.status)
        val body = parseJson(response.bodyAsText())
        assertTrue(body["providers"]!!.jsonArray.isEmpty())
    }

    @Test
    fun malformedJsonRejected() = serverTest { client ->
        val response = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("{not json")
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
    }
}

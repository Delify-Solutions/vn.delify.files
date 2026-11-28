package vn.delify.files.server

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respond
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import org.slf4j.event.Level
import java.nio.file.Files
import kotlin.system.exitProcess

val ServerJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = true
}

fun main() {
    val log = LoggerFactory.getLogger("vn.delify.files.server.Application")
    val config = try {
        ServerConfig.fromEnv()
    } catch (e: Exception) {
        log.error("Invalid server configuration: {}", e.message)
        exitProcess(1)
    }

    log.info(
        "Starting DeFiles sync server on {}:{} (data={}, quotaBytes={}, providers={})",
        config.host,
        config.port,
        config.dataDir,
        config.quotaBytes,
        config.providers.keys.ifEmpty { setOf("none") },
    )

    embeddedServer(Netty, port = config.port, host = config.host) {
        module(config)
    }.start(wait = true)
}

fun Application.module(config: ServerConfig) {
    Files.createDirectories(config.dataDir)
    Files.createDirectories(config.objectsDir)
    Files.createDirectories(config.tmpDir)

    val db = Database(config.databasePath, config.quotaBytes)
    val tokens = TokenService(config.jwtSecret)
    val auth = AuthService(db, tokens)
    val objects = ObjectStore(config.objectsDir, config.tmpDir)
    val http = HttpClient(CIO) {
        expectSuccess = false
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 5_000
            socketTimeoutMillis = 20_000
        }
    }
    val oauth = OAuthService(config, http)

    install(ContentNegotiation) {
        json(ServerJson)
    }

    install(CallLogging) {
        level = Level.INFO
        filter { call -> call.request.path() != "/health" }
    }

    install(StatusPages) {
        exception<ApiException> { call, cause ->
            if (cause.status == HttpStatusCode.Unauthorized) {
                call.response.header(HttpHeaders.WWWAuthenticate, "Bearer")
            }
            call.respond(cause.status, ErrorResponse(cause.code, cause.message))
        }
        status(HttpStatusCode.NotFound) { call, status ->
            call.respond(status, ErrorResponse("not_found", "Endpoint not found"))
        }
        exception<Throwable> { call, cause ->
            call.application.log.error(
                "Unhandled error for {} {}",
                call.request.httpMethod.value,
                call.request.path(),
                cause,
            )
            call.respond(
                HttpStatusCode.InternalServerError,
                ErrorResponse("internal_error", "Internal server error"),
            )
        }
    }

    configureRoutes(db, tokens, auth, oauth, objects, ServerJson)
    configureOAuthRelay(config, oauth, auth)

    monitor.subscribe(ApplicationStopped) {
        http.close()
        db.close()
    }
}

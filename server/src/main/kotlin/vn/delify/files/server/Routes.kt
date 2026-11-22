package vn.delify.files.server

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondFile
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.json.Json
import java.nio.file.Files

private const val VAULT_SALT_HEADER = "X-Vault-Salt"

fun Application.configureRoutes(
    db: Database,
    tokens: TokenService,
    auth: AuthService,
    oauth: OAuthService,
    objects: ObjectStore,
    json: Json,
) {
    routing {
        get("/health") {
            call.respond(HealthResponse("ok"))
        }

        route("/auth") {
            post("/register") {
                val request = call.receiveLimitedJson<RegisterRequest>(MAX_JSON_BYTES, json)
                call.respond(auth.register(request))
            }

            post("/login") {
                val request = call.receiveLimitedJson<LoginRequest>(MAX_JSON_BYTES, json)
                call.respond(auth.login(request))
            }

            get("/providers") {
                call.respond(ProvidersResponse(oauth.publicProviders()))
            }

            post("/oauth/{provider}") {
                val providerId = call.parameters["provider"]
                    ?: notFound("provider_not_configured", "This sign-in provider is not configured")
                val request = call.receiveLimitedJson<OAuthLoginRequest>(MAX_JSON_BYTES, json)
                val identity = oauth.authenticate(providerId, request)
                call.respond(auth.loginWithIdentity(identity, request.deviceName))
            }

            get("/me") {
                val user = call.requireUser(tokens, db)
                call.respond(MeResponse(user.toDto()))
            }
        }

        route("/sync") {
            get("/state") {
                val user = call.requireUser(tokens, db)
                call.respond(
                    SyncStateResponse(
                        revision = user.revision,
                        vaultSalt = user.vaultSalt,
                        updatedAt = user.manifestUpdatedAt ?: 0,
                        quotaBytes = user.quotaBytes,
                        usedBytes = user.usedBytes,
                    ),
                )
            }

            get("/manifest") {
                val user = call.requireUser(tokens, db)
                val manifest = db.getManifest(user.id)
                    ?: notFound("manifest_not_found", "No manifest has been uploaded yet")
                call.response.header(HttpHeaders.ETag, "\"${manifest.revision}\"")
                call.respondBytes(manifest.bytes, ContentType.Application.OctetStream)
            }

            put("/manifest") {
                val user = call.requireUser(tokens, db)
                val ifMatch = call.request.header(HttpHeaders.IfMatch)
                    ?: throw ApiException(
                        HttpStatusCode.fromValue(428),
                        "if_match_required",
                        "If-Match header with the current revision is required",
                    )
                val expectedRevision = parseIfMatchRevision(ifMatch)
                    ?: badRequest("invalid_if_match", "If-Match must contain a quoted revision")
                val salt = parseVaultSalt(call.request.header(VAULT_SALT_HEADER))
                    ?: badRequest("invalid_vault_salt", "X-Vault-Salt must be non-empty base64")
                val body = call.receiveLimitedBytes(MAX_MANIFEST_BYTES)
                val now = System.currentTimeMillis()

                when (val result = db.writeManifest(
                    userId = user.id,
                    expectedRevision = expectedRevision,
                    saltBytes = salt.second,
                    saltString = salt.first,
                    manifest = body,
                    now = now,
                )) {
                    is ManifestWriteResult.Updated -> {
                        call.response.header(HttpHeaders.ETag, "\"${result.revision}\"")
                        call.respond(RevisionResponse(result.revision))
                    }

                    is ManifestWriteResult.Conflict -> {
                        call.response.header(HttpHeaders.ETag, "\"${result.revision}\"")
                        call.respond(HttpStatusCode.Conflict, RevisionResponse(result.revision))
                    }

                    is ManifestWriteResult.SaltMismatch -> {
                        call.response.header(HttpHeaders.ETag, "\"${result.revision}\"")
                        call.respond(
                            HttpStatusCode.Conflict,
                            SaltMismatchResponse("vault_salt_mismatch", result.revision),
                        )
                    }
                }
            }

            get("/objects/{id}") {
                val user = call.requireUser(tokens, db)
                val objectId = call.requireObjectId()
                db.getObjectSize(user.id, objectId)
                    ?: notFound("object_not_found", "Object not found")
                val path = objects.pathFor(objectId)
                if (!Files.isRegularFile(path)) {
                    notFound("object_not_found", "Object not found")
                }
                call.response.header(HttpHeaders.ETag, "\"$objectId\"")
                call.response.header(
                    HttpHeaders.ContentType,
                    ContentType.Application.OctetStream.toString(),
                )
                call.respondFile(path.toFile())
            }

            put("/objects/{id}") {
                val user = call.requireUser(tokens, db)
                val objectId = call.requireObjectId()
                val temp = objects.newTempFile()
                try {
                    val received = call.receiveToFile(temp, user.quotaBytes)
                    if (received.sha256 != objectId) {
                        badRequest("hash_mismatch", "Object id does not match sha256 of the request body")
                    }
                    val installed = objects.install(temp, objectId)
                    val result = try {
                        db.addObject(user.id, objectId, received.size, System.currentTimeMillis())
                    } catch (e: Throwable) {
                        if (installed) objects.deleteIfExists(objectId)
                        throw e
                    }
                    when (result) {
                        is ObjectAddResult.Added -> call.respond(
                            ObjectPutResponse(objectId, result.size),
                        )

                        is ObjectAddResult.Existing -> call.respond(
                            ObjectPutResponse(objectId, result.size),
                        )

                        is ObjectAddResult.QuotaExceeded -> {
                            if (installed && !db.isObjectReferenced(objectId)) {
                                objects.deleteIfExists(objectId)
                            }
                            call.respond(
                                HttpStatusCode.PayloadTooLarge,
                                QuotaExceededResponse(
                                    error = "quota_exceeded",
                                    message = "Account storage quota exceeded",
                                    quotaBytes = result.quotaBytes,
                                    usedBytes = result.usedBytes,
                                ),
                            )
                        }
                    }
                } finally {
                    Files.deleteIfExists(temp)
                }
            }
        }
    }
}

private fun ApplicationCall.requireObjectId(): String {
    val id = parameters["id"] ?: badRequest("invalid_object_id", "Missing object id")
    if (!isValidObjectId(id)) {
        badRequest("invalid_object_id", "Object id must be 64 lowercase hex characters")
    }
    return id
}

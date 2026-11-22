package vn.delify.files.server

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.SQLException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class UserRecord(
    val id: String,
    val email: String,
    val passwordHash: String?,
    val displayName: String?,
    val createdAt: Long,
    val vaultSalt: String?,
    val revision: Long,
    val manifestUpdatedAt: Long?,
    val quotaBytes: Long,
    val usedBytes: Long,
)

data class ManifestRecord(val revision: Long, val bytes: ByteArray)

sealed interface ManifestWriteResult {
    data class Updated(val revision: Long) : ManifestWriteResult
    data class Conflict(val revision: Long) : ManifestWriteResult
    data class SaltMismatch(val revision: Long) : ManifestWriteResult
}

sealed interface ObjectAddResult {
    data class Added(val size: Long) : ObjectAddResult
    data class Existing(val size: Long) : ObjectAddResult
    data class QuotaExceeded(val quotaBytes: Long, val usedBytes: Long) : ObjectAddResult
}

/**
 * SQLite-backed store. SQLite is happiest with a single writer, so this class owns one
 * connection guarded by a lock. Calls are short; object bytes never pass through here.
 */
class Database(
    path: Path,
    private val defaultQuotaBytes: Long,
) : AutoCloseable {
    private val lock = ReentrantLock()
    private val connection: Connection

    init {
        Files.createDirectories(path.toAbsolutePath().parent)
        Class.forName("org.sqlite.JDBC")
        connection = DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}")
        connection.createStatement().use { statement ->
            statement.execute("PRAGMA journal_mode=WAL")
            statement.execute("PRAGMA foreign_keys=ON")
            statement.execute("PRAGMA busy_timeout=5000")
            statement.execute("PRAGMA synchronous=NORMAL")
        }
        connection.autoCommit = true
        createSchema()
        repairUsage()
    }

    private fun createSchema() = write { c ->
        c.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE IF NOT EXISTS users (
                    id TEXT PRIMARY KEY,
                    email TEXT NOT NULL UNIQUE,
                    password_hash TEXT,
                    display_name TEXT,
                    created_at INTEGER NOT NULL,
                    vault_salt TEXT,
                    revision INTEGER NOT NULL DEFAULT 0,
                    manifest BLOB,
                    manifest_updated_at INTEGER,
                    quota_bytes INTEGER NOT NULL,
                    used_bytes INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
            statement.execute(
                """
                CREATE TABLE IF NOT EXISTS identities (
                    provider TEXT NOT NULL,
                    provider_user_id TEXT NOT NULL,
                    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                    email TEXT,
                    created_at INTEGER NOT NULL,
                    PRIMARY KEY (provider, provider_user_id)
                )
                """.trimIndent(),
            )
            statement.execute(
                "CREATE INDEX IF NOT EXISTS idx_identities_user ON identities(user_id)",
            )
            statement.execute(
                """
                CREATE TABLE IF NOT EXISTS devices (
                    id TEXT PRIMARY KEY,
                    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                    name TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    last_seen_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            statement.execute(
                """
                CREATE TABLE IF NOT EXISTS objects (
                    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                    id TEXT NOT NULL,
                    size INTEGER NOT NULL,
                    created_at INTEGER NOT NULL,
                    PRIMARY KEY (user_id, id)
                )
                """.trimIndent(),
            )
        }
    }

    private fun repairUsage() = write { c ->
        c.createStatement().use { statement ->
            statement.executeUpdate(
                """
                UPDATE users SET used_bytes = COALESCE(
                    (SELECT SUM(size) FROM objects WHERE objects.user_id = users.id), 0
                )
                """.trimIndent(),
            )
        }
    }

    private fun <T> read(block: (Connection) -> T): T = lock.withLock { block(connection) }

    private fun <T> write(block: (Connection) -> T): T = lock.withLock {
        connection.autoCommit = false
        try {
            val result = block(connection)
            connection.commit()
            result
        } catch (e: Throwable) {
            try {
                connection.rollback()
            } catch (ignored: SQLException) {
                // Preserve the original failure.
            }
            throw e
        } finally {
            connection.autoCommit = true
        }
    }

    fun createUser(
        email: String,
        passwordHash: String?,
        displayName: String?,
        now: Long,
    ): UserRecord = write { c ->
        if (findUserByEmail(c, email) != null) throw EmailAlreadyRegisteredException()
        insertUser(c, email, passwordHash, displayName, now)
    }

    fun findByEmail(email: String): UserRecord? = read { c -> findUserByEmail(c, email) }

    fun findById(id: String): UserRecord? = read { c -> findUserById(c, id) }

    fun insertDevice(userId: String, name: String, now: Long) = write { c ->
        c.prepareStatement(
            "INSERT INTO devices (id, user_id, name, created_at, last_seen_at) VALUES (?, ?, ?, ?, ?)",
        ).use { ps ->
            ps.setString(1, UUID.randomUUID().toString())
            ps.setString(2, userId)
            ps.setString(3, name)
            ps.setLong(4, now)
            ps.setLong(5, now)
            ps.executeUpdate()
        }
    }

    /**
     * Returns the account bound to `(provider, providerUserId)`. When the identity is new,
     * links it to an account with the same verified email, or creates a fresh account.
     * Unverified provider emails never link to an existing account.
     */
    fun loginWithIdentity(
        provider: String,
        providerUserId: String,
        verifiedEmail: String?,
        displayName: String?,
        now: Long,
    ): UserRecord = write { c ->
        findIdentityUser(c, provider, providerUserId)?.let { return@write it }

        if (verifiedEmail != null) {
            val email = normalizeEmail(verifiedEmail)
            val existing = findUserByEmail(c, email)
            if (existing != null) {
                insertIdentity(c, provider, providerUserId, existing.id, email, now)
                if (existing.displayName == null && !displayName.isNullOrBlank()) {
                    updateDisplayName(c, existing.id, displayName.trim().take(200))
                    return@write findUserById(c, existing.id)!!
                }
                return@write existing
            }
            val created = insertUser(c, email, null, displayName?.trim()?.take(200), now)
            insertIdentity(c, provider, providerUserId, created.id, email, now)
            return@write created
        }

        val email = availablePlaceholderEmail(c, provider, providerUserId)
        val created = insertUser(c, email, null, displayName?.trim()?.take(200), now)
        insertIdentity(c, provider, providerUserId, created.id, null, now)
        created
    }

    fun getManifest(userId: String): ManifestRecord? = read { c ->
        c.prepareStatement("SELECT revision, manifest FROM users WHERE id = ?").use { ps ->
            ps.setString(1, userId)
            ps.executeQuery().use { rs ->
                if (!rs.next()) return@read null
                val bytes = rs.getBytes(2) ?: return@read null
                ManifestRecord(rs.getLong(1), bytes)
            }
        }
    }

    fun writeManifest(
        userId: String,
        expectedRevision: Long,
        saltBytes: ByteArray,
        saltString: String,
        manifest: ByteArray,
        now: Long,
    ): ManifestWriteResult = write { c ->
        c.prepareStatement("SELECT revision, vault_salt FROM users WHERE id = ?").use { ps ->
            ps.setString(1, userId)
            ps.executeQuery().use { rs ->
                if (!rs.next()) return@write ManifestWriteResult.Conflict(0)
                val revision = rs.getLong(1)
                val storedSalt = rs.getString(2)
                if (storedSalt != null) {
                    val storedBytes = decodeStoredSalt(storedSalt)
                    if (!MessageDigest.isEqual(storedBytes, saltBytes)) {
                        return@write ManifestWriteResult.SaltMismatch(revision)
                    }
                }
                if (revision != expectedRevision) {
                    return@write ManifestWriteResult.Conflict(revision)
                }

                val newRevision = revision + 1
                c.prepareStatement(
                    """
                    UPDATE users
                       SET manifest = ?, revision = ?, manifest_updated_at = ?,
                           vault_salt = COALESCE(vault_salt, ?)
                     WHERE id = ?
                    """.trimIndent(),
                ).use { update ->
                    update.setBytes(1, manifest)
                    update.setLong(2, newRevision)
                    update.setLong(3, now)
                    update.setString(4, saltString)
                    update.setString(5, userId)
                    update.executeUpdate()
                }
                ManifestWriteResult.Updated(newRevision)
            }
        }
    }

    fun addObject(userId: String, objectId: String, size: Long, now: Long): ObjectAddResult = write { c ->
        c.prepareStatement("SELECT size FROM objects WHERE user_id = ? AND id = ?").use { ps ->
            ps.setString(1, userId)
            ps.setString(2, objectId)
            ps.executeQuery().use { rs ->
                if (rs.next()) return@write ObjectAddResult.Existing(rs.getLong(1))
            }
        }

        c.prepareStatement("SELECT quota_bytes, used_bytes FROM users WHERE id = ?").use { ps ->
            ps.setString(1, userId)
            ps.executeQuery().use { rs ->
                if (!rs.next()) return@write ObjectAddResult.QuotaExceeded(0, 0)
                val quota = rs.getLong(1)
                val used = rs.getLong(2)
                if (used > quota || size > quota - used) {
                    return@write ObjectAddResult.QuotaExceeded(quota, used)
                }
                c.prepareStatement(
                    "INSERT INTO objects (user_id, id, size, created_at) VALUES (?, ?, ?, ?)",
                ).use { insert ->
                    insert.setString(1, userId)
                    insert.setString(2, objectId)
                    insert.setLong(3, size)
                    insert.setLong(4, now)
                    insert.executeUpdate()
                }
                c.prepareStatement("UPDATE users SET used_bytes = used_bytes + ? WHERE id = ?").use { update ->
                    update.setLong(1, size)
                    update.setString(2, userId)
                    update.executeUpdate()
                }
                ObjectAddResult.Added(size)
            }
        }
    }

    fun getObjectSize(userId: String, objectId: String): Long? = read { c ->
        c.prepareStatement("SELECT size FROM objects WHERE user_id = ? AND id = ?").use { ps ->
            ps.setString(1, userId)
            ps.setString(2, objectId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else null }
        }
    }

    fun isObjectReferenced(objectId: String): Boolean = read { c ->
        c.prepareStatement("SELECT 1 FROM objects WHERE id = ? LIMIT 1").use { ps ->
            ps.setString(1, objectId)
            ps.executeQuery().use { it.next() }
        }
    }

    override fun close() {
        lock.withLock {
            try {
                connection.close()
            } catch (ignored: SQLException) {
                // Nothing useful to do while shutting down.
            }
        }
    }

    private fun findUserByEmail(c: Connection, email: String): UserRecord? =
        findUser(c, "SELECT * FROM users WHERE email = ?") { it.setString(1, email) }

    private fun findUserById(c: Connection, id: String): UserRecord? =
        findUser(c, "SELECT * FROM users WHERE id = ?") { it.setString(1, id) }

    private fun findUser(
        c: Connection,
        sql: String,
        bind: (java.sql.PreparedStatement) -> Unit,
    ): UserRecord? = c.prepareStatement(sql).use { ps ->
        bind(ps)
        ps.executeQuery().use { rs -> if (rs.next()) rs.toUser() else null }
    }

    private fun ResultSet.toUser(): UserRecord = UserRecord(
        id = getString("id"),
        email = getString("email"),
        passwordHash = getString("password_hash"),
        displayName = getString("display_name"),
        createdAt = getLong("created_at"),
        vaultSalt = getString("vault_salt"),
        revision = getLong("revision"),
        manifestUpdatedAt = getLong("manifest_updated_at").let { if (wasNull()) null else it },
        quotaBytes = getLong("quota_bytes"),
        usedBytes = getLong("used_bytes"),
    )

    private fun insertUser(
        c: Connection,
        email: String,
        passwordHash: String?,
        displayName: String?,
        now: Long,
    ): UserRecord {
        val id = UUID.randomUUID().toString()
        c.prepareStatement(
            """
            INSERT INTO users (id, email, password_hash, display_name, created_at, quota_bytes)
            VALUES (?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, id)
            ps.setString(2, email)
            ps.setString(3, passwordHash)
            ps.setString(4, displayName)
            ps.setLong(5, now)
            ps.setLong(6, defaultQuotaBytes)
            ps.executeUpdate()
        }
        return UserRecord(
            id = id,
            email = email,
            passwordHash = passwordHash,
            displayName = displayName,
            createdAt = now,
            vaultSalt = null,
            revision = 0,
            manifestUpdatedAt = null,
            quotaBytes = defaultQuotaBytes,
            usedBytes = 0,
        )
    }

    private fun findIdentityUser(
        c: Connection,
        provider: String,
        providerUserId: String,
    ): UserRecord? = c.prepareStatement(
        """
        SELECT users.* FROM identities
          JOIN users ON users.id = identities.user_id
         WHERE identities.provider = ? AND identities.provider_user_id = ?
        """.trimIndent(),
    ).use { ps ->
        ps.setString(1, provider)
        ps.setString(2, providerUserId)
        ps.executeQuery().use { rs -> if (rs.next()) rs.toUser() else null }
    }

    private fun insertIdentity(
        c: Connection,
        provider: String,
        providerUserId: String,
        userId: String,
        email: String?,
        now: Long,
    ) {
        c.prepareStatement(
            """
            INSERT INTO identities (provider, provider_user_id, user_id, email, created_at)
            VALUES (?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, provider)
            ps.setString(2, providerUserId)
            ps.setString(3, userId)
            ps.setString(4, email)
            ps.setLong(5, now)
            ps.executeUpdate()
        }
    }

    private fun updateDisplayName(c: Connection, userId: String, displayName: String) {
        c.prepareStatement("UPDATE users SET display_name = ? WHERE id = ?").use { ps ->
            ps.setString(1, displayName)
            ps.setString(2, userId)
            ps.executeUpdate()
        }
    }

    private fun availablePlaceholderEmail(
        c: Connection,
        provider: String,
        providerUserId: String,
    ): String {
        val safeId = providerUserId.replace(Regex("[^A-Za-z0-9._-]"), "_").take(64)
        val base = "${provider}_${safeId.ifEmpty { UUID.randomUUID().toString().take(16) }}"
        var candidate = "$base@oauth.delify.invalid"
        var counter = 0
        while (findUserByEmail(c, candidate) != null) {
            counter += 1
            candidate = "$base+$counter@oauth.delify.invalid"
        }
        return candidate
    }

    private fun decodeStoredSalt(value: String): ByteArray = try {
        Base64.getDecoder().decode(value)
    } catch (e: IllegalArgumentException) {
        value.toByteArray(Charsets.UTF_8)
    }
}

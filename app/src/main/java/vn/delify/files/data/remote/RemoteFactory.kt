package vn.delify.files.data.remote

import vn.delify.files.data.Connection
import vn.delify.files.data.ProviderType
import vn.delify.files.tg.TelegramClient

object RemoteFactory {
    fun create(connection: Connection): RemoteClient = when (connection.type) {
        ProviderType.S3 -> S3Client(connection)
        ProviderType.WEBDAV -> WebDavClient(connection)
        ProviderType.TELEGRAM -> TelegramClient(connection)
    }
}

package vn.delify.files.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred

object PassphraseGate {
    data class Request(
        val connectionName: String,
        val hint: String,
        val result: CompletableDeferred<String?>,
    )

    var request by mutableStateOf<Request?>(null)
        private set

    /** Suspends until the user enters a passphrase (or cancels -> null). */
    suspend fun ask(connectionName: String, hint: String = "Nhập mã khoá để giải mã"): String? {
        val deferred = CompletableDeferred<String?>()
        request = Request(connectionName, hint, deferred)
        return deferred.await()
    }

    fun submit(value: String?) {
        val current = request ?: return
        request = null
        current.result.complete(value)
    }
}

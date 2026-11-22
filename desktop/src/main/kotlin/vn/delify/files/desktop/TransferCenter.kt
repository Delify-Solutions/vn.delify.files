package vn.delify.files.desktop

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import vn.delify.files.util.formatBytes
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** One unit of work shown in the status bar. */
data class TransferState(
    val title: String? = null,
    val processed: Long = 0L,
    val total: Long = -1L,
    val message: String? = null,
    val isError: Boolean = false,
    val busy: Boolean = false,
)

/**
 * App-wide transfer / status-bar state. All mutating functions are safe to call from any
 * thread: the backing StateFlow serializes publication, so screens can call them from IO work.
 */
object TransferCenter {
    private val ids = AtomicInteger(1)
    private val lastUpdate = AtomicLong(0L)
    private val _state = MutableStateFlow(TransferState())
    val state: StateFlow<TransferState> = _state.asStateFlow()

    fun begin(title: String): Int {
        val id = ids.getAndIncrement()
        lastUpdate.set(System.currentTimeMillis())
        _state.value = TransferState(title = title, busy = true, message = "Đang xử lý…")
        return id
    }

    fun progress(id: Int, processed: Long, total: Long) {
        val current = _state.value
        val title = current.title ?: return
        _state.value = current.copy(
            title = title,
            processed = processed.coerceAtLeast(0L),
            total = total,
            busy = true,
            message = if (total > 0) "${formatBytes(processed)} / ${formatBytes(total)}" else formatBytes(processed),
        )
    }

    /** Updates the status-bar message for an indeterminate operation (zip, unzip, delete...). */
    fun note(id: Int, text: String) {
        val current = _state.value
        _state.value = current.copy(busy = true, message = text)
    }

    fun success(id: Int, message: String) {
        _state.value = TransferState(message = message, isError = false)
    }

    fun error(id: Int, message: String) {
        _state.value = TransferState(message = message, isError = true)
    }

    /** Status message not tied to a running operation. */
    fun notify(message: String) {
        _state.value = TransferState(message = message, isError = false)
    }

    fun notifyError(message: String) {
        _state.value = TransferState(message = message, isError = true)
    }

    fun clear() {
        _state.value = TransferState()
    }
}

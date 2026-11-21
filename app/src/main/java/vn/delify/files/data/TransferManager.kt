package vn.delify.files.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicLong

enum class TransferDirection { UPLOAD, DOWNLOAD }
enum class TransferStatus { RUNNING, DONE, FAILED, CANCELLED }

data class TransferItem(
    val id: Long,
    val name: String,
    val direction: TransferDirection,
    val total: Long,
    val done: Long,
    val status: TransferStatus,
    val error: String? = null,
)

object TransferManager {
    private val counter = AtomicLong(1L)
    private val cancelled = java.util.Collections.synchronizedSet(HashSet<Long>())
    private val _items = MutableStateFlow<List<TransferItem>>(emptyList())
    val items: StateFlow<List<TransferItem>> = _items

    fun add(name: String, direction: TransferDirection, total: Long): Long {
        val id = counter.getAndIncrement()
        _items.value = _items.value + TransferItem(id, name, direction, total, 0L, TransferStatus.RUNNING)
        return id
    }

    fun progress(id: Long, done: Long) {
        _items.value = _items.value.map {
            if (it.id == id) it.copy(done = done.coerceAtMost(if (it.total > 0) it.total else done)) else it
        }
    }

    fun finish(id: Long, error: String? = null) {
        _items.value = _items.value.map {
            if (it.id != id) it
            else if (error == null) it.copy(status = TransferStatus.DONE, done = if (it.total > 0) it.total else it.done)
            else it.copy(status = TransferStatus.FAILED, error = error)
        }
    }

    fun markCancelled(id: Long) {
        cancelled.add(id)
        _items.value = _items.value.map { if (it.id == id) it.copy(status = TransferStatus.CANCELLED) else it }
    }

    fun isCancelled(id: Long): Boolean = cancelled.contains(id)

    fun clearFinished() {
        _items.value = _items.value.filter { it.status == TransferStatus.RUNNING }
    }
}

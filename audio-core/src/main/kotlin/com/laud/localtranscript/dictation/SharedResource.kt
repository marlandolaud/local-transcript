package com.laud.localtranscript.dictation

/**
 * One expensive resource (the speech model) shared by everyone who needs it at the same time.
 * The first [acquire] opens it, everyone waiting gets the same instance, and the last [Lease.release]
 * closes it. Callers are expected to be on one thread (Android's main thread).
 */
class SharedResource<T : Any>(
    private val open: (onReady: (T) -> Unit, onError: (Exception) -> Unit) -> Unit,
    private val close: (T) -> Unit,
) {
    fun interface Lease { fun release() }

    private inner class Holder(val onReady: (T) -> Unit, val onError: (Exception) -> Unit) : Lease {
        override fun release() {
            if (!holders.remove(this)) return
            if (holders.isEmpty()) value?.let { value = null; close(it) }
        }
    }

    private val holders = mutableListOf<Holder>()
    private var value: T? = null
    private var loading = false

    fun acquire(onReady: (T) -> Unit, onError: (Exception) -> Unit): Lease {
        val holder = Holder(onReady, onError)
        holders += holder
        val ready = value
        when {
            ready != null -> onReady(ready)
            !loading -> { loading = true; open(::loaded, ::failed) }
        }
        return holder
    }

    private fun loaded(v: T) {
        loading = false
        if (holders.isEmpty()) { close(v); return }
        value = v
        holders.toList().forEach { it.onReady(v) }
    }

    private fun failed(e: Exception) {
        loading = false
        val waiting = holders.toList()
        holders.clear()
        waiting.forEach { it.onError(e) }
    }
}

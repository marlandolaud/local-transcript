package com.laud.localtranscript.dictation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class SharedResourceTest {

    /** A loader whose loads finish only when the test says so, like StorageService.unpack. */
    private class Loader {
        var opens = 0
        val closed = mutableListOf<String>()
        private var pending: Pair<(String) -> Unit, (Exception) -> Unit>? = null
        val resource = SharedResource<String>(
            open = { ok, err -> opens++; pending = ok to err },
            close = { closed += it },
        )
        fun finish(value: String) = pending!!.first(value).also { pending = null }
        fun failWith(e: Exception) = pending!!.second(e).also { pending = null }
    }

    private class Got {
        var value: String? = null
        var error: Exception? = null
        val onReady: (String) -> Unit = { value = it }
        val onError: (Exception) -> Unit = { error = it }
    }

    @Test
    fun `the first acquire opens and delivers the resource when ready`() {
        val l = Loader()
        val got = Got()
        l.resource.acquire(got.onReady, got.onError)
        assertEquals(1, l.opens)
        assertNull(got.value)
        l.finish("model")
        assertEquals("model", got.value)
    }

    @Test
    fun `acquirers during loading share the one load`() {
        val l = Loader()
        val a = Got(); val b = Got()
        l.resource.acquire(a.onReady, a.onError)
        l.resource.acquire(b.onReady, b.onError)
        l.finish("model")
        assertEquals(1, l.opens)
        assertEquals("model", a.value)
        assertEquals("model", b.value)
    }

    @Test
    fun `acquiring a loaded resource delivers it at once without reopening`() {
        val l = Loader()
        l.resource.acquire(Got().onReady, Got().onError)
        l.finish("model")
        val later = Got()
        l.resource.acquire(later.onReady, later.onError)
        assertEquals("model", later.value)
        assertEquals(1, l.opens)
    }

    @Test
    fun `it is closed only when the last lease is released`() {
        val l = Loader()
        val a = l.resource.acquire(Got().onReady, Got().onError)
        val b = l.resource.acquire(Got().onReady, Got().onError)
        l.finish("model")
        a.release()
        assertEquals(emptyList<String>(), l.closed)
        b.release()
        assertEquals(listOf("model"), l.closed)
    }

    @Test
    fun `releasing a lease twice counts once`() {
        val l = Loader()
        val a = l.resource.acquire(Got().onReady, Got().onError)
        val b = l.resource.acquire(Got().onReady, Got().onError)
        l.finish("model")
        a.release(); a.release()
        assertEquals(emptyList<String>(), l.closed)
        b.release()
        assertEquals(listOf("model"), l.closed)
    }

    @Test
    fun `after closing, the next acquire opens it again`() {
        val l = Loader()
        l.resource.acquire(Got().onReady, Got().onError).also { l.finish("one") }.release()
        val got = Got()
        l.resource.acquire(got.onReady, got.onError)
        assertEquals(2, l.opens)
        l.finish("two")
        assertEquals("two", got.value)
    }

    @Test
    fun `everyone released before the load finished - it is closed as soon as it arrives`() {
        val l = Loader()
        val got = Got()
        l.resource.acquire(got.onReady, got.onError).release()
        l.finish("model")
        assertEquals(listOf("model"), l.closed)
        assertNull(got.value)
    }

    @Test
    fun `a released lease is not handed the resource when the load finishes`() {
        val l = Loader()
        val gone = Got(); val stays = Got()
        l.resource.acquire(gone.onReady, gone.onError).release()
        l.resource.acquire(stays.onReady, stays.onError)
        l.finish("model")
        assertNull(gone.value)
        assertEquals("model", stays.value)
        assertEquals(emptyList<String>(), l.closed)
    }

    @Test
    fun `a failed load reaches every waiter and the next acquire retries`() {
        val l = Loader()
        val a = Got(); val b = Got()
        l.resource.acquire(a.onReady, a.onError)
        l.resource.acquire(b.onReady, b.onError)
        val boom = Exception("disk full")
        l.failWith(boom)
        assertSame(boom, a.error)
        assertSame(boom, b.error)
        val retry = Got()
        l.resource.acquire(retry.onReady, retry.onError)
        assertEquals(2, l.opens)
        l.finish("model")
        assertEquals("model", retry.value)
    }

    @Test
    fun `releasing a lease after a failed load closes nothing`() {
        val l = Loader()
        val lease = l.resource.acquire(Got().onReady, Got().onError)
        l.failWith(Exception("x"))
        lease.release()
        assertEquals(emptyList<String>(), l.closed)
    }

    @Test
    fun `a released waiter is not told about a failed load`() {
        val l = Loader()
        val gone = Got()
        l.resource.acquire(gone.onReady, gone.onError).release()
        l.failWith(Exception("x"))
        assertNull(gone.error)
    }

    @Test
    fun `a waiter that was told the load failed is not handed a later successful load`() {
        val l = Loader()
        val failed = Got()
        l.resource.acquire(failed.onReady, failed.onError)
        l.failWith(Exception("x"))
        val retry = l.resource.acquire(Got().onReady, Got().onError)
        l.finish("model")
        assertNull(failed.value)
        retry.release()
        assertEquals(listOf("model"), l.closed)
    }
}

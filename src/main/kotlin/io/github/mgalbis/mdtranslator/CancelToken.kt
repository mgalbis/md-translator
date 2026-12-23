package io.github.mgalbis.mdtranslator

import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList

/** Cooperative cancellation that can also abort in-flight HTTP requests. */
class CancelToken {
    @Volatile var isCancelled = false
        private set
    private val hooks = CopyOnWriteArrayList<() -> Unit>()

    fun cancel() {
        isCancelled = true
        hooks.forEach { runCatching(it) }
    }

    fun check() { if (isCancelled) throw CancellationException("Translation cancelled") }

    /** Runs [hook] on cancel (immediately if already cancelled). Close the result when done. */
    fun onCancel(hook: () -> Unit): AutoCloseable {
        hooks += hook
        if (isCancelled) hook()
        return AutoCloseable { hooks -= hook }
    }

    fun sleep(ms: Long) {
        var left = ms
        while (left > 0) { check(); val s = minOf(left, 100); Thread.sleep(s); left -= s }
        check()
    }
}

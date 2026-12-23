package io.github.taverndroid

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs a block on another thread (the main thread, in the app) and waits for its result.
 *
 * If the wait runs out before the block has started, the block is called off: it will not run
 * later, so nothing it would make (a browser view nobody knows the id of) is left behind. A block
 * that has already started is waited for, so its result is never dropped.
 */
object MainCall {
    private const val WAITING = 0
    private const val RUNNING = 1
    private const val CALLED_OFF = 2

    fun <T> run(post: (Runnable) -> Unit, timeoutMs: Long, log: (Throwable) -> Unit = {}, block: () -> T): T? {
        val state = AtomicInteger(WAITING)
        val result = AtomicReference<T?>(null)
        val latch = CountDownLatch(1)
        post(Runnable {
            if (!state.compareAndSet(WAITING, RUNNING)) return@Runnable
            try {
                result.set(block())
            } catch (e: Exception) {
                log(e)
            } finally {
                latch.countDown()
            }
        })
        if (latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return result.get()
        if (state.compareAndSet(WAITING, CALLED_OFF)) return null
        // It started just in time; it runs on the main thread and finishes shortly.
        latch.await()
        return result.get()
    }
}

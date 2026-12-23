package io.github.taverndroid

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * /create makes a WebView on the main thread and waits a while for it. When the wait runs out the
 * bridge answers 503, so cl-helper never learns the view's id: the view must then not exist.
 */
class MainCallTest {
    private val main = Executors.newSingleThreadScheduledExecutor()
    private val created = AtomicInteger()

    @After
    fun tearDown() {
        main.shutdownNow()
    }

    private fun createView(workMs: Long = 0): String {
        if (workMs > 0) Thread.sleep(workMs)
        return "view-${created.incrementAndGet()}"
    }

    @Test
    fun aBlockThatGetsTheMainThreadInTimeReturnsItsResult() {
        val id = MainCall.run({ main.execute(it) }, 1_000) { createView() }
        assertEquals("view-1", id)
        assertEquals(1, created.get())
    }

    @Test
    fun aBlockStillQueuedWhenTheWaitRunsOutNeverRuns() {
        // The main thread is busy for longer than the caller waits.
        val id = MainCall.run({ main.schedule(it, 400, TimeUnit.MILLISECONDS) }, 100) { createView() }
        assertNull(id)
        Thread.sleep(700) // past the moment the main thread gets to the block
        assertEquals("a view was made after the caller gave up on it", 0, created.get())
    }

    @Test
    fun aBlockAlreadyRunningWhenTheWaitRunsOutIsWaitedFor() {
        // The block got the main thread in time but takes longer than the wait: its result must not be lost.
        val id = MainCall.run({ main.execute(it) }, 100) { createView(workMs = 400) }
        assertEquals("the view was made but its id was dropped", "view-1", id)
        assertEquals(1, created.get())
    }

    @Test
    fun aBlockThatThrowsGivesNullAndIsReported() {
        val errors = AtomicInteger()
        val id = MainCall.run<String>({ main.execute(it) }, 1_000, { errors.incrementAndGet() }) { error("boom") }
        assertNull(id)
        assertEquals(1, errors.get())
    }
}

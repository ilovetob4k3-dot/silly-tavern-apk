package io.github.taverndroid

import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The CL browser bridge's HTTP handling, kept free of Android classes so it can be unit-tested.
 *
 * It listens on 127.0.0.1, where any app on the phone can connect, so no client may hurt the app:
 *  - nothing a connection does can throw out of its thread (on Android that kills the whole app,
 *    and SillyTavern's Node with it);
 *  - connections are served by a few threads; when all are busy, the connection that has waited
 *    longest for its request (at least [EVICT_AFTER_MS]) is dropped to make room, so connections
 *    that never finish a request cannot keep cl-helper out, whose request arrives at once (a
 *    connection that still finds no thread within a moment is closed);
 *  - a request must arrive whole within [requestTimeoutMs], however slowly its bytes trickle in.
 */
class BridgeServer(
    private val token: String,
    private val route: (path: String, body: String) -> Reply,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
    private val slots: Int = SLOTS,
    private val requestTimeoutMs: Long = REQUEST_TIMEOUT_MS,
) {
    class Reply(val code: Int, val json: String)

    private val threadCount = AtomicInteger()
    private val quiet = QuietLog(LOG_EVERY_MS)
    /** Connections whose request has not arrived yet, oldest first. */
    private val waiting = ConcurrentLinkedDeque<Connection>()
    private val pool = ThreadPoolExecutor(
        slots, slots, 10, TimeUnit.SECONDS, SynchronousQueue(),
        { r -> Thread(r, "cl-browser-req-${threadCount.incrementAndGet()}").apply { isDaemon = true } },
        // Default policy: a full pool throws RejectedExecutionException, and serve() decides what to drop.
        ThreadPoolExecutor.AbortPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }

    /** Serves [s] until it is closed. Never throws. */
    fun serve(s: ServerSocket) {
        try {
            while (!s.isClosed) {
                val client = try { s.accept() } catch (_: IOException) { break }
                val connection = Connection(client)
                try {
                    if (!offer(connection) && !offerByEvicting(connection)) connection.drop()
                } catch (t: Throwable) {
                    // Out of threads or memory: drop this one, keep serving.
                    connection.drop()
                    log("CL browser bridge could not take a connection", t)
                }
            }
        } catch (t: Throwable) {
            log("CL browser bridge stopped accepting", t)
        } finally {
            pool.shutdownNow()
        }
    }

    /** Hands [connection] to a free thread; false if none is free. */
    private fun offer(connection: Connection): Boolean {
        waiting.addLast(connection)
        return try {
            pool.execute(connection)
            true
        } catch (_: RejectedExecutionException) {
            waiting.remove(connection)
            false
        }
    }

    /**
     * Every slot is busy: drop the connection that has waited longest for its request, once it has
     * waited [EVICT_AFTER_MS] (cl-helper's request arrives within milliseconds, so it is never that
     * one), and take its slot. Gives up after [ADMIT_WAIT_MS].
     */
    private fun offerByEvicting(connection: Connection): Boolean {
        val deadline = System.nanoTime() + ADMIT_WAIT_MS * 1_000_000
        var evicted = false
        while (true) {
            // One eviction per new connection: its thread comes free a moment later, and is ours.
            if (!evicted) {
                val oldest = waiting.peekFirst()
                if (oldest != null && oldest.waitedMs() >= EVICT_AFTER_MS && waiting.remove(oldest)) {
                    oldest.drop()
                    evicted = true
                }
            }
            if (offer(connection)) return true
            if (System.nanoTime() >= deadline) return false
            Thread.sleep(2)
        }
    }

    private inner class Connection(private val sock: Socket) : Runnable {
        private val accepted = System.nanoTime()

        fun waitedMs() = (System.nanoTime() - accepted) / 1_000_000

        fun drop() {
            runCatching { sock.close() }
        }

        /** Its request has arrived: no longer the one to drop for room. */
        fun received() {
            waiting.remove(this)
        }

        override fun run() {
            try {
                handle(sock, this)
            } catch (e: IOException) {
                // The client went away, reset, or was too slow: nothing to answer. A port scan does
                // this hundreds of times, so it is logged at most once per LOG_EVERY_MS.
                quiet.note { more -> log("CL browser bridge connection ended: $e" + (if (more > 0) " (and $more more since the last such line)" else ""), null) }
            } catch (t: Throwable) {
                log("CL browser bridge request failed", t)
            } finally {
                waiting.remove(this)
                drop()
            }
        }
    }

    private fun handle(sock: Socket, connection: Connection) {
        val input = DeadlineInput(sock, System.nanoTime() + requestTimeoutMs * 1_000_000)
        val head = input.readHead() ?: return respond(sock, 400, err("bad request"))
        val lines = head.split("\r\n")
        val parts = lines.first().split(" ")
        if (parts.size < 2) return respond(sock, 400, err("bad request"))
        val method = parts[0]
        val path = parts[1].substringBefore('?')
        val headers = lines.drop(1).mapNotNull { line ->
            val i = line.indexOf(':')
            if (i <= 0) null else line.substring(0, i).trim().lowercase() to line.substring(i + 1).trim()
        }.toMap()

        val auth = headers["authorization"].orEmpty()
        val expected = "Bearer $token"
        if (!MessageDigest.isEqual(auth.toByteArray(), expected.toByteArray())) {
            return respond(sock, 401, err("bad token"))
        }
        if (method != "POST") return respond(sock, 405, err("POST only"))

        val length = headers["content-length"]?.toIntOrNull() ?: 0
        if (length !in 0..MAX_BODY) return respond(sock, 413, err("body too large"))
        val body = input.readBody(length)
        connection.received()
        val reply = route(path, String(body, Charsets.UTF_8))
        respond(sock, reply.code, reply.json)
    }

    /** Reads one request, giving up at [deadline] (System.nanoTime) however the bytes arrive. */
    private class DeadlineInput(private val sock: Socket, private val deadline: Long) {
        private val raw = sock.getInputStream()
        private val buf = ByteArray(MAX_HEAD + MAX_BODY)
        private var filled = 0
        private var headEnd = -1

        private fun fill(): Int {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) throw SocketTimeoutException("request not received in time")
            sock.soTimeout = left.toInt().coerceAtLeast(1)
            val n = raw.read(buf, filled, buf.size - filled)
            if (n > 0) filled += n
            return n
        }

        /** The request line and headers, without the blank line; null if the client stops early or sends too much. */
        fun readHead(): String? {
            var scanned = 0
            while (true) {
                for (i in maxOf(0, scanned - 3) until filled - 3) {
                    if (buf[i] == CR && buf[i + 1] == LF && buf[i + 2] == CR && buf[i + 3] == LF) {
                        if (i + 4 > MAX_HEAD) return null
                        headEnd = i + 4
                        return String(buf, 0, i, Charsets.ISO_8859_1)
                    }
                }
                scanned = filled
                if (filled >= MAX_HEAD) return null
                if (fill() < 0) return null
            }
        }

        /** Up to [length] body bytes (fewer if the client stops early). */
        fun readBody(length: Int): ByteArray {
            while (filled - headEnd < length && filled < buf.size) {
                if (fill() < 0) break
            }
            val have = minOf(length, filled - headEnd)
            return buf.copyOfRange(headEnd, headEnd + have)
        }
    }

    private fun respond(sock: Socket, code: Int, json: String) {
        val bytes = json.toByteArray(Charsets.UTF_8)
        val status = when (code) { 200 -> "OK"; 401 -> "Unauthorized"; 404 -> "Not Found"; else -> "Error" }
        val out = sock.getOutputStream()
        out.write(("HTTP/1.1 $code $status\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1) + bytes)
        out.flush()
    }

    /** Lets one line through per [everyMs], counting the ones it held back. */
    private class QuietLog(private val everyMs: Long) {
        private var last = 0L
        private var held = 0
        private var started = false

        fun note(emit: (held: Int) -> Unit) {
            val now = System.nanoTime()
            val due = synchronized(this) {
                if (started && now - last < everyMs * 1_000_000) { held++; -1 } else {
                    started = true
                    last = now
                    held.also { held = 0 }
                }
            }
            if (due >= 0) emit(due)
        }
    }

    companion object {
        /** A dropped connection is logged at most this often. */
        const val LOG_EVERY_MS = 10_000L
        const val MAX_HEAD = 8 * 1024
        const val MAX_BODY = 4 * 1024
        /** cl-helper sends a request or two at a time; the rest are spare. */
        const val SLOTS = 8
        /** cl-helper writes each request in one go; anything slower is not cl-helper. */
        const val REQUEST_TIMEOUT_MS = 500L
        /** When all slots are busy, a connection still without its request after this may be dropped for room. */
        const val EVICT_AFTER_MS = 100L
        /** How long a new connection may wait for room before it is closed. */
        const val ADMIT_WAIT_MS = 300L
        private const val CR = '\r'.code.toByte()
        private const val LF = '\n'.code.toByte()

        fun err(message: String) = "{\"ok\":false,\"error\":\"$message\"}"
    }
}

package io.github.taverndroid

import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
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
 *  - connections are served by a few threads, and any beyond those are closed straight away;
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
    private val pool = ThreadPoolExecutor(
        slots, slots, 10, TimeUnit.SECONDS, SynchronousQueue(),
        { r -> Thread(r, "cl-browser-req-${threadCount.incrementAndGet()}").apply { isDaemon = true } },
        { r, _ -> (r as? Connection)?.drop() },
    ).apply { allowCoreThreadTimeOut(true) }

    /** Serves [s] until it is closed. Never throws. */
    fun serve(s: ServerSocket) {
        try {
            while (!s.isClosed) {
                val client = try { s.accept() } catch (_: IOException) { break }
                val connection = Connection(client)
                try {
                    pool.execute(connection)
                } catch (e: RejectedExecutionException) {
                    connection.drop()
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

    private inner class Connection(private val sock: Socket) : Runnable {
        fun drop() {
            runCatching { sock.close() }
        }

        override fun run() {
            try {
                handle(sock)
            } catch (e: IOException) {
                // The client went away, reset, or was too slow: nothing to answer.
                log("CL browser bridge connection ended: $e", null)
            } catch (t: Throwable) {
                log("CL browser bridge request failed", t)
            } finally {
                drop()
            }
        }
    }

    private fun handle(sock: Socket) {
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

    companion object {
        const val MAX_HEAD = 8 * 1024
        const val MAX_BODY = 4 * 1024
        /** cl-helper sends a request or two at a time; a few spare slots are plenty. */
        const val SLOTS = 4
        /** cl-helper's requests arrive in one go; anything slower is not cl-helper. */
        const val REQUEST_TIMEOUT_MS = 3_000L
        private const val CR = '\r'.code.toByte()
        private const val LF = '\n'.code.toByte()

        fun err(message: String) = "{\"ok\":false,\"error\":\"$message\"}"
    }
}

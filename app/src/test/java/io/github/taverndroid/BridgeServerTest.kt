package io.github.taverndroid

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The CL browser bridge listens on 127.0.0.1, where any app on the phone can connect. On Android an
 * exception that escapes any thread kills the whole app (and SillyTavern's Node with it), so no
 * client behaviour may make one escape, and no client may tie the server up.
 */
class BridgeServerTest {
    private val token = "test-token"
    private val uncaught = Collections.synchronizedList(ArrayList<String>())
    private var previousHandler: Thread.UncaughtExceptionHandler? = null
    private lateinit var socket: ServerSocket
    private val port get() = socket.localPort

    @Before
    fun setUp() {
        previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> uncaught.add("${t.name}: $e") }
        socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val server = BridgeServer(token, { path, body -> BridgeServer.Reply(200, "{\"ok\":true,\"path\":\"$path\",\"body\":$body}") })
        thread(name = "test-bridge-accept", isDaemon = true) { server.serve(socket) }
    }

    @After
    fun tearDown() {
        socket.close()
        Thread.setDefaultUncaughtExceptionHandler(previousHandler)
    }

    @Test
    fun clientsThatCloseOrResetNeverLetAnExceptionEscape() {
        repeat(50) { Socket("127.0.0.1", port).close() } // FIN without a request: the reply write fails
        repeat(50) {
            Socket("127.0.0.1", port).apply { setSoLinger(true, 0) }.close() // RST
        }
        repeat(20) {
            // A request cut off mid-head, then reset.
            Socket("127.0.0.1", port).apply {
                setSoLinger(true, 0)
                getOutputStream().write("POST /ping HTTP/1.1\r\nAuthor".toByteArray())
            }.close()
        }
        Thread.sleep(1500)
        assertEquals("exceptions escaped a bridge thread", emptyList<String>(), uncaught.toList())
        assertRealRequestAnswered()
    }

    @Test
    fun aBurstOfDroppedConnectionsLogsALineNotOneEach() {
        val lines = Collections.synchronizedList(ArrayList<String>())
        val quiet = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val server = BridgeServer(token, { _, _ -> BridgeServer.Reply(200, "{}") }, { message, _ -> lines.add(message) })
        thread(name = "test-bridge-quiet", isDaemon = true) { server.serve(quiet) }
        try {
            repeat(50) { Socket("127.0.0.1", quiet.localPort).apply { setSoLinger(true, 0) }.close() }
            Thread.sleep(1500)
            val ended = lines.filter { it.contains("connection ended") }
            assertTrue("a port scan filled logcat: ${ended.size} lines", ended.size <= 1)
        } finally {
            quiet.close()
        }
    }

    @Test
    fun aSilentClientIsDroppedWithinHalfASecond() {
        Socket("127.0.0.1", port).use { silent ->
            silent.soTimeout = 10_000
            val started = System.nanoTime()
            val closed = waitForClose(silent.getInputStream())
            val seconds = (System.nanoTime() - started) / 1e9
            assertTrue("the server never closed a silent connection", closed)
            // cl-helper writes its request in one go; anything slower is not cl-helper.
            assertTrue("a silent connection was held for $seconds s", seconds < 1.0)
        }
        Thread.sleep(300)
        assertEquals(emptyList<String>(), uncaught.toList())
        assertRealRequestAnswered()
    }

    @Test
    fun aClientTricklingBytesIsCutOffByTheDeadlineNotEachRead() {
        Socket("127.0.0.1", port).use { slow ->
            val started = System.nanoTime()
            val out = slow.getOutputStream()
            var cut = false
            for (b in "POST /ping HTTP/1.1\r\nAuthorization: Bearer test-token\r\nX-Padding: aaaaaaaaaaaaaaaaaaaa".toByteArray()) {
                try {
                    out.write(b.toInt())
                    out.flush()
                } catch (_: SocketException) {
                    cut = true
                    break
                }
                if ((System.nanoTime() - started) / 1e9 > 6) break
                Thread.sleep(100)
            }
            if (!cut) {
                slow.soTimeout = 2_000
                cut = waitForClose(slow.getInputStream())
            }
            val seconds = (System.nanoTime() - started) / 1e9
            assertTrue("a trickling client was still connected after $seconds s", cut && seconds < 1.5)
        }
        assertRealRequestAnswered()
    }

    @Test
    fun connectionsBeyondTheSlotsAreDroppedAndTheServerStillAnswers() {
        val silent = (1..20).map { Socket("127.0.0.1", port) }
        try {
            Thread.sleep(150)
            val busy = Thread.getAllStackTraces().keys.count { it.isAlive && it.name.startsWith("cl-browser-req") }
            assertTrue("$busy request threads for 20 idle connections", busy <= BridgeServer.SLOTS)
            // The excess connections are closed (making room for new ones) rather than queued or given
            // a thread each. Checked after the eviction age, before the held ones' own deadline.
            Thread.sleep(BridgeServer.EVICT_AFTER_MS + 150)
            val dropped = silent.count { s ->
                s.soTimeout = 1
                waitForClose(s.getInputStream())
            }
            assertTrue("only $dropped of 20 idle connections were dropped", dropped >= 20 - BridgeServer.SLOTS)
        } finally {
            silent.forEach { runCatching { it.close() } }
        }
        Thread.sleep(300)
        assertEquals(emptyList<String>(), uncaught.toList())
        assertRealRequestAnswered()
    }

    @Test
    fun aLocalAppTricklingBytesCannotKeepClHelperOut() {
        // Twelve connections that never finish a request, reconnecting the moment they are dropped.
        val stop = AtomicBoolean(false)
        val squatters = (1..12).map {
            thread(isDaemon = true) {
                while (!stop.get()) {
                    runCatching {
                        Socket("127.0.0.1", port).use { s ->
                            val out = s.getOutputStream()
                            while (!stop.get()) {
                                out.write('P'.code)
                                out.flush()
                                Thread.sleep(50)
                            }
                        }
                    }
                }
            }
        }
        try {
            Thread.sleep(400) // every slot is taken by now
            repeat(5) { n ->
                // One attempt each, the way cl-helper sends it: no retries.
                val started = System.nanoTime()
                val reply = runCatching { request("POST", "/ping", "Bearer $token", "{\"n\":1}") }.getOrDefault("")
                val seconds = (System.nanoTime() - started) / 1e9
                assertTrue("request $n kept out (${"%.2f".format(seconds)} s): '$reply'", reply.startsWith("HTTP/1.1 200 "))
                assertTrue("request $n took $seconds s", seconds < 1.5)
            }
        } finally {
            stop.set(true)
            squatters.forEach { it.join(2_000) }
        }
        Thread.sleep(300)
        assertEquals(emptyList<String>(), uncaught.toList())
    }

    @Test
    fun wrongTokenAndWrongMethodAreRefused() {
        assertTrue(request("POST", "/ping", "Bearer nope").startsWith("HTTP/1.1 401 "))
        assertTrue(request("GET", "/ping", "Bearer $token").startsWith("HTTP/1.1 405 "))
        assertRealRequestAnswered()
    }

    // ------------------------------------------------------------------ helpers

    /** True once the peer closed (EOF or reset) before the socket's read timeout ran out. */
    private fun waitForClose(input: InputStream): Boolean = try {
        input.read() < 0
    } catch (_: SocketTimeoutException) {
        false
    } catch (_: SocketException) {
        true
    }

    private fun assertRealRequestAnswered() {
        // A slot can still be finishing a dropped connection; give the real client a moment, like cl-helper's retry.
        var reply = ""
        for (attempt in 1..20) {
            reply = runCatching { request("POST", "/ping", "Bearer $token", "{\"n\":1}") }.getOrDefault("")
            if (reply.isNotEmpty()) break
            Thread.sleep(200)
        }
        assertTrue("no proper answer to a real request: $reply", reply.startsWith("HTTP/1.1 200 "))
        assertTrue(reply, reply.endsWith("{\"ok\":true,\"path\":\"/ping\",\"body\":{\"n\":1}}"))
    }

    private fun request(method: String, path: String, auth: String, body: String = "{}"): String =
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 5_000
            val bytes = body.toByteArray()
            s.getOutputStream().write(
                ("$method $path HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: $auth\r\n" +
                    "Content-Type: application/json\r\nContent-Length: ${bytes.size}\r\n\r\n").toByteArray() + bytes,
            )
            s.getInputStream().readBytes().decodeToString()
        }
}

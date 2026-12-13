package com.cyber6.client

import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Cyber6 v1.5.0 — speed test (ROADMAP item 3), speedtest.net
 * style: ping, then download Mbps, then upload Mbps, measured
 * against Cloudflare's public speed endpoints
 * (`speed.cloudflare.com/__down?bytes=N` / `__up`), plain
 * HTTP client code — no new libraries.
 *
 * WHAT GETS MEASURED is the CURRENT path, decided by
 * [SpeedPlan] exactly like the v1.3.3 exit-IP lookup:
 *  - an Xray session is measured THROUGH the tunnel: the app
 *    process is UID-excluded from the Xray TUN, so the test
 *    rides the session's loopback SOCKS port ([SocksSpeedStream]
 *    over [Socks5Http]);
 *  - a sing-box / MASQUE session is measured with a plain
 *    fetch ([DirectSpeedStream]) — the app's own traffic rides
 *    those TUNs, so the plain fetch transits the tunnel, the
 *    same transport decision ExitInfo makes;
 *  - disconnected, the plain fetch measures the direct
 *    connection.
 * The page states which path was measured (tunnel exit vs
 * direct) — [SpeedPlan] returns it alongside the transport.
 *
 * The math ([SpeedMath]) and the phase engine
 * ([SpeedTestEngine], over the [SpeedStream] interface) are
 * pure / JVM-tested with a scripted fake stream and a fake
 * clock; failures surface as an honest error state, never as
 * invented numbers.
 *
 * v1.5.1: neither transport can bound a blocked socket WRITE
 * with a timeout (HttpURLConnection's read timeout and an
 * SSLSocket's soTimeout govern reads only), and the v1.5.0
 * engine consulted its phase budget only BETWEEN transfers.
 * One stalled chunk could therefore spin the upload phase
 * forever. The engine now runs every transfer under a hard
 * per-phase deadline and calls [SpeedStream.abort] when it
 * expires (or on cancel), so a phase always ends: with the
 * data already counted when there is some, otherwise as an
 * honest error the page can retry.
 */

/** Pure speed arithmetic. */
object SpeedMath {
    /** Megabits per second for [bytes] transferred in [elapsedNanos]. */
    fun mbps(bytes: Long, elapsedNanos: Long): Double {
        if (bytes <= 0L || elapsedNanos <= 0L) return 0.0
        val seconds = elapsedNanos / 1_000_000_000.0
        return bytes * 8.0 / seconds / 1_000_000.0
    }

    fun formatMbps(v: Double): String =
        if (v.isNaN() || v.isInfinite() || v < 0.0) "—"
        else String.format(Locale.US, "%.1f", v)

    fun formatPing(ms: Long): String = if (ms < 0L) "—" else "$ms ms"
}

enum class SpeedTransportKind { DIRECT_HTTP, SOCKS }
enum class SpeedPath { DIRECT, TUNNEL }

/** Which transport measures the current state, and what it means. Pure. */
object SpeedPlan {
    fun decide(
        connected: Boolean,
        engine: CoreEngine?,
        socksPort: Int
    ): Pair<SpeedTransportKind, SpeedPath> {
        if (!connected) return SpeedTransportKind.DIRECT_HTTP to SpeedPath.DIRECT
        return when (engine) {
            CoreEngine.XRAY ->
                // The app is UID-excluded from the Xray TUN: only
                // the SOCKS port measures the tunnel. Without a
                // port the honest measurement is the direct one.
                if (socksPort > 0) SpeedTransportKind.SOCKS to SpeedPath.TUNNEL
                else SpeedTransportKind.DIRECT_HTTP to SpeedPath.DIRECT
            CoreEngine.SINGBOX, CoreEngine.MASQUE, null ->
                // App traffic rides these TUNs (the ExitInfo rule).
                SpeedTransportKind.DIRECT_HTTP to SpeedPath.TUNNEL
        }
    }

    /** Build the stream for a decided transport kind. */
    fun streamFor(kind: SpeedTransportKind, socksPort: Int): SpeedStream =
        when (kind) {
            SpeedTransportKind.SOCKS -> SocksSpeedStream(socksPort)
            SpeedTransportKind.DIRECT_HTTP -> DirectSpeedStream
        }
}

/**
 * One speed endpoint over one transport. All functions block;
 * [onBytes] receives CUMULATIVE body/payload bytes of the
 * current call. Return -1 on any failure.
 */
interface SpeedStream {
    fun download(url: String, onBytes: (Long) -> Unit): Long
    fun upload(url: String, totalBytes: Long, onBytes: (Long) -> Unit): Long
    fun pingMs(url: String): Long

    /**
     * Best-effort interruption of the transfer currently in
     * flight on this stream: close/disconnect its connection so
     * a blocked read or write fails instead of hanging. Called
     * by the engine when a phase deadline expires or the run is
     * cancelled. No-op when nothing is in flight.
     */
    fun abort() {}
}

/** Cloudflare speed endpoints + the generated upload payload. */
object SpeedEndpoints {
    const val HOST = "speed.cloudflare.com"
    const val BASE = "https://speed.cloudflare.com"
    fun downUrl(bytes: Long): String = "$BASE/__down?bytes=$bytes"
    val upUrl: String get() = "$BASE/__up"

    /** One reusable payload chunk (content is irrelevant). */
    val PAYLOAD_CHUNK: ByteArray = ByteArray(32 * 1024) { (it % 251).toByte() }
}

/** Plain HTTPS transport (direct connection, or a TUN the app rides). */
object DirectSpeedStream : SpeedStream {
    private const val CONNECT_TIMEOUT = 10_000
    private const val READ_TIMEOUT = 20_000

    // The connection currently in flight, for abort(): a blocked
    // write is bounded by NO HttpURLConnection timeout, so the
    // engine's deadline disconnects it to force the transfer out.
    @Volatile
    private var activeConn: HttpURLConnection? = null

    override fun abort() {
        runCatching { activeConn?.disconnect() }
    }

    override fun download(url: String, onBytes: (Long) -> Unit): Long {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT
                readTimeout = READ_TIMEOUT
                setRequestProperty("User-Agent", "Cyber6/1.5.0 Android")
            }
            activeConn = conn
            if (conn.responseCode != 200) return -1L
            var total = 0L
            val buf = ByteArray(32 * 1024)
            conn.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    onBytes(total)
                }
            }
            total
        } catch (_: Exception) {
            -1L
        } finally {
            if (activeConn === conn) activeConn = null
            conn?.disconnect()
        }
    }

    override fun upload(url: String, totalBytes: Long, onBytes: (Long) -> Unit): Long {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT
                readTimeout = READ_TIMEOUT
                requestMethod = "POST"
                doOutput = true
                setFixedLengthStreamingMode(totalBytes)
                setRequestProperty("Content-Type", "application/octet-stream")
                setRequestProperty("User-Agent", "Cyber6/1.5.0 Android")
            }
            activeConn = conn
            var sent = 0L
            conn.outputStream.use { out ->
                var remaining = totalBytes
                while (remaining > 0) {
                    val n = minOf(remaining, SpeedEndpoints.PAYLOAD_CHUNK.size.toLong()).toInt()
                    out.write(SpeedEndpoints.PAYLOAD_CHUNK, 0, n)
                    sent += n
                    remaining -= n
                    onBytes(sent)
                }
                out.flush()
            }
            val code = conn.responseCode
            // Drain the small response so the connection ends cleanly.
            runCatching { conn.inputStream.use { it.readBytes() } }
            if (code in 200..299) sent else -1L
        } catch (_: Exception) {
            -1L
        } finally {
            if (activeConn === conn) activeConn = null
            conn?.disconnect()
        }
    }

    override fun pingMs(url: String): Long {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT
                readTimeout = READ_TIMEOUT
                setRequestProperty("User-Agent", "Cyber6/1.5.0 Android")
            }
            activeConn = conn
            val started = System.nanoTime()
            val code = conn.responseCode // headers received = first answer
            val ms = (System.nanoTime() - started) / 1_000_000L
            runCatching { conn.inputStream.use { it.readBytes() } }
            if (code in 100..599) ms else -1L
        } catch (_: Exception) {
            -1L
        } finally {
            if (activeConn === conn) activeConn = null
            conn?.disconnect()
        }
    }
}

/**
 * Transport through the Xray session's loopback SOCKS port:
 * raw HTTP/1.1 over the TLS-over-SOCKS stream ([Socks5Http]).
 */
class SocksSpeedStream(private val socksPort: Int) : SpeedStream {
    // The raw socket under the current TLS stream, for abort():
    // closing it breaks a blocked read OR write on the stream
    // (the socket's soTimeout alone could never bound a write).
    @Volatile
    private var activeSocket: java.net.Socket? = null

    override fun abort() {
        runCatching { activeSocket?.close() }
    }

    private fun <T> withStream(block: (InputStream, OutputStream) -> T): T? {
        return try {
            Socks5Http.openHttpsStream(
                socksPort = socksPort,
                host = SpeedEndpoints.HOST,
                timeoutMs = 20_000,
                socketHook = { activeSocket = it },
                block = block
            )
        } finally {
            activeSocket = null
        }
    }

    override fun download(url: String, onBytes: (Long) -> Unit): Long {
        val u = URL(url)
        val path = u.path + if (u.query.isNullOrBlank()) "" else "?${u.query}"
        val result = withStream { input, output ->
            output.write(
                ("GET $path HTTP/1.1\r\nHost: ${SpeedEndpoints.HOST}\r\n" +
                    "User-Agent: Cyber6/1.5.0 Android\r\nConnection: close\r\n\r\n")
                    .toByteArray(Charsets.UTF_8)
            )
            output.flush()
            val (status, headers) = readHead(input) ?: return@withStream -1L
            if (status != 200) return@withStream -1L
            readBody(input, headers, onBytes)
        }
        return result ?: -1L
    }

    override fun upload(url: String, totalBytes: Long, onBytes: (Long) -> Unit): Long {
        val result = withStream { input, output ->
            output.write(
                ("POST /__up HTTP/1.1\r\nHost: ${SpeedEndpoints.HOST}\r\n" +
                    "User-Agent: Cyber6/1.5.0 Android\r\n" +
                    "Content-Type: application/octet-stream\r\n" +
                    "Content-Length: $totalBytes\r\nConnection: close\r\n\r\n")
                    .toByteArray(Charsets.UTF_8)
            )
            var sent = 0L
            var remaining = totalBytes
            while (remaining > 0) {
                val n = minOf(remaining, SpeedEndpoints.PAYLOAD_CHUNK.size.toLong()).toInt()
                output.write(SpeedEndpoints.PAYLOAD_CHUNK, 0, n)
                sent += n
                remaining -= n
                onBytes(sent)
            }
            output.flush()
            val (status, headers) = readHead(input) ?: return@withStream -1L
            readBody(input, headers) { }
            if (status in 200..299) sent else -1L
        }
        return result ?: -1L
    }

    override fun pingMs(url: String): Long {
        val u = URL(url)
        val path = u.path + if (u.query.isNullOrBlank()) "" else "?${u.query}"
        val started = System.nanoTime()
        val status = withStream { input, output ->
            output.write(
                ("GET $path HTTP/1.1\r\nHost: ${SpeedEndpoints.HOST}\r\n" +
                    "User-Agent: Cyber6/1.5.0 Android\r\nConnection: close\r\n\r\n")
                    .toByteArray(Charsets.UTF_8)
            )
            output.flush()
            val line = readLineRaw(input)
            Socks5Http.parseStatusLine(line)
        } ?: return -1L
        val ms = (System.nanoTime() - started) / 1_000_000L
        return if (status in 100..599) ms else -1L
    }

    /** Status + headers of one HTTP/1.1 response; null when unreadable. */
    private fun readHead(input: InputStream): Pair<Int, Map<String, String>>? {
        val statusLine = readLineRaw(input)
        val status = Socks5Http.parseStatusLine(statusLine)
        if (status < 0) return null
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readLineRaw(input)
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase()] =
                    line.substring(idx + 1).trim()
            }
            if (headers.size > 64) break
        }
        return status to headers
    }

    /** Read a response body (chunked / content-length / to-close), counting bytes. */
    private fun readBody(input: InputStream, headers: Map<String, String>, onBytes: (Long) -> Unit): Long {
        var total = 0L
        val buf = ByteArray(32 * 1024)
        val chunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
        val length = headers["content-length"]?.toLongOrNull()
        if (chunked) {
            while (true) {
                val sizeLine = readLineRaw(input).trim()
                val size = sizeLine.substringBefore(';').toIntOrNull(16) ?: return total
                if (size == 0) {
                    // Trailer part ends with an empty line.
                    while (readLineRaw(input).isNotEmpty()) { /* discard */ }
                    break
                }
                var remaining = size
                while (remaining > 0) {
                    val n = input.read(buf, 0, minOf(buf.size, remaining))
                    if (n < 0) return total
                    total += n
                    remaining -= n
                    onBytes(total)
                }
                // Chunk terminator CRLF.
                readLineRaw(input)
            }
            return total
        }
        if (length != null) {
            var remaining = length
            while (remaining > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (n < 0) break
                total += n
                remaining -= n
                onBytes(total)
            }
            return total
        }
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            onBytes(total)
        }
        return total
    }

    /** One CRLF-terminated line, without the terminator ("" at a bare CRLF). */
    private fun readLineRaw(input: InputStream): String {
        val out = java.io.ByteArrayOutputStream()
        var prev = -1
        while (out.size() < 8192) {
            val b = input.read()
            if (b < 0) break
            if (prev == '\r'.code && b == '\n'.code) {
                val bytes = out.toByteArray()
                return String(bytes, 0, bytes.size - 1, Charsets.UTF_8)
            }
            out.write(b)
            prev = b
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}

/**
 * The three-phase measurement over a [SpeedStream]. Blocking —
 * run it on a worker thread; the listener is called from that
 * thread. Chunk sizes grow geometrically so a fast link
 * finishes in about the phase budget (~10 s download, ~8 s
 * upload) while a slow link still completes its first chunks;
 * the first chunk of each phase is a warm-up and is excluded
 * from the average whenever a later chunk completed.
 */
class SpeedTestEngine(
    private val stream: SpeedStream,
    private val pingDeadlineNs: Long = PING_DEADLINE_NS,
    private val downloadDeadlineNs: Long = DOWNLOAD_DEADLINE_NS,
    private val uploadDeadlineNs: Long = UPLOAD_DEADLINE_NS,
    private val abortGraceMs: Long = ABORT_GRACE_MS,
    private val nanoTime: () -> Long = { System.nanoTime() }
) {
    enum class Phase { PING, DOWNLOAD, UPLOAD }

    data class Result(val pingMs: Long, val downloadMbps: Double, val uploadMbps: Double)

    interface Listener {
        fun onPhase(phase: Phase)
        fun onLive(phase: Phase, mbps: Double)
        fun onResult(result: Result)
        fun onError(message: String)
    }

    @Volatile
    var cancelled: Boolean = false
        private set

    // The single transfer thread of the current run; transfers
    // run here so the engine thread can enforce a hard deadline
    // with Future.get + stream.abort() (v1.5.1).
    @Volatile
    private var transferExecutor: java.util.concurrent.ExecutorService? = null

    fun cancel() {
        cancelled = true
        // Unblock an in-flight transfer too — between-chunk
        // checks alone could never stop a blocked write.
        runCatching { stream.abort() }
    }

    fun run(listener: Listener) {
        val exec = Executors.newSingleThreadExecutor { r ->
            Thread(r, "Cyber6SpeedTransfer").apply { isDaemon = true }
        }
        transferExecutor = exec
        try {
            runInternal(listener)
        } finally {
            if (transferExecutor === exec) transferExecutor = null
            exec.shutdownNow()
        }
    }

    /**
     * Run one blocking transfer under the time remaining to its
     * phase's hard deadline. On expiry the stream is aborted
     * (closing its connection is what actually unblocks a
     * stalled read/write); the transfer then reports -1, or —
     * if it still will not die within the grace window — the
     * engine proceeds with -1 anyway, so the phase ALWAYS ends.
     */
    private fun runTransfer(remainingNs: () -> Long, block: () -> Long): Long {
        if (cancelled) return -1L
        val exec = transferExecutor ?: return try {
            block()
        } catch (_: Exception) {
            -1L
        }
        val remaining = remainingNs()
        if (remaining <= 0L) {
            runCatching { stream.abort() }
            return -1L
        }
        val future = exec.submit(Callable { block() })
        return try {
            future.get(remaining, TimeUnit.NANOSECONDS)
        } catch (_: TimeoutException) {
            runCatching { stream.abort() }
            try {
                future.get(abortGraceMs, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                future.cancel(true)
                -1L
            }
        } catch (_: ExecutionException) {
            -1L
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            future.cancel(true)
            -1L
        }
    }

    private fun runInternal(listener: Listener) {
        // ---- ping: best of 4 tiny requests ----
        listener.onPhase(Phase.PING)
        var ping = -1L
        val pingRealStart = System.nanoTime()
        for (attempt in 1..PING_ATTEMPTS) {
            if (cancelled) return
            val ms = runTransfer(
                { pingDeadlineNs - (System.nanoTime() - pingRealStart) }
            ) { stream.pingMs(SpeedEndpoints.downUrl(0)) }
            if (ms >= 0 && (ping < 0 || ms < ping)) ping = ms
            // Deadline spent: keep any answer already measured;
            // with none, the phase fails honestly below.
            if (System.nanoTime() - pingRealStart >= pingDeadlineNs) break
        }
        if (ping < 0) {
            if (!cancelled) listener.onError("ping")
            return
        }
        // ---- download ----
        listener.onPhase(Phase.DOWNLOAD)
        val down = measurePhase(
            listener, Phase.DOWNLOAD, DOWNLOAD_SIZES, DOWNLOAD_BUDGET_NS, downloadDeadlineNs
        ) { size, cb ->
            stream.download(SpeedEndpoints.downUrl(size), cb)
        }
        if (cancelled) return
        if (down == null) {
            listener.onError("download")
            return
        }
        // ---- upload ----
        listener.onPhase(Phase.UPLOAD)
        val up = measurePhase(
            listener, Phase.UPLOAD, UPLOAD_SIZES, UPLOAD_BUDGET_NS, uploadDeadlineNs
        ) { size, cb ->
            stream.upload(SpeedEndpoints.upUrl, size, cb)
        }
        if (cancelled) return
        if (up == null) {
            listener.onError("upload")
            return
        }
        listener.onResult(Result(ping, down, up))
    }

    /**
     * Run one throughput phase; returns the average Mbps, or
     * null when even the first chunk failed. [transfer] returns
     * the bytes moved by one chunk request (or -1).
     */
    private fun measurePhase(
        listener: Listener,
        phase: Phase,
        sizes: List<Long>,
        budgetNs: Long,
        deadlineNs: Long,
        transfer: (Long, (Long) -> Unit) -> Long
    ): Double? {
        val phaseStart = nanoTime()
        // Hard deadlines run on the REAL clock, not the injected
        // measurement clock (tests freeze/scale the latter).
        val phaseRealStart = System.nanoTime()
        var countedBytes = 0L
        var countedStart = phaseStart
        var countedEnd = phaseStart
        var warmBytes = 0L
        var warmNanos = 0L
        var chunkIndex = 0
        val lastSize = sizes.last()
        while (true) {
            if (cancelled) return null
            val size = if (chunkIndex < sizes.size) sizes[chunkIndex] else lastSize
            val chunkStart = nanoTime()
            // Live readout: during the warm-up chunk it tracks
            // that chunk alone; afterwards it tracks the counted
            // window (warm-up excluded) plus the live chunk.
            val got = runTransfer(
                { deadlineNs - (System.nanoTime() - phaseRealStart) }
            ) {
                transfer(size) { cumulative ->
                    val now = nanoTime()
                    if (chunkIndex == 0) {
                        listener.onLive(phase, SpeedMath.mbps(cumulative, now - chunkStart))
                    } else {
                        listener.onLive(
                            phase,
                            SpeedMath.mbps(countedBytes + cumulative, now - countedStart)
                        )
                    }
                }
            }
            val chunkEnd = nanoTime()
            if (got < 0) {
                // A failed later chunk ends the phase with what
                // was measured; a failed FIRST chunk fails it.
                // With only the warm-up done, the warm-up IS the
                // measurement (a very slow link).
                return when {
                    chunkIndex == 0 -> null
                    countedBytes > 0 -> SpeedMath.mbps(countedBytes, countedEnd - countedStart)
                    else -> SpeedMath.mbps(warmBytes, warmNanos)
                }
            }
            if (chunkIndex == 0) {
                // Warm-up: excluded from the average — its end
                // becomes the counted window's zero.
                warmBytes = got
                warmNanos = chunkEnd - chunkStart
                countedBytes = 0L
                countedStart = chunkEnd
                countedEnd = chunkEnd
            } else {
                countedBytes += got
                countedEnd = chunkEnd
            }
            chunkIndex++
            if (chunkEnd - phaseStart >= budgetNs) break
        }
        // Only the warm-up ever completed (the budget went
        // inside it): report it rather than a fake 0.0.
        return if (countedBytes > 0) SpeedMath.mbps(countedBytes, countedEnd - countedStart)
        else SpeedMath.mbps(warmBytes, warmNanos)
    }

    companion object {
        const val PING_ATTEMPTS = 4
        val DOWNLOAD_SIZES = listOf(1_000_000L, 5_000_000L, 15_000_000L, 40_000_000L, 100_000_000L)
        val UPLOAD_SIZES = listOf(100_000L, 1_000_000L, 5_000_000L, 20_000_000L)
        const val DOWNLOAD_BUDGET_NS = 10_000_000_000L
        const val UPLOAD_BUDGET_NS = 8_000_000_000L

        // v1.5.1 hard per-phase deadlines (real time): a phase
        // may not exceed these no matter how a transfer stalls.
        // They sit well above the soft budgets above — the
        // budget decides when to stop STARTING chunks on a
        // healthy link; the deadline only kills a stuck one.
        const val PING_DEADLINE_NS = 25_000_000_000L
        const val DOWNLOAD_DEADLINE_NS = 30_000_000_000L
        const val UPLOAD_DEADLINE_NS = 30_000_000_000L

        /** Grace for an aborted transfer to unwind before the
         * engine proceeds without it. */
        const val ABORT_GRACE_MS = 2_000L
    }
}

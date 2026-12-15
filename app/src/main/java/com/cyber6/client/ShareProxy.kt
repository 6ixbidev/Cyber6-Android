package com.cyber6.client

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Live share servers (Every Proxy style): HTTP on 8080 and
 * SOCKS5 on 10808, started/stopped instantly without touching
 * the tunnel. Outgoing dials go through the Xray session's
 * loopback SOCKS when Xray is live (its TUN excludes our own
 * package); on sing-box/MASQUE our own sockets already transit
 * the tunnel, so they dial directly.
 */
object ShareStats {
    @Volatile var upBytes = 0L
    @Volatile var downBytes = 0L
    @Volatile var connections = 0
}

class ShareProxyService : Service() {
    private val servers = mutableListOf<ServerSocket>()
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopServers()
        val http = FeatureStore.shareHttp(this)
        val socks = FeatureStore.shareLan(this)
        if (!http && !socks) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("share", "Share VPN",
                NotificationManager.IMPORTANCE_LOW)
        )
        val notif = Notification.Builder(this, "share")
            .setSmallIcon(R.drawable.ic_stat_cyber6)
            .setContentTitle("Cyber6 — Share VPN")
            .setContentText(
                listOfNotNull(
                    if (http) "HTTP :8080" else null,
                    if (socks) "SOCKS5 :10808" else null
                ).joinToString(" · ")
            ).build()
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            startForeground(77, notif,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } else {
            startForeground(77, notif)
        }
        running = true
        if (http) serve(8080) { handleHttp(it) }
        if (socks) serve(10808) { handleSocks(it) }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // v3.1.0: recents clear is not an app close off
        // Xiaomi — Share VPN stays up there too.
        if (!TaskRemovalPolicy.stopOnTaskRemoval()) {
            super.onTaskRemoved(rootIntent)
            return
        }
        FeatureStore.setShareHttp(this, false)
        FeatureStore.setShareLan(this, false)
        stopServers()
        stopForeground(STOP_FOREGROUND_REMOVE)
        runCatching {
            getSystemService(NotificationManager::class.java).cancel(77)
        }
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopServers()
        // v3.0.7: never leave the Share notification behind.
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching {
            getSystemService(NotificationManager::class.java).cancel(77)
        }
        super.onDestroy()
    }

    private fun stopServers() {
        running = false
        val copy = synchronized(servers) {
            val c = servers.toList(); servers.clear(); c
        }
        copy.forEach { runCatching { it.close() } }
    }

    private fun serve(port: Int, handler: (Socket) -> Unit) {
        thread(isDaemon = true) {
            var server: ServerSocket? = null
            repeat(20) {
                if (server == null) {
                    server = runCatching {
                        ServerSocket().apply {
                            reuseAddress = true
                            bind(java.net.InetSocketAddress(port))
                        }
                    }.getOrNull()
                    if (server == null) Thread.sleep(100)
                }
            }
            val bound = server ?: return@thread
            synchronized(servers) { servers.add(bound) }
            val server2 = bound
            while (running) {
                val client = runCatching { server2.accept() }.getOrNull()
                    ?: break
                thread(isDaemon = true) {
                    runCatching { handler(client) }
                    runCatching { client.close() }
                }
            }
        }
    }

    /** Dial [host]:[port] through the live tunnel. */
    private fun dial(host: String, port: Int): Socket {
        val xrayPort = CoreState.socksPort
        if (CoreState.engine == CoreEngine.XRAY && xrayPort > 0) {
            val s = Socket("127.0.0.1", xrayPort)
            val out = s.getOutputStream()
            val inp = s.getInputStream()
            out.write(byteArrayOf(5, 1, 0)); out.flush()
            val hello = ByteArray(2); readFully(inp, hello)
            val hostBytes = host.toByteArray(Charsets.UTF_8)
            out.write(byteArrayOf(5, 1, 0, 3, hostBytes.size.toByte()))
            out.write(hostBytes)
            out.write(byteArrayOf((port shr 8).toByte(), port.toByte()))
            out.flush()
            val head = ByteArray(4); readFully(inp, head)
            val skip = when (head[3].toInt()) {
                1 -> 4
                3 -> inp.read()
                4 -> 16
                else -> 0
            }
            readFully(inp, ByteArray(skip + 2))
            if (head[1].toInt() != 0) {
                s.close(); throw java.io.IOException("tunnel dial failed")
            }
            return s
        }
        return Socket(host, port)
    }

    private fun readFully(inp: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = inp.read(buf, off, buf.size - off)
            if (n < 0) throw java.io.EOFException()
            off += n
        }
    }

    private fun pump(inp: InputStream, out: OutputStream, up: Boolean) {
        val buf = ByteArray(16384)
        while (true) {
            val n = inp.read(buf)
            if (n < 0) break
            out.write(buf, 0, n); out.flush()
            if (up) ShareStats.upBytes += n else ShareStats.downBytes += n
        }
    }

    private fun relay(a: Socket, b: Socket) {
        runCatching { a.tcpNoDelay = true }
        runCatching { b.tcpNoDelay = true }
        ShareStats.connections++
        val t = thread(isDaemon = true) {
            runCatching { pump(a.getInputStream(), b.getOutputStream(), true) }
            runCatching { b.shutdownOutput() }
        }
        runCatching { pump(b.getInputStream(), a.getOutputStream(), false) }
        runCatching { a.shutdownOutput() }
        t.join(2000)
        runCatching { b.close() }
    }

    private fun handleSocks(client: Socket) {
        val inp = client.getInputStream()
        val out = client.getOutputStream()
        val hello = ByteArray(2); readFully(inp, hello)
        readFully(inp, ByteArray(hello[1].toInt()))
        out.write(byteArrayOf(5, 0)); out.flush()
        val head = ByteArray(4); readFully(inp, head)
        val host = when (head[3].toInt()) {
            1 -> InetAddress.getByAddress(
                ByteArray(4).also { readFully(inp, it) }).hostAddress
            3 -> {
                val len = inp.read()
                String(ByteArray(len).also { readFully(inp, it) },
                    Charsets.UTF_8)
            }
            4 -> InetAddress.getByAddress(
                ByteArray(16).also { readFully(inp, it) }).hostAddress
            else -> return
        } ?: return
        val portBytes = ByteArray(2); readFully(inp, portBytes)
        val port = ((portBytes[0].toInt() and 0xFF) shl 8) or
            (portBytes[1].toInt() and 0xFF)
        if (head[1].toInt() != 1) {
            out.write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0)); return
        }
        val target = runCatching { dial(host, port) }.getOrNull()
        if (target == null) {
            out.write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0)); return
        }
        val bound = client.localAddress?.address
            ?.takeIf { it.size == 4 } ?: ByteArray(4)
        out.write(byteArrayOf(5, 0, 0, 1) + bound +
            byteArrayOf((client.localPort shr 8).toByte(),
                client.localPort.toByte()))
        out.flush()
        relay(client, target)
    }

    private fun readLineRaw(inp: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = inp.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 16384) break
        }
        return sb.toString()
    }

    private fun handleHttp(client: Socket) {
        val inp = client.getInputStream()
        val requestLine = readLineRaw(inp) ?: return
        val parts = requestLine.split(" ")
        if (parts.size < 2) return
        val headers = mutableListOf<String>()
        while (true) {
            val line = readLineRaw(inp) ?: break
            if (line.isEmpty()) break
            headers.add(line)
        }
        val out = client.getOutputStream()
        if (parts[0].equals("CONNECT", true)) {
            val hp = parts[1].substringBefore("/")
            val host = hp.substringBeforeLast(":")
            val port = hp.substringAfterLast(":").toIntOrNull() ?: 443
            val target = runCatching { dial(host, port) }.getOrNull()
            if (target == null) {
                out.write("HTTP/1.1 502 Bad Gateway\r\n\r\n"
                    .toByteArray()); return
            }
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n"
                .toByteArray()); out.flush()
            relay(client, target)
            return
        }
        val uri = runCatching { java.net.URI(parts[1]) }.getOrNull()
            ?: return
        val host = uri.host ?: return
        val port = if (uri.port > 0) uri.port else 80
        val target = runCatching { dial(host, port) }.getOrNull()
        if (target == null) {
            out.write("HTTP/1.1 502 Bad Gateway\r\n\r\n".toByteArray())
            return
        }
        val path = (uri.rawPath?.ifEmpty { "/" } ?: "/") +
            (uri.rawQuery?.let { "?$it" } ?: "")
        val tout = target.getOutputStream()
        tout.write("${parts[0]} $path HTTP/1.1\r\n".toByteArray())
        headers.filterNot {
            it.startsWith("Proxy-", true)
        }.forEach { tout.write("$it\r\n".toByteArray()) }
        tout.write("\r\n".toByteArray()); tout.flush()
        relay(client, target)
    }
}

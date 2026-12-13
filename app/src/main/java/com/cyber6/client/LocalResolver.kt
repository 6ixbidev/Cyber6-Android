package com.cyber6.client

import android.net.DnsResolver
import android.os.Build
import android.os.CancellationSignal
import io.nekohasekai.libbox.ExchangeContext
import io.nekohasekai.libbox.Func
import io.nekohasekai.libbox.LocalDNSTransport
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * "local" DNS transport for libbox, modelled on SFA's LocalResolver but
 * with plain threads/latches instead of coroutines:
 *  - API 29+: raw DNS via android.net.DnsResolver on the monitored
 *    default network.
 *  - lookup(): Network.getAllByName on the default network, filtered by
 *    address family — works on every supported API level.
 */
object LocalResolver : LocalDNSTransport {

    private val executor = Executors.newCachedThreadPool()

    override fun raw(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    override fun exchange(ctx: ExchangeContext, message: ByteArray) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            error("local DNS exchange requires Android 10+")
        }
        val network = DefaultNetworkMonitor.require()
        val latch = CountDownLatch(1)
        val signal = CancellationSignal()
        ctx.onCancel(object : Func {
            override fun invoke() {
                signal.cancel()
                latch.countDown()
            }
        })
        val callback = object : DnsResolver.Callback<ByteArray> {
            override fun onAnswer(answer: ByteArray, rcode: Int) {
                if (rcode == 0) ctx.rawSuccess(answer) else ctx.errorCode(rcode)
                latch.countDown()
            }

            override fun onError(error: DnsResolver.DnsException) {
                val cause = error.cause
                if (cause is android.system.ErrnoException) {
                    ctx.errnoCode(cause.errno)
                    latch.countDown()
                    return
                }
                latch.countDown()
                throw error
            }
        }
        DnsResolver.getInstance().rawQuery(
            network, message, DnsResolver.FLAG_NO_RETRY, executor, signal, callback
        )
        latch.await(30, TimeUnit.SECONDS)
    }

    override fun lookup(ctx: ExchangeContext, network: String, domain: String) {
        val net = DefaultNetworkMonitor.require()
        val addresses: Array<InetAddress> = net.getAllByName(domain)
        val want4 = network.endsWith("4")
        val want6 = network.endsWith("6")
        val filtered = addresses.filter {
            when {
                want4 -> it is Inet4Address
                want6 -> it is Inet6Address
                else -> true
            }
        }
        val result = (if (filtered.isEmpty()) addresses.toList() else filtered)
            .mapNotNull { it.hostAddress }
        if (result.isEmpty()) {
            ctx.errorCode(3) // NXDOMAIN
            return
        }
        ctx.success(result.joinToString("\n"))
    }
}

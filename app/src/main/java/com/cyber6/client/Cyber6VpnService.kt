package com.cyber6.client

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager.NameNotFoundException
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.IpPrefix
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.system.OsConstants
import android.util.Log
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.net.InetSocketAddress
import java.net.NetworkInterface
import io.nekohasekai.libbox.NetworkInterface as LibboxNetworkInterface
import io.nekohasekai.libbox.Notification as LibboxNotification

/**
 * Cyber6 VPN service (v0.4): a VpnService that also implements libbox's
 * PlatformInterface, following the SFA pattern (VPNService +
 * PlatformInterfaceWrapper) adapted to this AAR's API and to a
 * framework-only codebase (no AndroidX / coroutines).
 */
class Cyber6VpnService : VpnService(), PlatformInterface {

    private lateinit var runner: BoxRunner

    // v1.9.3: notification Pause/Resume + location line.
    @Volatile private var paused = false
    // v3.0.5: once stopping/destroyed, never re-post the
    // notification (MIUI kept the re-posted one after close).
    @Volatile private var notifAlive = false
    @Volatile private var notifLocation: String? = null
    @Volatile private var notifText: String = "Connecting…"
    @Volatile private var notifSpeedLine: String? = null
    @Volatile private var speedLoopRunning = false
    @Volatile private var speedLoopGeneration = 0

    fun onPaused() {
        stopSpeedLoop()
        paused = true
        ExternalState.setPaused(this, true)
        updateNotification("Paused — ${BoxRunner.profileName(this)}")
    }

    private val heartbeatArmed = AtomicBoolean(false)

    /**
     * v3.0.7: user removed the app task -> stop + cancel
     * notifications (Pause exempt). Never fires by itself:
     * background reclaim keeps the task in recents.
     */
    private fun armHeartbeat() {
        TaskGuardService.start(this)
        if (heartbeatArmed.compareAndSet(false, true)) {
            TaskHeartbeat.watch(this, heartbeatArmed, "sing-box") {
                onTaskGone()
            }
        }
    }

    private fun onTaskGone() {
        // v3.1.0: recents clear stops the tunnel only on
        // Xiaomi; Samsung/other OEMs keep the VPN up.
        if (!TaskRemovalPolicy.stopOnTaskRemoval()) {
            TaskDiag.log(this,
                "sing-box task gone: ignored on this OEM, VPN stays")
            return
        }
        if (paused) {
            TaskDiag.log(this, "sing-box task gone: paused, keeping")
            return
        }
        ExternalState.markIntentionalStop(this)
        disarmHeartbeat()
        stopSpeedLoop()
        notifAlive = false
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        VpnNotification.cancelAllStale(this)
        runner.stop()
        ExternalState.markDisconnected(this)
    }

    private fun disarmHeartbeat() {
        heartbeatArmed.set(false)
        TaskGuardService.stop(this)
    }

    private fun dismissPaused(startId: Int) {
        notifAlive = false
        disarmHeartbeat()
        paused = false
        ExternalState.setPaused(this, false)
        ExternalState.markDisconnected(this)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        VpnNotification.cancel(this)
        stopSelf(startId)
    }

    var systemProxyAvailable = false
    var systemProxyEnabled = false

    companion object {
        private const val TAG = "Cyber6VpnService"
        const val ACTION_START = "com.cyber6.client.action.START"
        const val ACTION_STOP = "com.cyber6.client.action.STOP"
        const val ACTION_PAUSE = "com.cyber6.client.action.PAUSE"
        const val ACTION_RESUME = "com.cyber6.client.action.RESUME"
        const val ACTION_LOCATION = "com.cyber6.client.action.LOCATION"
        const val ACTION_DISMISS_PAUSED =
            "com.cyber6.client.action.DISMISS_PAUSED"
        private const val CHANNEL_ID = "cyber6_vpn"
        private const val ALERT_CHANNEL_ID = "cyber6_alerts"
        private const val NOTIFICATION_ID = 1001
    }

    override fun onCreate() {
        super.onCreate()
        runner = BoxRunner(this, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                ExternalState.markIntentionalStop(this)
                disarmHeartbeat()
                stopSpeedLoop()
                if (paused) dismissPaused(startId) else {
                    notifAlive = false
                    stopSpeedLoop()
                    runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                    VpnNotification.cancel(this)
                    runner.stop()
                }
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                ExternalState.markIntentionalStop(this)
                stopSpeedLoop()
                if (!paused) runner.stop(pause = true)
                return START_NOT_STICKY
            }
            ACTION_RESUME -> {
                if (paused) {
                    paused = false
                    ExternalState.setPaused(this, false)
                    notifLocation = null
                    armHeartbeat()
                    startForegroundWithNotification("Connecting…")
                    runner.onStartCommand()
                }
                return START_NOT_STICKY
            }
            ACTION_LOCATION -> {
                notifLocation = intent.getStringExtra(
                    VpnNotification.EXTRA_LOCATION
                )
                if (!paused) updateNotification(notifText)
                return START_NOT_STICKY
            }
            ACTION_DISMISS_PAUSED -> {
                if (paused) dismissPaused(startId)
                return START_NOT_STICKY
            }
        }
        paused = false
        ExternalState.setPaused(this, false)
        notifLocation = null
        armHeartbeat()
        startForegroundWithNotification("Connecting…")
        runner.onStartCommand()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    override fun onTaskRemoved(rootIntent: Intent?) {
        // v3.0.7: user closed the app — no leftover
        // notification (Pause exempt).
        TaskDiag.log(this, "sing-box onTaskRemoved paused=$paused")
        onTaskGone()
        super.onTaskRemoved(rootIntent)
    }

    override fun onRevoke() {
        stopSpeedLoop()
        runner.stop()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopSpeedLoop()
        if (!paused) {
            notifAlive = false
            ExternalState.markDisconnected(this)
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            runCatching { notificationManager().cancel(NOTIFICATION_ID) }
            VpnNotification.cancelAllStale(this)
        }
        runner.onDestroy()
        super.onDestroy()
    }

    // ---------- foreground notification ----------

    private fun notificationManager(): NotificationManager =
        getSystemService(NotificationManager::class.java)

    private fun ensureChannel() {
        runCatching {
            notificationManager().cancel(1002)
            notificationManager().cancel(1003)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = notificationManager()
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Cyber6 VPN", NotificationManager.IMPORTANCE_LOW)
                )
            }
            if (nm.getNotificationChannel(ALERT_CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(ALERT_CHANNEL_ID, "Cyber6 alerts", NotificationManager.IMPORTANCE_HIGH)
                )
            }
        }
    }

    private fun buildNotification(text: String): Notification {
        ensureChannel()
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, Cyber6VpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val pauseResumeIntent = PendingIntent.getService(
            this, 2,
            Intent(this, Cyber6VpnService::class.java).setAction(
                if (paused) ACTION_RESUME else ACTION_PAUSE
            ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val switchIntent = PendingIntent.getActivity(
            this, 3,
            Intent(this, SwitchActivity::class.java)
                .setFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return VpnNotification.build(
            this, CHANNEL_ID, text, notifLocation,
            CoreState.startedAtMillis, paused,
            openIntent, pauseResumeIntent, stopIntent,
            if (ProfileStore.load(this)
                    .firstOrNull { it.id == BoxRunner.profileId(this) }
                    ?.badge in ProfileBadges.WG
            ) null else switchIntent,
            notifSpeedLine
        )
    }

    private fun startForegroundWithNotification(text: String) {
        notifAlive = true
        val notification = buildNotification(text)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "typed startForeground failed (${e.message}), retrying untyped")
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    fun updateNotification(text: String) {
        if (!notifAlive && !paused) return
        notifText = text
        if (text.startsWith("Connected")) startSpeedLoop() else stopSpeedLoop()
        runCatching { notificationManager().notify(NOTIFICATION_ID, buildNotification(text)) }
    }

    private fun stopSpeedLoop() {
        speedLoopRunning = false
        speedLoopGeneration++
        notifSpeedLine = null
    }

    private fun startSpeedLoop() {
        if (speedLoopRunning) return
        speedLoopRunning = true
        val generation = ++speedLoopGeneration
        Thread {
            while (notifAlive && speedLoopRunning && generation == speedLoopGeneration && !paused &&
                CoreState.status == CoreState.Status.STARTED &&
                notifText.startsWith("Connected")
            ) {
                val snap = TrafficMonitor.snapshot
                notifSpeedLine = VpnNotification.speedLine(snap.downRate, snap.upRate)
                ExternalState.saveLive(
                    this, snap.downRate, snap.upRate,
                    snap.downTotal, snap.upTotal
                )
                if (notifAlive && speedLoopRunning && generation == speedLoopGeneration && !paused &&
                    CoreState.status == CoreState.Status.STARTED &&
                    notifText.startsWith("Connected")
                ) {
                    runCatching {
                        if (FeatureStore.shouldRefreshNotification(this)) notificationManager().notify(NOTIFICATION_ID, buildNotification(notifText))
                    }
                }
                try { Thread.sleep(1000) } catch (e: InterruptedException) { break }
            }
            if (generation == speedLoopGeneration) speedLoopRunning = false
        }.start()
    }

    // ---------- PlatformInterface ----------

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        protect(fd)
    }

    override fun openTun(options: TunOptions): Int {
        if (prepare(this) != null) error("android: missing vpn permission")

        val builder = Builder()
            .setSession("Cyber6")
            .setMtu(options.mtu)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        val inet4Address = options.inet4Address
        while (inet4Address.hasNext()) {
            val address = inet4Address.next()
            builder.addAddress(address.address(), address.prefix())
        }
        val inet6Address = options.inet6Address
        while (inet6Address.hasNext()) {
            val address = inet6Address.next()
            builder.addAddress(address.address(), address.prefix())
        }

        if (options.autoRoute) {
            // lx 1.14 core: dnsServerAddress is a StringIterator
            // (it was a StringBox in the 1.13 AAR).
            runCatching { options.dnsServerAddress }
                .getOrNull()
                ?.let { servers ->
                    while (servers.hasNext()) {
                        val server = servers.next()
                        if (server.isNotBlank()) builder.addDnsServer(server)
                    }
                }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val inet4RouteAddress = options.inet4RouteAddress
                if (inet4RouteAddress.hasNext()) {
                    while (inet4RouteAddress.hasNext()) {
                        val route = inet4RouteAddress.next()
                        builder.addRoute(IpPrefix(InetAddress.getByName(route.address()), route.prefix()))
                    }
                } else if (options.inet4Address.hasNext()) {
                    builder.addRoute("0.0.0.0", 0)
                }
                val inet6RouteAddress = options.inet6RouteAddress
                if (inet6RouteAddress.hasNext()) {
                    while (inet6RouteAddress.hasNext()) {
                        val route = inet6RouteAddress.next()
                        builder.addRoute(IpPrefix(InetAddress.getByName(route.address()), route.prefix()))
                    }
                } else if (options.inet6Address.hasNext()) {
                    builder.addRoute("::", 0)
                }
                val inet4Exclude = options.inet4RouteExcludeAddress
                while (inet4Exclude.hasNext()) {
                    val route = inet4Exclude.next()
                    builder.excludeRoute(IpPrefix(InetAddress.getByName(route.address()), route.prefix()))
                }
                val inet6Exclude = options.inet6RouteExcludeAddress
                while (inet6Exclude.hasNext()) {
                    val route = inet6Exclude.next()
                    builder.excludeRoute(IpPrefix(InetAddress.getByName(route.address()), route.prefix()))
                }
            } else {
                val inet4Range = options.inet4RouteRange
                while (inet4Range.hasNext()) {
                    val route = inet4Range.next()
                    builder.addRoute(route.address(), route.prefix())
                }
                val inet6Range = options.inet6RouteRange
                while (inet6Range.hasNext()) {
                    val route = inet6Range.next()
                    builder.addRoute(route.address(), route.prefix())
                }
            }

            val includePackage = options.includePackage
            while (includePackage.hasNext()) {
                try {
                    builder.addAllowedApplication(includePackage.next())
                } catch (e: NameNotFoundException) {
                    Log.e(TAG, "addAllowedApplication failed", e)
                }
            }
            val excludePackage = options.excludePackage
            while (excludePackage.hasNext()) {
                try {
                    builder.addDisallowedApplication(excludePackage.next())
                } catch (e: NameNotFoundException) {
                    Log.e(TAG, "addDisallowedApplication failed", e)
                }
            }
        }

        if (options.isHTTPProxyEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Our generated configs never enable the system proxy, but
            // honour the flag if the core ever sets it.
            systemProxyAvailable = true
            systemProxyEnabled = false
        } else {
            systemProxyAvailable = false
            systemProxyEnabled = false
        }

        val pfd = builder.establish()
            ?: error("android: the application is not prepared or is revoked")
        runner.tunFd = pfd
        return pfd.fd
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        DefaultNetworkMonitor.setListener(listener)
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        DefaultNetworkMonitor.setListener(null)
    }

    override fun getInterfaces(): NetworkInterfaceIterator {
        val networks = Cyber6App.connectivity.allNetworks
        val javaInterfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        val interfaces = mutableListOf<LibboxNetworkInterface>()
        for (network in networks) {
            val linkProperties = Cyber6App.connectivity.getLinkProperties(network) ?: continue
            val capabilities = Cyber6App.connectivity.getNetworkCapabilities(network) ?: continue
            val javaInterface = javaInterfaces.find { it.name == linkProperties.interfaceName } ?: continue
            val boxInterface = LibboxNetworkInterface()
            boxInterface.name = linkProperties.interfaceName
            boxInterface.dnsServer = StringArray(
                linkProperties.dnsServers.mapNotNull { it.hostAddress }.iterator()
            )
            boxInterface.type = when {
                capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ->
                    io.nekohasekai.libbox.Libbox.InterfaceTypeWIFI
                capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) ->
                    io.nekohasekai.libbox.Libbox.InterfaceTypeCellular
                capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) ->
                    io.nekohasekai.libbox.Libbox.InterfaceTypeEthernet
                else -> io.nekohasekai.libbox.Libbox.InterfaceTypeOther
            }
            boxInterface.index = javaInterface.index
            runCatching { boxInterface.mtu = javaInterface.mtu }
            boxInterface.addresses = StringArray(
                javaInterface.interfaceAddresses.map { it.toPrefix() }.iterator()
            )
            var flags = 0
            if (capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                flags = flags or OsConstants.IFF_UP or OsConstants.IFF_RUNNING
            }
            if (javaInterface.isLoopback) flags = flags or OsConstants.IFF_LOOPBACK
            if (javaInterface.isPointToPoint) flags = flags or OsConstants.IFF_POINTOPOINT
            if (javaInterface.supportsMulticast()) flags = flags or OsConstants.IFF_MULTICAST
            boxInterface.flags = flags
            boxInterface.metered =
                !capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            interfaces.add(boxInterface)
        }
        return InterfaceArray(interfaces.iterator())
    }

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int
    ): ConnectionOwner {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            error("android: findConnectionOwner requires Android 10+")
        }
        val uid = Cyber6App.connectivity.getConnectionOwnerUid(
            ipProtocol,
            InetSocketAddress(sourceAddress, sourcePort),
            InetSocketAddress(destinationAddress, destinationPort)
        )
        if (uid == android.os.Process.INVALID_UID) error("android: connection owner not found")
        val owner = ConnectionOwner()
        owner.userId = uid
        val packages = packageManager.getPackagesForUid(uid)
        owner.userName = packages?.firstOrNull() ?: ""
        owner.setAndroidPackageNames(StringArray(packages?.toList()?.iterator() ?: emptyList<String>().iterator()))
        return owner
    }

    override fun localDNSTransport(): LocalDNSTransport = LocalResolver

    override fun readWIFIState(): WIFIState? {
        return try {
            @Suppress("DEPRECATION")
            val wifiInfo = Cyber6App.wifiManager.connectionInfo ?: return null
            var ssid = wifiInfo.ssid ?: return null
            if (ssid == "<unknown ssid>") return WIFIState("", "")
            if (ssid.startsWith("\"") && ssid.endsWith("\"")) {
                ssid = ssid.substring(1, ssid.length - 1)
            }
            WIFIState(ssid, wifiInfo.bssid ?: "")
        } catch (e: Exception) {
            null
        }
    }

    override fun sendNotification(notification: LibboxNotification) {
        ensureChannel()
        val builder = Notification.Builder(this, ALERT_CHANNEL_ID)
            .setContentTitle(notification.title)
            .setContentText(notification.body)
            .setSmallIcon(R.drawable.ic_stat_cyber6)
            .setAutoCancel(true)
        if (!notification.subtitle.isNullOrBlank()) {
            builder.setContentInfo(notification.subtitle)
        }
        runCatching {
            notificationManager().notify(notification.identifier, notification.typeID, builder.build())
        }
    }

    // NOTE (lx 1.14 core): systemCertificates() and useProcFS() are gone
    // from PlatformInterface — the core now reads the Android CA store
    // natively (common/certificate/system_android.go), so there is no
    // platform callback to implement any more.

    override fun includeAllNetworks(): Boolean = false

    override fun underNetworkExtension(): Boolean = false

    override fun clearDNSCache() {}

    // ---------- PlatformInterface additions in the lx 1.14 core ----------
    // Cyber6 is a plain VPN client: no root, no platform shell, no
    // bridge. The shell/bridge methods are therefore honest stubs in
    // the same shape SFA uses when root is unavailable — the core only
    // calls them when the corresponding usePlatform*() returns true.

    override fun cancelNotification(identifier: String, typeID: Int) {
        runCatching { notificationManager().cancel(identifier, typeID) }
    }

    override fun usePlatformShell(): Boolean = false

    override fun checkPlatformShell() {
        error("platform shell is not available in Cyber6")
    }

    override fun openShellSession(
        user: PlatformUser?,
        command: String?,
        environ: StringIterator?,
        term: String?,
        rows: Int,
        cols: Int
    ): ShellSession {
        error("platform shell is not supported in Cyber6")
    }

    override fun readSystemSSHHostKey(): String {
        error("not supported")
    }

    override fun lookupSFTPServer(): String {
        error("not supported")
    }

    override fun lookupUser(username: String?): PlatformUser {
        error("not supported")
    }

    override fun tailscaleHostname(): String =
        android.provider.Settings.Global.getString(contentResolver, android.provider.Settings.Global.DEVICE_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: "${Build.MANUFACTURER} ${Build.MODEL}"

    override fun usePlatformBridge(): Boolean = false

    override fun createBridge(options: BridgeOptions?): BridgeSession {
        error("platform bridge is not supported in Cyber6")
    }

    override fun registerMyInterface(name: String?) {}

    override fun startNeighborMonitor(listener: NeighborUpdateListener?) {}

    override fun closeNeighborMonitor(listener: NeighborUpdateListener?) {}

    // Keep referenced so the handler type is visibly wired like SFA's.
    @Suppress("unused")
    private fun systemProxyStatus(): SystemProxyStatus = runner.getSystemProxyStatus()
}

class StringArray(private val iterator: Iterator<String>) : StringIterator {
    override fun len(): Int = 0 // not used by the core (same as SFA)
    override fun hasNext(): Boolean = iterator.hasNext()
    override fun next(): String = iterator.next()
}

class InterfaceArray(private val iterator: Iterator<LibboxNetworkInterface>) : NetworkInterfaceIterator {
    override fun hasNext(): Boolean = iterator.hasNext()
    override fun next(): LibboxNetworkInterface = iterator.next()
}

fun StringIterator.toKotlinList(): List<String> {
    val out = mutableListOf<String>()
    while (hasNext()) out.add(next())
    return out
}

private fun java.net.InterfaceAddress.toPrefix(): String =
    if (address is java.net.Inet6Address) {
        "${java.net.Inet6Address.getByAddress(address.address).hostAddress}/$networkPrefixLength"
    } else {
        "${address.hostAddress}/$networkPrefixLength"
    }

package com.simplevpn.xray

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.IpPrefix
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.StrictMode
import android.util.Log
import androidx.core.app.NotificationCompat
import hev.htproxy.TProxyService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.io.File
import java.net.InetAddress
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

class XrayVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val isBusy = AtomicBoolean(false)

    @Volatile
    private var vpnInterface: ParcelFileDescriptor? = null

    @Volatile
    private var coreController: CoreController? = null

    @Volatile
    private var tunnelStarted = false

    private var statsJob: Job? = null
    private var geoIpJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        val policy = StrictMode.ThreadPolicy.Builder().permitAll().build()
        StrictMode.setThreadPolicy(policy)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                disconnectAsync()
                return START_NOT_STICKY
            }

            ACTION_CONNECT, null, SERVICE_INTERFACE -> {
                val profileId = intent?.getStringExtra(EXTRA_PROFILE_ID)
                val profileStore = ProfileStore(this)
                val profile = if (!profileId.isNullOrBlank()) {
                    profileStore.getProfiles().firstOrNull { it.id == profileId }
                } else {
                    profileStore.getSelectedProfile()
                }

                if (profile == null) {
                    VpnStateHolder.reset("Сначала добавьте ссылку vless://")
                    stopSelf()
                    return START_NOT_STICKY
                }

                startForegroundWithNotification(
                    title = getString(R.string.app_name),
                    text = "Подключение к ${profile.displayName}..."
                )
                connectAsync(profile)
                return START_STICKY
            }

            else -> return START_NOT_STICKY
        }
    }

    private fun connectAsync(profile: VlessProfile) {
        if (!isBusy.compareAndSet(false, true)) {
            Log.w(TAG, "Service transition already in progress")
            return
        }

        serviceScope.launch {
            try {
                // Clean up any existing session before starting a new one
                stopEngineInternal()

                VpnStateHolder.update {
                    VpnUiState(
                        state = ConnectionState.CONNECTING,
                        activeProfileId = profile.id,
                        activeProfileName = profile.displayName
                    )
                }

                if (prepare(this@XrayVpnService) != null) {
                    throw IllegalStateException("Нет разрешения на создание VPN-подключения")
                }

                XrayCoreHelper.ensureInitialized(applicationContext)

                val socksPort = XrayCoreHelper.findFreeLocalPort()
                val socksUser = randomHex(8)
                val socksPass = randomHex(12)

                val configJson = XrayConfigBuilder.buildVpnConfig(
                    profile = profile,
                    socksPort = socksPort,
                    socksUser = socksUser,
                    socksPass = socksPass
                )

                val controller = Libv2ray.newCoreController(object : CoreCallbackHandler {
                    override fun startup(): Long = 0L

                    override fun shutdown(): Long = 0L

                    override fun onEmitStatus(code: Long, message: String?): Long {
                        Log.d(TAG, "Xray status ($code): $message")
                        return 0L
                    }
                })
                coreController = controller
                controller.startLoop(configJson, 0)

                val pfd = establishVpnInterface(profile.displayName)
                vpnInterface = pfd

                val hevConfigFile = writeHevConfig(
                    socksPort = socksPort,
                    socksUser = socksUser,
                    socksPass = socksPass
                )

                val started = TProxyService.TProxyStartService(hevConfigFile.absolutePath, pfd.fd)
                if (!started) {
                    throw IllegalStateException("Не удалось запустить TUN-туннель")
                }
                tunnelStarted = true

                val now = System.currentTimeMillis()
                VpnStateHolder.update {
                    VpnUiState(
                        state = ConnectionState.CONNECTED,
                        activeProfileId = profile.id,
                        activeProfileName = profile.displayName,
                        connectedSinceMs = now,
                        exitIpLoading = true
                    )
                }

                updateNotification(
                    title = "VPN подключён",
                    text = "${profile.displayName} (${profile.address}:${profile.port})"
                )

                startStatsPolling()
                startGeoIpLookup(profile, socksPort, socksUser, socksPass)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start VPN", e)
                stopEngineInternal()
                val errorText = e.message?.takeIf { it.isNotBlank() } ?: "Ошибка подключения"
                VpnStateHolder.reset(errorMessage = errorText)
                stopForegroundCompat()
                stopSelf()
            } finally {
                isBusy.set(false)
            }
        }
    }

    private fun disconnectAsync() {
        if (!isBusy.compareAndSet(false, true)) {
            Log.w(TAG, "Service transition already in progress during disconnect")
            return
        }

        serviceScope.launch {
            try {
                VpnStateHolder.update {
                    it.copy(state = ConnectionState.DISCONNECTING, errorMessage = null)
                }
                stopEngineInternal()
                VpnStateHolder.reset()
            } catch (e: Exception) {
                Log.e(TAG, "Error stopping VPN", e)
                VpnStateHolder.reset(errorMessage = e.message)
            } finally {
                isBusy.set(false)
                stopForegroundCompat()
                stopSelf()
            }
        }
    }

    private fun stopEngineInternal() {
        statsJob?.cancel()
        statsJob = null
        geoIpJob?.cancel()
        geoIpJob = null

        if (tunnelStarted) {
            try {
                TProxyService.TProxyStopService()
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping hev-socks5-tunnel", e)
            }
            tunnelStarted = false
        }

        vpnInterface?.let { pfd ->
            try {
                pfd.close()
            } catch (e: Exception) {
                Log.w(TAG, "Error closing VPN interface", e)
            }
            vpnInterface = null
        }

        coreController?.let { controller ->
            try {
                if (controller.isRunning) {
                    controller.stopLoop()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping Xray core", e)
            }
            coreController = null
        }
    }

    private fun establishVpnInterface(sessionName: String): ParcelFileDescriptor {
        val builder = Builder()
            .setSession(sessionName.ifBlank { getString(R.string.app_name) })
            .setMtu(VPN_MTU)
            .addAddress(VPN_CLIENT_IPV4, 30)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("1.1.1.1")
            .addDnsServer("8.8.8.8")

        // Exclude local/private subnets on Android 13+ so LAN devices remain reachable
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val lanPrefixes = listOf(
                "10.0.0.0" to 8,
                "172.16.0.0" to 12,
                "192.168.0.0" to 16,
                "127.0.0.0" to 8,
                "169.254.0.0" to 16
            )
            lanPrefixes.forEach { (addr, prefixLen) ->
                try {
                    builder.excludeRoute(IpPrefix(InetAddress.getByName(addr), prefixLen))
                } catch (_: Exception) {
                    // Safe fallback: Xray routing rule also forwards private ranges directly
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        // Prevent our own Xray outbound traffic from looping back into the TUN device
        try {
            builder.addDisallowedApplication(packageName)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to exclude self package", e)
        }

        return builder.establish()
            ?: throw IllegalStateException("Система отказала в создании VPN-интерфейса")
    }

    private fun writeHevConfig(socksPort: Int, socksUser: String, socksPass: String): File {
        val yaml = buildString {
            appendLine("tunnel:")
            appendLine("  mtu: $VPN_MTU")
            appendLine("  ipv4: $VPN_CLIENT_IPV4")
            appendLine("socks5:")
            appendLine("  port: $socksPort")
            appendLine("  address: ${XrayConfigBuilder.LOOPBACK}")
            appendLine("  udp: 'udp'")
            appendLine("  username: '$socksUser'")
            appendLine("  password: '$socksPass'")
            appendLine("misc:")
            appendLine("  tcp-read-write-timeout: 300000")
            appendLine("  udp-read-write-timeout: 60000")
            appendLine("  log-level: warn")
        }
        return File(filesDir, "hev-socks5-tunnel.yaml").apply {
            writeText(yaml)
        }
    }

    private fun startStatsPolling() {
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            while (isActive && tunnelStarted) {
                try {
                    val stats = TProxyService.TProxyGetStats()
                    if (stats != null && stats.size >= 4) {
                        val txBytes = stats[1]
                        val rxBytes = stats[3]
                        VpnStateHolder.update {
                            if (it.state == ConnectionState.CONNECTED) {
                                it.copy(txBytes = txBytes, rxBytes = rxBytes)
                            } else {
                                it
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Ignore transient JNI stats read failures
                }
                delay(1000L)
            }
        }
    }

    private fun startGeoIpLookup(
        profile: VlessProfile,
        socksPort: Int,
        socksUser: String,
        socksPass: String
    ) {
        geoIpJob?.cancel()
        geoIpJob = serviceScope.launch {
            var info: GeoIpInfo? = null
            for (attempt in 0..1) {
                if (!isActive) return@launch
                if (attempt > 0) delay(1500L)
                info = ExitGeoIpLookup.lookupThroughSocks(
                    socksHost = XrayConfigBuilder.LOOPBACK,
                    socksPort = socksPort,
                    socksUser = socksUser,
                    socksPass = socksPass,
                    serverAddress = profile.address
                )
                if (info != null && !info.countryCode.isNullOrBlank()) break
            }

            if (!isActive) return@launch
            VpnStateHolder.update {
                if (it.state == ConnectionState.CONNECTED && it.activeProfileId == profile.id) {
                    it.copy(
                        exitIp = info?.ip,
                        exitCountryCode = info?.countryCode,
                        exitCountryName = info?.countryName,
                        exitIpLoading = false
                    )
                } else {
                    it
                }
            }

            if (info != null) {
                val flag = info.flagEmoji
                val label = if (flag.isNotEmpty()) "$flag ${info.ip}" else info.ip
                if (VpnStateHolder.uiState.value.state == ConnectionState.CONNECTED &&
                    VpnStateHolder.uiState.value.activeProfileId == profile.id
                ) {
                    updateNotification(
                        title = "VPN подключён",
                        text = "${profile.displayName} • $label"
                    )
                }
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Статус VPN",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Показывает текущее состояние VPN-подключения"
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(title: String, text: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val disconnectIntent = Intent(this, XrayVpnService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val disconnectPendingIntent = PendingIntent.getService(
            this,
            1,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield_vpn)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentPendingIntent)
            .addAction(
                R.drawable.ic_power,
                "Отключить",
                disconnectPendingIntent
            )
            .build()
    }

    private fun startForegroundWithNotification(title: String, text: String) {
        val notification = buildNotification(title, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(title: String, text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.notify(NOTIFICATION_ID, buildNotification(title, text))
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    override fun onRevoke() {
        super.onRevoke()
        disconnectAsync()
    }

    override fun onDestroy() {
        stopEngineInternal()
        if (VpnStateHolder.uiState.value.state == ConnectionState.CONNECTED ||
            VpnStateHolder.uiState.value.state == ConnectionState.CONNECTING
        ) {
            VpnStateHolder.reset()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun randomHex(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val TAG = "XrayVpnService"
        private const val CHANNEL_ID = "xray_vpn_status"
        private const val NOTIFICATION_ID = 1001
        private const val VPN_MTU = 1500
        private const val VPN_CLIENT_IPV4 = "10.0.0.2"

        const val ACTION_CONNECT = "com.simplevpn.xray.ACTION_CONNECT"
        const val ACTION_DISCONNECT = "com.simplevpn.xray.ACTION_DISCONNECT"
        const val EXTRA_PROFILE_ID = "extra_profile_id"

        fun connect(context: Context, profileId: String) {
            val intent = Intent(context, XrayVpnService::class.java).apply {
                action = ACTION_CONNECT
                putExtra(EXTRA_PROFILE_ID, profileId)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun disconnect(context: Context) {
            val intent = Intent(context, XrayVpnService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            context.startService(intent)
        }
    }
}

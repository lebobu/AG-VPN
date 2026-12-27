package com.simplevpn.xray

import android.content.Context
import android.provider.Settings
import go.Seq
import libv2ray.Libv2ray
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

object XrayCoreHelper {

    private const val DELAY_TEST_URL = "https://www.gstatic.com/generate_204"
    private val initialized = AtomicBoolean(false)

    fun ensureInitialized(context: Context) {
        if (initialized.compareAndSet(false, true)) {
            try {
                val appContext = context.applicationContext
                Seq.setContext(appContext)
                val assetPath = appContext.filesDir.absolutePath
                val deviceKey = buildXudpKey(appContext)
                Libv2ray.initCoreEnv(assetPath, deviceKey)
            } catch (e: Exception) {
                initialized.set(false)
                throw e
            }
        }
    }

    fun getCoreVersion(): String {
        return try {
            Libv2ray.checkVersionX()
        } catch (_: Exception) {
            "Xray-core"
        }
    }

    fun measureDelay(context: Context, profile: VlessProfile): Result<Long> {
        return try {
            ensureInitialized(context)
            val configJson = XrayConfigBuilder.buildDelayTestConfig(profile)
            val delay = Libv2ray.measureOutboundDelay(configJson, DELAY_TEST_URL)
            if (delay >= 0) {
                Result.success(delay)
            } else {
                Result.failure(IllegalStateException("Сервер не ответил"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun findFreeLocalPort(preferred: Int = XrayConfigBuilder.DEFAULT_SOCKS_PORT): Int {
        return try {
            ServerSocket(preferred).use { it.localPort }
        } catch (_: Exception) {
            try {
                ServerSocket(0).use { it.localPort }
            } catch (_: Exception) {
                preferred
            }
        }
    }

    private fun buildXudpKey(context: Context): String {
        val raw = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            ?: context.packageName
        return encodeXudpKey(raw)
    }

    internal fun encodeXudpKey(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }
}

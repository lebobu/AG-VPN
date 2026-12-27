package com.simplevpn.xray

import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.Locale
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class GeoIpInfo(
    val ip: String,
    val countryCode: String?,
    val countryName: String?
) {
    val flagEmoji: String
        get() = ExitGeoIpLookup.countryCodeToFlag(countryCode)
}

object ExitGeoIpLookup {

    private const val TAG = "ExitGeoIpLookup"
    private const val TIMEOUT_MS = 6000

    /**
     * Queries the VPN exit IP and GeoIP country through the local Xray SOCKS5 inbound
     * (so it bypasses VpnService.addDisallowedApplication and returns the real VPN exit IP).
     * Falls back to resolving the server hostname and looking up GeoIP for that IP only.
     */
    fun lookupThroughSocks(
        socksHost: String,
        socksPort: Int,
        socksUser: String,
        socksPass: String,
        serverAddress: String
    ): GeoIpInfo? {
        // Primary: through the active VLESS tunnel
        lookupViaSocksHttp(
            socksHost, socksPort, socksUser, socksPass,
            host = "ip-api.com",
            port = 80,
            path = "/json/?fields=status,countryCode,country,query",
            useTls = false
        )?.let { parseIpApi(it) }?.let { return it }

        lookupViaSocksHttp(
            socksHost, socksPort, socksUser, socksPass,
            host = "ipwho.is",
            port = 443,
            path = "/",
            useTls = true
        )?.let { parseIpWhoIs(it) }?.let { return it }

        lookupViaSocksHttp(
            socksHost, socksPort, socksUser, socksPass,
            host = "api.ip.sb",
            port = 443,
            path = "/geoip",
            useTls = true
        )?.let { parseIpSb(it) }?.let { return it }

        // Fallback: look up the configured server IP directly (never queries the user's own IP)
        return lookupServerAddressDirect(serverAddress)
    }

    private fun lookupServerAddressDirect(serverAddress: String): GeoIpInfo? {
        val resolvedIp = try {
            InetAddress.getByName(serverAddress).hostAddress
        } catch (e: Exception) {
            Log.w(TAG, "Failed to resolve server address $serverAddress", e)
            return null
        } ?: return null

        val body = try {
            val conn = (URL("http://ip-api.com/json/$resolvedIp?fields=status,countryCode,country,query")
                .openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("User-Agent", "SicuroVPN")
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: Exception) {
            Log.w(TAG, "Direct GeoIP lookup failed for $resolvedIp", e)
            null
        }

        return body?.let { parseIpApi(it) } ?: GeoIpInfo(
            ip = resolvedIp,
            countryCode = null,
            countryName = null
        )
    }

    internal fun parseIpApi(jsonText: String): GeoIpInfo? {
        return try {
            val obj = JSONObject(jsonText)
            if (obj.optString("status") != "success") return null
            val ip = obj.optString("query").trim()
            if (ip.isEmpty()) return null
            GeoIpInfo(
                ip = ip,
                countryCode = obj.optString("countryCode").takeIf { it.isNotBlank() },
                countryName = obj.optString("country").takeIf { it.isNotBlank() }
            )
        } catch (_: Exception) {
            null
        }
    }

    internal fun parseIpWhoIs(jsonText: String): GeoIpInfo? {
        return try {
            val obj = JSONObject(jsonText)
            if (obj.has("success") && !obj.optBoolean("success", true)) return null
            val ip = obj.optString("ip").trim()
            if (ip.isEmpty()) return null
            GeoIpInfo(
                ip = ip,
                countryCode = obj.optString("country_code").takeIf { it.isNotBlank() },
                countryName = obj.optString("country").takeIf { it.isNotBlank() }
            )
        } catch (_: Exception) {
            null
        }
    }

    internal fun parseIpSb(jsonText: String): GeoIpInfo? {
        return try {
            val obj = JSONObject(jsonText)
            val ip = obj.optString("ip").trim()
            if (ip.isEmpty()) return null
            GeoIpInfo(
                ip = ip,
                countryCode = obj.optString("country_code").takeIf { it.isNotBlank() },
                countryName = obj.optString("country").takeIf { it.isNotBlank() }
            )
        } catch (_: Exception) {
            null
        }
    }

    internal fun countryCodeToFlag(countryCode: String?): String {
        val code = countryCode?.trim()?.uppercase(Locale.US) ?: return ""
        if (code.length != 2 || code.any { it !in 'A'..'Z' }) return ""
        val first = Character.codePointAt(code, 0) - 'A'.code + 0x1F1E6
        val second = Character.codePointAt(code, 1) - 'A'.code + 0x1F1E6
        return String(Character.toChars(first)) + String(Character.toChars(second))
    }

    private fun lookupViaSocksHttp(
        socksHost: String,
        socksPort: Int,
        socksUser: String,
        socksPass: String,
        host: String,
        port: Int,
        path: String,
        useTls: Boolean
    ): String? {
        var rawSocket: Socket? = null
        var activeSocket: Socket? = null
        return try {
            rawSocket = Socket()
            rawSocket.soTimeout = TIMEOUT_MS
            rawSocket.connect(InetSocketAddress(socksHost, socksPort), TIMEOUT_MS)
            socks5Connect(rawSocket, socksUser, socksPass, host, port)

            activeSocket = if (useTls) {
                val tlsFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                (tlsFactory.createSocket(rawSocket, host, port, true) as SSLSocket).apply {
                    soTimeout = TIMEOUT_MS
                    startHandshake()
                }
            } else {
                rawSocket
            }

            val req = buildString {
                append("GET ").append(path).append(" HTTP/1.1\r\n")
                append("Host: ").append(host).append("\r\n")
                append("Accept: application/json\r\n")
                append("User-Agent: SicuroVPN\r\n")
                append("Connection: close\r\n\r\n")
            }
            val out = activeSocket.getOutputStream()
            out.write(req.toByteArray(Charsets.US_ASCII))
            out.flush()

            val responseBytes = readAll(BufferedInputStream(activeSocket.getInputStream()))
            extractHttpBody(responseBytes)
        } catch (e: Exception) {
            Log.d(TAG, "GeoIP lookup via SOCKS failed for $host: ${e.message}")
            null
        } finally {
            try {
                activeSocket?.close()
            } catch (_: Exception) {
            }
            try {
                if (rawSocket !== activeSocket) rawSocket?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun socks5Connect(
        socket: Socket,
        user: String,
        pass: String,
        targetHost: String,
        targetPort: Int
    ) {
        val out = socket.getOutputStream()
        val input = socket.getInputStream()

        val useAuth = user.isNotEmpty() && pass.isNotEmpty()
        if (useAuth) {
            out.write(byteArrayOf(0x05, 0x01, 0x02))
        } else {
            out.write(byteArrayOf(0x05, 0x01, 0x00))
        }
        out.flush()

        val greetingReply = readFully(input, 2)
        if (greetingReply[0].toInt() != 0x05) {
            throw IllegalStateException("Invalid SOCKS5 version")
        }

        val method = greetingReply[1].toInt() and 0xFF
        if (method == 0x02) {
            val u = user.toByteArray(Charsets.UTF_8)
            val p = pass.toByteArray(Charsets.UTF_8)
            val authReq = ByteArray(3 + u.size + p.size)
            authReq[0] = 0x01
            authReq[1] = u.size.toByte()
            System.arraycopy(u, 0, authReq, 2, u.size)
            authReq[2 + u.size] = p.size.toByte()
            System.arraycopy(p, 0, authReq, 3 + u.size, p.size)
            out.write(authReq)
            out.flush()

            val authReply = readFully(input, 2)
            if (authReply[1].toInt() != 0x00) {
                throw IllegalStateException("SOCKS5 authentication failed")
            }
        } else if (method != 0x00) {
            throw IllegalStateException("Unsupported SOCKS5 auth method: $method")
        }

        val hostBytes = targetHost.toByteArray(Charsets.US_ASCII)
        val req = ByteArray(7 + hostBytes.size)
        req[0] = 0x05 // VER
        req[1] = 0x01 // CMD = CONNECT
        req[2] = 0x00 // RSV
        req[3] = 0x03 // ATYP = DOMAINNAME
        req[4] = hostBytes.size.toByte()
        System.arraycopy(hostBytes, 0, req, 5, hostBytes.size)
        req[5 + hostBytes.size] = ((targetPort shr 8) and 0xFF).toByte()
        req[6 + hostBytes.size] = (targetPort and 0xFF).toByte()
        out.write(req)
        out.flush()

        val respHeader = readFully(input, 4)
        if (respHeader[0].toInt() != 0x05 || respHeader[1].toInt() != 0x00) {
            throw IllegalStateException("SOCKS5 connect failed: ${respHeader[1].toInt() and 0xFF}")
        }
        when (respHeader[3].toInt() and 0xFF) {
            0x01 -> readFully(input, 6) // IPv4 (4) + port (2)
            0x03 -> {
                val len = readFully(input, 1)[0].toInt() and 0xFF
                readFully(input, len + 2)
            }
            0x04 -> readFully(input, 18) // IPv6 (16) + port (2)
            else -> throw IllegalStateException("Unknown SOCKS5 address type")
        }
    }

    private fun readFully(input: java.io.InputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buf, offset, length - offset)
            if (read < 0) throw IllegalStateException("Unexpected EOF from SOCKS5")
            offset += read
        }
        return buf
    }

    private fun readAll(input: BufferedInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(2048)
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            out.write(buf, 0, read)
            if (out.size() > 64 * 1024) break // Safety cap for GeoIP JSON
        }
        return out.toByteArray()
    }

    internal fun extractHttpBody(responseBytes: ByteArray): String? {
        val raw = responseBytes.toString(Charsets.UTF_8)
        val sepIndex = raw.indexOf("\r\n\r\n")
        if (sepIndex < 0) return null
        val headers = raw.substring(0, sepIndex)
        val statusLine = headers.lineSequence().firstOrNull().orEmpty()
        if (!statusLine.contains(" 200")) return null
        val bodyPart = raw.substring(sepIndex + 4)
        return if (headers.contains("transfer-encoding: chunked", ignoreCase = true)) {
            decodeChunked(bodyPart)
        } else {
            bodyPart
        }
    }

    private fun decodeChunked(body: String): String {
        val sb = StringBuilder()
        var idx = 0
        while (idx < body.length) {
            val lineEnd = body.indexOf("\r\n", idx)
            if (lineEnd < 0) break
            val sizeToken = body.substring(idx, lineEnd).substringBefore(';').trim()
            val chunkSize = sizeToken.toIntOrNull(16) ?: break
            if (chunkSize == 0) break
            val start = lineEnd + 2
            val end = (start + chunkSize).coerceAtMost(body.length)
            sb.append(body, start, end)
            idx = end + 2
        }
        return sb.toString()
    }
}

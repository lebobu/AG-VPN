package com.simplevpn.xray

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.UUID

object VlessParser {

    sealed class ParseResult {
        data class Success(val profile: VlessProfile) : ParseResult()
        data class Error(val message: String) : ParseResult()
    }

    fun parse(input: String, existingId: String? = null): ParseResult {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) {
            return ParseResult.Error("Введите ссылку vless://")
        }
        if (!trimmed.startsWith("vless://", ignoreCase = true)) {
            return ParseResult.Error("Ссылка должна начинаться с vless://")
        }

        val hashIndex = trimmed.indexOf('#')
        val withoutFragment = if (hashIndex >= 0) trimmed.substring(0, hashIndex) else trimmed
        val rawFragment = if (hashIndex >= 0) trimmed.substring(hashIndex + 1) else ""

        val uri = try {
            URI(withoutFragment)
        } catch (e: Exception) {
            return ParseResult.Error("Некорректный формат ссылки: ${e.message ?: "ошибка разбора"}")
        }

        val uuidRaw = uri.rawUserInfo?.let { decode(it) }.orEmpty().trim()
        if (uuidRaw.isEmpty()) {
            return ParseResult.Error("В ссылке отсутствует UUID пользователя")
        }

        val host = uri.host?.removePrefix("[")?.removeSuffix("]")?.trim().orEmpty()
        if (host.isEmpty()) {
            return ParseResult.Error("В ссылке отсутствует адрес сервера")
        }

        val port = uri.port
        if (port !in 1..65535) {
            return ParseResult.Error("Некорректный порт сервера (ожидается 1–65535)")
        }

        val params = parseQueryParams(uri.rawQuery.orEmpty())
        val fragment = decode(rawFragment).trim()

        val network = params["type"]?.lowercase()?.ifBlank { "tcp" } ?: "tcp"
        val supportedNetworks = setOf("tcp", "raw", "ws", "grpc", "httpupgrade", "xhttp")
        if (network !in supportedNetworks) {
            return ParseResult.Error("Неподдерживаемый транспорт: $network")
        }

        val security = params["security"]?.lowercase()?.ifBlank { "none" } ?: "none"
        val supportedSecurity = setOf("none", "tls", "reality")
        if (security !in supportedSecurity) {
            return ParseResult.Error("Неподдерживаемый тип безопасности: $security")
        }

        val alpn = params["alpn"]
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()

        val allowInsecure = when (params["allowInsecure"]?.lowercase()) {
            "1", "true", "yes" -> true
            else -> false
        }

        val pathParam = params["path"].orEmpty()
        val hostParam = params["host"].orEmpty()
        val sniParam = params["sni"].orEmpty()

        return ParseResult.Success(
            VlessProfile(
                id = existingId ?: UUID.randomUUID().toString(),
                rawUri = trimmed,
                name = fragment,
                address = host,
                port = port,
                uuid = uuidRaw,
                encryption = params["encryption"]?.ifBlank { "none" } ?: "none",
                flow = params["flow"].orEmpty(),
                network = if (network == "raw") "tcp" else network,
                security = security,
                sni = sniParam,
                fingerprint = params["fp"].orEmpty(),
                alpn = alpn,
                allowInsecure = allowInsecure,
                publicKey = params["pbk"].orEmpty(),
                shortId = params["sid"].orEmpty(),
                spiderX = params["spx"].orEmpty(),
                wsPath = pathParam,
                wsHost = hostParam,
                headerType = params["headerType"].orEmpty(),
                grpcServiceName = params["serviceName"].orEmpty(),
                grpcAuthority = params["authority"].orEmpty(),
                grpcMode = params["mode"].orEmpty(),
                xhttpMode = params["mode"].orEmpty(),
                xhttpExtra = params["extra"].orEmpty()
            )
        )
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in rawQuery.split("&")) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            if (idx >= 0) {
                val key = decode(pair.substring(0, idx))
                val value = decode(pair.substring(idx + 1))
                result[key] = value
            } else {
                result[decode(pair)] = ""
            }
        }
        return result
    }

    private fun decode(value: String): String {
        return try {
            URLDecoder.decode(value, StandardCharsets.UTF_8.name())
        } catch (_: Exception) {
            value
        }
    }
}

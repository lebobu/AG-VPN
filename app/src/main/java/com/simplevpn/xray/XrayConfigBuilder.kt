package com.simplevpn.xray

import org.json.JSONArray
import org.json.JSONObject

object XrayConfigBuilder {

    const val DEFAULT_SOCKS_PORT = 10808
    const val LOOPBACK = "127.0.0.1"

    fun buildVpnConfig(
        profile: VlessProfile,
        socksPort: Int = DEFAULT_SOCKS_PORT,
        socksUser: String? = null,
        socksPass: String? = null
    ): String {
        val root = JSONObject()

        root.put(
            "log",
            JSONObject().put("loglevel", "warning")
        )

        val socksSettings = JSONObject()
            .put("udp", true)
        if (!socksUser.isNullOrEmpty() && !socksPass.isNullOrEmpty()) {
            socksSettings
                .put("auth", "password")
                .put(
                    "accounts",
                    JSONArray().put(
                        JSONObject()
                            .put("user", socksUser)
                            .put("pass", socksPass)
                    )
                )
        } else {
            socksSettings.put("auth", "noauth")
        }

        val socksInbound = JSONObject()
            .put("tag", "socks")
            .put("listen", LOOPBACK)
            .put("port", socksPort)
            .put("protocol", "socks")
            .put("settings", socksSettings)
            .put(
                "sniffing",
                JSONObject()
                    .put("enabled", true)
                    .put("destOverride", JSONArray().put("http").put("tls").put("quic"))
                    .put("routeOnly", false)
            )

        root.put("inbounds", JSONArray().put(socksInbound))

        root.put(
            "outbounds",
            JSONArray()
                .put(buildProxyOutbound(profile))
                .put(
                    JSONObject()
                        .put("tag", "direct")
                        .put("protocol", "freedom")
                        .put("settings", JSONObject())
                )
        )

        val routing = JSONObject()
            .put("domainStrategy", "AsIs")
            .put(
                "rules",
                JSONArray().put(
                    JSONObject()
                        .put("type", "field")
                        .put(
                            "ip",
                            JSONArray()
                                .put("10.0.0.0/8")
                                .put("172.16.0.0/12")
                                .put("192.168.0.0/16")
                                .put("127.0.0.0/8")
                                .put("169.254.0.0/16")
                        )
                        .put("outboundTag", "direct")
                )
            )
        root.put("routing", routing)

        return root.toString(2)
    }

    fun buildDelayTestConfig(profile: VlessProfile): String {
        val root = JSONObject()
        root.put("log", JSONObject().put("loglevel", "warning"))
        root.put("inbounds", JSONArray())
        root.put(
            "outbounds",
            JSONArray()
                .put(buildProxyOutbound(profile))
                .put(
                    JSONObject()
                        .put("tag", "direct")
                        .put("protocol", "freedom")
                        .put("settings", JSONObject())
                )
        )
        return root.toString()
    }

    private fun buildProxyOutbound(profile: VlessProfile): JSONObject {
        val settings = JSONObject()
            .put("address", profile.address)
            .put("port", profile.port)
            .put("id", profile.uuid)
            .put("encryption", profile.encryption.ifBlank { "none" })
        if (profile.flow.isNotBlank()) {
            settings.put("flow", profile.flow)
        }

        val streamSettings = JSONObject()
            .put("network", profile.network)
            .put("security", profile.security)

        when (profile.network) {
            "ws" -> {
                val wsSettings = JSONObject()
                val path = profile.wsPath.ifBlank { "/" }
                wsSettings.put("path", path)
                if (profile.wsHost.isNotBlank()) {
                    wsSettings.put("host", profile.wsHost)
                }
                streamSettings.put("wsSettings", wsSettings)
            }

            "grpc" -> {
                val grpcSettings = JSONObject()
                if (profile.grpcServiceName.isNotBlank()) {
                    grpcSettings.put("serviceName", profile.grpcServiceName)
                }
                if (profile.grpcAuthority.isNotBlank()) {
                    grpcSettings.put("authority", profile.grpcAuthority)
                }
                if (profile.grpcMode == "multi") {
                    grpcSettings.put("multiMode", true)
                }
                streamSettings.put("grpcSettings", grpcSettings)
            }

            "httpupgrade" -> {
                val httpUpgrade = JSONObject()
                httpUpgrade.put("path", profile.wsPath.ifBlank { "/" })
                if (profile.wsHost.isNotBlank()) {
                    httpUpgrade.put("host", profile.wsHost)
                }
                streamSettings.put("httpupgradeSettings", httpUpgrade)
            }

            "xhttp" -> {
                val xhttpSettings = JSONObject()
                xhttpSettings.put("path", profile.wsPath.ifBlank { "/" })
                if (profile.wsHost.isNotBlank()) {
                    xhttpSettings.put("host", profile.wsHost)
                }
                if (profile.xhttpMode.isNotBlank()) {
                    xhttpSettings.put("mode", profile.xhttpMode)
                }
                if (profile.xhttpExtra.isNotBlank()) {
                    try {
                        xhttpSettings.put("extra", JSONObject(profile.xhttpExtra))
                    } catch (_: Exception) {
                        // Ignore malformed extra JSON
                    }
                }
                streamSettings.put("xhttpSettings", xhttpSettings)
            }

            else -> {
                if (profile.headerType == "http") {
                    val request = JSONObject()
                        .put("version", "1.1")
                        .put("method", "GET")
                        .put("path", JSONArray().put(profile.wsPath.ifBlank { "/" }))
                    if (profile.wsHost.isNotBlank()) {
                        request.put(
                            "headers",
                            JSONObject().put("Host", JSONArray().put(profile.wsHost))
                        )
                    }
                    streamSettings.put(
                        "tcpSettings",
                        JSONObject().put(
                            "header",
                            JSONObject()
                                .put("type", "http")
                                .put("request", request)
                        )
                    )
                }
            }
        }

        when (profile.security) {
            "tls" -> {
                val tlsSettings = JSONObject()
                    .put("allowInsecure", profile.allowInsecure)
                val serverName = profile.sni.ifBlank { profile.address }
                tlsSettings.put("serverName", serverName)
                if (profile.fingerprint.isNotBlank()) {
                    tlsSettings.put("fingerprint", profile.fingerprint)
                }
                if (profile.alpn.isNotEmpty()) {
                    val alpnArray = JSONArray()
                    profile.alpn.forEach { alpnArray.put(it) }
                    tlsSettings.put("alpn", alpnArray)
                }
                streamSettings.put("tlsSettings", tlsSettings)
            }

            "reality" -> {
                val realitySettings = JSONObject()
                    .put("show", false)
                    .put("serverName", profile.sni.ifBlank { profile.address })
                    .put("fingerprint", profile.fingerprint.ifBlank { "chrome" })
                if (profile.publicKey.isNotBlank()) {
                    realitySettings.put("publicKey", profile.publicKey)
                }
                if (profile.shortId.isNotBlank()) {
                    realitySettings.put("shortId", profile.shortId)
                }
                if (profile.spiderX.isNotBlank()) {
                    realitySettings.put("spiderX", profile.spiderX)
                }
                streamSettings.put("realitySettings", realitySettings)
            }
        }

        return JSONObject()
            .put("tag", "proxy")
            .put("protocol", "vless")
            .put("settings", settings)
            .put("streamSettings", streamSettings)
    }
}

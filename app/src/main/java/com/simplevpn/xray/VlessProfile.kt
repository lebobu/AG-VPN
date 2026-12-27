package com.simplevpn.xray

import java.util.UUID

data class VlessProfile(
    val id: String = UUID.randomUUID().toString(),
    val rawUri: String,
    val name: String,
    val address: String,
    val port: Int,
    val uuid: String,
    val encryption: String = "none",
    val flow: String = "",
    val network: String = "tcp",
    val security: String = "none",
    val sni: String = "",
    val fingerprint: String = "",
    val alpn: List<String> = emptyList(),
    val allowInsecure: Boolean = false,
    val publicKey: String = "",
    val shortId: String = "",
    val spiderX: String = "",
    val wsPath: String = "",
    val wsHost: String = "",
    val headerType: String = "",
    val grpcServiceName: String = "",
    val grpcAuthority: String = "",
    val grpcMode: String = "",
    val xhttpMode: String = "",
    val xhttpExtra: String = "",
    val latencyMs: Long? = null
) {
    val displayName: String
        get() = name.ifBlank { "$address:$port" }

    val protocolBadge: String
        get() = buildList {
            add("VLESS")
            add(network.uppercase())
            if (security.isNotBlank() && security != "none") {
                add(security.uppercase())
            }
        }.joinToString(" · ")
}

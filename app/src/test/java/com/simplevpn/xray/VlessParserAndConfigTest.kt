package com.simplevpn.xray

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VlessParserAndConfigTest {

    @Test
    fun parsesWsTlsLinkAndBuildsValidConfig() {
        val sampleLink =
            "vless://00000000-0000-0000-0000-000000000000@example.com:443?alpn=http%2F1.1&encryption=none&fp=firefox&host=&path=%2Fws%2Fpath%2F&security=tls&sni=example.com&type=ws#Sample-VLESS"
        val result = VlessParser.parse(sampleLink)
        assertTrue("Expected success, got $result", result is VlessParser.ParseResult.Success)
        val profile = (result as VlessParser.ParseResult.Success).profile

        assertEquals("00000000-0000-0000-0000-000000000000", profile.uuid)
        assertEquals("example.com", profile.address)
        assertEquals(443, profile.port)
        assertEquals("none", profile.encryption)
        assertEquals("ws", profile.network)
        assertEquals("tls", profile.security)
        assertEquals("example.com", profile.sni)
        assertEquals("firefox", profile.fingerprint)
        assertEquals(listOf("http/1.1"), profile.alpn)
        assertEquals("/ws/path/", profile.wsPath)
        assertEquals("", profile.wsHost)
        assertEquals("Sample-VLESS", profile.name)
        assertEquals("VLESS · WS · TLS", profile.protocolBadge)

        val configJson = XrayConfigBuilder.buildVpnConfig(
            profile = profile,
            socksPort = 10808,
            socksUser = "user1",
            socksPass = "pass1"
        )
        val root = JSONObject(configJson)

        val inbound = root.getJSONArray("inbounds").getJSONObject(0)
        assertEquals("socks", inbound.getString("protocol"))
        assertEquals(10808, inbound.getInt("port"))
        assertEquals("password", inbound.getJSONObject("settings").getString("auth"))
        assertTrue(inbound.getJSONObject("settings").getBoolean("udp"))

        val outbound = root.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("vless", outbound.getString("protocol"))
        val settings = outbound.getJSONObject("settings")
        assertEquals("example.com", settings.getString("address"))
        assertEquals(443, settings.getInt("port"))
        assertEquals("00000000-0000-0000-0000-000000000000", settings.getString("id"))
        assertEquals("none", settings.getString("encryption"))
        assertFalse(settings.has("vnext"))

        val stream = outbound.getJSONObject("streamSettings")
        assertEquals("ws", stream.getString("network"))
        assertEquals("tls", stream.getString("security"))
        val ws = stream.getJSONObject("wsSettings")
        assertEquals("/ws/path/", ws.getString("path"))
        assertFalse(ws.has("host"))

        val tls = stream.getJSONObject("tlsSettings")
        assertEquals("example.com", tls.getString("serverName"))
        assertEquals("firefox", tls.getString("fingerprint"))
        assertEquals("http/1.1", tls.getJSONArray("alpn").getString(0))
        assertFalse(tls.getBoolean("allowInsecure"))
    }

    @Test
    fun parsesRealityLinkWithFlow() {
        val link =
            "vless://11111111-2222-3333-4444-555555555555@example.com:443?encryption=none&flow=xtls-rprx-vision&security=reality&sni=www.cloudflare.com&fp=chrome&pbk=TESTKEY&sid=abcd&spx=%2F&type=tcp#Мой Сервер"
        val result = VlessParser.parse(link)
        assertTrue(result is VlessParser.ParseResult.Success)
        val profile = (result as VlessParser.ParseResult.Success).profile

        assertEquals("Мой Сервер", profile.name)
        assertEquals("xtls-rprx-vision", profile.flow)
        assertEquals("reality", profile.security)
        assertEquals("TESTKEY", profile.publicKey)
        assertEquals("abcd", profile.shortId)
        assertEquals("/", profile.spiderX)

        val config = JSONObject(XrayConfigBuilder.buildVpnConfig(profile))
        val outbound = config.getJSONArray("outbounds").getJSONObject(0)
        val settings = outbound.getJSONObject("settings")
        assertEquals("xtls-rprx-vision", settings.getString("flow"))
        val reality = outbound.getJSONObject("streamSettings").getJSONObject("realitySettings")
        assertEquals("TESTKEY", reality.getString("publicKey"))
        assertEquals("abcd", reality.getString("shortId"))
    }

    @Test
    fun parsesGrpcAndIpv6Links() {
        val grpcLink =
            "vless://11111111-2222-3333-4444-555555555555@[2001:db8::1]:8443?type=grpc&security=tls&serviceName=mygrpc&authority=auth.example&mode=multi#IPv6"
        val result = VlessParser.parse(grpcLink)
        assertTrue(result is VlessParser.ParseResult.Success)
        val profile = (result as VlessParser.ParseResult.Success).profile
        assertEquals("2001:db8::1", profile.address)
        assertEquals(8443, profile.port)
        assertEquals("grpc", profile.network)
        assertEquals("mygrpc", profile.grpcServiceName)
        assertEquals("auth.example", profile.grpcAuthority)
        assertEquals("multi", profile.grpcMode)
    }

    @Test
    fun rejectsInvalidLinks() {
        assertTrue(VlessParser.parse("") is VlessParser.ParseResult.Error)
        assertTrue(VlessParser.parse("vmess://abc") is VlessParser.ParseResult.Error)
        assertTrue(VlessParser.parse("vless://example.com:443") is VlessParser.ParseResult.Error)
        assertTrue(VlessParser.parse("vless://uuid@example.com:99999") is VlessParser.ParseResult.Error)
        assertTrue(
            VlessParser.parse("vless://uuid@example.com:443?type=kcp") is VlessParser.ParseResult.Error
        )
        assertTrue(
            VlessParser.parse("vless://uuid@example.com:443?security=xtls") is VlessParser.ParseResult.Error
        )
    }

    @Test
    fun encodesXudpKeyTo32BytesRawUrlBase64() {
        val key = XrayCoreHelper.encodeXudpKey("sample-android-id")
        assertFalse(key.contains('='))
        assertFalse(key.contains('+'))
        assertFalse(key.contains('/'))
        assertFalse(key.contains('\n'))
        val decoded = java.util.Base64.getUrlDecoder().decode(key)
        assertEquals(32, decoded.size)
        assertEquals(43, key.length)
    }

    @Test
    fun convertsCountryCodeToFlagEmoji() {
        assertEquals("🇮🇹", ExitGeoIpLookup.countryCodeToFlag("IT"))
        assertEquals("🇳🇱", ExitGeoIpLookup.countryCodeToFlag("nl"))
        assertEquals("🇩🇪", ExitGeoIpLookup.countryCodeToFlag(" De "))
        assertEquals("", ExitGeoIpLookup.countryCodeToFlag(null))
        assertEquals("", ExitGeoIpLookup.countryCodeToFlag("USA"))
        assertEquals("", ExitGeoIpLookup.countryCodeToFlag("12"))
    }

    @Test
    fun parsesGeoIpResponsesAndChunkedHttpBody() {
        val ipApi = ExitGeoIpLookup.parseIpApi(
            """{"status":"success","country":"Italy","countryCode":"IT","query":"93.184.216.34"}"""
        )
        assertEquals("93.184.216.34", ipApi?.ip)
        assertEquals("IT", ipApi?.countryCode)
        assertEquals("🇮🇹", ipApi?.flagEmoji)

        val ipWho = ExitGeoIpLookup.parseIpWhoIs(
            """{"success":true,"ip":"1.1.1.1","country_code":"AU","country":"Australia"}"""
        )
        assertEquals("1.1.1.1", ipWho?.ip)
        assertEquals("AU", ipWho?.countryCode)

        val ipSb = ExitGeoIpLookup.parseIpSb(
            """{"ip":"8.8.8.8","country_code":"US","country":"United States"}"""
        )
        assertEquals("8.8.8.8", ipSb?.ip)
        assertEquals("US", ipSb?.countryCode)

        val chunkedPayload = """{"status":"success","query":"93.184.216.34","countryCode":"IT"}"""
        val chunkedHttp = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/json\r\n")
            append("Transfer-Encoding: chunked\r\n\r\n")
            append(chunkedPayload.toByteArray(Charsets.UTF_8).size.toString(16)).append("\r\n")
            append(chunkedPayload).append("\r\n")
            append("0\r\n\r\n")
        }
        assertEquals(chunkedPayload, ExitGeoIpLookup.extractHttpBody(chunkedHttp.toByteArray(Charsets.UTF_8)))
    }
}

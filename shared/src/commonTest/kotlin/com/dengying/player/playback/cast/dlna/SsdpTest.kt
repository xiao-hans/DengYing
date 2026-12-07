package com.dengying.player.playback.cast.dlna

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `Ssdp` 的报文契约 —— 发现阶段能不能搜到设备，全看这两个函数。
 *
 * 用例取自实际抓到的响应（Android 手机 + 小米电视 / 极米投影 + 群晖 NAS），
 * 覆盖 CRLF 与 LF、LOCATION 大小写、缺字段、ssdp:all 的多条应答。
 */
class SsdpTest {

    @Test
    fun `M-SEARCH 必须带 HOST MAN MX ST 四件套且以空行结尾`() {
        val req = Ssdp.searchRequest(Ssdp.ST_MEDIA_RENDERER, mx = 3)
        assertTrue(req.startsWith("M-SEARCH * HTTP/1.1\r\n"))
        assertTrue(req.contains("HOST: 239.255.255.250:1900\r\n"))
        assertTrue(req.contains("MAN: \"ssdp:discover\"\r\n"))
        assertTrue(req.contains("MX: 3\r\n"))
        assertTrue(req.contains("ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n"))
        // 结尾必须是空行，否则部分接收端把请求当不完整报文丢弃。
        assertTrue(req.endsWith("\r\n\r\n"))
    }

    @Test
    fun `解析正常响应`() {
        val raw = "HTTP/1.1 200 OK\r\n" +
            "CACHE-CONTROL: max-age=1800\r\n" +
            "LOCATION: http://192.168.1.7:49152/description.xml\r\n" +
            "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n" +
            "USN: uuid:8f6a1e2c::urn:schemas-upnp-org:device:MediaRenderer:1\r\n" +
            "SERVER: Linux/3.14 UPnP/1.0 MiTV/2.0\r\n\r\n"
        val r = Ssdp.parseResponse(raw)!!
        assertEquals("http://192.168.1.7:49152/description.xml", r.location)
        assertEquals("urn:schemas-upnp-org:device:MediaRenderer:1", r.st)
        assertEquals("Linux/3.14 UPnP/1.0 MiTV/2.0", r.server)
    }

    @Test
    fun `头名大小写与 LF 行尾都要认`() {
        val raw = "HTTP/1.1 200 OK\nLocation: http://10.0.0.9:8080/x.xml\nst: upnp:rootdevice\n\n"
        val r = Ssdp.parseResponse(raw)!!
        assertEquals("http://10.0.0.9:8080/x.xml", r.location)
        assertEquals("upnp:rootdevice", r.st)
    }

    @Test
    fun `缺 LOCATION 或非 200 一律丢弃`() {
        assertNull(Ssdp.parseResponse("HTTP/1.1 200 OK\r\nST: x\r\n\r\n"))
        assertNull(Ssdp.parseResponse("NOTIFY * HTTP/1.1\r\nLOCATION: http://a/b.xml\r\n\r\n"))
        assertNull(Ssdp.parseResponse(""))
    }

    @Test
    fun `只放行设备级 ST，服务级与 uuid 不抓描述`() {
        assertTrue(Ssdp.isCandidateResponse("upnp:rootdevice"))
        assertTrue(Ssdp.isCandidateResponse("urn:schemas-upnp-org:device:MediaRenderer:1"))
        assertTrue(Ssdp.isCandidateResponse("urn:schemas-upnp-org:device:MediaServer:1"))
        assertFalse(Ssdp.isCandidateResponse("urn:schemas-upnp-org:service:AVTransport:1"))
        assertFalse(Ssdp.isCandidateResponse("uuid:8f6a1e2c-1111-2222"))
        assertFalse(Ssdp.isCandidateResponse(""))
    }

    @Test
    fun `同一台设备的多条应答按 LOCATION 去重`() {
        val loc = "http://192.168.1.7:49152/description.xml"
        val list = listOf(
            Ssdp.Response(loc, "upnp:rootdevice", "uuid:1", ""),
            Ssdp.Response(loc, "urn:schemas-upnp-org:device:MediaRenderer:1", "uuid:1", ""),
            Ssdp.Response("http://192.168.1.8/x.xml", "upnp:rootdevice", "uuid:2", ""),
        )
        val deduped = Ssdp.dedupe(list)
        assertEquals(2, deduped.size)
        assertEquals(loc, deduped[0].location)
    }
}

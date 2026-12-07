package com.dengying.player.playback.cast.dlna

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * DIDL-Lite 与 SOAP 报文契约 —— 下发阶段电视「收不收」这套请求，全在这几段字符串。
 *
 * 重点固定三件事：两层转义（片名带 `&`）、`SOAPACTION` 头格式、
 * 状态码 200 之外的「伪成功」（返回 200 但带 `<s:Fault>`）。
 */
class DlnaSoapTest {

    private val url = "http://cdn.example.com/ep01.mp4?token=a&b=1"

    @Test
    fun `DIDL-Lite 带片名与 protocolInfo`() {
        val didl = DlnaSoap.didlLite("第1集 & 预告", url, "video/mp4")
        assertTrue(didl.startsWith("<DIDL-Lite "))
        assertTrue(didl.contains("<dc:title>第1集 &amp; 预告</dc:title>"))
        assertTrue(didl.contains("protocolInfo=\"http-get:*:video/mp4:*\""))
        assertTrue(didl.contains("http://cdn.example.com/ep01.mp4?token=a&amp;b=1"))
        assertTrue(didl.contains("<upnp:class>object.item.videoItem</upnp:class>"))
    }

    @Test
    fun `SetAVTransportURI 里的元数据要再转义一层`() {
        val didl = DlnaSoap.didlLite("A&B", url, "video/mp4")
        val soap = DlnaSoap.setAvTransportUri(url, didl)
        // DIDL 的 < 在 SOAP 文本节点里必须变成 &lt;
        assertTrue(soap.contains("&lt;DIDL-Lite"))
        assertTrue(soap.contains("&lt;dc:title&gt;A&amp;amp;B&lt;/dc:title&gt;"))
        assertTrue(soap.contains("<InstanceID>0</InstanceID>"))
    }

    @Test
    fun `SOAPACTION 头带引号且服务名拼在井号前`() {
        assertEquals(
            "\"urn:schemas-upnp-org:service:AVTransport:1#Play\"",
            DlnaSoap.soapActionHeader(DlnaSoap.Action.Play),
        )
    }

    @Test
    fun `播放与停止的报文含对应动作名`() {
        val play = DlnaSoap.play()
        assertTrue(play.contains("<u:Play xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">"))
        assertTrue(play.contains("<Speed>1</Speed>"))
        assertTrue(DlnaSoap.stop().contains("<u:Stop "))
    }

    @Test
    fun `Seek 用 REL_TIME 且毫秒截断`() {
        val seek = DlnaSoap.seek(3725000L)
        assertTrue(seek.contains("<Unit>REL_TIME</Unit>"))
        assertTrue(seek.contains("<Target>01:02:05</Target>"))
        assertEquals("00:00:00", DlnaSoap.formatRelTime(-1))
        assertEquals("10:00:00", DlnaSoap.formatRelTime(36_000_000))
    }

    @Test
    fun `TransportState 归一`() {
        fun body(state: String) = "<Envelope><Body><GetTransportInfoResponse>" +
            "<CurrentTransportState>$state</CurrentTransportState>" +
            "</GetTransportInfoResponse></Body></Envelope>"
        assertEquals(DlnaSoap.TransportState.Playing, DlnaSoap.parseTransportState(body("PLAYING")))
        assertEquals(DlnaSoap.TransportState.Paused, DlnaSoap.parseTransportState(body("PAUSED_PLAYBACK")))
        assertEquals(DlnaSoap.TransportState.Stopped, DlnaSoap.parseTransportState(body("STOPPED")))
        assertEquals(DlnaSoap.TransportState.Unknown, DlnaSoap.parseTransportState("<x/>"))
    }

    @Test
    fun `200 但带 Fault 要判失败`() {
        assertTrue(DlnaSoap.isFault(500, "<s:Fault>...</s:Fault>"))
        assertTrue(DlnaSoap.isFault(200, "<s:Envelope><s:Body><s:Fault>UPnPError</s:Fault></s:Body></s:Envelope>"))
        assertFalse(DlnaSoap.isFault(200, "<s:Envelope><s:Body><u:PlayResponse/></s:Body></s:Envelope>"))
    }

    @Test
    fun `MIME 按扩展名推断，猜不出给通配`() {
        assertEquals("application/x-mpegURL", DlnaSoap.mimeFromUrl("http://a/b.m3u8?x=1"))
        assertEquals("video/mp4", DlnaSoap.mimeFromUrl("http://a/b.MP4"))
        assertEquals("video/x-matroska", DlnaSoap.mimeFromUrl("http://a/b.mkv"))
        assertEquals("video/*", DlnaSoap.mimeFromUrl("http://a/stream"))
    }
}

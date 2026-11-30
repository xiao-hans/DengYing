package com.dengying.player.playback.cast.dlna

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * 设备描述解析契约 —— 决定「哪些设备进列表、投屏请求发到哪个地址」。
 *
 * 样例按真实报文裁剪：带命名空间的 Sony/小米、只用默认命名空间的极米、
 * 以及一台只有 RenderingControl 的音箱（必须被判掉）。
 */
class DlnaDescriptionTest {

    private val location = "http://192.168.1.7:49152/dmr/description.xml"

    private val sonyLike = """
        <?xml version="1.0"?>
        <root xmlns="urn:schemas-upnp-org:device-1-0">
          <device>
            <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
            <friendlyName>客厅电视 &amp; 极光</friendlyName>
            <modelName>XR-55</modelName>
            <serviceList>
              <service>
                <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
                <controlURL>/upnp/control/RenderingControl1</controlURL>
              </service>
              <service>
                <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                <controlURL>/upnp/control/AVTransport1</controlURL>
              </service>
            </serviceList>
          </device>
        </root>
    """.trimIndent()

    @Test
    fun `取 friendlyName 并解实体`() {
        val d = assertNotNull(DlnaDescription.parse(sonyLike, location))
        assertEquals("客厅电视 & 极光", d.friendlyName)
        assertEquals("XR-55", d.modelName)
    }

    @Test
    fun `controlURL 必须落在 AVTransport 所在的 service 块内`() {
        val d = DlnaDescription.parse(sonyLike, location)!!
        assertEquals("http://192.168.1.7:49152/upnp/control/AVTransport1", d.controlUrl)
    }

    @Test
    fun `带命名空间前缀的标签也要认`() {
        val xml = """
            <upnp:root xmlns:upnp="urn:schemas-upnp-org:device-1-0">
              <upnp:device>
                <upnp:friendlyName>书房音箱</upnp:friendlyName>
                <upnp:serviceList>
                  <upnp:service>
                    <upnp:serviceType>urn:schemas-upnp-org:service:AVTransport:2</upnp:serviceType>
                    <upnp:controlURL>AVTransport/control</upnp:controlURL>
                  </upnp:service>
                </upnp:serviceList>
              </upnp:device>
            </upnp:root>
        """.trimIndent()
        val d = DlnaDescription.parse(xml, "http://10.0.0.5:1234/desc.xml")!!
        assertEquals("书房音箱", d.friendlyName)
        // 路径相对：以 LOCATION 所在目录为基准
        assertEquals("http://10.0.0.5:1234/AVTransport/control", d.controlUrl)
    }

    @Test
    fun `没有 AVTransport 的设备不进列表`() {
        val xml = """
            <root>
              <device>
                <friendlyName>智能音箱</friendlyName>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
                    <controlURL>/rc/control</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()
        assertNull(DlnaDescription.parse(xml, location))
    }

    @Test
    fun `相对地址四种形态`() {
        val base = "http://192.168.1.7:49152/dmr/description.xml"
        assertEquals("http://other/x", DlnaDescription.resolveUrl(base, "http://other/x"))
        assertEquals("http://192.168.1.7:49152/x", DlnaDescription.resolveUrl(base, "/x"))
        assertEquals("http://192.168.1.7:49152/dmr/x", DlnaDescription.resolveUrl(base, "x"))
        assertEquals("http://192.168.1.7:49152/x", DlnaDescription.resolveUrl(base, "../x"))
    }

    @Test
    fun `路径里的点段要消干净`() {
        assertEquals("/a/b", DlnaDescription.normalizePath("/a/./b/"))
        assertEquals("/a", DlnaDescription.normalizePath("/a/b/.."))
        assertEquals("/", DlnaDescription.normalizePath("/../"))
    }
}

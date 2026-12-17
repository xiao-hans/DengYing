package com.dengying.player.ui.pages

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DiscoverHandoffTest {

    @BeforeTest
    fun setUp() {
        DiscoverHandoff.clear()
    }

    @AfterTest
    fun tearDown() {
        DiscoverHandoff.clear()
    }

    @Test
    fun 交接地址与卡片地址不一致时拒收() {
        DiscoverHandoff.record(
            DiscoverHandoff.Payload(
                url = "A",
                headers = "h=1",
                positionMs = 12_000L,
                vodId = 1L,
                source = "origin",
                originResolvedUrl = "B",
            ),
        )
        assertNull(DiscoverHandoff.take())
    }

    @Test
    fun 卡片地址为空时拒收() {
        DiscoverHandoff.record(
            DiscoverHandoff.Payload(
                url = "A",
                headers = "h=1",
                positionMs = 12_000L,
                vodId = 1L,
                source = "origin",
                originResolvedUrl = "",
            ),
        )
        assertNull(DiscoverHandoff.take())
    }

    @Test
    fun 地址一致时交接并在取走后清空() {
        DiscoverHandoff.record(
            DiscoverHandoff.Payload(
                url = "A",
                headers = "h=1",
                positionMs = 12_000L,
                vodId = 1L,
                source = "origin",
                originResolvedUrl = "A",
            ),
        )
        val payload = DiscoverHandoff.take()
        assertNotNull(payload)
        assertEquals("A", payload.url)
        assertEquals("A", payload.originResolvedUrl)
        assertEquals("h=1", payload.headers)
        assertEquals(12_000L, payload.positionMs)
        assertEquals(1L, payload.vodId)
        assertEquals("origin", payload.source)
        assertNull(DiscoverHandoff.take())
    }
}

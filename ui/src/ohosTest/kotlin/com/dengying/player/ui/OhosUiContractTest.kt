package com.dengying.player.ui

import com.dengying.player.playback.PlaybackHeaderPolicy
import com.dengying.player.player.OhosPlayerEngine
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 鸿蒙 UI 侧原生契约测试，随 `ohosArm64Test` / `ohosX64Test` 编译验证鸿蒙引擎能力声明（IMP-06 / RISK-04）。 */
class OhosUiContractTest {

    @Test
    fun ohosEngineDeclaresCustomHeadersUnsupported() {
        val engine = OhosPlayerEngine()
        assertFalse(engine.supportsCustomHeaders)
        assertTrue(
            PlaybackHeaderPolicy.headersUnsupported(
                """{"Referer":"https://origin.example.com"}""",
                engine,
            ),
        )
        assertFalse(PlaybackHeaderPolicy.headersUnsupported("", engine))
        engine.release()
    }
}

package com.dengying.player.ui

import com.dengying.player.playback.PlaybackHeaderPolicy
import com.dengying.player.ui.player.AvPlayerEngine
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** iOS UI 侧原生契约测试，随 `iosArm64Test` / `iosSimulatorArm64Test` 编译验证 AVPlayer 能力与暂停设倍速契约（IMP-06 / RISK-04 / BUG-15）。 */
class IosUiContractTest {

    @Test
    fun avPlayerEngineDeclaresCustomHeadersUnsupportedAndKeepsPausedStateOnSetSpeed() {
        val engine = AvPlayerEngine()
        try {
            assertNotNull(engine.viewHandle())
            assertFalse(engine.supportsCustomHeaders)
            assertTrue(
                PlaybackHeaderPolicy.headersUnsupported(
                    """{"Referer":"https://origin.example.com"}""",
                    engine,
                ),
            )
            assertFalse(PlaybackHeaderPolicy.headersUnsupported("{}", engine))
            engine.setSpeed(2.0f)
            assertFalse(engine.isPlaying)
        } finally {
            engine.release()
        }
    }
}

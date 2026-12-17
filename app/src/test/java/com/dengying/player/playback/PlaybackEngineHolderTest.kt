package com.dengying.player.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import com.dengying.player.player.PlayerEngine
import com.dengying.player.player.PlayerListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PlaybackEngineHolder] 双引擎互斥与释放契约测试。
 *
 * 覆盖预览引擎单独存在时的强制释放、缓冲中（`playWhenReady = true` 且 `isPlaying = false`）引擎的互斥暂停、
 * `onWillPlay` 互斥不变量以及 Media3 音频焦点装配。
 */
@OptIn(UnstableApi::class)
class PlaybackEngineHolderTest {

    @After
    fun tearDown() {
        PlaybackEngineHolder.resetForTest()
    }

    @Test
    fun forceReleaseReleasesPreviewEvenWhenMainIsNull() {
        val preview = FakeEngine()
        preview.setMedia("https://example.com/preview.mp4", "", 0)
        PlaybackEngineHolder.installForTest(main = null, preview = preview)
        assertEquals(preview, PlaybackEngineHolder.previewEngineIfAny())

        PlaybackEngineHolder.forceRelease()

        assertEquals(1, preview.releaseCount)
        assertNull(PlaybackEngineHolder.peek())
        assertNull(PlaybackEngineHolder.previewEngineIfAny())
    }

    @Test
    fun forceReleaseReleasesBothMainAndPreview() {
        val main = FakeEngine()
        val preview = FakeEngine()
        PlaybackEngineHolder.installForTest(main = main, preview = preview)

        PlaybackEngineHolder.forceRelease()

        assertEquals(1, main.releaseCount)
        assertEquals(1, preview.releaseCount)
        assertNull(PlaybackEngineHolder.peek())
        assertNull(PlaybackEngineHolder.previewEngineIfAny())
    }

    @Test
    fun pauseEnginesExceptPausesBufferingPlayWhenReadyOtherEngine() {
        val keep = FakeEngine()
        val bufferingPreview = FakeEngine(initialPlaying = false, initialPlayWhenReady = true)
        PlaybackEngineHolder.installForTest(main = keep, preview = bufferingPreview)

        PlaybackEngineHolder.pauseEnginesExcept(keep)

        assertEquals(1, bufferingPreview.pauseCount)
        assertFalse(bufferingPreview.playWhenReady)
        assertEquals(0, keep.pauseCount)

        val bufferingMain = FakeEngine(initialPlaying = false, initialPlayWhenReady = true)
        val keepPreview = FakeEngine()
        PlaybackEngineHolder.installForTest(main = bufferingMain, preview = keepPreview)

        PlaybackEngineHolder.pauseEnginesExcept(keepPreview)

        assertEquals(1, bufferingMain.pauseCount)
        assertFalse(bufferingMain.playWhenReady)
        assertEquals(0, keepPreview.pauseCount)
    }

    @Test
    fun onWillPlayMutualExclusionKeepsAtMostOneEngineActive() {
        val pauseOther: (PlayerEngine) -> Unit = { PlaybackEngineHolder.pauseEnginesExcept(it) }
        val main = FakeEngine(onWillPlay = pauseOther)
        val preview = FakeEngine(onWillPlay = pauseOther)
        PlaybackEngineHolder.installForTest(main = main, preview = preview)

        repeat(3) {
            main.play()
            assertTrue(main.isPlaying && main.playWhenReady)
            assertFalse(preview.isPlaying || preview.playWhenReady)

            preview.play()
            assertTrue(preview.isPlaying && preview.playWhenReady)
            assertFalse(main.isPlaying || main.playWhenReady)
        }

        assertEquals(3, main.pauseCount)
        // 首轮 main.play() 时 preview 尚未活跃，pauseEnginesExcept 按契约跳过空暂停，故 3 轮交替共暂停 preview 2 次
        assertEquals(2, preview.pauseCount)
    }

    @Test
    fun playerFactoryEnablesMediaAudioFocus() {
        assertTrue(PlayerFactory.HANDLE_AUDIO_FOCUS)
        val attributes = PlayerFactory.buildAudioAttributes()
        assertEquals(C.USAGE_MEDIA, attributes.usage)
        assertEquals(C.AUDIO_CONTENT_TYPE_MOVIE, attributes.contentType)
    }

    /** 最小 [PlayerEngine] 替身：记录暂停/释放次数，可挂载 `onWillPlay` 回调模拟真实引擎的起播互斥。 */
    private class FakeEngine(
        initialPlaying: Boolean = false,
        initialPlayWhenReady: Boolean = false,
        private val onWillPlay: ((PlayerEngine) -> Unit)? = null,
    ) : PlayerEngine {

        var pauseCount: Int = 0
            private set

        var releaseCount: Int = 0
            private set

        override var isPlaying: Boolean = initialPlaying

        override var playWhenReady: Boolean = initialPlayWhenReady

        override var currentUrl: String? = null

        override val currentPosition: Long get() = 0L

        override val duration: Long get() = 0L

        override fun setMedia(url: String, headersJson: String, startPositionMs: Long) {
            currentUrl = url
        }

        override fun play() {
            onWillPlay?.invoke(this)
            isPlaying = true
            playWhenReady = true
        }

        override fun pause() {
            pauseCount++
            isPlaying = false
            playWhenReady = false
        }

        override fun seekTo(positionMs: Long) {}

        override fun setSpeed(speed: Float) {}

        override fun release() {
            releaseCount++
            isPlaying = false
            playWhenReady = false
            currentUrl = null
        }

        override fun addListener(listener: PlayerListener) {}

        override fun removeListener(listener: PlayerListener) {}

        override fun viewHandle(): Any? = null
    }
}

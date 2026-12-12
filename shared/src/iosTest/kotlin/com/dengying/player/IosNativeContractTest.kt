package com.dengying.player

import com.dengying.player.data.download.DownloadStorage
import com.dengying.player.platform.toByteArray
import com.dengying.player.platform.toNSData
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** iOS 原生平台契约测试，随 `iosArm64Test` / `iosSimulatorArm64Test` 编译验证 iOS 存储与桥接不变式（IMP-06）。 */
class IosNativeContractTest {

    @Test
    fun byteArrayNsDataRoundTripHandlesEmptyAndNonEmpty() {
        val empty = ByteArray(0)
        assertContentEquals(empty, empty.toNSData().toByteArray())

        val sample = byteArrayOf(0, 1, 127, -128, -1, 42)
        assertContentEquals(sample, sample.toNSData().toByteArray())
    }

    @Test
    fun downloadStorageRejectsTraversalAndSupportsTempRoundTrip() {
        val root = NSTemporaryDirectory().trimEnd('/') + "/dy-ios-test-" + NSUUID().UUIDString
        DownloadStorage.init(root)
        try {
            assertTrue(DownloadStorage.supported)
            assertTrue(DownloadStorage.isReady())
            assertFalse(DownloadStorage.writeBytes("../escape.bin", byteArrayOf(1, 2)))
            assertFalse(DownloadStorage.appendBytes("/abs/path.bin", byteArrayOf(1, 2)))
            assertFalse(DownloadStorage.rename("../a", "b"))

            assertTrue(DownloadStorage.writeBytes("ep1/video.mp4.part", byteArrayOf(1, 2, 3)))
            assertTrue(DownloadStorage.appendBytes("ep1/video.mp4.part", byteArrayOf(4, 5)))
            assertEquals(5L, DownloadStorage.sizeOf("ep1/video.mp4.part"))
            assertContentEquals(byteArrayOf(1, 2, 3, 4), DownloadStorage.readHead("ep1/video.mp4.part", 4))
            assertTrue(DownloadStorage.rename("ep1/video.mp4.part", "ep1/video.mp4"))
            assertTrue(DownloadStorage.exists("ep1/video.mp4"))
            assertFalse(DownloadStorage.exists("ep1/video.mp4.part"))
            assertTrue(DownloadStorage.fileUrl("ep1/video.mp4").startsWith("file://"))
        } finally {
            DownloadStorage.deleteAll()
        }
    }
}

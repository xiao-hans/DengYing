package com.dengying.player.playback.cast

import android.content.Context
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions

/**
 * Google Cast 框架配置提供者，在 `AndroidManifest.xml` 中注册供 `CastContext` 初始化时反射加载。
 *
 * 使用 Google 默认媒体接收器将媒体地址交由局域网接收端拉流，不部署自定义接收端且不上传用户数据；[getCastOptions] 直接映射纯常量配置 [descriptor] 以支持 JVM 单元测试断言。
 */
class DengYingCastOptionsProvider : OptionsProvider {

    override fun getCastOptions(context: Context): CastOptions = CastOptions.Builder()
        .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
        .setCastMediaOptions(
            CastMediaOptions.Builder()
                .setMediaSessionEnabled(false)
                .build(),
        )
        .setStopReceiverApplicationWhenEndingSession(true)
        .setResumeSavedSession(false)
        .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider> = emptyList()

    /** 可在纯 JVM 单测里断言的选项口径（不触碰 GMS 类）。 */
    data class Descriptor(
        val receiverApplicationId: String,
        val stopReceiverOnEnd: Boolean,
        val resumeSavedSession: Boolean,
        val mediaSessionEnabled: Boolean,
    )

    companion object {
        /**
         * Google 默认媒体接收器的公开 ID 字面量（对应 `CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID`），供纯 JVM 单测在 GMS stub 环境下直接断言。
         */
        const val RECEIVER_APPLICATION_ID: String = "CC1AD845"

        /** Manifest 登记的 value，必须与本类全名一致。 */
        const val CLASS_NAME: String =
            "com.dengying.player.playback.cast.DengYingCastOptionsProvider"

        val descriptor: Descriptor = Descriptor(
            receiverApplicationId = RECEIVER_APPLICATION_ID,
            stopReceiverOnEnd = true,
            resumeSavedSession = false,
            mediaSessionEnabled = false,
        )
    }
}

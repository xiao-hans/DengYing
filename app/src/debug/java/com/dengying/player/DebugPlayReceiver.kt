package com.dengying.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.dengying.player.app.DengYingApp

/**
 * 仅在 Debug 构建中注册的调试广播接收器，通过本地 Intent 直接触发播放路由。
 *
 * 参数与 `Routes.player` 保持一致，不联网、不上报且不进入 Release 产物。
 */
class DebugPlayReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val url = intent.getStringExtra("url") ?: return
        probe(context, "receiver-enter", "url=${url.take(80)}")
        Log.w("DY/Debug", "play intent received url=${url.take(60)}")

        val app = context.applicationContext as DengYingApp
        probe(context, "app", "hash=${app.hashCode()} store=${app.store.storeState()}")
        val route = com.dengying.player.ui.navigation.Routes.player(
            url = url,
            title = intent.getStringExtra("title") ?: "调试播放",
            vodId = intent.getLongExtra("vodId", 0L),
            source = intent.getStringExtra("source") ?: "",
            vodName = intent.getStringExtra("vodName") ?: "",
            vodPic = "",
            vodUri = "",
            lineFrom = intent.getStringExtra("lineFrom") ?: "",
            episodeIndex = 0,
            episodeName = "正片",
            altUrls = emptyList(),
            epUrls = emptyList(),
            epNames = emptyList(),
        )
        val open = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_DEBUG_ROUTE
            putExtra(MainActivity.EXTRA_DEBUG_ROUTE, route)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        context.startActivity(open)
        probe(context, "route-dispatched", "len=${route.length}")
        Log.w("DY/Debug", "route dispatched len=${route.length} app=${app.hashCode()}")
    }

    /** 把一行观测写进 files/probe.log（覆盖写，只关心最后一次） */
    private fun probe(context: Context, tag: String, detail: String) {
        runCatching {
            context.getFileStreamPath("probe.log")
                .writeText("[$tag] $detail\n", Charsets.UTF_8)
        }
    }
}

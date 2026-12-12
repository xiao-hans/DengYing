package com.dengying.player.player

import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * [PlaybackProbe] 的 JVM 与 Android 共用实现。
 *
 * 通过单线程守护线程池异步顺序追加日志，异常由 `runCatching` 吞吐静默处理，未初始化时不产生文件副作用。
 */
actual object PlaybackProbe {

    @Volatile
    private var file: File? = null

    /**
     * 探针写入器：**单线程**，保证顺序追加且不阻塞调用线程。
     *
     * 理由见 [note] 的说明——同步写在高频状态下会成为卡顿来源。
     */
    private val writer: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "DY-ProbeWriter").apply { isDaemon = true }
    }

    actual fun init(dir: String) {
        file = File(dir, "playback.log")
    }

    actual fun note(tag: String, detail: String) {
        val f = file ?: return
        val task = Runnable {
            runCatching { f.appendText("[$tag] $detail\n", Charsets.UTF_8) }
        }
        runCatching { writer.execute(task) }
    }

    actual fun reset() {
        runCatching { file?.writeText("", Charsets.UTF_8) }
    }

    /** 将分享页原始 HTML 写入同目录下的 `sharepage.html`，仅供调试期分析页面地址提取规则（仅限 debug 构建调用）。 */
    actual fun dumpSharePage(url: String) {
        val dir = file?.parentFile ?: return
        runCatching {
            Thread {
                runCatching {
                    val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                    conn.connectTimeout = 8000
                    conn.readTimeout = 8000
                    conn.setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36",
                    )
                    val html = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                    File(dir, "sharepage.html").writeText(html, Charsets.UTF_8)
                    note("sharePage-dumped", "len=${html.length}")
                }.onFailure {
                    note("sharePage-dump-failed", "${it.javaClass.simpleName}: ${it.message?.take(80)}")
                }
            }.start()
        }
    }
}

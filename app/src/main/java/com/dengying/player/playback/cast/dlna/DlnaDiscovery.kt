package com.dengying.player.playback.cast.dlna

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

/**
 * SSDP 设备发现（Android 侧，跑在后台线程）。
 *
 * ## 为什么不加 MulticastLock
 *
 * 本应用的发现方式是「发一条 M-SEARCH，等对方**单播**回给我们的临时端口」，
 * 不需要接收组播 NOTIFY —— 因此不申请 `CHANGE_WIFI_MULTICAST_STATE`。
 * 清单里的权限面刻意保持最小（见 AndroidManifest 顶部注释），
 * 少一条权限就少一条可被质疑的权限。
 *
 * ## 为什么要重发
 *
 * 客厅 Wi-Fi 丢包是常态：只发一次时，用户第一屏经常是空白。这里每 2.2 秒重发一轮，
 * 直到发现窗口结束（默认 6 秒），代价是几个几十字节的 UDP 包。
 *
 * ## 线程约定
 *
 * [onResponses] 在**后台线程**回调，且只回「新增」的响应（按 LOCATION 去重），
 * 由调用方负责切主线程。
 */
class DlnaDiscovery(
    private val executor: ExecutorService,
    private val onResponses: (List<Ssdp.Response>) -> Unit,
) {

    @Volatile
    private var running = false

    private var socket: DatagramSocket? = null

    private var task: Future<*>? = null

    /**
     * 轮次标号：每 [start] 一次加一。
     *
     * 【为什么需要】`stop()` 关 socket 后，旧窗口的线程可能还挂在 `receive()` 上，
     * 醒来后才走到 `finally`。若它照旧把 `running = false` / `socket = null` 写回去，
     * 刚起步的新窗口会被误判成「已结束」，第二轮发现直接失效。
     * 只有标号仍是自己的窗口才有资格写这些共享字段。
     */
    @Volatile
    private var generation = 0

    /** 已上报过的 LOCATION，避免同址多条应答反复触发上层抓描述。 */
    private val reported = mutableSetOf<String>()

    /**
     * 开启一轮发现窗口。
     *
     * 【为什么要先 stop 再 start】`start()` 原先以 `running` 做幂等守卫，
     * 于是「重新搜索」若落在上一轮 6 秒窗口内就会被静默吞掉：设备列表已被上层清空、
     * 新窗口又没起来、旧窗口随后自然结束 —— 面板从此长期空白。
     * 现在无条件先收掉旧窗口，保证每一轮「重新搜索」都真的重发 M-SEARCH。
     */
    fun start(windowMs: Long = DEFAULT_WINDOW_MS) {
        stop()
        val gen = ++generation
        running = true
        reported.clear()
        task = executor.submit(Runnable { runWindow(windowMs, gen) })
    }

    fun stop() {
        running = false
        // 关 socket 是唯一能立刻打断 receive() 的办法：soTimeout 只保证 800ms 内醒来一次。
        runCatching { socket?.close() }
        socket = null
        task?.cancel(true)
        task = null
    }

    private fun runWindow(windowMs: Long, gen: Int) {
        val sock = runCatching { DatagramSocket() }.getOrNull() ?: return
        // 旧轮次的窗口不得覆盖新轮次的 socket：只有自己还是当前轮次才写。
        if (gen != generation) {
            runCatching { sock.close() }
            return
        }
        socket = sock
        try {
            sock.soTimeout = POLL_TIMEOUT_MS
            android.util.Log.w("DY/dlna", "discovery start, local=${sock.localAddress} port=${sock.localPort}")
            val deadline = System.currentTimeMillis() + windowMs
            var lastSearch = 0L
            val buf = ByteArray(2048)
            while (running && System.currentTimeMillis() < deadline) {
                val now = System.currentTimeMillis()
                if (now - lastSearch > RESEND_INTERVAL_MS) {
                    sendSearches(sock)
                    lastSearch = now
                }
                val packet = DatagramPacket(buf, buf.size)
                try {
                    sock.receive(packet)
                } catch (e: java.net.SocketTimeoutException) {
                    continue
                } catch (e: Exception) {
                    // socket 被 stop() 关掉，或网络切换；两种都按「本轮结束」处理。
                    break
                }
                val raw = String(packet.data, 0, packet.length, Charsets.UTF_8)
                android.util.Log.w("DY/dlna", "ssdp recv ${packet.length}B from ${packet.address}:${packet.port} head=${raw.lineSequence().firstOrNull()}")
                val response = Ssdp.parseResponse(raw) ?: continue
                if (!Ssdp.isCandidateResponse(response.st)) continue
                val isNew = synchronized(reported) { reported.add(response.location) }
                if (isNew) onResponses(listOf(response))
            }
        } finally {
            runCatching { sock.close() }
            // 只有当前轮次能复位共享状态；被 stop() 打断的旧窗口到此为止。
            if (gen == generation) {
                socket = null
                running = false
            }
        }
    }

    private fun sendSearches(sock: DatagramSocket) {
        for (st in listOf(Ssdp.ST_MEDIA_RENDERER, Ssdp.ST_ALL)) {
            val body = Ssdp.searchRequest(st, mx = 2).toByteArray(Charsets.UTF_8)
            runCatching {
                val address = InetSocketAddress(InetAddress.getByName(Ssdp.GROUP), Ssdp.PORT)
                sock.send(DatagramPacket(body, body.size, address))
            }
        }
    }

    private companion object {
        /** MX=2 时接收端最迟 2 秒应答；留一倍余量给丢包重发。 */
        const val DEFAULT_WINDOW_MS = 6000L

        const val POLL_TIMEOUT_MS = 800

        const val RESEND_INTERVAL_MS = 2200L
    }
}

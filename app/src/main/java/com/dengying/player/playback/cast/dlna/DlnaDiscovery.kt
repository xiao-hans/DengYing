package com.dengying.player.playback.cast.dlna

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

/**
 * 基于 SSDP M-SEARCH 的 Android 局域网设备发现器。
 *
 * 仅接收单播应答而无需申请 `CHANGE_WIFI_MULTICAST_STATE` 权限；发现窗口内（默认 6 秒）每 2.2 秒重发一次探测包以应对网络丢包。
 * [onResponses] 在后台线程回调按 `LOCATION` 去重后的新增响应，需由调用方切回主线程。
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
     * 发现轮次标号，每次调用 [start] 递增。
     *
     * 用于标识当前有效发现窗口，防止旧窗口的阻塞读在关闭唤醒后执行 `finally` 清理时误覆写新窗口的 `running` 或 `socket` 状态。
     */
    @Volatile
    private var generation = 0

    /** 已上报过的 LOCATION，避免同址多条应答反复触发上层抓描述。 */
    private val reported = mutableSetOf<String>()

    /**
     * 开启一轮新的设备发现窗口。
     *
     * 每次调用均先无条件执行 [stop] 终止上一轮窗口并递增 [generation]，确保重新搜索一定会重发 M-SEARCH 探测包。
     *
     * @param windowMs 发现窗口持续时长（毫秒），默认 [DEFAULT_WINDOW_MS]。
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
        runCatching { socket?.close() }
        socket = null
        task?.cancel(true)
        task = null
    }

    private fun runWindow(windowMs: Long, gen: Int) {
        val sock = runCatching { DatagramSocket() }.getOrNull() ?: return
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

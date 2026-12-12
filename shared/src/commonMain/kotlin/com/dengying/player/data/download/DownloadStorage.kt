package com.dengying.player.data.download

/**
 * 离线下载可缓冲文件写入句柄；减少高频小块写入的系统调用与文件开关开销。
 */
interface DownloadSink {
    /** 写入 [bytes] 从 [offset] 起的 [length] 字节，失败或已关闭返回 false。 */
    fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size): Boolean

    /** 将内存缓冲刷入操作系统文件描述符，失败返回 false。 */
    fun flush(): Boolean

    /** 刷新并关闭底层文件句柄；支持幂等多次调用。 */
    fun close()
}

/**
 * 离线下载文件存储契约，仅接收相对路径并映射到应用沙盒目录。
 *
 * 平台实现必须拒绝包含 `..` 或绝对路径的输入，防止越界写入。
 */
expect object DownloadStorage {

    /** 当前平台是否实现了可写沙盒目录 */
    val supported: Boolean

    /** 注入下载根目录（Android/JVM = filesDir，iOS/OHOS = 应用沙盒） */
    fun init(root: String)

    fun isReady(): Boolean

    /** 写入字节；父目录不存在时自动创建 */
    fun writeBytes(relPath: String, bytes: ByteArray): Boolean
    /** 追加写入一块字节；不支持返回 false，上层回退整段写入 */
    fun appendBytes(relPath: String, bytes: ByteArray): Boolean
    /** 打开带内存缓冲的追加写入流；路径非法或打开失败返回 null。 */
    fun openAppendSink(relPath: String, bufferSize: Int = 128 * 1024): DownloadSink?
    /** 打开指定字节偏移的带缓冲随机写入流（用于多 Range 并发分块直写）；不支持或失败返回 null。 */
    fun openOffsetSink(relPath: String, offset: Long, bufferSize: Int = 256 * 1024): DownloadSink?
    /** 预分配目标文件长度，供多 Range 并发写入前校验磁盘空间并建立偏移槽位。 */
    fun preallocate(relPath: String, totalBytes: Long): Boolean
    /** 读取文件开头最多 [maxBytes] 字节；文件不存在时返回 null */
    fun readHead(relPath: String, maxBytes: Int): ByteArray?

    fun exists(relPath: String): Boolean

    /** 已下载字节数；不存在返回 -1 */
    fun sizeOf(relPath: String): Long
    /** 原子改名（用于 .part 落盘）；失败返回 false */
    fun rename(from: String, to: String): Boolean
    /** 删除单个文件，失败返回 false */
    fun delete(relPath: String): Boolean

    /** 删除任务目录（递归），失败返回 false */
    fun deleteTree(relPath: String): Boolean
    /** 列出任务目录下以 .part 结尾的文件名（启动清理用）；默认空列表，平台可覆盖 */
    fun listParts(relPath: String): List<String>

    /** 清空根目录下的全部下载内容 */
    fun deleteAll(): Boolean

    /** 本地文件的可播放 URL（Android/iOS/OHOS 均为 file:// 形式） */
    fun fileUrl(relPath: String): String
}

/** 文本写入的通用实现，平台只需提供字节写入 */
fun DownloadStorage.writeText(relPath: String, text: String): Boolean =
    writeBytes(relPath, text.encodeToByteArray())

/** 生成安全的相对目录名（任务 id 只含小写字母、数字、下划线） */
internal fun safeDownloadDir(id: String): String =
    id.lowercase().map { c ->
        if (c in 'a'..'z' || c in '0'..'9' || c == '_') c else '_'
    }.joinToString("")


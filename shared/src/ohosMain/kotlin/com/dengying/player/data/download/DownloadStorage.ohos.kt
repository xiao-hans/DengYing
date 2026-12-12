package com.dengying.player.data.download

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.EINTR
import platform.posix.O_APPEND
import platform.posix.O_CREAT
import platform.posix.O_RDONLY
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.close
import platform.posix.closedir
import platform.posix.errno
import platform.posix.ftruncate
import platform.posix.lseek
import platform.posix.mkdir
import platform.posix.open
import platform.posix.opendir
import platform.posix.read
import platform.posix.readdir
import platform.posix.remove
import platform.posix.rename as posixRename
import platform.posix.write

/**
 * 鸿蒙下载目录存储实现，基于 `dengy_app_init` 传入的 `filesDir` 拼接 `<filesDir>/downloads` 路径。
 *
 * 底层通过 POSIX 文件接口进行读写，不改变现有播放与网络链路。
 */
@OptIn(ExperimentalForeignApi::class)
actual object DownloadStorage {

    private var root: String? = null

    actual val supported: Boolean = true

    actual fun init(root: String) {
        this.root = root
        ensureDir(root)
    }

    actual fun isReady(): Boolean = !root.isNullOrEmpty()

    /** 返回沙盒内流式下载临时文件路径，供 `HttpTransport.ohos` 落盘中转分块数据。 */
    internal fun tempStreamPath(id: Long): String? {
        val base = root ?: return null
        ensureDir(base)
        return "$base/.stream_$id.tmp"
    }

    private fun pathOf(relPath: String): String? {
        val base = root ?: return null
        val rel = relPath.replace('\\', '/')
        if (rel.isEmpty() || rel.startsWith("/") || rel.contains("..")) return null
        return "$base/$rel"
    }

    private fun ensureDir(path: String) {
        if (path.isEmpty() || path == "/") return
        val parent = path.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) ensureDir(parent)
        mkdir(path, 495.convert<UInt>())
    }

    private fun writePinned(fd: Int, bytes: ByteArray, offset: Int, length: Int): Boolean {
        if (length <= 0) return true
        return bytes.usePinned { pinned ->
            var off = 0
            while (off < length) {
                val n = write(fd, pinned.addressOf(offset + off), (length - off).convert<ULong>()).convert<Int>()
                if (n < 0 && errno == EINTR) continue
                if (n <= 0) return@usePinned false
                off += n
            }
            true
        }
    }

    private class PosixBufferedSink(
        private val fd: Int,
        bufferSize: Int,
    ) : DownloadSink {
        private val buf = ByteArray(bufferSize)
        private var bufLen = 0
        private var closed = false

        override fun write(bytes: ByteArray, offset: Int, length: Int): Boolean {
            if (closed || offset < 0 || length < 0 || offset + length > bytes.size) return false
            if (length == 0) return true
            if (bufLen + length > buf.size) {
                if (!flush()) return false
                if (length >= buf.size) {
                    return writePinned(fd, bytes, offset, length)
                }
            }
            bytes.copyInto(buf, destinationOffset = bufLen, startIndex = offset, endIndex = offset + length)
            bufLen += length
            return true
        }

        override fun flush(): Boolean {
            if (closed) return false
            if (bufLen <= 0) return true
            val ok = writePinned(fd, buf, 0, bufLen)
            if (ok) bufLen = 0
            return ok
        }

        override fun close() {
            if (closed) return
            try {
                flush()
            } finally {
                closed = true
                close(fd)
            }
        }
    }

    private fun appendAll(path: String, bytes: ByteArray): Boolean {
        val fd = open(path, O_WRONLY or O_CREAT or O_APPEND, 420.convert<UInt>())
        if (fd < 0) return false
        return try {
            writePinned(fd, bytes, 0, bytes.size)
        } finally {
            close(fd)
        }
    }

    private fun writeAll(path: String, bytes: ByteArray): Boolean {
        val fd = open(path, O_WRONLY or O_CREAT or O_TRUNC, 420.convert<UInt>())
        if (fd < 0) return false
        return try {
            writePinned(fd, bytes, 0, bytes.size)
        } finally {
            close(fd)
        }
    }

    actual fun writeBytes(relPath: String, bytes: ByteArray): Boolean {
        val path = pathOf(relPath) ?: return false
        val parent = path.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) ensureDir(parent)
        return writeAll(path, bytes)
    }

    actual fun appendBytes(relPath: String, bytes: ByteArray): Boolean {
        val path = pathOf(relPath) ?: return false
        val parent = path.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) ensureDir(parent)
        return appendAll(path, bytes)
    }

    actual fun openAppendSink(relPath: String, bufferSize: Int): DownloadSink? {
        val path = pathOf(relPath) ?: return null
        val parent = path.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) ensureDir(parent)
        val fd = open(path, O_WRONLY or O_CREAT or O_APPEND, 420.convert<UInt>())
        if (fd < 0) return null
        return PosixBufferedSink(fd, bufferSize.coerceAtLeast(8192))
    }

    actual fun openOffsetSink(relPath: String, offset: Long, bufferSize: Int): DownloadSink? {
        if (offset < 0L) return null
        val path = pathOf(relPath) ?: return null
        val parent = path.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) ensureDir(parent)
        val fd = open(path, O_WRONLY or O_CREAT, 420.convert<UInt>())
        if (fd < 0) return null
        if (lseek(fd, offset.convert(), SEEK_SET).convert<Long>() < 0L) {
            close(fd)
            return null
        }
        return PosixBufferedSink(fd, bufferSize.coerceAtLeast(8192))
    }

    actual fun preallocate(relPath: String, totalBytes: Long): Boolean {
        if (totalBytes < 0L) return false
        val path = pathOf(relPath) ?: return false
        val parent = path.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) ensureDir(parent)
        val fd = open(path, O_WRONLY or O_CREAT, 420.convert<UInt>())
        if (fd < 0) return false
        return try {
            ftruncate(fd, totalBytes.convert()) == 0
        } finally {
            close(fd)
        }
    }

    actual fun readHead(relPath: String, maxBytes: Int): ByteArray? = memScoped {
        if (maxBytes <= 0) return@memScoped ByteArray(0)
        val path = pathOf(relPath) ?: return@memScoped null
        val fd = open(path, O_RDONLY)
        if (fd < 0) return@memScoped null
        try {
            val buf = allocArray<ByteVar>(maxBytes)
            val n = read(fd, buf, maxBytes.convert<ULong>()).convert<Int>()
            if (n <= 0) return@memScoped ByteArray(0)
            return@memScoped ByteArray(n) { buf[it] }
        } finally {
            close(fd)
        }
    }

    actual fun sizeOf(relPath: String): Long {
        val path = pathOf(relPath) ?: return -1L
        val fd = open(path, O_RDONLY)
        if (fd < 0) return -1L
        return try {
            lseek(fd, 0, SEEK_END).convert<Long>()
        } finally {
            close(fd)
        }
    }

    actual fun rename(from: String, to: String): Boolean = memScoped {
        val src = pathOf(from) ?: return@memScoped false
        val dst = pathOf(to) ?: return@memScoped false
        if (src == dst) return@memScoped exists(from)
        val parent = dst.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) ensureDir(parent)
        if (posixRename(src, dst) == 0) return@memScoped true

        val inFd = open(src, O_RDONLY)
        if (inFd < 0) return@memScoped false
        val outFd = open(dst, O_CREAT or O_WRONLY or O_TRUNC, 420.convert<UInt>())
        if (outFd < 0) {
            close(inFd)
            return@memScoped false
        }
        val copyOk = try {
            val buf = allocArray<ByteVar>(8192)
            var ok = true
            while (true) {
                val n = read(inFd, buf, 8192.convert<ULong>()).convert<Int>()
                if (n == 0) break
                if (n < 0) {
                    if (errno == EINTR) continue
                    ok = false
                    break
                }
                var off = 0
                while (off < n) {
                    val w = write(outFd, buf.plus(off), (n - off).convert<ULong>()).convert<Int>()
                    if (w < 0 && errno == EINTR) continue
                    if (w <= 0) {
                        ok = false
                        break
                    }
                    off += w
                }
                if (!ok) break
            }
            ok
        } finally {
            close(inFd)
            close(outFd)
        }
        if (!copyOk) {
            remove(dst)
            return@memScoped false
        }
        remove(src) == 0
    }

    actual fun listParts(relPath: String): List<String> {
        val dirPath = pathOf(relPath) ?: return emptyList()
        val handle = opendir(dirPath) ?: return emptyList()
        val out = mutableListOf<String>()
        try {
            while (true) {
                val entry = readdir(handle) ?: break
                val name = entry.pointed?.d_name?.toKString() ?: continue
                if (name == "." || name == ".." || !name.endsWith(".part")) continue
                out += "$relPath/$name"
            }
        } finally {
            closedir(handle)
        }
        return out
    }

    actual fun exists(relPath: String): Boolean {
        val path = pathOf(relPath) ?: return false
        val fd = open(path, O_RDONLY)
        if (fd < 0) return false
        close(fd)
        return true
    }

    actual fun delete(relPath: String): Boolean {
        val path = pathOf(relPath) ?: return false
        return remove(path) == 0
    }

    actual fun deleteTree(relPath: String): Boolean {
        val path = pathOf(relPath) ?: return false
        val dir = opendir(path)
        if (dir == null) return delete(relPath)
        try {
            while (true) {
                val entry = readdir(dir) ?: break
                val name = entry.pointed?.d_name?.toKString() ?: continue
                if (name == "." || name == "..") continue
                val child = "$path/$name"
                if (!deleteTree(child.substringAfter("$root/", ""))) {
                    remove(child)
                }
            }
        } finally {
            closedir(dir)
        }
        return remove(path) == 0
    }

    actual fun deleteAll(): Boolean {
        val dir = root ?: return false
        val handle = opendir(dir) ?: return true
        var ok = true
        try {
            while (true) {
                val entry = readdir(handle) ?: break
                val name = entry.pointed?.d_name?.toKString() ?: continue
                if (name == "." || name == "..") continue
                if (!deleteTree(name)) ok = false
            }
        } finally {
            closedir(handle)
        }
        return ok
    }

    actual fun fileUrl(relPath: String): String {
        val path = pathOf(relPath) ?: return ""
        return "file://$path"
    }
}

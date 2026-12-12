package com.dengying.player.data.download

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.usePinned
import platform.Foundation.NSFileManager
import platform.posix.O_APPEND
import platform.posix.O_CREAT
import platform.posix.O_RDONLY
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.SEEK_SET
import platform.posix.close
import platform.posix.ftruncate
import platform.posix.lseek
import platform.posix.open
import platform.posix.read
import platform.posix.write

/**
 * iOS 平台下载存储实现，将文件写入应用沙盒的 `Documents/downloads` 目录。
 *
 * 根目录由 [com.dengying.player.ui.MainViewController] 注入，接口仅接受相对路径，底层通过 POSIX `open`/`write` 写入字节。
 */
@OptIn(ExperimentalForeignApi::class)
actual object DownloadStorage {

    private var root: String? = null

    actual val supported: Boolean = true

    actual fun init(root: String) {
        this.root = root
        NSFileManager.defaultManager.createDirectoryAtPath(
            path = root,
            withIntermediateDirectories = true,
            attributes = null,
            error = null,
        )
    }

    actual fun isReady(): Boolean = !root.isNullOrEmpty()

    private fun pathOf(relPath: String): String? {
        val base = root ?: return null
        val rel = relPath.replace('\\', '/')
        if (rel.isEmpty() || rel.startsWith("/") || rel.contains("..")) return null
        return "$base/$rel"
    }

    actual fun writeBytes(relPath: String, bytes: ByteArray): Boolean {
        val path = pathOf(relPath) ?: return false
        val parent = path.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) {
            NSFileManager.defaultManager.createDirectoryAtPath(
                path = parent,
                withIntermediateDirectories = true,
                attributes = null,
                error = null,
            )
        }
        return writeAll(path, bytes)
    }


    actual fun appendBytes(relPath: String, bytes: ByteArray): Boolean {
        val path = pathOf(relPath) ?: return false
        val parent = path.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) {
            NSFileManager.defaultManager.createDirectoryAtPath(
                path = parent,
                withIntermediateDirectories = true,
                attributes = null,
                error = null,
            )
        }
        return appendAll(path, bytes)
    }

    actual fun openAppendSink(relPath: String, bufferSize: Int): DownloadSink? {
        val path = pathOf(relPath) ?: return null
        val parent = path.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) {
            NSFileManager.defaultManager.createDirectoryAtPath(
                path = parent,
                withIntermediateDirectories = true,
                attributes = null,
                error = null,
            )
        }
        val fd = open(path, O_WRONLY or O_CREAT or O_APPEND, 420.convert<UInt>())
        if (fd < 0) return null
        return PosixBufferedSink(fd, bufferSize.coerceAtLeast(8192))
    }

    actual fun openOffsetSink(relPath: String, offset: Long, bufferSize: Int): DownloadSink? {
        if (offset < 0L) return null
        val path = pathOf(relPath) ?: return null
        val parent = path.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) {
            NSFileManager.defaultManager.createDirectoryAtPath(
                path = parent,
                withIntermediateDirectories = true,
                attributes = null,
                error = null,
            )
        }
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
        if (parent.isNotEmpty()) {
            NSFileManager.defaultManager.createDirectoryAtPath(
                path = parent,
                withIntermediateDirectories = true,
                attributes = null,
                error = null,
            )
        }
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
        val attrs = NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)
            ?: return -1L
        val size = attrs[platform.Foundation.NSFileSize] as? Number ?: return -1L
        return size.toLong()
    }

    actual fun rename(from: String, to: String): Boolean {
        val src = pathOf(from) ?: return false
        val dst = pathOf(to) ?: return false
        val parent = dst.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) {
            NSFileManager.defaultManager.createDirectoryAtPath(
                path = parent,
                withIntermediateDirectories = true,
                attributes = null,
                error = null,
            )
        }
        if (NSFileManager.defaultManager.fileExistsAtPath(dst)) {
            if (!NSFileManager.defaultManager.removeItemAtPath(dst, error = null)) return false
        }
        return NSFileManager.defaultManager.moveItemAtPath(src, toPath = dst, error = null)
    }

    actual fun listParts(relPath: String): List<String> {
        val dirPath = pathOf(relPath) ?: return emptyList()
        val names = NSFileManager.defaultManager.contentsOfDirectoryAtPath(dirPath, error = null)
            ?: return emptyList()
        return names.mapNotNull { it as? String }
            .filter { it.endsWith(".part") }
            .map { "$relPath/$it" }
    }

    actual fun exists(relPath: String): Boolean {
        val path = pathOf(relPath) ?: return false
        return NSFileManager.defaultManager.fileExistsAtPath(path)
    }

    actual fun delete(relPath: String): Boolean {
        val path = pathOf(relPath) ?: return false
        if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return true
        return NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }

    actual fun deleteTree(relPath: String): Boolean = delete(relPath)

    actual fun deleteAll(): Boolean {
        val base = root ?: return false
        val names = NSFileManager.defaultManager.contentsOfDirectoryAtPath(base, error = null)
            ?: return true
        var ok = true
        for (name in names) {
            val text = name as? String ?: continue
            if (!NSFileManager.defaultManager.removeItemAtPath("$base/$text", error = null)) {
                ok = false
            }
        }
        return ok
    }

    actual fun fileUrl(relPath: String): String {
        val path = pathOf(relPath) ?: return ""
        return "file://$path"
    }

    private fun writePinned(fd: Int, bytes: ByteArray, offset: Int, length: Int): Boolean {
        if (length <= 0) return true
        return bytes.usePinned { pinned ->
            var off = 0
            while (off < length) {
                val n = write(fd, pinned.addressOf(offset + off), (length - off).convert<ULong>()).convert<Int>()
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
}


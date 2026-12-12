package com.dengying.player.data.download

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

actual object DownloadStorage {

    private val rootLock = Any()

    private interface TrackedSink : DownloadSink {
        val relPath: String
        fun forceClose()
    }

    private val activeSinks = ArrayList<TrackedSink>()

    private fun registerSink(sink: TrackedSink) {
        synchronized(activeSinks) { activeSinks.add(sink) }
    }

    private fun unregisterSink(sink: TrackedSink) {
        synchronized(activeSinks) { activeSinks.remove(sink) }
    }

    private fun normalizeRel(relPath: String): String =
        relPath.replace('\\', '/').trimStart('/').trimEnd('/')

    private fun closeSinksMatching(relPrefix: String?) {
        val norm = relPrefix?.let { normalizeRel(it) }
        val targets = synchronized(activeSinks) {
            if (norm == null) {
                activeSinks.toList()
            } else {
                activeSinks.filter { it.relPath == norm || it.relPath.startsWith("$norm/") }
            }
        }
        for (sink in targets) sink.forceClose()
    }

    private var root: String? = null

    actual val supported: Boolean = true

    actual fun init(root: String) {
        this.root = root
        File(root).mkdirs()
    }

    actual fun isReady(): Boolean = !root.isNullOrEmpty()

    private fun fileOf(relPath: String): File? {
        val base = root ?: return null
        val rel = relPath.replace('\\', '/')
        if (rel.isEmpty() || rel.startsWith("/") || rel.contains("..")) return null
        return File(base, rel)
    }

    actual fun writeBytes(relPath: String, bytes: ByteArray): Boolean {
        val f = fileOf(relPath) ?: return false
        return try {
            f.parentFile?.mkdirs()
            f.writeBytes(bytes)
            true
        } catch (e: Exception) {
            false
        }
    }

    actual fun appendBytes(relPath: String, bytes: ByteArray): Boolean {
        val f = fileOf(relPath) ?: return false
        return try {
            f.parentFile?.mkdirs()
            FileOutputStream(f, true).use { it.write(bytes) }
            true
        } catch (e: Exception) {
            false
        }
    }

    actual fun openAppendSink(relPath: String, bufferSize: Int): DownloadSink? {
        val f = fileOf(relPath) ?: return null
        val normRel = normalizeRel(relPath)
        return try {
            f.parentFile?.mkdirs()
            val stream = BufferedOutputStream(FileOutputStream(f, true), bufferSize.coerceAtLeast(8192))
            val sink = object : TrackedSink {
                override val relPath: String = normRel
                @Volatile
                private var closed = false
                private val ioLock = Any()

                override fun write(bytes: ByteArray, offset: Int, length: Int): Boolean {
                    if (closed || offset < 0 || length < 0 || offset + length > bytes.size) return false
                    if (length == 0) return true
                    return synchronized(ioLock) {
                        if (closed) return@synchronized false
                        try {
                            stream.write(bytes, offset, length)
                            true
                        } catch (_: Exception) {
                            false
                        }
                    }
                }

                override fun flush(): Boolean {
                    if (closed) return false
                    return synchronized(ioLock) {
                        if (closed) return@synchronized false
                        try {
                            stream.flush()
                            true
                        } catch (_: Exception) {
                            false
                        }
                    }
                }

                override fun forceClose() {
                    close()
                }

                override fun close() {
                    synchronized(ioLock) {
                        if (closed) return
                        closed = true
                        runCatching { stream.close() }
                    }
                    unregisterSink(this)
                }
            }
            registerSink(sink)
            sink
        } catch (_: Exception) {
            null
        }
    }

    actual fun openOffsetSink(relPath: String, offset: Long, bufferSize: Int): DownloadSink? {
        if (offset < 0L) return null
        val f = fileOf(relPath) ?: return null
        val normRel = normalizeRel(relPath)
        return try {
            f.parentFile?.mkdirs()
            val raf = RandomAccessFile(f, "rw")
            try {
                raf.seek(offset)
            } catch (e: Exception) {
                runCatching { raf.close() }
                return null
            }
            val cap = bufferSize.coerceAtLeast(8192)
            val sink = object : TrackedSink {
                override val relPath: String = normRel
                private val buf = ByteArray(cap)
                private var bufLen = 0
                @Volatile
                private var closed = false
                private val ioLock = Any()

                override fun write(bytes: ByteArray, offset: Int, length: Int): Boolean {
                    if (closed || offset < 0 || length < 0 || offset + length > bytes.size) return false
                    if (length == 0) return true
                    return synchronized(ioLock) {
                        if (closed) return@synchronized false
                        try {
                            if (bufLen + length > buf.size) {
                                if (bufLen > 0) {
                                    raf.write(buf, 0, bufLen)
                                    bufLen = 0
                                }
                                if (length >= buf.size) {
                                    raf.write(bytes, offset, length)
                                    return@synchronized true
                                }
                            }
                            bytes.copyInto(buf, destinationOffset = bufLen, startIndex = offset, endIndex = offset + length)
                            bufLen += length
                            true
                        } catch (_: Exception) {
                            false
                        }
                    }
                }

                override fun flush(): Boolean {
                    if (closed) return false
                    return synchronized(ioLock) {
                        if (closed) return@synchronized false
                        try {
                            if (bufLen > 0) {
                                raf.write(buf, 0, bufLen)
                                bufLen = 0
                            }
                            true
                        } catch (_: Exception) {
                            false
                        }
                    }
                }

                override fun forceClose() {
                    synchronized(ioLock) {
                        if (closed) return
                        closed = true
                        bufLen = 0
                        runCatching { raf.close() }
                    }
                    unregisterSink(this)
                }

                override fun close() {
                    synchronized(ioLock) {
                        if (closed) return
                        try {
                            if (bufLen > 0) {
                                raf.write(buf, 0, bufLen)
                                bufLen = 0
                            }
                        } catch (_: Exception) {
                        } finally {
                            closed = true
                            runCatching { raf.close() }
                        }
                    }
                    unregisterSink(this)
                }
            }
            registerSink(sink)
            sink
        } catch (_: Exception) {
            null
        }
    }

    actual fun preallocate(relPath: String, totalBytes: Long): Boolean {
        if (totalBytes < 0L) return false
        val f = fileOf(relPath) ?: return false
        return try {
            f.parentFile?.mkdirs()
            RandomAccessFile(f, "rw").use { it.setLength(totalBytes) }
            true
        } catch (_: Exception) {
            false
        }
    }
    actual fun readHead(relPath: String, maxBytes: Int): ByteArray? {
        val f = fileOf(relPath)?.takeIf { it.isFile } ?: return null
        if (maxBytes <= 0) return ByteArray(0)
        return try {
            val out = ByteArrayOutputStream()
            f.inputStream().use { input ->
                val buf = ByteArray(minOf(maxBytes, 8192))
                var remaining = maxBytes
                while (remaining > 0) {
                    val read = input.read(buf, 0, minOf(remaining, buf.size))
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    remaining -= read
                }
            }
            out.toByteArray()
        } catch (e: Exception) {
            null
        }
    }
    actual fun sizeOf(relPath: String): Long =
        fileOf(relPath)?.takeIf { it.isFile }?.length() ?: -1L
    actual fun rename(from: String, to: String): Boolean {
        val src = fileOf(from) ?: return false
        val dst = fileOf(to) ?: return false
        return try {
            dst.parentFile?.mkdirs()
            if (dst.exists() && !dst.delete()) return false
            src.renameTo(dst)
        } catch (e: Exception) {
            false
        }
    }
    actual fun exists(relPath: String): Boolean =
        fileOf(relPath)?.isFile == true

    actual fun delete(relPath: String): Boolean {
        val f = fileOf(relPath) ?: return false
        closeSinksMatching(relPath)
        return try {
            !f.exists() || f.delete()
        } catch (e: Exception) {
            false
        }
    }

    actual fun deleteTree(relPath: String): Boolean {
        val f = fileOf(relPath) ?: return false
        closeSinksMatching(relPath)
        return try {
            if (!f.exists()) true else f.deleteRecursively()
        } catch (e: Exception) {
            false
        }
    }

    actual fun listParts(relPath: String): List<String> {
        val f = fileOf(relPath) ?: return emptyList()
        return f.listFiles { it -> it.isFile && it.name.endsWith(".part") }
            ?.map { "$relPath/${it.name}" } ?: emptyList()
    }
    actual fun deleteAll(): Boolean {
        val base = root ?: return false
        closeSinksMatching(null)
        val f = File(base)
        val children = f.listFiles() ?: return true
        var ok = true
        for (child in children) {
            if (!child.deleteRecursively()) ok = false
        }
        return ok
    }

    actual fun fileUrl(relPath: String): String {
        val f = fileOf(relPath) ?: return ""
        val path = f.absolutePath.replace('\\', '/')
        return if (path.startsWith("/")) "file://$path" else "file:///$path"
    }
}


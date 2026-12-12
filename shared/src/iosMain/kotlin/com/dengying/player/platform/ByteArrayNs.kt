package com.dengying.player.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.set
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.UByteVar
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFRelease
import platform.Foundation.NSData
import platform.Foundation.create
import platform.posix.memcpy

/** iOS 平台 `ByteArray`、`NSData` 与 `CFData` 之间的字节缓冲桥接工具，统一处理空数组等边界转换。 */

/** `ByteArray` → `NSData`。空数组单独处理：`addressOf(0)` 对空数组非法。 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
fun ByteArray.toNSData(): NSData {
    if (isEmpty()) return NSData()
    return usePinned { pinned ->
        NSData.create(bytes = pinned.addressOf(0), length = size.toULong())
    }
}

/** `NSData` → `ByteArray` */
@OptIn(ExperimentalForeignApi::class)
fun NSData.toByteArray(): ByteArray {
    val len = length.toInt()
    if (len == 0) return ByteArray(0)
    val src = bytes ?: return ByteArray(0)
    return ByteArray(len).also { out ->
        out.usePinned { pinned -> memcpy(pinned.addressOf(0), src, length) }
    }
}

/**
 * 将 `ByteArray` 拷贝转换为 `CFDataRef`。
 *
 * 使用深拷贝以避免临时字节数组释放后产生悬垂引用；调用方负责对返回值执行 `CFRelease`。
 */
@OptIn(ExperimentalForeignApi::class)
fun ByteArray.toCFData(): CFDataRef? {
    val src = this
    return memScoped {
        val len = src.size
        val buf = allocArray<UByteVar>(if (len == 0) 1 else len)
        for (i in 0 until len) buf[i] = src[i].toUByte()
        CFDataCreate(null, buf, len.toLong())
    }
}

/**
 * `CFData` → `ByteArray`（**不释放** [ref]，所有权仍归调用方）。
 */
@OptIn(ExperimentalForeignApi::class)
fun cfDataToByteArray(ref: CFDataRef?): ByteArray {
    if (ref == null) return ByteArray(0)
    val len = CFDataGetLength(ref).toInt()
    if (len <= 0) return ByteArray(0)
    val ptr = CFDataGetBytePtr(ref) ?: return ByteArray(0)
    return ByteArray(len) { ptr[it].toByte() }
}

/** 释放一个可能为 null 的 CF 对象（`CFRelease(null)` 会崩，必须判空） */
@OptIn(ExperimentalForeignApi::class)
fun cfRelease(ref: kotlinx.cinterop.COpaquePointer?) {
    if (ref != null) CFRelease(ref)
}

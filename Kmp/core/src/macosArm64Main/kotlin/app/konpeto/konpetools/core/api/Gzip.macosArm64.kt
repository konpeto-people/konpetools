package app.konpeto.konpetools.core.api

// gzip actual（platform.zlib の deflate を gzip ラッパ付きで一発。D-7 の OS プリミティブ穴・HttpServerEngine と同所）。
// windowBits=31（16+15）で zlib が gzip ヘッダ/CRC32/元サイズまで書くため、Swift のような自前コンテナ組み立ては不要。

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVarOf
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import platform.zlib.Z_DEFLATED
import platform.zlib.Z_FINISH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.ZLIB_VERSION
import platform.zlib.deflate
import platform.zlib.deflateBound
import platform.zlib.deflateEnd
import platform.zlib.deflateInit2_
import platform.zlib.z_stream

@OptIn(ExperimentalForeignApi::class)
internal actual fun presentationGzip(data: ByteArray): ByteArray? {
    if (data.isEmpty()) return null
    return memScoped {
        val strm = alloc<z_stream>()
        // gzip ラッパ（windowBits=31）・既定レベル・既定メモリ/戦略
        val init = deflateInit2_(strm.ptr, -1, Z_DEFLATED, 31, 8, 0, ZLIB_VERSION, sizeOf<z_stream>().toInt())
        if (init != Z_OK) return@memScoped null
        try {
            // 出力は deflateBound（最悪ケースの必要領域）に確保 → 1 打ちで収まる
            val bound = deflateBound(strm.ptr, data.size.convert<ULong>()).toInt()
            val out = ByteArray(bound)
            val rc = data.usePinned { pin ->
                out.usePinned { outPin ->
                    strm.next_in = pin.addressOf(0).reinterpret<UByteVarOf<UByte>>()
                    strm.avail_in = data.size.convert()
                    strm.next_out = outPin.addressOf(0).reinterpret<UByteVarOf<UByte>>()
                    strm.avail_out = bound.convert()
                    deflate(strm.ptr, Z_FINISH)
                }
            }
            if (rc != Z_STREAM_END) null else out.copyOf(strm.total_out.toInt())
        } finally {
            deflateEnd(strm.ptr)
        }
    }
}

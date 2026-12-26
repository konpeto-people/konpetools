package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.presentationGzip
import app.konpeto.konpetools.core.api.presentationGzipIfSmaller
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** gzip（Swift gzipIfSmaller 対応）の検査。実 HTTP 往復は check-api（curl --compressed）が正。 */
class PresentationGzipTests {

    @Test
    fun compressibleBodyShrinksWithGzipContainer() {
        val data = ("座談会のスナップショット。".repeat(400)).encodeToByteArray()
        val zipped = assertNotNull(presentationGzipIfSmaller(data))
        assertTrue(zipped.size < data.size)
        // gzip マジック + _deflate + フッタ（CRC32 + ISIZE）の形
        assertEquals(0x1f.toByte(), zipped[0])
        assertEquals(0x8b.toByte(), zipped[1])
        assertEquals(0x08.toByte(), zipped[2])
        val isize = data.size.toUInt()
        // ISIZE はリトルエンディアン 4 バイト（末尾 4 _byte を LE で読む）
        val tail = zipped.takeLast(4).reversed().fold(0u) { acc, b -> (acc shl 8) or (b.toUInt() and 0xffu) }
        assertEquals(isize, tail) // ISIZE = 元サイズ mod 2^32
    }

    @Test
    fun incompressibleTinyBodyStaysUncompressed() {
        // 生データに gzip ヘッダを被せない契約（ZlibError 対策・Swift と同じ理由）
        assertNull(presentationGzipIfSmaller("ok\n".encodeToByteArray()))
        assertNull(presentationGzip(byteArrayOf()))
    }
}

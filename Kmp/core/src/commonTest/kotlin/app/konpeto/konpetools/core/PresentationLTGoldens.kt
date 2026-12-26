package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.PresentationControl
import app.konpeto.konpetools.core.api.PresentationItem
import app.konpeto.konpetools.core.api.PresentationItemKind
import app.konpeto.konpetools.core.api.PresentationOnairKind
import app.konpeto.konpetools.core.api.PresentationOnairRef
import app.konpeto.konpetools.core.api.PresentationSession
import app.konpeto.konpetools.core.api.PresentationState
import app.konpeto.konpetools.core.api.PresentationTheme
import app.konpeto.konpetools.core.api.PresentationTopic
import app.konpeto.konpetools.core.api.PresentationTokens
import app.konpeto.konpetools.core.api.presentationDefaultTheme

// ============================================================================
// **生成物（編集禁止）**: `--lt-serve` Kotlin 実装の Swift golden 固定値。
//
// 抽出元（Swift 正・2026-12-26 実測）:
//   - JSON body: `swift build --package-path Core` にリンクした検査プログラムから
//     `PresentationJSONEncode.encode(...)` の実出力（検査台 tmp/lt-golden/golden.swift）
//   - HTTP 応答全 byte 列: 上記 body + `Sources/PresentationServer.swift write(_:)` の
//     ヘッダ順（reply.headers → x-robots-tag → connection: close → content-length）再現
//   - SSE フレーム: `Sources/PresentationServer.swift frameBytes(_:)` 同一ロジック再現
//   - healthz body は Swift 側 "ok konpetools (swift)\n"。Kotlin は意図的に
//     "ok konpetools (kotlin)\n"（check-api の契約は "konpetools"  substring。司会報告済み）
//
// 決定的セッション（[ltGoldenState]）は Swift 検査台と同一の注入値。
// 片方だけ変えると byte 一致検査が赤になる（両側同時に変更すること）。
// ============================================================================

/** golden セッションの 4 トークン（22 字 base64url 形。Swift 検査台と同一）。 */
object LtGoldenTokens {
    const val P = "PPPPPPPPPPPPPPPPPPPP01"
    const val D = "DDDDDDDDDDDDDDDDDDDD02"
    const val H = "HHHHHHHHHHHHHHHHHHHH03"
    const val M = "MMMMMMMMMMMMMMMMMMMM04"
}

/** golden 用 topic 1 件（`SSE_FRAME_TOPICS` の元）。 */
fun ltGoldenTopic(): PresentationTopic =
    PresentationTopic(id = "t_a1b2c3d4e5f6", title = "第1議題", detail = "背景整理", createdAt = 1_699_999_990_000)

/** golden 用 comment 1 件（hidden なし。`SSE_FRAME_ITEM_COMMENT` の元）。 */
fun ltGoldenComment(): PresentationItem = PresentationItem(
    id = "c_a1b2c3d4e5f6", seq = 1, kind = PresentationItemKind.COMMENT,
    text = "こんにちは世界", nickname = "太郎", createdAt = 1_699_999_991_000, hidden = null,
)

/** golden 用 question 1 件（hidden=true。`SSE_FRAME_ITEM_QUESTION` の元）。 */
fun ltGoldenQuestion(): PresentationItem = PresentationItem(
    id = "q_a1b2c3d4e5f6", seq = 2, kind = PresentationItemKind.QUESTION,
    text = "質問がありますか", nickname = "", createdAt = 1_699_999_992_000, hidden = true,
)

/** golden 決定的セッション（Swift 検査台と同一注入値・baseUrl http://127.0.0.1:8791・seq 2）。 */
fun ltGoldenSession(): PresentationSession = PresentationSession(
    tokens = PresentationTokens(p = LtGoldenTokens.P, d = LtGoldenTokens.D, h = LtGoldenTokens.H, m = LtGoldenTokens.M),
    baseUrl = "http://127.0.0.1:8791",
    startedAt = 1_700_000_000_000,
    seq = 2,
    topics = listOf(ltGoldenTopic()),
    items = listOf(ltGoldenComment(), ltGoldenQuestion()),
    onair = PresentationOnairRef(kind = PresentationOnairKind.TOPIC, id = "t_a1b2c3d4e5f6"),
    control = PresentationControl(paused = false, clap = false, subtitles = true),
    share = app.konpeto.konpetools.core.api.PresentationShare.OFF,
    theme = presentationDefaultTheme,
    idleNote = app.konpeto.konpetools.core.api.PRESENTATION_DEFAULT_IDLE_NOTE,
)

/** golden 決定的セッションの [PresentationState]（ring は空・resume 直後の形）。 */
fun ltGoldenState(): PresentationState = PresentationState(ltGoldenSession())

/** 生成 golden 定数（由来は各 doc コメントの実測 byte 数）。 */
object PresentationLTGoldens {
    /** GET /api/d/state body（PresentationJSONEncode.encode(displayState())）（Swift 実測 287 byte）。 */
    const val JSON_DISPLAY_STATE: String =
        "{\"seq\":2,\"onair\":{\"kind\":\"topic\",\"id\":\"t_a1b2c3d4e5f6\",\"title\":\"第1議題\",\"detail\":\"背景整理\"},\"control\":{\"paused\":false,\"clap\":false,\"subtitles\":true},\"share\":{\"state\":\"off\",\"kind\":null,\"label\":\"\",\"updatedAt\":0},\"theme\":\"dark\",\"idleNote\":\"QR を読み込むと書き込めます\"}"

    /** GET /api/h/state body（Swift 実測 667 byte）。 */
    const val JSON_HOST_STATE: String =
        "{\"seq\":2,\"onair\":{\"kind\":\"topic\",\"id\":\"t_a1b2c3d4e5f6\",\"title\":\"第1議題\",\"detail\":\"背景整理\"},\"control\":{\"paused\":false,\"clap\":false,\"subtitles\":true},\"share\":{\"state\":\"off\",\"kind\":null,\"label\":\"\",\"updatedAt\":0},\"theme\":\"dark\",\"idleNote\":\"QR を読み込むと書き込めます\",\"topics\":[{\"id\":\"t_a1b2c3d4e5f6\",\"title\":\"第1議題\",\"detail\":\"背景整理\",\"createdAt\":1699999990000}],\"items\":[{\"id\":\"c_a1b2c3d4e5f6\",\"seq\":1,\"kind\":\"comment\",\"text\":\"こんにちは世界\",\"nickname\":\"太郎\",\"createdAt\":1699999991000},{\"id\":\"q_a1b2c3d4e5f6\",\"seq\":2,\"kind\":\"question\",\"text\":\"質問がありますか\",\"nickname\":\"\",\"createdAt\":1699999992000,\"hidden\":true}]}"

    /** GET /api/p/<t>/onair body（Swift 実測 101 byte）。 */
    const val JSON_PAD_ONAIR: String =
        "{\"seq\":2,\"onair\":{\"kind\":\"topic\",\"id\":\"t_a1b2c3d4e5f6\",\"title\":\"第1議題\",\"detail\":\"背景整理\"}}"

    /** GET /api/h/urls body（Swift 実測 297 byte）。 */
    const val JSON_HOST_URLS: String =
        "{\"base\":\"http://127.0.0.1:8791\",\"local\":\"http://127.0.0.1:8791\",\"participant\":\"http://127.0.0.1:8791/p/PPPPPPPPPPPPPPPPPPPP01\",\"display\":\"http://127.0.0.1:8791/d/DDDDDDDDDDDDDDDDDDDD02\",\"host\":\"http://127.0.0.1:8791/h/HHHHHHHHHHHHHHHHHHHH03\",\"mic\":\"http://127.0.0.1:8791/m/MMMMMMMMMMMMMMMMMMMM04\"}"

    /** GET /robots.txt 応答全 byte 列（ヘッダ順含む）（Swift 実測 158 byte）。 */
    const val HTTP_ROBOTS_FULL: String =
        "HTTP/1.1 200 OK\r\ncontent-type: text/plain; charset=UTF-8\r\nx-robots-tag: noindex, nofollow\r\nconnection: close\r\ncontent-length: 26\r\n\r\nUser-agent: *\nDisallow: /\n"

    /** 404 同型応答全 byte 列（Swift 実測 173 byte）。 */
    const val HTTP_NOTFOUND_FULL: String =
        "HTTP/1.1 404 Not Found\r\ncontent-type: text/plain; charset=UTF-8\r\nx-robots-tag: noindex, nofollow\r\nconnection: close\r\ncontent-length: 34\r\n\r\nこのページはありません\n"

    /** GET /api/d/state 応答全 byte 列（ヘッダ順: content-type → x-robots-tag → connection → content-length）（Swift 実測 411 byte）。 */
    const val HTTP_DISPLAY_STATE_FULL: String =
        "HTTP/1.1 200 OK\r\ncontent-type: application/json\r\nx-robots-tag: noindex, nofollow\r\nconnection: close\r\ncontent-length: 287\r\n\r\n{\"seq\":2,\"onair\":{\"kind\":\"topic\",\"id\":\"t_a1b2c3d4e5f6\",\"title\":\"第1議題\",\"detail\":\"背景整理\"},\"control\":{\"paused\":false,\"clap\":false,\"subtitles\":true},\"share\":{\"state\":\"off\",\"kind\":null,\"label\":\"\",\"updatedAt\":0},\"theme\":\"dark\",\"idleNote\":\"QR を読み込むと書き込めます\"}"

    /** GET /api/h/state 応答全 byte 列（Swift 実測 791 byte）。 */
    const val HTTP_HOST_STATE_FULL: String =
        "HTTP/1.1 200 OK\r\ncontent-type: application/json\r\nx-robots-tag: noindex, nofollow\r\nconnection: close\r\ncontent-length: 667\r\n\r\n{\"seq\":2,\"onair\":{\"kind\":\"topic\",\"id\":\"t_a1b2c3d4e5f6\",\"title\":\"第1議題\",\"detail\":\"背景整理\"},\"control\":{\"paused\":false,\"clap\":false,\"subtitles\":true},\"share\":{\"state\":\"off\",\"kind\":null,\"label\":\"\",\"updatedAt\":0},\"theme\":\"dark\",\"idleNote\":\"QR を読み込むと書き込めます\",\"topics\":[{\"id\":\"t_a1b2c3d4e5f6\",\"title\":\"第1議題\",\"detail\":\"背景整理\",\"createdAt\":1699999990000}],\"items\":[{\"id\":\"c_a1b2c3d4e5f6\",\"seq\":1,\"kind\":\"comment\",\"text\":\"こんにちは世界\",\"nickname\":\"太郎\",\"createdAt\":1699999991000},{\"id\":\"q_a1b2c3d4e5f6\",\"seq\":2,\"kind\":\"question\",\"text\":\"質問がありますか\",\"nickname\":\"\",\"createdAt\":1699999992000,\"hidden\":true}]}"

    /** GET /api/p/<t>/onair 応答全 byte 列（Swift 実測 225 byte）。 */
    const val HTTP_PAD_ONAIR_FULL: String =
        "HTTP/1.1 200 OK\r\ncontent-type: application/json\r\nx-robots-tag: noindex, nofollow\r\nconnection: close\r\ncontent-length: 101\r\n\r\n{\"seq\":2,\"onair\":{\"kind\":\"topic\",\"id\":\"t_a1b2c3d4e5f6\",\"title\":\"第1議題\",\"detail\":\"背景整理\"}}"

    /** GET /api/h/urls 応答全 byte 列（Swift 実測 421 byte）。 */
    const val HTTP_HOST_URLS_FULL: String =
        "HTTP/1.1 200 OK\r\ncontent-type: application/json\r\nx-robots-tag: noindex, nofollow\r\nconnection: close\r\ncontent-length: 297\r\n\r\n{\"base\":\"http://127.0.0.1:8791\",\"local\":\"http://127.0.0.1:8791\",\"participant\":\"http://127.0.0.1:8791/p/PPPPPPPPPPPPPPPPPPPP01\",\"display\":\"http://127.0.0.1:8791/d/DDDDDDDDDDDDDDDDDDDD02\",\"host\":\"http://127.0.0.1:8791/h/HHHHHHHHHHHHHHHHHHHH03\",\"mic\":\"http://127.0.0.1:8791/m/MMMMMMMMMMMMMMMMMMMM04\"}"

    /** SSE 応答 head（content-length なし）（Swift 実測 181 byte）。 */
    const val SSE_HEAD: String =
        "HTTP/1.1 200 OK\r\ncontent-type: text/event-stream; charset=utf-8\r\ncache-control: no-cache, no-transform\r\nx-accel-buffering: no\r\nx-robots-tag: noindex, nofollow\r\nconnection: close\r\n\r\n"

    /** 上映 snapshot 初フレーム（Swift 実測 317 byte）。 */
    const val SSE_SNAPSHOT_DISPLAY_FRAME: String =
        "id: 2\nevent: snapshot\ndata: {\"seq\":2,\"onair\":{\"kind\":\"topic\",\"id\":\"t_a1b2c3d4e5f6\",\"title\":\"第1議題\",\"detail\":\"背景整理\"},\"control\":{\"paused\":false,\"clap\":false,\"subtitles\":true},\"share\":{\"state\":\"off\",\"kind\":null,\"label\":\"\",\"updatedAt\":0},\"theme\":\"dark\",\"idleNote\":\"QR を読み込むと書き込めます\"}\n\n"

    /** 司会 snapshot 初フレーム（Swift 実測 697 byte）。 */
    const val SSE_SNAPSHOT_HOST_FRAME: String =
        "id: 2\nevent: snapshot\ndata: {\"seq\":2,\"onair\":{\"kind\":\"topic\",\"id\":\"t_a1b2c3d4e5f6\",\"title\":\"第1議題\",\"detail\":\"背景整理\"},\"control\":{\"paused\":false,\"clap\":false,\"subtitles\":true},\"share\":{\"state\":\"off\",\"kind\":null,\"label\":\"\",\"updatedAt\":0},\"theme\":\"dark\",\"idleNote\":\"QR を読み込むと書き込めます\",\"topics\":[{\"id\":\"t_a1b2c3d4e5f6\",\"title\":\"第1議題\",\"detail\":\"背景整理\",\"createdAt\":1699999990000}],\"items\":[{\"id\":\"c_a1b2c3d4e5f6\",\"seq\":1,\"kind\":\"comment\",\"text\":\"こんにちは世界\",\"nickname\":\"太郎\",\"createdAt\":1699999991000},{\"id\":\"q_a1b2c3d4e5f6\",\"seq\":2,\"kind\":\"question\",\"text\":\"質問がありますか\",\"nickname\":\"\",\"createdAt\":1699999992000,\"hidden\":true}]}\n\n"

    /** item（hidden なし）フレーム byte 列（Swift 実測 151 byte）。 */
    const val SSE_FRAME_ITEM_COMMENT: String =
        "id: 1\nevent: item\ndata: {\"id\":\"c_a1b2c3d4e5f6\",\"seq\":1,\"kind\":\"comment\",\"text\":\"こんにちは世界\",\"nickname\":\"太郎\",\"createdAt\":1699999991000}\n\n"

    /** item（hidden=true）フレーム byte 列（Swift 実測 163 byte）。 */
    const val SSE_FRAME_ITEM_QUESTION: String =
        "id: 2\nevent: item\ndata: {\"id\":\"q_a1b2c3d4e5f6\",\"seq\":2,\"kind\":\"question\",\"text\":\"質問がありますか\",\"nickname\":\"\",\"createdAt\":1699999992000,\"hidden\":true}\n\n"

    /** topics フレーム byte 列（Swift 実測 124 byte）。 */
    const val SSE_FRAME_TOPICS: String =
        "id: 3\nevent: topics\ndata: [{\"id\":\"t_a1b2c3d4e5f6\",\"title\":\"第1議題\",\"detail\":\"背景整理\",\"createdAt\":1699999990000}]\n\n"

}

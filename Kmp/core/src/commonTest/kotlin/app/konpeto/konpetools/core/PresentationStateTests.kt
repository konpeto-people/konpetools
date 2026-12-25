package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.PresentationControl
import app.konpeto.konpetools.core.api.PresentationEvent
import app.konpeto.konpetools.core.api.PresentationFrame
import app.konpeto.konpetools.core.api.PresentationItem
import app.konpeto.konpetools.core.api.PresentationItemKind
import app.konpeto.konpetools.core.api.PresentationJSON
import app.konpeto.konpetools.core.api.PresentationJSONEncode
import app.konpeto.konpetools.core.api.PresentationOnairKind
import app.konpeto.konpetools.core.api.PresentationOnairRef
import app.konpeto.konpetools.core.api.PresentationOnairView
import app.konpeto.konpetools.core.api.PresentationRandom
import app.konpeto.konpetools.core.api.PresentationSession
import app.konpeto.konpetools.core.api.PresentationShare
import app.konpeto.konpetools.core.api.PresentationShareKind
import app.konpeto.konpetools.core.api.PresentationSharePatch
import app.konpeto.konpetools.core.api.PresentationShareState
import app.konpeto.konpetools.core.api.PresentationState
import app.konpeto.konpetools.core.api.PresentationTheme
import app.konpeto.konpetools.core.api.PresentationTopicPatch
import app.konpeto.konpetools.core.api.PresentationValidated
import app.konpeto.konpetools.core.api.parsePresentationJSON
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * LT-System `apps/server/src/state.test.ts` の 1:1 ポート（`PresentationStateTests.swift` の移管）。
 * `fresh()` は setUp 相当。時計は `clock` を固定して決定的にする（TS テストの
 * 「session.share.updatedAt を直接書き換える」は注入した `now` 経由で同じ検証に寄せる）。
 */
class PresentationStateTests {
    private lateinit var store: PresentationState
    private var clock: Long = 1_700_000_000_000

    /** TS `fresh()`。トークンは実 random（検査は形しか見ない）。時計はテスト変数 `clock` に従う。 */
    private fun fresh() {
        clock = 1_700_000_000_000
        store = PresentationState(
            PresentationState.createSession("http://localhost:1", { 1_700_000_000_000 }) { PresentationRandom.newToken() },
        )
        store.now = { clock }
        store.makeToken = { PresentationRandom.newToken() }
    }

    @BeforeTest
    fun setUp() {
        fresh()
    }

    // --- ヘルパー ---------------------------------------------------------

    private fun events(frames: List<PresentationFrame>?): List<String> = frames?.map { it.event } ?: emptyList()

    /** 配信 JSON のキー集合（キーの有無・不在の検査用。Swift テストの `keys(_:)` 相当）。 */
    private fun keys(json: String): Set<String> =
        (parsePresentationJSON(json) as? PresentationJSON.Obj)?.fields?.keys ?: emptySet()

    // --- seq ---------------------------------------------------------------

    @Test
    fun test投稿のseqと配信フレームのseqが常に一致する() {
        val seen = mutableListOf<PresentationFrame>()
        val off = store.onFrame { seen.add(it) }
        val first = store.addItem(PresentationItemKind.COMMENT, "a", "")
        val second = store.addItem(PresentationItemKind.COMMENT, "b", "")
        store.addTopic("t", "")
        off()
        assertEquals(listOf(1L, 2L), listOf(first.seq, second.seq))
        assertEquals(listOf(1L, 2L, 3L), seen.map { it.seq })
        assertEquals(listOf(PresentationEvent.ITEM, PresentationEvent.ITEM, PresentationEvent.TOPICS), events(seen))
        assertEquals(3L, store.session.seq)
    }

    @Test
    fun testhideとclearは記録を消さずに配信だけする() {
        val item = store.addItem(PresentationItemKind.COMMENT, "消したい", "")
        store.hideItem(item.id)
        store.clearScreen()
        assertEquals(1, store.session.items.size)
        assertEquals(true, store.session.items[0].hidden) // 記録は残す。司会一覧と export に見える
        assertEquals(listOf(PresentationEvent.HIDE, PresentationEvent.CLEAR), events(store.framesSince(0)).drop(1))
    }

    // --- ring buffer -------------------------------------------------------

    @Test
    fun testringは300件まで保持し1件でも割れたらnull() {
        for (i in 0..PresentationState.RING) store.addItem(PresentationItemKind.COMMENT, "$i", "") // RING+1 件
        assertEquals(PresentationState.RING + 1L, store.session.seq)

        val replay = store.framesSince(1) // 2..RING+1 は揃っている
        assertEquals(PresentationState.RING, replay?.size)
        assertEquals(2L, replay?.first()?.seq)
        assertEquals(PresentationState.RING + 1L, replay?.get(PresentationState.RING - 1)?.seq)
        assertNull(store.framesSince(0)) // 1 件目を取りこぼしている → snapshot
    }

    @Test
    fun test受け取り済みは空未来はnull() {
        store.addItem(PresentationItemKind.COMMENT, "1 件目", "")
        assertEquals(0, store.framesSince(1)?.size) // 既に受け取り済み（null ではなく空配列）
        assertEquals(1, store.framesSince(0)?.size)
        assertNull(store.framesSince(store.session.seq + 1)) // 未来（クライアント時計が飛んだ等）
        // TS の `Number.isInteger` ガード（NaN / 1.5 → null）は Long が型で担保する。
        // 小数・非数の last-event-id はシェル側のルートで snapshot 扱いにする（check-api で検査）
    }

    // --- onair -------------------------------------------------------------

    @Test
    fun test存在しない議題や質問は上映できない() {
        if (store.setOnair(PresentationOnairRef(PresentationOnairKind.TOPIC, "t_nope")) is PresentationValidated.Ok) {
            fail("弾けるはず")
        }
        val comment = store.addItem(PresentationItemKind.COMMENT, "コメント", "")
        if (store.setOnair(PresentationOnairRef(PresentationOnairKind.QUESTION, comment.id)) is PresentationValidated.Ok) {
            fail("質問しか上映できない")
        }
        assertNull(store.session.onair)
    }

    @Test
    fun test質問を上映するとタイトルに質問本文が乗る() {
        val question = store.addItem(PresentationItemKind.QUESTION, "なぜ SSE なのか", "太郎")
        val r = store.setOnair(PresentationOnairRef(PresentationOnairKind.QUESTION, question.id))
        if (r is PresentationValidated.Ng) fail(r.error)
        assertEquals(
            PresentationOnairView(kind = PresentationOnairKind.QUESTION, id = question.id, title = "なぜ SSE なのか", detail = ""),
            store.displayState().onair,
        )
    }

    @Test
    fun test議題の補足は上映へ伝わるし上映中の編集も即反映() {
        val topic = store.addTopic("第1議題", "前提の整理")
        store.setOnair(PresentationOnairRef(PresentationOnairKind.TOPIC, topic.id))
        assertEquals("前提の整理", store.displayState().onair.detail)
        store.patchTopic(topic.id, PresentationTopicPatch(detail = ""))
        assertEquals("", store.displayState().onair.detail) // 空なら上映では 1 行も場所を取らない
    }

    @Test
    fun test上映中の議題を消すと待機状態に戻る() {
        val topic = store.addTopic("第1議題", "")
        store.setOnair(PresentationOnairRef(PresentationOnairKind.TOPIC, topic.id))
        if (store.deleteTopic(topic.id) is PresentationValidated.Ng) fail("成功するはず")
        assertNull(store.session.onair)
        assertNull(store.displayState().onair.title)
        if (store.deleteTopic(topic.id) is PresentationValidated.Ok) fail("2 回目の削除は弾けるはず")
    }

    @Test
    fun test質問を議題に登録してそのまま上映する() {
        val question = store.addItem(PresentationItemKind.QUESTION, "記録はどうなるの", "花子")
        val ok = store.questionToTopic(question.id) as? PresentationValidated.Ok ?: return fail("成功するはず")
        val topic = ok.value
        assertEquals("記録はどうなるの", topic.title) // 実測: 質問本文そのまま（最初の行だけには切らない）
        assertEquals("出典: 花子", topic.detail)
        assertEquals(
            PresentationOnairView(kind = PresentationOnairKind.TOPIC, id = topic.id, title = "記録はどうなるの", detail = "出典: 花子"),
            store.displayState().onair,
        )
        if (store.questionToTopic("q_nope") is PresentationValidated.Ok) fail("弾けるはず")
    }

    @Test
    fun test目次を上映すると登録済み議題の一覧が配信へ出る() {
        val first = store.addTopic("第1議題", "内訳は内緒")
        store.addTopic("第2議題", "")
        if (store.setOnair(PresentationOnairRef(PresentationOnairKind.TOC, "toc")) is PresentationValidated.Ng) {
            fail("目次の id は照合しない")
        }
        assertEquals(
            PresentationOnairView(
                kind = PresentationOnairKind.TOC, id = "toc", title = null, // 「目次」badge がタイトルを兼ねる
                detail = "", toc = listOf("第1議題", "第2議題"),
            ),
            store.displayState().onair,
        )
        assertFalse(PresentationJSONEncode.encode(store.displayState().onair).contains("内訳は内緒"))
        store.deleteTopic(first.id)
        assertEquals(listOf("第2議題"), store.displayState().onair.toc)
    }

    @Test
    fun test目次を上映中に議題を変えるとonairで更新が伝わる() {
        store.setOnair(PresentationOnairRef(PresentationOnairKind.TOC, "toc"))
        val seen = mutableListOf<String>()
        val off = store.onFrame { seen.add(it.event) }
        val topic = store.addTopic("第1議題", "")
        store.patchTopic(topic.id, PresentationTopicPatch(title = "第1議題直"))
        off()
        assertEquals(
            listOf(PresentationEvent.TOPICS, PresentationEvent.ONAIR, PresentationEvent.TOPICS, PresentationEvent.ONAIR),
            seen,
        )
        assertEquals(listOf("第1議題直"), store.displayState().onair.toc)
    }

    @Test
    fun test目次を上映していないとき射影にtocは無い() {
        store.addTopic("極秘議題", "内訳")
        assertNull(store.displayState().onair.toc) // 議題一覧を配信から抜かせない
        assertNull(store.padState().onair.toc)
    }

    // --- 射影 ---------------------------------------------------------------

    @Test
    fun test上映にはonairとcontrolと共有状態と背景だけ() {
        store.addTopic("極秘議題", "内訳")
        store.addItem(PresentationItemKind.COMMENT, "コメント", "")
        assertEquals(setOf("control", "idleNote", "onair", "seq", "share", "theme"), keys(PresentationJSONEncode.encode(store.displayState())))
        assertFalse(PresentationJSONEncode.encode(store.displayState()).contains("極秘議題"))
        assertEquals(
            setOf("control", "idleNote", "items", "onair", "seq", "share", "theme", "topics"),
            keys(PresentationJSONEncode.encode(store.hostState())),
        )
        // ★参加者の射影に `theme` が無いこと = 客席は司会の背景に縛られず自分の端末が真実（P20）
        assertEquals(setOf("onair", "seq"), keys(PresentationJSONEncode.encode(store.padState())))
    }

    @Test
    fun test司会のsnapshotにはHOST_WINDOW件だけ載せる() {
        for (i in 0..PresentationState.HOST_WINDOW) store.addItem(PresentationItemKind.COMMENT, "$i", "") // 501 件
        val view = store.hostState()
        assertEquals(PresentationState.HOST_WINDOW, view.items.size)
        assertEquals("1", view.items.first().text) // 古い方から落ちる（新しい方は全部残る）
        assertEquals(PresentationState.HOST_WINDOW + 1, store.toSnapshot().session.items.size) // export は全件
    }

    @Test
    fun testcontrolの変更は伝わる射影を書き換えても内部状態は変わらない() {
        store.setPaused(true)
        val view = store.displayState()
        // Kotlin の data class は immutable な値型（Swift の値型コピー = TS の `{...}` 射影と同じ守り）。
        // 射影を受け取った側が paused を false に書き戻す操作は型として存在せず、内部状態は不変
        assertTrue(view.control.paused)
        assertTrue(store.displayState().control.paused)
        val last = store.framesSince(0)!!.last()
        assertEquals(1L, last.seq)
        assertEquals(PresentationEvent.CONTROL, last.event)
        assertEquals("""{"paused":true,"clap":false,"subtitles":true}""", last.sseData())
    }

    // --- 画面共有 -----------------------------------------------------------

    @Test
    fun testsetShareはringに載る() {
        val before = store.session.seq
        val share = store.setShare(
            PresentationSharePatch(state = PresentationShareState.CONNECTING, kind = PresentationShareKind.SCREEN, label = "Keynote — Window"),
        )
        assertEquals(PresentationShareState.CONNECTING, share.state)
        assertEquals(PresentationShareKind.SCREEN, share.kind)
        assertEquals("Keynote — Window", share.label)
        assertTrue(share.updatedAt > 0)
        val frames = store.framesSince(before)!!
        assertEquals(1, frames.size)
        assertEquals(before + 1, frames[0].seq)
        assertEquals(PresentationEvent.SHARE, frames[0].event)
        assertEquals(share, store.displayState().share)
    }

    @Test
    fun test射影を書き換えても内部状態が変わらない() {
        store.setShare(PresentationSharePatch(state = PresentationShareState.LIVE))
        val view = store.displayState()
        // view は immutable data class の値（射影から内部状態へ書き返す経路は型として存在しない）
        assertEquals(PresentationShareState.LIVE, view.share.state)
        assertEquals(PresentationShareState.LIVE, store.displayState().share.state)
    }

    @Test
    fun testrelayはringを通らないseqもsince再生も汚れない() {
        store.addItem(PresentationItemKind.COMMENT, "a", "")
        val before = store.session.seq
        val seen = mutableListOf<PresentationFrame>()
        val off = store.onFrame { seen.add(it) }
        store.relay(
            PresentationEvent.SIGNAL,
            PresentationJSON.Obj(linkedMapOf("from" to PresentationJSON.Str("host"), "type" to PresentationJSON.Str("offer"))),
        )
        off()
        assertEquals(before, store.session.seq) // last-event-id が進まない
        assertEquals(emptyList(), store.framesSince(before)) // 再接続の再生に SDP が混ざらない
        assertEquals(1, seen.size)
        assertEquals(0L, seen[0].seq)
        assertEquals(PresentationEvent.SIGNAL, seen[0].event)
    }

    @Test
    fun testconnectingだけ見張りliveを時間で切らない() {
        store.setShare(PresentationSharePatch(state = PresentationShareState.CONNECTING)) // updatedAt = clock
        assertTrue(store.shareStale(clock + PresentationState.SHARE_CONNECT_TIMEOUT_MS + 1))
        store.touchShare() // signal が飛んできた = 生きている（updatedAt を現在へ）
        assertFalse(store.shareStale(clock))

        store.setShare(PresentationSharePatch(state = PresentationShareState.LIVE))
        // 「遥か昔でも live は切らない」= connecting でなければ何をしても false。見張りは上映の映像側
        assertFalse(store.shareStale(clock + 10_000_000))
        store.touchShare()
        assertEquals(PresentationShareState.LIVE, store.session.share.state)

        store.stopShare()
        assertFalse(store.shareStale(clock + 10_000_000)) // off は見張らない
    }

    @Test
    fun testexportにもresumeにも共有を残さない() {
        store.setShare(
            PresentationSharePatch(state = PresentationShareState.LIVE, kind = PresentationShareKind.SCREEN, label = "Keynote — Window"),
        )
        val saved = store.toSnapshot()
        assertEquals(PresentationShare.OFF, saved.session.share) // {state off, kind null, label "", updatedAt 0}

        fresh()
        val restored = store.fromSnapshot(parsePresentationJSON(PresentationJSONEncode.encode(saved)))
        assertEquals(PresentationShare.OFF, restored?.share)
    }

    // --- 拍手（P12）---------------------------------------------------------

    @Test
    fun testsetClapは変化したときだけringに載せる() {
        val before = store.session.seq
        assertEquals(PresentationControl(paused = false, clap = true, subtitles = true), store.setClap(true))
        assertEquals(1, store.framesSince(before)?.size)

        // 司会は長押し中 1 秒ごとに**同じ値**を送る。framesSince が 1 のまま = 配信されていない
        repeat(5) { assertEquals(PresentationControl(paused = false, clap = true, subtitles = true), store.setClap(true)) }
        assertEquals(1, store.framesSince(before)?.size)

        store.setClap(false)
        assertEquals(listOf(PresentationEvent.CONTROL, PresentationEvent.CONTROL), events(store.framesSince(before)))
        assertEquals(2L, store.session.seq - before) // 1 回の拍手 = ring 2 枠だけ
    }

    @Test
    fun test拍手のlease更新が止まればstaletouchで延びる() {
        assertFalse(store.clapStale()) // 拍手していないときは見張らない
        store.setClap(true) // clapAt = clock
        assertFalse(store.clapStale(clock))
        assertFalse(store.clapStale(clock + PresentationState.CLAP_LEASE_MS / 2)) // lease の半分ではまだ切るな
        assertTrue(store.clapStale(clock + PresentationState.CLAP_LEASE_MS * 3)) // 更新なしで過ぎたら切る
        store.touchClap()
        assertFalse(store.clapStale(clock + PresentationState.CLAP_LEASE_MS / 2)) // 更新 ping で延びる
        store.setClap(false)
        assertFalse(store.clapStale(clock + PresentationState.CLAP_LEASE_MS * 3)) // off は見張らない
    }

    @Test
    fun test止を押しても拍手が消えない() {
        store.setClap(true)
        assertEquals(PresentationControl(paused = true, clap = true, subtitles = true), store.setPaused(true))
        assertEquals(PresentationControl(paused = true, clap = true, subtitles = true), store.displayState().control)
        store.setClap(false)
        assertEquals(PresentationControl(paused = false, clap = false, subtitles = true), store.setPaused(false))
    }

    @Test
    fun test拍手はitemsを増やさない() {
        store.setClap(true)
        store.touchClap()
        store.setClap(false)
        assertEquals(0, store.session.items.size)
        assertEquals(0, store.toSnapshot().session.items.size)
    }

    @Test
    fun testexportにもresumeにも拍手を残さない() {
        store.setPaused(true)
        store.setClap(true)
        val saved = store.toSnapshot()
        // ⏸ は残る／拍手は捨てる
        assertEquals(PresentationControl(paused = true, clap = false, subtitles = true), saved.session.control)

        // 保存 JSON を byte で回してから resume（ディスク往復そのもの）
        val data = PresentationJSONEncode.encode(saved)
        fresh()
        val restored = store.fromSnapshot(parsePresentationJSON(data))
        assertEquals(PresentationControl(paused = true, clap = false, subtitles = true), restored?.control)

        // `clap` が無い時代の JSON も resume できる（autosave はディスクに残る）
        val legacy = parsePresentationJSON("""{"session":{"tokens":{"p":"x"},"seq":1,"topics":[],"items":[],"control":{"paused":true}}}""")
        assertEquals(PresentationControl(paused = true, clap = false, subtitles = true), store.fromSnapshot(legacy)?.control)
    }

    // --- 背景（P20）---------------------------------------------------------

    @Test
    fun test背景の既定はdarkで参加者の射影には載らない() {
        assertEquals(PresentationTheme.DARK, store.displayState().theme)
        assertEquals(PresentationTheme.DARK, store.hostState().theme)
        assertEquals(setOf("onair", "seq"), keys(PresentationJSONEncode.encode(store.padState())))
    }

    @Test
    fun testsetThemeは司会と上映の両方に同じフレームで伝わる() {
        assertEquals(PresentationTheme.LIGHT, store.setTheme(PresentationTheme.LIGHT))
        assertEquals(PresentationTheme.LIGHT, store.displayState().theme)
        assertEquals(PresentationTheme.LIGHT, store.hostState().theme)
        val last = store.framesSince(0)!!.last()
        assertEquals(1L, last.seq)
        assertEquals(PresentationEvent.THEME, last.event)
        assertEquals("\"light\"", last.sseData()) // TS は文字列をそのまま載せる
    }

    @Test
    fun test背景は同じ値を何度送っても配信しない() {
        store.setTheme(PresentationTheme.LIGHT)
        val before = store.session.seq
        repeat(5) { assertEquals(PresentationTheme.LIGHT, store.setTheme(PresentationTheme.LIGHT)) }
        assertEquals(0, store.framesSince(before)?.size)
        assertEquals(PresentationTheme.DARK, store.setTheme(PresentationTheme.DARK))
        assertEquals(1, store.framesSince(before)?.size)
    }

    @Test
    fun testresumeで背景が戻る無い時代のJSONはdarkに寄せる() {
        store.setTheme(PresentationTheme.LIGHT)
        val data = PresentationJSONEncode.encode(store.toSnapshot())
        fresh()
        assertEquals(PresentationTheme.LIGHT, store.fromSnapshot(parsePresentationJSON(data))?.theme)

        val legacy = parsePresentationJSON("""{"session":{"tokens":{"p":"x"},"seq":1,"topics":[],"items":[]}}""")
        assertEquals(PresentationTheme.DARK, store.fromSnapshot(legacy)?.theme)
    }

    // --- 待機中の注記（P21）--------------------------------------------------

    @Test
    fun test注記の既定と射影の載り方() {
        assertEquals(app.konpeto.konpetools.core.api.PRESENTATION_DEFAULT_IDLE_NOTE, store.displayState().idleNote)
        assertEquals(app.konpeto.konpetools.core.api.PRESENTATION_DEFAULT_IDLE_NOTE, store.hostState().idleNote)
        assertEquals(setOf("onair", "seq"), keys(PresentationJSONEncode.encode(store.padState())))
    }

    @Test
    fun testsetIdleNoteは司会と上映の両方に同じフレームで伝わる() {
        assertEquals("QR を読み込んでね", store.setIdleNote("QR を読み込んでね"))
        assertEquals("QR を読み込んでね", store.displayState().idleNote)
        assertEquals("QR を読み込んでね", store.hostState().idleNote)
        val last = store.framesSince(0)!!.last()
        assertEquals(1L, last.seq)
        assertEquals(PresentationEvent.IDLE_NOTE, last.event)
        assertEquals("\"QR を読み込んでね\"", last.sseData())
    }

    @Test
    fun test注記は同じ値の連打でringを埋めない() {
        store.setIdleNote("書き込んでね")
        val before = store.session.seq
        repeat(5) { assertEquals("書き込んでね", store.setIdleNote("書き込んでね")) }
        assertEquals(0, store.framesSince(before)?.size)
        assertEquals("やあ", store.setIdleNote("やあ"))
        assertEquals(1, store.framesSince(before)?.size)
    }

    @Test
    fun testresumeで注記が戻る無い時代のJSONは既定に寄せる() {
        store.setIdleNote("専用テキスト")
        val data = PresentationJSONEncode.encode(store.toSnapshot())
        fresh()
        assertEquals("専用テキスト", store.fromSnapshot(parsePresentationJSON(data))?.idleNote)

        val legacy = parsePresentationJSON("""{"session":{"tokens":{"p":"x"},"seq":1,"topics":[],"items":[]}}""")
        assertEquals(app.konpeto.konpetools.core.api.PRESENTATION_DEFAULT_IDLE_NOTE, store.fromSnapshot(legacy)?.idleNote)
    }

    // --- snapshot / resume ---------------------------------------------------

    @Test
    fun testexportからresumeでトークンとseqがそのまま戻る() {
        val topic = store.addTopic("第1議題", "詳細")
        store.addItem(PresentationItemKind.COMMENT, "コメント", "太郎")
        store.setOnair(PresentationOnairRef(PresentationOnairKind.TOPIC, topic.id))
        val saved = store.toSnapshot()

        fresh() // プロセス再起動
        val data = PresentationJSONEncode.encode(saved)
        val restored = store.fromSnapshot(parsePresentationJSON(data)) ?: return fail("壊れてない")
        store.setSession(restored)
        assertEquals(saved.session.tokens, store.session.tokens) // 同じ URL が動き続ける
        assertEquals(3L, store.session.seq)
        assertEquals("太郎", store.session.items.last().nickname)
        assertEquals("第1議題", store.displayState().onair.title)
    }

    @Test
    fun test壊れたJSONはnull() {
        val bad = listOf(
            "null",
            "{}",
            """{"session":{}}""",
            """{"session":{"seq":1}}""",
            """{"session":{"seq":"x","topics":[],"items":[],"tokens":{"p":"q"}}}""",
        )
        for (input in bad) {
            assertNull(store.fromSnapshot(parsePresentationJSON(input)), input)
        }
        assertNull(store.fromSnapshot(null))
    }

    @Test
    fun testresume後はringが空で初フレームは必ずsnapshotになる() {
        store.addItem(PresentationItemKind.COMMENT, "前回のコメント", "")
        val data = PresentationJSONEncode.encode(store.toSnapshot())
        val restored = store.fromSnapshot(parsePresentationJSON(data))!!
        store.setSession(restored)
        assertEquals(1L, store.session.seq)
        assertNull(store.framesSince(0))
        assertNull(store.framesSince(1))
    }

    @Test
    fun testsetSessionで差し替え前のフレームが混ざらない() {
        store.addItem(PresentationItemKind.COMMENT, "前回", "")
        fresh()
        assertEquals(0, store.session.items.size)
        assertNull(store.framesSince(0)) // ring が空 → 接続時は snapshot から組み直す
    }

    // --- 字幕（P22）----------------------------------------------------------

    @Test
    fun test字幕のrelayはseqもringも汚れない() {
        store.addItem(PresentationItemKind.COMMENT, "本物コメント", "")
        val before = store.session.seq
        val frame = PresentationJSON.Obj(
            linkedMapOf("text" to PresentationJSON.Str("書きかけ"), "final" to PresentationJSON.Bool(false)),
        )
        repeat(5) { store.relay(PresentationEvent.SUBTITLE, frame) }
        assertEquals(before, store.session.seq)
        assertEquals(0, store.framesSince(before)?.size) // ring に 1 個も積まない（共有 signal と同じ手）
    }

    @Test
    fun testmトークンが無い時代のJSONもresumeできる() {
        // m が欠落したままだと認証の比較が壊れる（resume 後全リクエスト 500 の実事故があった）
        assertTrue(PresentationRandom.isTokenShape(store.toSnapshot().session.tokens.m))

        val legacy = parsePresentationJSON(
            """{"session":{"tokens":{"p":"PPPPPPPPPPPPPPPPPPPPPP","d":"DDDDDDDDDDDDDDDDDDDDDD","h":"HHHHHHHHHHHHHHHHHHHHH"},"seq":1,"topics":[],"items":[]}}""",
        )
        val restored = store.fromSnapshot(legacy)
        assertEquals("P".repeat(22), restored?.tokens?.p) // 他のトークンはそのまま
        assertTrue(PresentationRandom.isTokenShape(restored?.tokens?.m)) // m だけ新しい 1 個
    }

    @Test
    fun test司会が字幕をとめるcontrolフレーム1回で配信連打は配信しない() {
        val before = store.session.seq
        assertEquals(false, store.setSubtitles(false).subtitles)
        val offFrames = store.framesSince(before)!!
        assertEquals(1, offFrames.size)
        assertEquals(PresentationEvent.CONTROL, offFrames[0].event)
        assertEquals(false, store.setSubtitles(false).subtitles)
        assertEquals(1, store.framesSince(before)?.size) // 同じ値で ring を埋めない
        assertEquals(true, store.setSubtitles(true).subtitles)
        assertTrue(store.displayState().control.subtitles) // 上映 F5 でも真実が戻る
    }

    @Test
    fun testsubtitlesの無い古いJSONはresumeでONに寄せる() {
        val legacy = parsePresentationJSON("""{"session":{"tokens":{"p":"x"},"seq":1,"topics":[],"items":[],"control":{"paused":false,"clap":true,"subtitles":true}}}""")
        assertEquals(true, store.fromSnapshot(legacy)?.control?.subtitles)
        val off = parsePresentationJSON("""{"session":{"tokens":{"p":"x"},"seq":1,"topics":[],"items":[],"control":{"paused":false,"clap":false,"subtitles":false}}}""")
        assertEquals(false, store.fromSnapshot(off)?.control?.subtitles) // false だけ false が残る
    }

    // --- EVT の配信範囲 -------------------------------------------------------

    /** 新しいイベントを足したら司会・上映の `onEvent` 分岐とこの表を更新する（表が古いとここで落ちる）。 */
    @Test
    fun test司会が処理するのは10名() {
        val host = setOf(
            PresentationEvent.SNAPSHOT, PresentationEvent.ITEM, PresentationEvent.TOPICS, PresentationEvent.ONAIR,
            PresentationEvent.CONTROL, PresentationEvent.HIDE, PresentationEvent.SHARE, PresentationEvent.THEME,
            PresentationEvent.IDLE_NOTE, PresentationEvent.SIGNAL,
        )
        assertEquals(listOf(PresentationEvent.CLEAR, PresentationEvent.SUBTITLE, PresentationEvent.HEARTBEAT), PresentationEvent.ALL_IN_ORDER.filterNot { it in host })
    }

    @Test
    fun test上映が処理するのは11名() {
        val display = setOf(
            PresentationEvent.SNAPSHOT, PresentationEvent.ITEM, PresentationEvent.SUBTITLE, PresentationEvent.HIDE,
            PresentationEvent.CLEAR, PresentationEvent.ONAIR, PresentationEvent.CONTROL, PresentationEvent.SHARE,
            PresentationEvent.THEME, PresentationEvent.IDLE_NOTE, PresentationEvent.SIGNAL,
        )
        assertEquals(listOf(PresentationEvent.TOPICS, PresentationEvent.HEARTBEAT), PresentationEvent.ALL_IN_ORDER.filterNot { it in display })
    }

    // --- JSON 契約（autosave 相互読込の byte 契約）---------------------------

    /** `hidden` は true のときだけキーが出る（TS は未設定キーを書かない）。 */
    @Test
    fun testItemのJSONキーの出し分け() {
        val visible = PresentationItem(id = "c_x", seq = 1, kind = PresentationItemKind.COMMENT, text = "あ", nickname = "", createdAt = 1)
        assertEquals(
            """{"id":"c_x","seq":1,"kind":"comment","text":"あ","nickname":"","createdAt":1}""",
            PresentationJSONEncode.encode(visible),
        )
        val hidden = visible.copy(hidden = true)
        assertEquals(
            """{"id":"c_x","seq":1,"kind":"comment","text":"あ","nickname":"","createdAt":1,"hidden":true}""",
            PresentationJSONEncode.encode(hidden),
        )
    }

    /** 待機中でも `onair: null` キーは出る。share の `kind` も null でキーを出す。 */
    @Test
    fun testSessionのJSONでnullでもキーを出す() {
        val json = PresentationJSONEncode.encode(store.session)
        assertTrue(json.contains(""""onair":null"""), json)
        assertTrue(json.contains(""""kind":null"""), json)
        assertTrue(json.contains(""""theme":"dark""""), json)
    }

    /** onair 射影: 待機中は 4 キー（toc キーなし）、目次上映中だけ toc が増える。 */
    @Test
    fun testOnairViewのJSONキー() {
        assertEquals("""{"kind":null,"id":null,"title":null,"detail":null}""", PresentationJSONEncode.encode(store.onairView()))
        store.addTopic("t1", "d1")
        store.setOnair(PresentationOnairRef(PresentationOnairKind.TOPIC, store.session.topics[0].id))
        assertTrue(PresentationJSONEncode.encode(store.onairView()).contains(""""detail":"d1""""))
        store.setOnair(PresentationOnairRef(PresentationOnairKind.TOC, "toc"))
        assertEquals(
            """{"kind":"toc","id":"toc","title":null,"detail":"","toc":["t1"]}""",
            PresentationJSONEncode.encode(store.onairView()),
        )
    }

    /**
     * LT-System（TS）の `JSON.stringify(toSnapshot())` が同じキー順・同じエスケープで出る金色固定。
     * TS と Swift が**バイト単位で同じ autosave** を出す契約の証憑（fixture は bun 実測の 1 行）。
     */
    @Test
    fun testSnapshotのJSONバイト列がTSと一致する() {
        val fixture = """{"version":1,"exportedAt":1700000009999,"session":{"tokens":{"p":"pPPPPPPPPPPPPPPPPPPPPP","d":"dDDDDDDDDDDDDDDDDDDDDD","h":"hHHHHHHHHHHHHHHHHHHHHH","m":"mMMMMMMMMMMMMMMMMMMMMM"},"baseUrl":"https://rt.example.ts.net","startedAt":1700000000000,"seq":3,"topics":[{"id":"t_aaaaaaaaaaaa","title":"第1議題 \"quoted\" 🙂","detail":"詳細 — 補足","createdAt":1700000001000}],"items":[{"id":"q_aaaaaaaaaaaa","seq":1,"kind":"question","text":"なぜ SSE なのか","nickname":"太郎","createdAt":1},{"id":"c_aaaaaaaaaaaa","seq":2,"kind":"comment","text":"なるほど","nickname":"花子","createdAt":2,"hidden":true}],"onair":{"kind":"topic","id":"t_aaaaaaaaaaaa"},"control":{"paused":true,"clap":false,"subtitles":false},"share":{"state":"off","kind":null,"label":"","updatedAt":0},"theme":"light","idleNote":"書き込んでね"}}"""
        // fixture の session を resume → toSnapshot（clap false / share off が TS と同じ位置で効く）
        val parsed = parsePresentationJSON(fixture) ?: return fail("fixture が読めない")
        val restored = store.fromSnapshot(parsed) ?: return fail("fixture が読めない")
        store.setSession(restored)
        store.now = { 1_700_000_009_999 }
        val out = PresentationJSONEncode.encode(store.toSnapshot())
        assertEquals(fixture, out)
    }

    /** `framesSince` の各フレームが SSE data 行として TS と同じ JSON になる（typed のキー順）。 */
    @Test
    fun testフレームdataのキー順がTSと一致する() {
        val item = store.addItem(PresentationItemKind.COMMENT, "あ", "n")
        val data = store.framesSince(0)!!.last().sseData()
        assertEquals("""{"id":"${item.id}","seq":1,"kind":"comment","text":"あ","nickname":"n","createdAt":$clock}""", data)
        store.hideItem(item.id)
        val hideData = store.framesSince(1)!![0].sseData()
        assertEquals("""{"id":"${item.id}"}""", hideData)
        store.clearScreen()
        assertEquals(PresentationEvent.CLEAR, store.framesSince(2)!![0].event)
        assertEquals("{}", store.framesSince(2)!![0].sseData())
    }
}

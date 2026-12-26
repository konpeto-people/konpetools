package app.konpeto.konpetools.shell.presentation

import app.konpeto.konpetools.core.api.HttpServerEngine
import app.konpeto.konpetools.core.api.PresentationApi
import app.konpeto.konpetools.core.api.PresentationHTTP
import app.konpeto.konpetools.core.api.PresentationSharePatch
import app.konpeto.konpetools.core.api.PresentationShareState
import app.konpeto.konpetools.core.api.PresentationState
import app.konpeto.konpetools.core.api.PresentationStaticProvider
import app.konpeto.konpetools.core.api.PresentationURLs
import kotlin.concurrent.AtomicReference

/**
 * `--lt-serve` / メニュートグルの両方から叩くプレゼンサーバの結線 facade（Swift `PresentationServer` 対応）。
 *
 * 所有者契約（Swift の「PresentationState と sseClients は server.queue の単一所有者」の Kotlin 版）:
 * **起動中、[state] を触るのはサーバ内の周期タスク・リクエストハンドラ・[post] で投げたタスク
 * （= サーバスレッド）だけ**。起動前に resume/setSession を済ませ、停止後（[stop] は join 済みで同期的）に
 * 読み書きするのは安全。起動中に別スレッドから state を mutate してはいけない（Swift と同じ禁止）。
 */
class PresentationServer(
    val state: PresentationState,
    val port: Int,
    statics: PresentationStaticProvider,
    /** 投稿レート制限（/分）。Swift は env `RATE_LIMIT_PER_MIN`。shell 側が env から渡す。 */
    ratePerMin: Int = PresentationApi.RATE_PER_MIN_DEFAULT,
    /** 字幕レート制限（/分）。Swift は env `SUBTITLE_RATE_PER_MIN`（別バケット）。 */
    subtitleRatePerMin: Int = PresentationApi.SUBTITLE_RATE_PER_MIN_DEFAULT,
) {
    /** ルータ（応答の正）。結線前後どちらでも参照できるが、route はサーバ内からのみ呼ばれる。 */
    val api = PresentationApi(state, port, statics, ratePerMin, subtitleRatePerMin)

    private var engine: HttpServerEngine? = null
    private var frameSubscription: (() -> Unit)? = null
    private val pendingTimers = mutableListOf<Pair<Long, () -> Unit>>()

    /** サーバスレッドへ投げるタスク列（[post]。CAS 交換なのでロック不要・投入側はどのスレッドからでも可）。 */
    private val postQueue = AtomicReference<List<() -> Unit>>(emptyList())

    /** サーバスレッドが生きているか。 */
    val isRunning: Boolean get() = engine?.isRunning == true

    /** 開いている SSE 接続数（status 表示用）。 */
    val sseClientCount: Int get() = engine?.sseClientCount ?: 0

    /** bind 後に確定した実ポート（port=0 運用時。停止中は 0）。 */
    val boundPort: Int get() = engine?.boundPort ?: 0

    /**
     * 起動。**bind 失敗は [app.konpeto.konpetools.core.api.HttpListenException] を同期 throw**（R8 契約）。
     * throw 時は購読も fd も残さない（roll back 済み・再 start 可能）。
     */
    fun start() {
        check(engine == null) { "PresentationServer は既に起動しています（stop() を先に）" }
        val e = HttpServerEngine(port)
        e.requestHandler = { req -> api.route(req) }
        // heartbeat 20 秒 / 拍手 lease 見張り 1 秒 / 共有 connecting 見張り 5 秒（TS main.ts・Swift と同じ周期）。
        // 全部サーバスレッドで発火させる（状態の単一所有者原則）
        e.addPeriodic(HEARTBEAT_MS) { e.broadcast { _ -> PresentationHTTP.HEARTBEAT } }
        e.addPeriodic(CLAP_WATCH_MS) {
            if (state.clapStale()) state.setClap(false) // 司会タブが死んでも「8」を残さない
        }
        e.addPeriodic(SHARE_WATCH_MS) {
            if (state.shareStale()) state.setShare(PresentationSharePatch(state = PresentationShareState.ERROR))
        }
        for ((periodMs, task) in pendingTimers) e.addPeriodic(periodMs, task) // autosave 等の追加周期
        // post キューの drain（常駐 funnel 開閉の setBaseUrl 等がここ経由でサーバスレッド実行になる）。
        // 周期は engine の poll tick と同じ 100ms — 目覚まし追加ゼロで Swift の queue.async 相当の遅延に収まる
        e.addPeriodic(POST_DRAIN_MS) { drainPosts() }
        // 状態の全 emit を SSE へ。delivers() の関門を通った購読者だけが届く（broadcastBytesFor）
        val unsubscribe = state.onFrame { frame ->
            e.broadcast { role -> api.broadcastBytesFor(role, frame) }
        }
        try {
            e.start()
        } catch (t: Throwable) {
            unsubscribe() // bind 失敗で購読が宙に浮かない（state を触り続ける幽読者は事故の元）
            throw t
        }
        engine = e
        frameSubscription = unsubscribe
    }

    /** 停止（同期・join 済み）。stop() 後は呼び出しスレッドが state を単独で触れる。 */
    fun stop() {
        engine?.stop()
        engine = null
        frameSubscription?.invoke()
        frameSubscription = null
    }

    /** 起動 banner / メニュー表示向けの 4 ロール URL（base はセッションの正）。 */
    fun urls(): PresentationURLs = api.urlsForServe()

    /**
     * 追加の周期タスク（autosave など）。**start() 前専用**。task はサーバスレッドで発火する
     * （= state と同じスレッドで走る。停止後は呼ばれない）。
     */
    fun addTimer(periodMs: Long, task: () -> Unit) {
        check(engine == null) { "addTimer は start() 前に呼ぶこと" }
        pendingTimers.add(periodMs to task)
    }

    /**
     * 稼働中に**サーバスレッドへタスクを投げる**（Swift `srv.queue.async {}` の Kotlin 形。
     * 常駐 funnel 開閉の `setBaseUrl` はこれ経由のみ — 状態の単一所有者原則は動かさない）。
     * 投入から [POST_DRAIN_MS] 内のサーバスレッド周期で一括実行される。
     * 停止中（未 start / stop 済み）は false を返して積まない。
     * 投直後に stop() と競合したタスクは実行されないまま落ちる — 停止済みサーバへの未達更新は
     * 意味的に捨てて可（次回 start で作り直される。呼び出し側は main で isRunning を見てから投げる）。
     */
    fun post(task: () -> Unit): Boolean {
        if (engine == null) return false
        while (true) {
            val current = postQueue.value
            if (postQueue.compareAndSet(current, current + task)) return true
        }
    }

    /** post キューの排出（サーバスレッドで実行。タスク例外でサーバループを止めない）。 */
    private fun drainPosts() {
        for (task in postQueue.getAndSet(emptyList())) {
            runCatching(task)
        }
    }

    companion object {
        /** SSE heartbeat の周期（Swift startTimers と同じ）。 */
        const val HEARTBEAT_MS: Long = 20_000L

        /** 拍手 lease 見張りの周期。 */
        const val CLAP_WATCH_MS: Long = 1_000L

        /** 共有 connecting 見張りの周期。 */
        const val SHARE_WATCH_MS: Long = 5_000L

        /** [post] キューの drain 周期。engine の poll tick（100ms）と同順 — 追加の目覚ましを生まない。 */
        const val POST_DRAIN_MS: Long = 100L
    }
}

package app.konpeto.konpetools.core.api

/** setShare の部分更新 patch。TS の `setShare(patch)` は merge + updatedAt=now 上書き（throw なし）。 */
class PresentationSharePatch(
    /** null = 変更なし。 */
    var state: PresentationShareState? = null,
    /** null = 変更なし。明示的に kind を消す（TS の `kind: null`）ときは [kindSpecified]=true で表す。 */
    var kind: PresentationShareKind? = null,
    /** Swift の `PresentationShareKind??`（二重 optional）対応: true かつ kind==null で「明示 null」。 */
    var kindSpecified: Boolean = false,
    /** null = 変更なし。 */
    var label: String? = null,
)

/** patchTopic の部分更新 patch（null = 変更なし）。 */
class PresentationTopicPatch(
    var title: String? = null,
    var detail: String? = null,
)

/**
 * プレゼンサーバの正の状態（Swift `PresentationState` の契約写し）。
 * ring buffer・seq・lease・autosave などの**セマンティクスは TS `state.ts` と Swift が既に一致済み**。
 * 実装は Swift 側を 1:1 で写す（A。`PresentationStateTests.swift` がそのまま golden になる）。
 */
class PresentationState {
    /** 現在のセッション（正）。 */
    var session: PresentationSession
        private set

    /** 時刻注入（epoch ミリ秒）。テストでは固定値を差し替える。 */
    var now: () -> Long = ::nowEpochMillis

    /** トークン生成注入。テストでは固定値を差し替える。 */
    var makeToken: () -> String = { PresentationRandom.newToken() }

    /** セッション直注入コンストラクタ。 */
    constructor(session: PresentationSession) {
        this.session = session
    }

    /** 新規セッション開始コンストラクタ（[createSession] 経由）。 */
    constructor(baseUrl: String) {
        this.session = createSession(baseUrl, ::nowEpochMillis) { PresentationRandom.newToken() }
    }

    companion object {
        /** 配信 ring buffer の深さ。 */
        const val RING: Int = 300

        /** 自動保存の間隔（ms）。[PresentationDefaults.AUTOSAVE_EVERY_MS] と同一値。 */
        const val EXPORT_EVERY_MS: Long = 60_000L

        /** last-event-id 欠落時、司会に許す遡及幅。 */
        const val HOST_WINDOW: Int = 500

        /** 拍手 lease（ms）。lease 切れで clap 自動解除。 */
        const val CLAP_LEASE_MS: Long = 4_000L

        /** 共有接続タイムアウト（ms。20 秒ではない・state.ts 実測準拠）。 */
        const val SHARE_CONNECT_TIMEOUT_MS: Long = 60_000L

        /** システム時刻（epoch ミリ秒）。 */
        fun systemNow(): Long = nowEpochMillis()

        /** 新規セッションを作る（tokens は makeToken 4 回・seq=0・既定 control/share/theme/idleNote）。 */
        fun createSession(baseUrl: String, now: () -> Long, makeToken: () -> String): PresentationSession {
            TODO("P1-A")
        }
    }

    /** セッションを丸ごと差し替える（resume 用）。 */
    fun setSession(next: PresentationSession) {
        TODO("P1-A")
    }

    /** base URL だけ差し替える（funnel 開閉で呼ぶ）。 */
    fun setBaseUrl(url: String) {
        TODO("P1-A")
    }

    /** フレーム購読。返り値は解除クロージャ。 */
    fun onFrame(fn: (PresentationFrame) -> Unit): () -> Unit {
        TODO("P1-A")
    }

    /** seq を積まずに購読者へだけ流す（signal/subtitle の relay 経路）。 */
    fun relay(event: String, data: PresentationJSON) {
        TODO("P1-A")
    }

    /** last-event-id からの追いつき配信。ring 外・古すぎは null（呼び出し側は snapshot へ）。 */
    fun framesSince(since: Long): List<PresentationFrame>? {
        TODO("P1-A")
    }

    /** 上映中の射影（onair ref → タイトル・詳細・目次付き）。 */
    fun onairView(): PresentationOnairView {
        TODO("P1-A")
    }

    /** 上映画面への配信状態。 */
    fun displayState(): PresentationDisplayState {
        TODO("P1-A")
    }

    /** 司会画面への配信状態。 */
    fun hostState(): PresentationHostState {
        TODO("P1-A")
    }

    /** 参加者画面への配信状態。 */
    fun padState(): PresentationPadState {
        TODO("P1-A")
    }

    /** 投稿・質問を追加（seq 発番・items リング 300 上限・即配信）。 */
    fun addItem(kind: PresentationItemKind, text: String, nickname: String): PresentationItem {
        TODO("P1-A")
    }

    /** 議題を追加（即配信）。 */
    fun addTopic(title: String, detail: String): PresentationTopic {
        TODO("P1-A")
    }

    /** 議題の部分更新。 */
    fun patchTopic(id: String, patch: PresentationTopicPatch): PresentationValidated<Boolean> {
        TODO("P1-A")
    }

    /** 議題を削除。onair 中なら onair も下りる。 */
    fun deleteTopic(id: String): PresentationValidated<Boolean> {
        TODO("P1-A")
    }

    /** 上映対象を差し替える（null で上映終了）。onair フレーム配信。 */
    fun setOnair(next: PresentationOnairRef?): PresentationValidated<Boolean> {
        TODO("P1-A")
    }

    /** 質問を議題へ昇格。**質問は消さない／隠さない**。title は質問本文そのまま。 */
    fun questionToTopic(questionId: String): PresentationValidated<PresentationTopic> {
        TODO("P1-A")
    }

    /** 投稿を 1 件隠す（記録は消さない）。 */
    fun hideItem(id: String) {
        TODO("P1-A")
    }

    /** スクリーン消去（clear フレーム）。 */
    fun clearScreen() {
        TODO("P1-A")
    }

    /** 一時停止。同じ値でも毎回配信する（TS 準拠）。 */
    fun setPaused(paused: Boolean): PresentationControl {
        TODO("P1-A")
    }

    /** 字幕 on/off。変化したときだけ配信。 */
    fun setSubtitles(on: Boolean): PresentationControl {
        TODO("P1-A")
    }

    /** 背景。変化したときだけ配信。 */
    fun setTheme(theme: PresentationTheme): PresentationTheme {
        TODO("P1-A")
    }

    /** 待機注記。変化したときだけ配信。 */
    fun setIdleNote(note: String): String {
        TODO("P1-A")
    }

    /** 拍手。lease の延長。変化したときだけ配信。 */
    fun setClap(on: Boolean): PresentationControl {
        TODO("P1-A")
    }

    /** 拍手 lease の延長のみ（watchdog 用）。 */
    fun touchClap() {
        TODO("P1-A")
    }

    /** 拍手 lease が切れているか（見張りは厳密 `>`）。 */
    fun clapStale(at: Long? = null): Boolean {
        TODO("P1-A")
    }

    /** 共有状態の patch merge + updatedAt=now（throw なし）。変化したときだけ配信。 */
    fun setShare(patch: PresentationSharePatch): PresentationShare {
        TODO("P1-A")
    }

    /** 共有をオフにする。 */
    fun stopShare(): PresentationShare {
        TODO("P1-A")
    }

    /** connecting/live の見時計更新（watchdog 用）。 */
    fun touchShare() {
        TODO("P1-A")
    }

    /** 共有 lease が切れているか（見張りは厳密 `>`）。 */
    fun shareStale(at: Long? = null): Boolean {
        TODO("P1-A")
    }

    /** autosave スナップショット化。 */
    fun toSnapshot(): PresentationSnapshot {
        TODO("P1-A")
    }

    /** autosave.json の中身（TS と byte 一致 golden）。 */
    fun autosaveJSON(): String = PresentationJSONEncode.encode(toSnapshot())

    /** autosave.json（生 JSON）からセッションを復元。壊れていたら null（呼び出し側が新規開始）。 */
    fun fromSnapshot(raw: PresentationJSON?): PresentationSession? {
        TODO("P1-A")
    }
}

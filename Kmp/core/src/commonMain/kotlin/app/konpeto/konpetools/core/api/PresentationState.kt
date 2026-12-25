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
 *
 * スレッド安全は担保しない（Swift と同じ）。シェル側は直列のシリアルキューからだけ触る。
 */
class PresentationState {
    /** 現在のセッション（正）。 */
    var session: PresentationSession
        private set

    /** 時刻注入（epoch ミリ秒）。テストでは固定値を差し替える。 */
    var now: () -> Long = ::nowEpochMillis

    /** トークン生成注入。テストでは固定値を差し替える。 */
    var makeToken: () -> String = { PresentationRandom.newToken() }

    /** 配信フレームの ring buffer（[framesSince] の再生元）。 */
    private val log = mutableListOf<PresentationFrame>()

    /** SSE サブスクライバ（Key は解除用 id。購読者に順序依存の契約はない — Swift の辞書と同じ）。 */
    private val listeners = LinkedHashMap<Long, (PresentationFrame) -> Unit>()
    private var listenerIdSeed = 0L

    /** 拍手 lease の最終更新。状態ではないので session にも snapshot にも載せない。 */
    private var clapAt = 0L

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
        fun createSession(baseUrl: String, now: () -> Long, makeToken: () -> String): PresentationSession =
            PresentationSession(
                tokens = PresentationTokens(p = makeToken(), d = makeToken(), h = makeToken(), m = makeToken()),
                baseUrl = baseUrl,
                startedAt = now(),
                seq = 0,
                topics = emptyList(),
                items = emptyList(),
                onair = null,
                control = PresentationControl(paused = false, clap = false, subtitles = true),
                share = PresentationShare.OFF,
                theme = presentationDefaultTheme,
                idleNote = PRESENTATION_DEFAULT_IDLE_NOTE,
            )
    }

    /** セッションを丸ごと差し替える（resume 用）。ring を空にする（差し替え前のフレームが混ざらない）。 */
    fun setSession(next: PresentationSession) {
        session = next
        log.clear()
    }

    /** base URL だけ差し替える（funnel 開閉で呼ぶ）。フレームは出さない（画面は次回 fetch で読む）。 */
    fun setBaseUrl(url: String) {
        session = session.copy(baseUrl = url)
    }

    /** フレーム購読。返り値は解除クロージャ。 */
    fun onFrame(fn: (PresentationFrame) -> Unit): () -> Unit {
        val id = ++listenerIdSeed
        listeners[id] = fn
        return { listeners.remove(id) }
    }

    /** seq を積まずに購読者へだけ流す（signal/subtitle の relay 経路）。`seq: 0` で last-event-id を汚さない。 */
    fun relay(event: String, data: PresentationJSON) {
        val frame = PresentationFrame(seq = 0, event = event, data = PresentationFrameData.Json(data))
        for (fn in listeners.values.toList()) fn(frame) // 配信中の解除で辞書が変わるのでスナップショット
    }

    /** last-event-id からの追いつき配信。ring 外・古すぎは null（呼び出し側は snapshot へ）。 */
    fun framesSince(since: Long): List<PresentationFrame>? {
        val oldest = log.firstOrNull()?.seq ?: return null
        if (since < oldest - 1 || since > session.seq) return null
        return log.filter { it.seq > since }
    }

    /** 上映中の射影（onair ref → タイトル・詳細・目次付き）。 */
    fun onairView(): PresentationOnairView {
        val onair = session.onair ?: return PresentationOnairView.WAITING
        // 目次: タイトルはなく「目次」badge + 一覧そのもの。detail も出さない（出典名を客席に映さない）
        if (onair.kind == PresentationOnairKind.TOC) {
            return PresentationOnairView(kind = onair.kind, id = onair.id, title = null, detail = "", toc = session.topics.map { it.title })
        }
        if (onair.kind == PresentationOnairKind.TOPIC) {
            val topic = session.topics.firstOrNull { it.id == onair.id }
            return PresentationOnairView(kind = onair.kind, id = onair.id, title = topic?.title, detail = topic?.detail ?: "")
        }
        // 質問は本文が大タイトル。補足は空（出典名をでっかく映すのは避けたい）
        val question = session.items.firstOrNull { it.id == onair.id }
        return PresentationOnairView(kind = onair.kind, id = onair.id, title = question?.text, detail = "")
    }

    /** 上映画面への配信状態。 */
    fun displayState(): PresentationDisplayState =
        PresentationDisplayState(
            seq = session.seq, onair = onairView(), control = session.control,
            share = session.share, theme = session.theme, idleNote = session.idleNote,
        )

    /** 司会画面への配信状態（上映射影 + topics/items 全量、items は新しい [HOST_WINDOW] 件）。 */
    fun hostState(): PresentationHostState =
        PresentationHostState(
            seq = session.seq, onair = onairView(), control = session.control,
            share = session.share, theme = session.theme, idleNote = session.idleNote,
            topics = session.topics, items = session.items.takeLast(HOST_WINDOW),
        )

    /** 参加者画面への配信状態（theme を意図的に載せない — P20）。 */
    fun padState(): PresentationPadState =
        PresentationPadState(seq = session.seq, onair = onairView())

    /** 投稿・質問を追加（seq 発番・items は全件保持・即配信）。投稿 seq とフレーム seq は常に一致。 */
    fun addItem(kind: PresentationItemKind, text: String, nickname: String): PresentationItem {
        val item = PresentationItem(
            id = PresentationRandom.newId(if (kind == PresentationItemKind.COMMENT) "c" else "q"),
            seq = session.seq + 1, kind = kind, text = text, nickname = nickname, createdAt = now(),
        )
        session = session.copy(items = session.items + item)
        emit(PresentationEvent.ITEM, PresentationFrameData.Item(item))
        return item
    }

    /** 議題を追加（即配信）。 */
    fun addTopic(title: String, detail: String): PresentationTopic {
        val topic = PresentationTopic(id = PresentationRandom.newId("t"), title = title, detail = detail, createdAt = now())
        session = session.copy(topics = session.topics + topic)
        emitTopics()
        return topic
    }

    /** 議題の部分更新。 */
    fun patchTopic(id: String, patch: PresentationTopicPatch): PresentationValidated<Boolean> {
        val index = session.topics.indexOfFirst { it.id == id }
        if (index == -1) return PresentationValidated.Ng("議題が見つからない")
        val topic = session.topics[index]
        val updated = topic.copy(
            title = patch.title ?: topic.title,
            detail = patch.detail ?: topic.detail,
        )
        session = session.copy(topics = session.topics.toMutableList().also { it[index] = updated })
        emitTopics()
        return PresentationValidated.Ok(true)
    }

    /** 議題を削除。onair 中なら onair も下りる。 */
    fun deleteTopic(id: String): PresentationValidated<Boolean> {
        val remaining = session.topics.filterNot { it.id == id }
        if (remaining.size == session.topics.size) return PresentationValidated.Ng("議題が見つからない")
        var next = session.copy(topics = remaining)
        val onair = next.onair
        if (onair != null && onair.kind == PresentationOnairKind.TOPIC && onair.id == id) {
            // 上映中の議題を消したら待機状態に戻す（幽霊 onair を作らない）
            next = next.copy(onair = null)
            session = next
            emit(PresentationEvent.ONAIR, PresentationFrameData.Onair(onairView()))
        } else {
            session = next
        }
        emitTopics() // onair を先に打った後でも topics（TS の emitTopics 順序を維持）
        return PresentationValidated.Ok(true)
    }

    /** 上映対象を差し替える（null で上映終了）。質問は実在する question のみ（comment は弾く）。 */
    fun setOnair(next: PresentationOnairRef?): PresentationValidated<Boolean> {
        // 目次は特定の 1 件を指さない（id は照合しない）。その他は実在するものしか上映できない
        if (next != null && next.kind != PresentationOnairKind.TOC) {
            val exists = if (next.kind == PresentationOnairKind.TOPIC) {
                session.topics.any { it.id == next.id }
            } else {
                session.items.any { it.id == next.id && it.kind == PresentationItemKind.QUESTION }
            }
            if (!exists) return PresentationValidated.Ng("上映対象が見つからない")
        }
        session = session.copy(onair = next)
        emit(PresentationEvent.ONAIR, PresentationFrameData.Onair(onairView()))
        return PresentationValidated.Ok(true)
    }

    /** 質問を議題へ昇格。**質問は消さない／隠さない**。title は質問本文そのまま。 */
    fun questionToTopic(questionId: String): PresentationValidated<PresentationTopic> {
        val question = session.items.firstOrNull { it.id == questionId && it.kind == PresentationItemKind.QUESTION }
            ?: return PresentationValidated.Ng("質問が見つからない")
        val topic = addTopic(question.text, if (question.nickname.isEmpty()) "" else "出典: ${question.nickname}")
        session = session.copy(onair = PresentationOnairRef(kind = PresentationOnairKind.TOPIC, id = topic.id))
        emit(PresentationEvent.ONAIR, PresentationFrameData.Onair(onairView()))
        return PresentationValidated.Ok(topic)
    }

    /** 投稿を 1 件隠す（記録は消さない）。見つからなくても hide は配信する（TS 実測準拠）。 */
    fun hideItem(id: String) {
        val index = session.items.indexOfFirst { it.id == id }
        if (index != -1) {
            session = session.copy(items = session.items.toMutableList().also { it[index] = it[index].copy(hidden = true) })
        }
        emit(PresentationEvent.HIDE, PresentationFrameData.Hide(id))
    }

    /** スクリーン消去（clear フレーム）。記録にも onair にも触れない。 */
    fun clearScreen() {
        emit(PresentationEvent.CLEAR, PresentationFrameData.Clear)
    }

    /** 一時停止。同じ値でも毎回配信する（TS 準拠。clap を消さないよう control は merge）。 */
    fun setPaused(paused: Boolean): PresentationControl {
        val control = session.control.copy(paused = paused)
        session = session.copy(control = control)
        emit(PresentationEvent.CONTROL, PresentationFrameData.Control(control))
        return control
    }

    /** 字幕 on/off。変化したときだけ配信。 */
    fun setSubtitles(on: Boolean): PresentationControl {
        if (session.control.subtitles == on) return session.control
        val control = session.control.copy(subtitles = on)
        session = session.copy(control = control)
        emit(PresentationEvent.CONTROL, PresentationFrameData.Control(control))
        return control
    }

    /** 背景。変化したときだけ配信。 */
    fun setTheme(theme: PresentationTheme): PresentationTheme {
        if (session.theme == theme) return session.theme
        session = session.copy(theme = theme)
        emit(PresentationEvent.THEME, PresentationFrameData.Theme(theme))
        return session.theme
    }

    /** 待機注記。変化したときだけ配信。 */
    fun setIdleNote(note: String): String {
        if (session.idleNote == note) return session.idleNote
        session = session.copy(idleNote = note)
        emit(PresentationEvent.IDLE_NOTE, PresentationFrameData.IdleNote(note))
        return session.idleNote
    }

    /** 拍手。lease の延長。変化したときだけ配信（付けたときだけ lease を更新 — TS 実測準拠）。 */
    fun setClap(on: Boolean): PresentationControl {
        if (session.control.clap == on) return session.control
        val control = session.control.copy(clap = on)
        session = session.copy(control = control)
        clapAt = now()
        emit(PresentationEvent.CONTROL, PresentationFrameData.Control(control))
        return control
    }

    /** 拍手 lease の延長のみ（watchdog 用。状態を変えないので配信しない）。 */
    fun touchClap() {
        if (session.control.clap) clapAt = now()
    }

    /** 拍手 lease が切れているか（見張りは厳密 `>`。拍手していないとき・off は見張らない）。 */
    fun clapStale(at: Long? = null): Boolean =
        session.control.clap && (at ?: now()) - clapAt > CLAP_LEASE_MS

    /** 共有状態の patch merge + updatedAt=now（throw なし）。変化したときだけ配信。 */
    fun setShare(patch: PresentationSharePatch): PresentationShare {
        var share = session.share
        val patchState = patch.state
        if (patchState != null) share = share.copy(state = patchState)
        if (patch.kindSpecified || patch.kind != null) share = share.copy(kind = patch.kind) // kindSpecified && kind==null で明示 null
        val patchLabel = patch.label
        if (patchLabel != null) share = share.copy(label = patchLabel)
        share = share.copy(updatedAt = now()) // patch に updatedAt があっても必ず上書き（TS と同じ）
        session = session.copy(share = share)
        emit(PresentationEvent.SHARE, PresentationFrameData.Share(share))
        return share
    }

    /** 共有をオフにする。冪等。updatedAt は now になる（0 ではない）。 */
    fun stopShare(): PresentationShare =
        setShare(PresentationSharePatch(state = PresentationShareState.OFF, kind = null, kindSpecified = true, label = ""))

    /** connecting/live の見時計更新（signal が飛んできただけで延命。配信しない）。 */
    fun touchShare() {
        if (session.share.state != PresentationShareState.OFF) {
            session = session.copy(share = session.share.copy(updatedAt = now()))
        }
    }

    /** 共有 lease が切れているか（connecting だけ見る。境界ちょうどは stale ではない）。 */
    fun shareStale(at: Long? = null): Boolean =
        session.share.state == PresentationShareState.CONNECTING && (at ?: now()) - session.share.updatedAt > SHARE_CONNECT_TIMEOUT_MS

    /** autosave スナップショット化。共有と拍手は必ず捨てる（幽霊「共有中」「拍手中」を作らない）。 */
    fun toSnapshot(): PresentationSnapshot {
        val copy = session.copy(
            control = session.control.copy(clap = false),
            share = PresentationShare.OFF,
        )
        return PresentationSnapshot(exportedAt = now(), session = copy)
    }

    /** autosave.json の中身（TS と byte 一致 golden）。 */
    fun autosaveJSON(): String = PresentationJSONEncode.encode(toSnapshot())

    /** autosave.json（生 JSON）からセッションを復元。壊れていたら null（呼び出し側が新規開始）。 */
    fun fromSnapshot(raw: PresentationJSON?): PresentationSession? {
        val top = (raw as? PresentationJSON.Obj) ?: return null
        val s = (top.fields["session"] as? PresentationJSON.Obj) ?: return null
        val seq = (s.fields["seq"] as? PresentationJSON.Num)?.intValueOrNull() ?: return null
        if (s.fields["topics"] !is PresentationJSON.Arr) return null
        if (s.fields["items"] !is PresentationJSON.Arr) return null
        val tokens = (s.fields["tokens"] as? PresentationJSON.Obj) ?: return null
        val p = (tokens.fields["p"] as? PresentationJSON.Str)?.value ?: return null

        val topics = decodeTopics(s.fields["topics"]) ?: return null
        val items = decodeItems(s.fields["items"]) ?: return null

        // `m` が無い時代の autosave も resume できること（無い/new 形式でなければ新しい 1 個）
        val mField = (tokens.fields["m"] as? PresentationJSON.Str)?.value
        val m = if (mField != null && PresentationRandom.isTokenShape(mField)) mField else makeToken()

        val controlJSON = s.fields["control"] as? PresentationJSON.Obj
        // 古い JSON を resume したときに「拍手中」の幽霊を出さない / 無い時代の subtitles は ON に寄せる
        val control = PresentationControl(
            paused = controlJSON?.fields?.get("paused") == PresentationJSON.Bool(true),
            clap = false,
            subtitles = controlJSON?.fields?.get("subtitles") != PresentationJSON.Bool(false),
        )

        return PresentationSession(
            tokens = PresentationTokens(
                p = p,
                d = (tokens.fields["d"] as? PresentationJSON.Str)?.value ?: "",
                h = (tokens.fields["h"] as? PresentationJSON.Str)?.value ?: "",
                m = m,
            ),
            baseUrl = (s.fields["baseUrl"] as? PresentationJSON.Str)?.value ?: "",
            startedAt = (s.fields["startedAt"] as? PresentationJSON.Num)?.intValueOrNull() ?: now(),
            seq = seq,
            topics = topics,
            items = items,
            onair = decodeOnairRef(s.fields["onair"]), // null / 壊れは nil（待機中）
            control = control,
            share = PresentationShare.OFF, // 保存された共有は必ず捨てる
            theme = s.fields["theme"]?.themeValue ?: presentationDefaultTheme,
            idleNote = (s.fields["idleNote"] as? PresentationJSON.Str)?.value
                ?.takeIf { it.isNotEmpty() } ?: PRESENTATION_DEFAULT_IDLE_NOTE,
        )
    }

    // --- 内部 ---------------------------------------------------------------

    /** seq を進めて ring に積み、購読者へ配る。 */
    private fun emit(event: String, data: PresentationFrameData): PresentationFrame {
        session = session.copy(seq = session.seq + 1)
        val frame = PresentationFrame(seq = session.seq, event = event, data = data)
        log.add(frame)
        if (log.size > RING) log.removeAt(0) // 1 件ずつなので shift は無視できる（TS と同じ判断）
        for (fn in listeners.values.toList()) fn(frame)
        return frame
    }

    /** 議題一覧の変化を配る唯一の出口。目次上映中なら onair も打ち直す。 */
    private fun emitTopics() {
        emit(PresentationEvent.TOPICS, PresentationFrameData.Topics(session.topics))
        if (session.onair?.kind == PresentationOnairKind.TOC) {
            emit(PresentationEvent.ONAIR, PresentationFrameData.Onair(onairView()))
        }
    }

    /** PresentationJSON サブツリー → 議題配列（要素 1 つでも壊れていたらファイルごと不正 — Swift と同じ寄せ方）。 */
    private fun decodeTopics(json: PresentationJSON?): List<PresentationTopic>? {
        val arr = json as? PresentationJSON.Arr ?: return null
        return arr.items.map { element ->
            val o = element as? PresentationJSON.Obj ?: return null
            val id = (o.fields["id"] as? PresentationJSON.Str)?.value ?: return null
            val title = (o.fields["title"] as? PresentationJSON.Str)?.value ?: return null
            val detail = (o.fields["detail"] as? PresentationJSON.Str)?.value ?: return null
            val createdAt = (o.fields["createdAt"] as? PresentationJSON.Num)?.intValueOrNull() ?: return null
            PresentationTopic(id = id, title = title, detail = detail, createdAt = createdAt)
        }
    }

    /** PresentationJSON サブツリー → 投稿配列（hidden 欠落は null、型違いは全体不正）。 */
    private fun decodeItems(json: PresentationJSON?): List<PresentationItem>? {
        val arr = json as? PresentationJSON.Arr ?: return null
        return arr.items.map { element ->
            val o = element as? PresentationJSON.Obj ?: return null
            val id = (o.fields["id"] as? PresentationJSON.Str)?.value ?: return null
            val seq = (o.fields["seq"] as? PresentationJSON.Num)?.intValueOrNull() ?: return null
            val kind = PresentationItemKind.fromRaw((o.fields["kind"] as? PresentationJSON.Str)?.value) ?: return null
            val text = (o.fields["text"] as? PresentationJSON.Str)?.value ?: return null
            val nickname = (o.fields["nickname"] as? PresentationJSON.Str)?.value ?: return null
            val createdAt = (o.fields["createdAt"] as? PresentationJSON.Num)?.intValueOrNull() ?: return null
            val hidden = when (val h = o.fields["hidden"]) {
                null -> null // 未設定キー（TS は true のときだけ書く）
                is PresentationJSON.Bool -> h.value
                else -> return null // decodeIfPresent の型違い失敗と同じ = 全体不正
            }
            PresentationItem(id = id, seq = seq, kind = kind, text = text, nickname = nickname, createdAt = createdAt, hidden = hidden)
        }
    }

    /** PresentationJSON サブツリー → onair 参照（壊れ・null は null = 待機中）。 */
    private fun decodeOnairRef(json: PresentationJSON?): PresentationOnairRef? {
        val o = json as? PresentationJSON.Obj ?: return null
        val kind = PresentationOnairKind.fromRaw((o.fields["kind"] as? PresentationJSON.Str)?.value) ?: return null
        val id = (o.fields["id"] as? PresentationJSON.Str)?.value ?: return null
        return PresentationOnairRef(kind = kind, id = id)
    }
}

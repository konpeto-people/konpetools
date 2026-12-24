import AppKit
import ApplicationServices
import KonpeToolsCore

/// ウィンドウタイルセンター（M5・D-8/D-13）。frontmost アプリのフォーカスウィンドウを
/// AX position/size で動かす。権限は⌘V 送出と同一のアクセシビリティ 1 個（新規 0）。
///
/// 矩形表・照合は Core の `Tiling`（純関数）。ここは AX と座標系と「直前タイル記録」のグルー。
/// キー配線（⌘ 矢印直取り・ユーザー指定 2026-12-19）は AppDelegate が `HotKeyCenter` に登録する。
///
/// **座標系の約束（実測で踏んだ落とし穴・doc/kb-window-tiling.md）**:
/// AX の position/size は「左上原点・y 下向き」のグローバル座標。NSScreen の frame/visibleFrame は
/// 「左下原点」。ここを混ぜると上下反転した。内部は AX 空間（左上原点）で統一し、
/// NSScreen から受けるときだけ `axVisibleFrame` で反転する。Core の `UnitRect`（y=上起点）と
/// 同じ向きなので規格化・逆変換は素直に書ける。
///
/// 付録機能: タイル済みウィンドウを**ドラッグし始めた瞬間から、サイズがタイル前のサイズへ
/// 戻る**（ユーザー要望 2026-12-19・即時復帰版）。タイル実行時に 1 枠だけ「タイル前の枠」を
/// 覚え、窓が実際に動き続けている検出のたびにサイズだけ set する（位置はドラッグ側に譲る）。
/// ドラッグ判定は目標矩形からの距離ではなく静止基準からの実変位（実機バグ: クリックだけで
/// 誤発火した — doc/kb-window-tiling.md）。監視窓は毎ティック焦点窓を再取得しつつ
/// CFEqual の同一性ゲートで追跡窓固定（同じく kb）。
/// ドラッグ中の set を無視するアプリには、据わった時点（ドロップ）のフル復元でフォールバック。
/// メインスレッドからのみ触る前提（`@unchecked Sendable`）。
final class TilingCenter: Utility, @unchecked Sendable {
    let id = "window-tiling"
    let displayName = "ウィンドウタイル"

    /// 「ドラッグ時に元のウインドウサイズに戻す」等の設定読み取り（設定 UI とは
    /// UserDefaults を介して間接に共有。反映口クロージャは不要な値読み取り型）。
    private let settings: AppSettings

    init(settings: AppSettings = AppSettings()) {
        self.settings = settings
    }

    /// 直近タイルしたウィンドウの記録。**1 枠だけ**（別ウィンドウをタイルすると上書き。
    /// 甜品として被害が小さいので許容 — plan のリスク欄）。枠は AX 空間（左上原点）。
    private struct TileRecord {
        /// タイルしたアプリの pid（生存確認に使う）。
        let pid: pid_t
        /// タイルしたアプリの AX 要素（保持しておく）。監視の焦点窓再取得は全部この
        /// 要素経由 — 毎回 `AXUIElementCreateApplication` し直すと要素プロキシの
        /// 同一性（CFEqual）が安定せず、追跡窓の照合がこわれる。
        let appElement: AXUIElement
        /// 適用したタイル枠（AX 空間）。「まだタイルサイズのままか」のサイズ照合に使う。
        /// 位置は照合しない — 実位置が目標とズレて着地することは普通にある。
        let tileRect: CGRect
        /// タイル前のウィンドウ枠（AX 空間）。⌘↑ 復元とドラッグ時サイズ戻しの復元元。
        let prevFrame: CGRect
        /// 実際に適用したタイル（半分巡回の anchored 歩目判定に使う・M18）。
        let appliedTile: Tile
        /// 適用先画面の `NSScreen.screens` index（跨ぎ後に別画面で anchored
        /// 誤一致しないためのゲート・M18）。
        let appliedScreenIndex: Int?
    }
    private var lastTile: TileRecord?

    /// ドラッグ監視が「これがタイルした窓だ」と追跡している AX 要素。
    /// 毎ティックの焦点窓再取得結果をこれと CFEqual 照合して、フォーカスが別窓へ
    /// 移ったティック（幽霊枠）を判定から除外する。
    private var watchWindow: AXUIElement?

    /// `setFrame` 再適用連鎖の世代番号。新しい外部セット（apply・⌘↑ 復元）でインクリメント
    /// すると、走りかけの旧連鎖の読み戻しリトライが不一致で自己中断する。これがないと
    /// 連打時に旧連鎖が窓を前タイルへ引き戻し続け、新位置と往復してちらつく
    /// （サイズ制約窓は読み戻しが永遠に目標と一致しないので連鎖が特に長い・M18）。
    private var setFrameGeneration = 0

    /// タイル記録がある間だけ回すドラッグ監視ポーリング（通常は停止 = 常駐コストなし）。
    private var dragWatchTimer: Timer?
    /// 直近ティックの実測 origin（ティック間の移動検出用）。nil = 未サンプリング。
    private var lastWatchedOrigin: CGPoint?
    /// 直近静止時の origin。ドラッグ確定判定「累計変位 >24pt」の基準で、静止中に受け直す。
    private var anchorOrigin: CGPoint?
    /// ドラッグ監視で受け入れている「実着地サイズ」。初回ティックと未確定中は実測で
    /// 受け直し続ける — 目標タイル枠とは数 pt〜十数 pt ズレて着地することがあるため、
    /// 目標照合で「対象外」にすると監視が死ぬ（改修 3 の真因・kb-window-tiling）。
    private var landingSize: CGSize?
    /// ドラッグ確定済み（静止基準から累計変位 >24pt）。確定前はサイズに一切触らない。
    private var dragConfirmed = false
    /// 「焦点窓が別」見送りログの残り回数（CFEqual が不安定な環境で毎ティック流すのを防ぐ）。
    private var identitySkipLogs = 3
    /// 確定後の「位置が据わった」連続ティック数。フォールバック（ドロップ時フル復元）の発火判定に使う。
    private var dragSettleTicks = 0
    /// ドラッグ中に試したサイズ set の回数。アプリがドラッグ中の AX set を無視することがあり、
    /// 効かなければ次のティックで再試行（上限超過後は据わりフォールバックに任せる）。
    private var liveResizeTries = 0
    /// タイルアーム後の猶予窓の期限。`setFrame` の自己収束（位置→サイズの 2 段 set での
    /// 中間ズレと 50ms 読み戻しリトライの引き戻し）は「窓が自分で動く」動きで、
    /// これを累计変位ゲート（>24pt）がドラッグと誤認すると浮元サイズ誤復帰になる
    /// （下 1/4 の縦が大きいバグ・M16）。窓内は判定せず基準の受け直しだけ行う。
    /// ponytail: 固定 0.3s。リトライ 3 回使い切り worst ~200ms + 余裕。
    /// 収束完了イベントで明けるほど密にするのは今のところ過剰。
    private var dragWatchGraceUntil: Date?

    /// 指定タイルをフォーカスウィンドウへ適用する（⌘←/→・4 隅系）。位置・サイズの一括適用。
    /// 半分タイルは**画面間巡回の入口**（ユーザー指定 2026-12-19・kb-window-tiling M8）:
    /// 現在位置が巡回表（メイン右→サブの左/右→メイン左）の歩目なら、押した方向の
    /// 次/前歩目（画面を跨ぎ得る）へ進み、表の外（浮遊・4 分割・最大化）なら従来どおり
    /// 今いる画面の該当半分に適用する。4 分割・最大化はこの分岐に入らない。
    func apply(_ tile: Tile) {
        DiagLog.log("apply \(String(describing: tile)) enter enabled=\(settings.tilingDragRestoreEnabled)")
        // 前押下から走り続けている読み戻しリトライ連鎖を無効化（連打時のちらつき対策・M18）。
        setFrameGeneration += 1
        guard let app = NSWorkspace.shared.frontmostApplication,
              let current = currentContext() else {
            DiagLog.log("apply ctx=nil（frontmost/AX 取得失敗 or フルスクリーン）")
            return
        }
        // まだ浮いている窓なら「浮元」をここに記録。既にタイル中の窓の貼り直しなら
        // 本物の浮元（前回の prevFrame）を守って上書きしない。サイズ制約でタイル通り
        // に着地しない窓は `isTiled` に当たらないので「自分が置いた位置に留まる」
        // 判定も通す（M18 — ここの取りこぼしは浮元が clamp 着地枠になる）。
        var prev = current.frame
        if let last = lastTile(ofPid: app.processIdentifier),
           Tiling.isTiled(current.normalized) || parkedAt(last, current.frame) {
            prev = last.prevFrame
        }
        // 巡回の目的地（画面・半分）。表の外なら「今いる画面・押された半分」のまま。
        var destination = current.screen
        var unit = tile.unit
        var appliedTile = tile
        if tile.isHalf,
           let index = NSScreen.screens.firstIndex(of: current.screen) {
            let anchored = anchoredHalfStep(index: index, frame: current.frame,
                                            pid: app.processIdentifier)
            if let step = Tiling.nextHalfCycleStep(
                screenIndex: index, rect: current.normalized,
                screenCount: NSScreen.screens.count,
                direction: tile == .rightHalf ? 1 : -1,
                anchored: anchored
            ) {
                if anchored != nil {
                    DiagLog.log("cycle: anchored 歩目 \(step.screenIndex)/\(step.tile) を採用")
                }
                destination = NSScreen.screens[step.screenIndex]
                unit = step.tile.unit
                appliedTile = step.tile
            }
        }
        let frame = rect(for: unit, in: axVisibleFrame(of: destination))
        setFrame(frame, to: current.window)
        lastTile = TileRecord(pid: app.processIdentifier, appElement: current.appElement,
                              tileRect: frame, prevFrame: prev,
                              appliedTile: appliedTile,
                              appliedScreenIndex: NSScreen.screens.firstIndex(of: destination))
        startDragWatchIfNeeded()
    }

    /// 直前のタイル記録を、指定アプリ（pid）に属するときだけ返す。
    /// 「自分の直前タイルか」の pid ゲートはこの 1 箇所に集める（重複解消 #2）。
    private func lastTile(ofPid pid: pid_t) -> TileRecord? {
        guard let last = lastTile, last.pid == pid else { return nil }
        return last
    }

    /// 窓が「記録の適用時タイル枠の origin」にまだ留まっているか（≤8pt）。
    /// **サイズは照合しない** — 最小/最大サイズ制約でタイルサイズに着地できない窓
    /// （Settings 等）はサイズ込みの `Tiling.isTiled` が永遠に当たらず、巡回歩目も
    /// 浮元守りも不発になる（2 回目押下で画面を跨がない症状・M18）。
    /// origin を見るのは、直後にドラッグで動いた窓を「まだ居る」と誤認しないため。
    /// ponytail: 8pt は実測なき既定値。幅広制約の窓で position ごと clamp される
    /// ケースは救えない — 実機で出たら適用枠との面積重複判定へ。
    private func parkedAt(_ record: TileRecord, _ frame: CGRect) -> Bool {
        abs(frame.minX - record.tileRect.minX) <= 8 && abs(frame.minY - record.tileRect.minY) <= 8
    }

    /// 直前に同画面で適用した半分タイルの位置に留まっていれば、その巡回歩目
    /// （でなければ nil）。Core の `nextHalfCycleStep` は実枠照合 `matches` が
    /// 外れたときだけこれを信用する（M18）。
    private func anchoredHalfStep(index: Int, frame: CGRect, pid: pid_t) -> TileStep? {
        guard let last = lastTile(ofPid: pid), last.appliedScreenIndex == index,
              last.appliedTile.isHalf,
              parkedAt(last, frame) else { return nil }
        return TileStep(screenIndex: index, tile: last.appliedTile)
    }

    /// 最大化 ↔ 復元（⌘↑）。最大化中に再押下なら、**自分がこのアプリに置いて動かれていない
    /// 枠**に限ってタイル前の枠（位置・サイズ）へ戻す。それ以外は再適用に落とす。
    func toggleMaximize() {
        guard let app = NSWorkspace.shared.frontmostApplication,
              let current = currentContext() else { return }
        // 復元ゲート: lastTile は 1 枠のみで、①別アプリのタイルで上書きされる
        // （apply は lastTile(ofPid:) を見るが toggle 経路は素の lastTile だった）、
        // ②ドラッグ復帰 off では窓を別画面へドラッグしても記録が残る。無ガード復元は
        // 別画面の浮元枠を無条件 set して窓を別ディスプレイへテレポートさせる（M19 実機
        // バグ）。M18 の anchored と同源の既存ゲートだけで締める（kb-window-tiling）
        if Tiling.isMaximized(current.normalized),
           let last = lastTile(ofPid: app.processIdentifier) {
            if parkedAt(last, current.frame) {
                lastTile = nil
                setFrameGeneration += 1  // 直前タイルの残連鎖に復元枠を潰させない（M18）
                setFrame(last.prevFrame, to: current.window)
                return
            }
            DiagLog.log("toggleMaximize: 記録があるが窓が自分が置いた枠にいない — 復元せず再適用")
        }
        apply(.maximized)
    }

    // MARK: - ドラッグ監視（タイル済み窓をドラッグしたらタイル前のサイズへ）

    private func startDragWatchIfNeeded() {
        // 監視状態は毎回リセット（再タイルでは基準位置が変わる。タイマー継続中でも必須）。
        lastWatchedOrigin = nil
        anchorOrigin = nil
        landingSize = nil
        watchWindow = nil
        dragConfirmed = false
        dragSettleTicks = 0
        liveResizeTries = 0
        identitySkipLogs = 3
        dragWatchGraceUntil = Date().addingTimeInterval(0.3)
        // 設定ウィンドウのチェック off（M10）: 監視を張らない／走っていれば止める。
        // lastTile は消さない — ⌘↑ の最大化復元が同じ記録を使う。
        guard settings.tilingDragRestoreEnabled else {
            DiagLog.log("drag: 設定 off — アームしない")
            stopDragWatch()
            return
        }
        if let rec = lastTile {
            watchLog("監視開始 tile=\(Int(rec.tileRect.width))x\(Int(rec.tileRect.height)) "
                   + "prev=\(Int(rec.prevFrame.width))x\(Int(rec.prevFrame.height))")
        }
        guard dragWatchTimer == nil else { return }
        // ドラッグ中の即時復帰を見るので 0.1s。タイル記録が無い間は動かないので常駐コストは 0。
        let timer = Timer(timeInterval: 0.1, repeats: true) { [weak self] _ in self?.watchDrag() }
        RunLoop.main.add(timer, forMode: .common)
        dragWatchTimer = timer
    }

    /// ドラッグ監視。**毎ティック焦点窓を再取得**し、追跡窓（`watchWindow`）と
    /// CFEqual で同一な窓だけを判定に使う。その窓が「静止基準点から累計変位 >24pt」
    /// でドラッグ確定、サイズだけ浮元へ戻す（位置はドラッグ側に譲る）。
    /// 速いドラッグ（着地済み）も拾う。
    ///
    /// 実機バグの系譜（doc/kb-window-tiling.md）:
    /// - 旧々方式: 焦点窓の実位置 vs 目標矩形のズレで判定 → クリックや自己調整での
    ///   ズレ着地・別窓の幽霊枠をドラッグと誤認（クリックだけで浮元に戻った）
    /// - 旧方式（M9）: 一度取得した窓要素を持ち回りで読んだ → **実機でドラッグが
    ///   検出されなかった**（持ち回りの窓要素の読みがliveでない疑い）→ 再取得方式に
    ///   戻し、幽霊枠は CFEqual の同一性ゲートで排除する形にした
    ///
    /// アプリがドラッグ中の AX set を無視することがあるので、効かなければ再試行し、
    /// 確定後に位置が据わったら（ドロップ）位置・サイズ一括のフル復元で締める。
    private func watchDrag() {
        // 監視中に設定ウィンドウでチェック off → 次回ティック（0.1s 以内）で停止。
        // lastTile は ⌘↑ 復元に残すので forgetTile はしない。
        guard settings.tilingDragRestoreEnabled else {
            stopDragWatch()
            return
        }
        guard let tile = lastTile,
              let app = NSRunningApplication(processIdentifier: tile.pid),
              !app.isTerminated else {
            forgetTile()  // アプリ終了
            return
        }
        // 焦点窓を毎ティック再取得（M5 で live 実証済みの読み方）。取れないティック
        // （シートフォーカス等の一瞬）はなにもせず見送り。
        guard let fresh = focusedWindow(of: tile.appElement) else { return }
        if let watched = watchWindow, !CFEqual(watched, fresh) {
            // フォーカスが別窓へ移った → そのティックは見送り（幽霊枠を判定に入れない）。
            // ただし枠が追跡窓と連続（真裏に重なる窓・プロキシ入れ替わりで実は同一窓）
            // なら追跡を乗り換える。
            guard let last = lastWatchedOrigin, let freshFrame = frame(of: fresh),
                  hypot(freshFrame.minX - last.x, freshFrame.minY - last.y) <= 4 else {
                if identitySkipLogs > 0 {
                    identitySkipLogs -= 1
                    watchLog("焦点窓が追跡窓と別 — ティック見送り（残りログ \(identitySkipLogs)）")
                }
                return
            }
        }
        watchWindow = fresh
        guard let frame = frame(of: fresh) else {
            watchLog("追跡窓が読めない — 監視終了")
            forgetTile()  // 追跡窓が読めない（クローズ等）— 静かに手放す
            return
        }
        // タイル直後の猶予窓: 自分の setFrame 収束（中間ズレ着地→読み戻しリトライの
        // 引き戻し）をドラッグと誤認しない。窓内のティックは基準を現在着地に
        // 受け直すだけで判定しない — 窓明けの基準が収束後の位置になる（M16）。
        if let grace = dragWatchGraceUntil {
            if Date() < grace {
                lastWatchedOrigin = frame.origin
                anchorOrigin = frame.origin
                landingSize = frame.size
                return
            }
            dragWatchGraceUntil = nil  // 窓明け初ティック: ここから判定、基準は収束後着地
            watchLog("猶予窓明け origin=(\(Int(frame.minX)),\(Int(frame.minY))) size=\(Int(frame.width))x\(Int(frame.height))")
        }
        guard let last = lastWatchedOrigin, let landed = landingSize else {
            // 初回ティック: 実着地（位置・サイズ）を基準に採用 — 目標矩形とは比較しない。
            // 実着地は目標から十数 pt ズレることがあり（実測: 半分タイルがアプリ側 clamp
            // で 12pt 短く着地）、目標枠照合で「対象外」即手放しが復帰不発の真因だった
            // （M9 改修 3・kb-window-tiling）。
            lastWatchedOrigin = frame.origin
            anchorOrigin = frame.origin
            landingSize = frame.size
            watchLog("初回ティック sample origin=(\(Int(frame.minX)),\(Int(frame.minY))) size=\(Int(frame.width))x\(Int(frame.height)) vs tile=\(Int(tile.tileRect.width))x\(Int(tile.tileRect.height))")
            return
        }
        lastWatchedOrigin = frame.origin
        // ponytail: 2pt（移動見なし）/ 24pt（ドラッグ確定変位）は実測なき既定値。
        // クリックでまだ誤発火するなら 24 を上げる／小さなドラッグで不発なら下げる。
        let movedNow = hypot(frame.minX - last.x, frame.minY - last.y) >= 2

        if !dragConfirmed {
            // 未確定の間はドリフトを全部吸収する: 静止なら位置基準を、サイズは毎ティック
            // 実測で受け直す（自 setFrame リトライの遅れ着地・アプリ自己調整を覆盖）。
            if !movedNow {
                anchorOrigin = frame.origin
            }
            landingSize = frame.size
            // ドラッグ確定 = 静止基準点からの**累計変位 >24pt**。移動ティックの
            // 連続性は要求しない — 実ドラッグは 2 サンプル（0.2s）以内で終わることが
            // 多く、連続要求だと着地後に永遠に確定せず戻らない（実機報告 2026-12-20）。
            // 着地済みでも変位が大到着ならドラッグ確定で即復帰させる。
            // クリック揺れ・アプリ自己調整の一発 ≤10pt 級は閾値未満で取りこぼす。
            guard let anchor = anchorOrigin,
                  hypot(frame.minX - anchor.x, frame.minY - anchor.y) > 24 else { return }
            dragConfirmed = true
            watchLog("ドラッグ確定（変位 \(Int(hypot(frame.minX - anchor.x, frame.minY - anchor.y)))pt）")
        }

        // --- 確定後のサイズ処理 ---
        let floatSized = abs(frame.width - tile.prevFrame.width) <= 4 && abs(frame.height - tile.prevFrame.height) <= 4
        if floatSized {
            watchLog("浮元サイズ確認 — 復帰完了")
            forgetTile()  // 浮元サイズへの戻し完了 — 役目終了
            return
        }
        // サイズ対象外は「着地サイズからのズレ」でのみ見る（確定後は着地サイズ凍結）。
        let landedNow = landingSize ?? landed
        let landingSized = abs(frame.width - landedNow.width) <= 4 && abs(frame.height - landedNow.height) <= 4
        guard landingSized else {
            watchLog("サイズ変化 \(Int(frame.width))x\(Int(frame.height)) vs 着地 \(Int(landedNow.width))x\(Int(landedNow.height)) — 対象外")
            forgetTile()  // 手動リサイズ・ネイティブ ドラッグタイル — 対象外
            return
        }

        // ドラッグ確定中: 左上を掴んだまま（= 現在位置で）サイズだけ即浮元へ。位置には触らない。
        // set を無視するアプリには次ティックで再試行（上限後は据わりフォールバックに任せる）。
        if liveResizeTries < 3 {
            watchLog("サイズを浮元 \(Int(tile.prevFrame.width))x\(Int(tile.prevFrame.height)) へ set（\(liveResizeTries + 1) 回目）")
            setSizeOnly(tile.prevFrame.size, to: fresh)
            liveResizeTries += 1
        }
        // フォールバック: 位置が据わる（≈0.4s 静止）まで残り、それでもタイルサイズのままなら
        // ドロップ後のフル復元（位置+サイズ一括・検証リトライ付き）で仕留める。
        if movedNow {
            dragSettleTicks = 0
            return
        }
        dragSettleTicks += 1
        guard dragSettleTicks >= 4 else { return }
        let target = CGRect(origin: frame.origin, size: tile.prevFrame.size)
        watchLog("据わり — 位置+サイズ一括フル復元")
        setFrame(target, to: fresh)
        forgetTile()
    }

    /// ドラッグ監視の状態遷移ログ（遷移のみ・毎ティックでは出さない）。
    /// 第一系統はファイル（`DiagLog`・開発側から直接読める）。NSLog は Console 用の
    /// 副系統で、実機では統一ログが当てにならない（ %@ マスキング・書式化崩れ実測）。
    private func watchLog(_ message: String) {
        DiagLog.log("drag: \(message)")
        NSLog("TilingCenter drag: %@", message)
    }

    /// サイズだけ AX set。ドラッグ中は位置の主導権がドラッグ側にあるので位置を触らない場面用
    /// 兼、`setFrame` 内の size set 共通部（`AXValueCreate(.cgSize)` → set）。
    private func setSizeOnly(_ size: CGSize, to window: AXUIElement) {
        var size = size
        if let sizeValue = AXValueCreate(.cgSize, &size) {
            AXUIElementSetAttributeValue(window, kAXSizeAttribute as CFString, sizeValue)
        }
    }

    /// 監視タイマーだけ止める（lastTile は残す — チェック off でも ⌘↑ 復元は生かす）。
    private func stopDragWatch() {
        dragWatchTimer?.invalidate()
        dragWatchTimer = nil
    }

    private func forgetTile() {
        stopDragWatch()
        lastWatchedOrigin = nil
        anchorOrigin = nil
        landingSize = nil
        watchWindow = nil
        dragConfirmed = false
        dragSettleTicks = 0
        liveResizeTries = 0
        dragWatchGraceUntil = nil
        lastTile = nil
    }

    // MARK: - 現ウィンドウ収集と座標変換

    /// フォーカスウィンドウの実枠（AX 空間）・画面・規格化枠・アプリ AX 要素。
    /// 取得失敗・フルスクリーン（別 Space で AX 移動不可）は nil。
    /// nil のとき誘導ダイアログ等は出さない — 静かな no-op（権限導線はメニューの「貼付権限」が兼ねる）。
    private func currentContext()
        -> (appElement: AXUIElement, window: AXUIElement, frame: CGRect, screen: NSScreen, normalized: UnitRect)? {
        guard let app = NSWorkspace.shared.frontmostApplication else { return nil }
        let appElement = AXUIElementCreateApplication(app.processIdentifier)
        guard let window = focusedWindow(of: appElement), !isFullScreen(window),
              let frame = frame(of: window) else {
            return nil
        }
        // 画面選択だけ Cocoa 空間でやる（NSScreen.frame は左下原点なので AX 枠を変換して当てる）。
        let screen = screen(containing: cocoaFrame(fromAX: frame))
        let visible = axVisibleFrame(of: screen)
        return (appElement, window, frame, screen, normalized(frame, within: visible))
    }

    /// focused window。取れないとき（シートフォーカス等のごく少数）は windows 先頭で代用。
    private func focusedWindow(of appElement: AXUIElement) -> AXUIElement? {
        var value: CFTypeRef?
        if AXUIElementCopyAttributeValue(appElement, kAXFocusedWindowAttribute as CFString, &value) == .success,
           let candidate = value, CFGetTypeID(candidate) == AXUIElementGetTypeID() {
            return (candidate as! AXUIElement)
        }
        var windows: CFTypeRef?
        if AXUIElementCopyAttributeValue(appElement, kAXWindowsAttribute as CFString, &windows) == .success,
           let array = windows as? [AXUIElement], let first = array.first {
            return first
        }
        return nil
    }

    /// ウィンドウの現在枠（AX 空間 = グローバル左上原点）。読み失敗は nil。
    private func frame(of window: AXUIElement) -> CGRect? {
        guard let position = copyPoint(window, kAXPositionAttribute),
              let size = copySize(window, kAXSizeAttribute) else { return nil }
        return CGRect(origin: position, size: size)
    }

    /// ネイティブのフルスクリーン（別 Space）は AX 移動不可。触らずに引く（feasibility の落とし穴）。
    /// `kAXFullScreenAttribute` は Swift にエクスポートされていないため属性名リテラルで読む（AX の wire 名）。
    private func isFullScreen(_ window: AXUIElement) -> Bool {
        var value: CFTypeRef?
        guard AXUIElementCopyAttributeValue(window, "AXFullScreen" as CFString, &value) == .success else {
            return false
        }
        return (value as? Bool) == true
    }

    /// AX の CGPoint 属性を読む（読み失敗は nil）。
    private func copyPoint(_ element: AXUIElement, _ attribute: String) -> CGPoint? {
        var value: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, attribute as CFString, &value) == .success,
              let axValue = value, CFGetTypeID(axValue) == AXValueGetTypeID() else {
            return nil
        }
        var point = CGPoint.zero
        guard AXValueGetValue((axValue as! AXValue), .cgPoint, &point) else { return nil }
        return point
    }

    /// AX の CGSize 属性を読む（読み失敗は nil）。
    private func copySize(_ element: AXUIElement, _ attribute: String) -> CGSize? {
        var value: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, attribute as CFString, &value) == .success,
              let axValue = value, CFGetTypeID(axValue) == AXValueGetTypeID() else {
            return nil
        }
        var size = CGSize.zero
        guard AXValueGetValue((axValue as! AXValue), .cgSize, &size) else { return nil }
        return size
    }

    /// メイン画面（メニューバー側 = screens[0]）の高さ。Cocoa↔AX の上下反転換算に使う。
    private var primaryHeight: CGFloat { NSScreen.screens.first?.frame.height ?? 0 }

    /// Cocoa（左下原点）⇔ AX（左上原点）の y 反転。**両方向で同一の式**
    /// （`primaryHeight - maxY`）。反転を忘れると上下反転バグになる（実測・kb-window-tiling）。
    /// この 1 箇所以外で反転式を書かない。
    private func flippedY(_ frame: CGRect) -> CGRect {
        CGRect(x: frame.minX, y: primaryHeight - frame.maxY, width: frame.width, height: frame.height)
    }

    /// AX 空間の枠 → Cocoa 空間の枠（画面選択のための変換。y 反転）。
    private func cocoaFrame(fromAX frame: CGRect) -> CGRect {
        flippedY(frame)
    }

    /// NSScreen の使用領域（Cocoa・メニューバー/Dock 補正済）→ AX 空間の使用領域。
    /// ここを反転し忘れると「全ショートカットで上下に空間が空く」上下反転バグになる（実測）。
    private func axVisibleFrame(of screen: NSScreen) -> CGRect {
        flippedY(screen.visibleFrame)
    }

    /// ウィンドウ中心を含む画面（Cocoa 空間で判定）。どれも含まなければ main。
    private func screen(containing frame: CGRect) -> NSScreen {
        let center = CGPoint(x: frame.midX, y: frame.midY)
        return NSScreen.screens.first { $0.frame.contains(center) } ?? NSScreen.main ?? NSScreen.screens[0]
    }

    /// AX 空間の枠 → 使用領域内の規格化枠。AX も UnitRect も上起点なので反転なしで素直に書ける。
    private func normalized(_ frame: CGRect, within visible: CGRect) -> UnitRect {
        UnitRect(
            x: (frame.minX - visible.minX) / visible.width,
            y: (frame.minY - visible.minY) / visible.height,
            w: frame.width / visible.width,
            h: frame.height / visible.height
        )
    }

    /// 規格化枠 → AX 空間のターゲット矩形（そのまま AX に set できる）。
    private func rect(for unit: UnitRect, in visible: CGRect) -> CGRect {
        CGRect(
            x: visible.minX + unit.x * visible.width,
            y: visible.minY + unit.y * visible.height,
            width: unit.w * visible.width,
            height: unit.h * visible.height
        )
    }

    /// AX set。**位置→サイズの順**にする（サイズを先にすると「今いる位置から画面に収まる」よう
    /// リサイズが clamp され、縦が足りない枠で確定することがある。実測: 半分タイルが 2 回押しに
    /// なる症状）。セット後 50ms で読み戻し、1pt 以上ズレていれば再適用（最大 3 回）。
    /// 一括 set がまれに効き切る前に終わる（実測: 最大化で左に余白）の対策。
    /// 最小サイズ制約のあるウィンドウは相手側で clamp され、リトライも同じ結果になる（仕様）。
    /// 連鎖は開始時の `setFrameGeneration` を引き継ぎ、途中で新しい外部セットが入ったら
    /// 自己中断する（旧連鎖が新位置を前タイルへ引き戻す連打時ちらつきの対策・M18）。
    private func setFrame(_ frame: CGRect, to window: AXUIElement, attempt: Int = 0, chainGen: Int? = nil) {
        let gen = chainGen ?? setFrameGeneration
        guard attempt == 0 || gen == setFrameGeneration else {
            DiagLog.log("setFrame a\(attempt) 新しいセットで無効化 — 連鎖放棄")
            return
        }
        DiagLog.log("setFrame a\(attempt) target=(\(Int(frame.minX)),\(Int(frame.minY)))"
            + " \(Int(frame.width))x\(Int(frame.height))")
        var origin = frame.origin
        if let positionValue = AXValueCreate(.cgPoint, &origin) {
            AXUIElementSetAttributeValue(window, kAXPositionAttribute as CFString, positionValue)
        }
        setSizeOnly(frame.size, to: window)  // size set はドラッグ時戻しと共通（位置→サイズの順は維持）
        guard attempt < 3 else { return }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { [weak self] in
            guard let now = self?.frame(of: window) else { return }
            if abs(now.minX - frame.minX) > 1 || abs(now.minY - frame.minY) > 1
                || abs(now.width - frame.width) > 1 || abs(now.height - frame.height) > 1 {
                DiagLog.log("setFrame a\(attempt) 読戻し=(\(Int(now.minX)),\(Int(now.minY)))"
                    + " \(Int(now.width))x\(Int(now.height)) — 再適用")
                self?.setFrame(frame, to: window, attempt: attempt + 1, chainGen: gen)
            }
        }
    }
}

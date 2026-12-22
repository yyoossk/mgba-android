package com.mgba.emulator

import kotlin.math.abs

/**
 * センサー値の変換。ここに置くのは、実績のある参照実装の移植だけである
 * （当アプリ側の設計は持たない。作業指示: ~/workspace/.mgba-sensor-exactport/workorder.md）。
 *
 * - ワリオ（GBA ジャイロ）のホスト側: GBARecomp の製品経路
 *   （~/workspace/.mgba-ref-survey/src/gbarecomp の host_window.cpp / runtime.cpp、
 *    wwt-recomp の main.cpp、launcher_seam.h）。中心だけは GBATEK 実測の 0x6C0
 *   （第2回調査 ~/workspace/.mgba-ref-survey2/report.md。作業指示の D9）
 * - カービィ（GB MBC7 傾き）: 確立済み尺度（112カウント/g。一次資料の実機REと
 *   SameBoy / coffee-gb が一致。survey2 §3.2）。消費はコア素の mbc.c が
 *   ハードウェアモデルそのもの（中心 0x81D0、ラッチ必須）なのでパッチしない。
 *   GBE+ の MBC7 モデル（中心 2047）は一次資料で誤りとされた系譜のため使わない（D10）
 * - GBA 傾き: GBE+ のモデル（~/workspace/.mgba-ref-survey/src/gbe-plus の
 *   gba/gamepad.cpp。GBATEK 実測と完全一致）
 *
 * コア側の消費は、ジャイロと GBA 傾きだけ参照モデルへのパッチで置き換えてある
 * （sgb_patch.cmake の mgba_patch_sensors）。
 * 中心の取得・学習・保存は、どの参照実装にも無いため置かない
 * （GBARecomp gba_gyro.h: 「ゼロ = 較正済み中心」が前提）。
 * 唯一の例外はカービィの端末センサー経路のセッション中心（保存なし・開始直後の
 * 平均だけ。理由と証拠は下記カービィ節の CentreAverage の注記）。
 * Android に触らない純粋な計算だけをここに置き、ハーネスでそのまま確かめられるようにする。
 * 表示回転の値は android.view.Surface と同じ数（ROTATION_0=0 / 90=1 / 180=2 / 270=3）を使う。
 */
object SensorMapping {
    // ---------- ワリオ（GBA ジャイロ）: GBARecomp のホスト側製品経路 ----------

    /** デバイスジャイロのドリフト用デッドゾーン（rad/s）。
     *  出典: GBARecomp host_window.cpp の kDeviceDriftDeadzone = 0.025 */
    const val GYRO_DEVICE_DEADZONE_RAD_S = 0.025f

    /** コントローラジャイロのドリフト用デッドゾーン（rad/s）。
     *  出典: GBARecomp host_window.cpp の kDriftDeadzone = 0.035 */
    const val GYRO_CONTROLLER_DEADZONE_RAD_S = 0.035f

    /** 製品較正。出典: wwt-recomp main.cpp の gyro_sensitivity_calibration = 0.75。
     *  runtime.cpp の −128.0 と合わせて実効ゲインは −96 カウント/(rad/s) になる */
    const val GYRO_CALIBRATION = 0.75f

    /** offset のクランプ（カウント）。出典: GBARecomp runtime.cpp の ±0x600 */
    const val GYRO_OFFSET_LIMIT = 0x600

    /**
     * デバイスジャイロの読み取り（GBARecomp host_window.cpp のデバイス側）:
     * 最新の rate[2] について、|rate[2]| >= 0.025 のときだけその値、それ以外は 0。
     * GBARecomp は使用時点で SDL_SensorUpdate() してから GetData する。
     * 当アプリでは前端がイベントのたびに最新値を保持し、コア側が capture の
     * 瞬間に最新値を読むため、配送の意味は等価（作業指示の D7）。
     */
    fun gyroDeviceRateZ(rawZ: Float): Float =
        if (abs(rawZ) >= GYRO_DEVICE_DEADZONE_RAD_S) rawZ else 0f

    /** コントローラジャイロの読み取り（同 host_window.cpp のコントローラ側。デッドゾーン 0.035） */
    fun gyroControllerRateZ(rawZ: Float): Float =
        if (abs(rawZ) >= GYRO_CONTROLLER_DEADZONE_RAD_S) rawZ else 0f

    /**
     * ジャイロの rate（rad/s）→ カートリッジへの sample offset（GBARecomp runtime.cpp）:
     *   raw_offset = -gyro_rate_z * 128.0
     *   offset = clamp((int)(raw_offset * sensitivity * calibration), -0x600, +0x600)
     * (int) への変換は C++ の static_cast<int> と同じ 0 方向への切り捨て。
     * sensitivity は launcher の感度（既定 1.00、[0.25, 4.00] にクランプされる。
     * launcher_seam.h）。コア側のデバイスモデル（GbaGyro）への受け渡しは
     * mgba_jni.c の atomic 経由で、capture の瞬間に最新値を読む。
     * コア側の中心は GBARecomp の 0x700 ではなく GBATEK 実測の 0x6C0（survey2。
     * 作業指示の D9）: ゲームは電源投入時とマイクロゲーム間に自動キャリブレーションを
     * 行うため、モデルは静止値を一貫して 0x6C0 に保つ（中心の取得は置かない）。
     */
    fun gyroSampleOffset(rateZ: Float, sensitivity: Float): Int =
        (-rateZ * 128f * sensitivity * GYRO_CALIBRATION).toInt()
            .coerceIn(-GYRO_OFFSET_LIMIT, GYRO_OFFSET_LIMIT)

    // ---------- カービィ（GB / MBC7 傾き）: 確立済み尺度（消費はコア素の mbc.c） ----------

    /** 尺度（カウント/g）。一次資料（endrift の実機RE、Pan Docs の出典）の
     *  「地球の重力でおよそ 0x70（112）変化」と、SameBoy / coffee-gb の 0x70 が一致する
     *  確立済みの値（survey2 §3.2） */
    const val KIRBY_COUNTS_PER_G = 112f

    /** カウントのクランプ（±224） */
    const val KIRBY_LIMIT = 224

    /** X 軸の符号（+ax → ゲーム値が増加する向きを +1 とする）。
     *  実機で左右が逆だったら、この定数だけを反転する（実機未確認） */
    const val KIRBY_SIGN_X = 1

    /** Y 軸の符号（+ay → ゲーム値が減少するため −1）。
     *  実機で前後が逆だったら、この定数だけを反転する（実機未確認） */
    const val KIRBY_SIGN_Y = -1

    /** 前端デッドゾーン（m/s²、軸ごと）。この大きさ未満の軸は中心（カウント 0）にする */
    const val KIRBY_DEADZONE_MS2 = 0.5f

    /**
     * 付け替え済みの加速度（m/s²）→ 中心からのカウント (cx, cy)。
     * c = clamp(符号 × 112 ×（g 単位の加速度）, −224, +224)。デッドゾーン未満の軸は 0。
     * 消費はコア素の mbc.c（値 = 0x81D0 + ((−入力) >> 21)、ラッチプロトコル込みで
     * ハードウェアモデルそのもの）。
     */
    fun kirbyCounts(rx: Float, ry: Float): Pair<Int, Int> {
        val x = if (abs(rx) < KIRBY_DEADZONE_MS2) 0f else rx
        val y = if (abs(ry) < KIRBY_DEADZONE_MS2) 0f else ry
        val cx = (KIRBY_SIGN_X * KIRBY_COUNTS_PER_G * x / 9.807f).toInt().coerceIn(-KIRBY_LIMIT, KIRBY_LIMIT)
        val cy = (KIRBY_SIGN_Y * KIRBY_COUNTS_PER_G * y / 9.807f).toInt().coerceIn(-KIRBY_LIMIT, KIRBY_LIMIT)
        return cx to cy
    }

    /** カウント → コアへ渡す入力（素の mbc.c の消費が 値 = 0x81D0 + カウント になる形） */
    fun kirbyInputFromCounts(counts: Pair<Int, Int>): Pair<Int, Int> =
        (-counts.first shl 21) to (-counts.second shl 21)

    // ---------- カービィのセッション中心（端末センサー経路だけ。参照実装からの逸脱） ----------

    /** セッション中心の取得窓のサンプル数。登録周期 20000µs（50Hz）で約300ミリ秒。
     *  ユーザー定義（2026-12-18）「中心は最初の端末の傾き。開始直後の短い区間の平均を
     *  そのセッションの中心として固定し、保存はしない」に従う */
    const val CENTRE_WINDOW_SAMPLES = 15

    /**
     * セッション中心の取得器。定義は従来どおり（遊び始めの短い区間の平均を、その
     * セッションの中心として固定し、保存はしない）。取り方だけを変えた経緯:
     * - v1.0.35: 窓をセンサー開始直後に開いた。実機では一切効かなかった
     *   （開始の瞬間は、机に置いたまま・持ち上げ途中・ダイアログ表示中など、
     *    遊び姿勢とは限らない）。
     * - v1.0.36: 窓を「最初のゲーム入力の直後」に開いた。実機では一切効かなかった。
     *   加えて、続き確認のダイアログをタッチで閉じて傾けだけで遊ぶ流れでは
     *   キー入力が来ず、中心が永遠に取られない欠けがコードから確定した。
     * - 併せて、startSensors が onResume のたびに中心を捨てていたため、途中で
     *   画面を離れて戻るたびに取り直しになっていた（呼び出し側で直した）。
     * 現在の取り方: サンプルは常時リング（直近 CENTRE_WINDOW_SAMPLES 個）に保持し、
     * 中心は「遊び始めの合図」（最初のゲーム入力、または続き確認への回答）の時点で、
     * その直前までのサンプルの平均に固定する。合図の時点では端末は既に遊び姿勢で
     * 持たれており、合図の動作自体で端末が揺れる前の値が取れる。固定後は再追従
     * しない。取り直しはゲームの読み込み・差し替えのときだけ（呼び出し側）。
     *
     * 注意（未確定）: 2026-12-17 の実機ログには、中心なし（v1.0.22 世代）の同じ
     * スマホで、静止時の供給が約 −103 カウントのまま正常に遊べた記録がある。
     * したがって「縦持ちのずれ幅そのものが後ろへ転がらない原因」とは断定できない。
     * 中心合わせはユーザー定義の仕様として置くが、これで実機の症状が直るかは
     * 実機未確認。発火の有無と中心の値は sensordiag の centre 行で記録する。
     */
    class CentreAverage {
        var centreX = 0f
            private set
        var centreY = 0f
            private set
        /** 中心が確定したかどうか */
        var fixed = false
            private set
        /** リングに保持しているサンプル数（最大 CENTRE_WINDOW_SAMPLES） */
        var sampleCount = 0
            private set
        private val ringX = FloatArray(CENTRE_WINDOW_SAMPLES)
        private val ringY = FloatArray(CENTRE_WINDOW_SAMPLES)
        private var head = 0
        private var sumX = 0f
        private var sumY = 0f
        private var freezePending = false

        fun reset() {
            centreX = 0f
            centreY = 0f
            fixed = false
            sampleCount = 0
            head = 0
            sumX = 0f
            sumY = 0f
            freezePending = false
        }

        /**
         * サンプルを1つリングへ入れる（固定後もリングは回し続けるが、中心は変わらない）。
         * freeze がサンプル不足で保留されていた場合に、窓が満ちて中心が確定した
         * 瞬間だけ true を返す。
         */
        fun offerRing(x: Float, y: Float): Boolean {
            if (sampleCount == CENTRE_WINDOW_SAMPLES) {
                sumX -= ringX[head]
                sumY -= ringY[head]
            } else {
                sampleCount++
            }
            ringX[head] = x
            ringY[head] = y
            sumX += x
            sumY += y
            head = (head + 1) % CENTRE_WINDOW_SAMPLES
            if (freezePending && !fixed && sampleCount >= CENTRE_WINDOW_SAMPLES) {
                doFreeze()
                return true
            }
            return false
        }

        /**
         * 中心を、リングにある直近サンプルの平均に固定する。今回の呼び出しで
         * 固定できた場合だけ true を返す。サンプルがまだ1つも無い場合は保留にし、
         * 窓が満ちた時点で offerRing が固定する。
         */
        fun freeze(): Boolean {
            if (fixed) return false
            if (sampleCount == 0) {
                freezePending = true
                return false
            }
            doFreeze()
            return true
        }

        private fun doFreeze() {
            centreX = sumX / sampleCount
            centreY = sumY / sampleCount
            fixed = true
            freezePending = false
        }
    }

    /** 中心を引いてから確立済み尺度へ渡す（中心は尺度・デッドゾーンより前に引く） */
    fun kirbyCountsCentred(rx: Float, ry: Float, centreX: Float, centreY: Float): Pair<Int, Int> =
        kirbyCounts(rx - centreX, ry - centreY)

    // ---------- カービィのスマホ用経路（一から作り直し。端末センサー・Thor 以外だけ） ----------

    /** スマホ用経路の前後（Y）の符号。1か所に集約する。
     *  上端を向こうへ倒すと、重力方向は中立から画面の外向き（手前方向 f'）側へ回り
     *  sinFB が正になる。その操作でゲーム値が増えるのが現行経路の符号（現行経路では
     *  同じ操作で ay が減り、KIRBY_SIGN_Y = −1 と合わせて cy が正になる）であり、
     *  それと一致させるためこちらは +1 とする。
     *  実機カートリッジとの対照では未確認（facts.md §3.2-7）。実機で前後が逆だったら、
     *  この定数だけを反転する */
    const val KIRBY_PHONE_SIGN_Y = 1

    /** スマホ用経路の左右（X）の符号。右へ傾けるとゲーム値が減る（小さいほど右。
     *  Pan Docs の実機仕様と、現行経路で確認済みの向きに一致） */
    const val KIRBY_PHONE_SIGN_X = 1

    /** 全範囲（±[KIRBY_LIMIT]）に届く傾きの大きさ（中立からの傾き角の sin）。
     *  1.0 = 中立から 90° で全範囲。途中の 30° では sin 0.5 で 112 カウントになる。
     *  実機カートリッジの2倍の強さ（ユーザー決定 2026-12-22「強い方」）。
     *  ゲインは [KIRBY_LIMIT] / この値 = 224 カウント（sin 1.0 あたり）になる */
    const val KIRBY_PHONE_FULL_SCALE_SIN = 1.0f

    /** スマホ用経路の通常時の上限（供給の大きさ √(cx²+cy²) の丸め先）。
     *  実機カートリッジの面内2軸センサーは、純粋な傾けでは重力の面内成分しか
     *  測れないため、大きさは 1g 分（[KIRBY_COUNTS_PER_G] = 112）を決して超えない。
     *  超えるのは本体をはじいたときの直線加速度が加わる場合だけであり、その形に
     *  寄せるための上限（調査: ~/workspace/.mgba-kirby-jump/report.md §1.1・§5 案3。
     *  ユーザー決定 2026-12-22「通常は実機並み（最大112）に抑え、はじいた時だけ
     *  大きく出す」）。強さの基本（30° で 112）は [KIRBY_PHONE_FULL_SCALE_SIN] の
     *  側で変えず、上限の扱いだけをここで変える */
    const val KIRBY_PHONE_NORMAL_LIMIT = 112

    /** はじき判定のしきい値: 加速度の大きさ |a| が中立ベクトルの長さ（静止時の
     *  重力の大きさ）からこの割合以上外れたら「はじき」とみなす。
     *  根拠（中立 ≈ (0, 8.9, 3.8) m/s² の実機姿勢で計算）: 純粋な傾けでは |a| は
     *  重力の大きさのまま（割合 0）で、画面法線方向のタップ衝撃は 3 m/s² で 0.16、
     *  5 m/s² で 0.29、7 m/s² でも 0.44 に留まる。一方、本体をはじく操作
     *  （(0, +8, +5) m/s² 級の直線加速度）では 0.68〜0.96 になる。0.5 は
     *  タップ側の最大（0.44）と はじき側の最小（0.68）の間に置く */
    const val KIRBY_PHONE_FLICK_DEV_RATIO = 0.5f

    /** はじき判定が開いたままになるサンプル数。登録周期 20000µs（50Hz）で
     *  約160ミリ秒。はじきの加速度の山が過ぎた直後の回転（カウントが大きくなる
     *  側）まで上限を開いたままにするための保持で、単発の山だけで閉じないようにする */
    const val KIRBY_PHONE_FLICK_HOLD_SAMPLES = 8

    /** 変化の速さの上限に足す追いつき分の余裕（カウント/サンプル）。
     *  上限そのものは、そのサンプルで丸め前の値が動いた大きさの半分
     *  （= 1倍の効きが同じ動きで出す変化。実機センサーと従来経路は
     *  112 カウント/g の割合で、この経路の 224 の半分）として決める。
     *  ただし上限だけでは、速い動きの後に目標が止まったとき、供給が目標へ
     *  二度と届かなくなる（供給が現在の傾きと食い違ったまま静止する状態は
     *  実機には無い）ため、追いつき用にこの余裕を足す。余裕は丸め前の値の
     *  変化が小さいとき（≒端末が止まっているとき）だけ効かせ、変化が
     *  [KIRBY_PHONE_SLEW_FADE] 以上の動きでは 0 にする。動いている間の上限は
     *  実機側の水準そのものに一致し、追いつきは静止側でのみ起きる。
     *  追いつきの間も供給の変化はこの余裕の大きさまでに収まる（疑われて
     *  いる材料である大きな段差を作らない）。値は「大きな変化」と数える
     *  50 カウントより十分小さい。決め方は
     *  ~/workspace/.mgba-kirby-jump/report-slew.md（ハーネスで追いつきの
     *  遅れと、大きな変化の回数を実測して選んだ） */
    const val KIRBY_PHONE_SLEW_FLOOR = 6f

    /** 追いつき分の余裕が消える、丸め前の値の変化の大きさ（カウント）。
     *  これ以上の速さで動いている間は、余裕は 0 になる（上限は実機側の
     *  水準そのもの）。センサーのノイズで丸め前の値が動く大きさ（数カウント）
     *  より大きく、通常の傾けの変化（1サンプルで数カウント）も範囲に含む */
    const val KIRBY_PHONE_SLEW_FADE = 16f

    /**
     * 表示枠への3軸付け替え（Android 標準の remapCoordinateSystem と等価な回転のみの表）。
     * 入力は端末座標の加速度 (x, y, z)、出力は表示枠（画面右・画面上・画面の外向き）の3成分。
     * z は表示回転では変わらない。回転180・270 でも反射にならないため、3成分の幾何学
     * （外積で作る手前方向）が全ての回転で同じ意味になる。スマホ用経路専用で、
     * 従来経路の Imagine 表（remapGbaEmu）とは別に置く（あちらは触らない）。
     */
    fun remapStandard3(x: Float, y: Float, z: Float, rotation: Int): Triple<Float, Float, Float> = when (rotation) {
        1 -> Triple(-y, x, z)
        2 -> Triple(-x, -y, z)
        3 -> Triple(y, -x, z)
        else -> Triple(x, y, z)
    }

    /**
     * スマホ用カービィ供給（一から作り直し。作業指示: ~/workspace/.mgba-kirby-rebuild/workorder.md）。
     *
     * 従来の経路（軸ごとに中心を引いて 112 カウント/g で換算）は、縦持ちのスマホでは
     * 前後の信号が Y と Z の間の余弦としてしか現れず、後ろ方向の振れ幅が最大でも
     * 約23カウント（範囲 ±224 に対して）しか取れない（thor-mechanism.md の確定:
     * スマホの欠陥は「枠」ではなく「範囲」）。この経路は重力ベクトルの3成分全体を使い、
     * 開始時の姿勢（中立ベクトル）からの傾きそのものを前後・左右として取る:
     * - 中立ベクトル n̂ と画面右方向から直交枠（右 r'・手前 f'）を作る
     * - 左右 = 現在の重力方向 ĝ と r' の内積（中立からの横傾きの sin）
     * - 前後 = ĝ と f' の内積（中立からの前後傾きの sin。縦持ちでは Z 成分が担う）
     * どちらの信号も、中立から 30° の傾きで 112 カウント、90° で全範囲 ±224 に届く
     * （実機カートリッジの2倍の強さ。ユーザー決定）。
     * デッドゾーンは置かない（実機に対応物が無く、小さい信号の下端を削るため）。
     * 中立の定義はユーザーの指定どおり: 開始時の姿勢（遊び始めの合図の直前までの
     * 平均）をその回の中心として固定し、保存しない。固定の合図と保留の意味は
     * [CentreAverage] と同じ。固定前は中立が無いため (0, 0) を供給する。
     * 供給の大きさは通常 [KIRBY_PHONE_NORMAL_LIMIT]（112）までに丸める。この経路は
     * 方向だけを使うため、そのままでは通常の傾けでも実機の傾け上限を超え続け、
     * 画面法線方向の衝撃まで前後の急変に変えていた（勝手にジャンプする症状。
     * ~/workspace/.mgba-kirby-jump/report.md）。実機で上限を超えるのは本体を
     * はじいたときだけなので、加速度の大きさが静止時の重力から大きく外れた
     * 間（はじき判定、[KIRBY_PHONE_FLICK_DEV_RATIO]）だけ上限を [KIRBY_LIMIT]
     * （224）まで開く。タップ衝撃では |a| の外れがしきい値に届かないため、
     * 判定はタップでは発火しない。
     * 大きさの上限だけでは症状は止まらなかった（v1.0.39 の実機記録:
     * 大きさは全て112以下に収まっても、供給値の振れは全面のまま残った。
     * ~/workspace/.mgba-kirby-jump/report-reinvestigate.md §4・§5 候補E）。
     * 残った差は「変化の速さ」で、ゲインが実機の2倍のため、同じ動きに対する
     * 1サンプルの変化も実機の2倍になる。そこで、はじき判定が開いていない間は、
     * 供給の1サンプルの変化の大きさを「1倍の効きが同じ動きで出す変化」
     * （丸め前の値の変化の半分）までに抑える。速い動きの後に残った遅れは、
     * 端末が止まっている間にだけ [KIRBY_PHONE_SLEW_FLOOR] の追いつき分で
     * 取り戻す。定常の効き（30° で 112）と大きさの上限は変えない。
     * 抑えた回数と、その間の供給の変化の最大は、診断用に数えて
     * [drainSlewDiag] で読み出せる（sensordiag phone の行に並ぶ）。
     * AYN Thor では使わない（呼び出し側が端末で分ける。Thor は従来経路のまま）。
     */
    class KirbyPhoneTilt {
        /** 中立ベクトルの成分（表示枠の3成分の平均。m/s²） */
        var neutralX = 0f
            private set
        var neutralY = 0f
            private set
        var neutralZ = 0f
            private set
        /** 中立が確定したかどうか */
        var fixed = false
            private set
        /** リングに保持しているサンプル数（最大 CENTRE_WINDOW_SAMPLES） */
        var sampleCount = 0
            private set
        private val ringX = FloatArray(CENTRE_WINDOW_SAMPLES)
        private val ringY = FloatArray(CENTRE_WINDOW_SAMPLES)
        private val ringZ = FloatArray(CENTRE_WINDOW_SAMPLES)
        private var head = 0
        private var sumX = 0f
        private var sumY = 0f
        private var sumZ = 0f
        private var freezePending = false
        private var lastCounts: Pair<Int, Int> = 0 to 0
        /** はじき判定の保持の残りサンプル数。0 より大きい間は上限が開いている */
        private var flickHold = 0
        /** 変化の速さの上限用の、前回サンプルの丸め前の値（浮動小数） */
        private var prevRawX = 0f
        private var prevRawY = 0f
        /** 変化の速さの上限用の、前回サンプルの供給値（浮動小数。切り捨て前） */
        private var prevOutX = 0f
        private var prevOutY = 0f
        /** 中立の固定後に最初の供給をしたかどうか。固定の瞬間は、固定前に
         *  供給していた (0, 0) から目標へそのまま移る（実機には固定前の状態が
         *  無く、ここで抑えると遊び始めの傾きが遅れて届くため） */
        private var slewPrimed = false
        /** 診断用: 前回の読み出し以降に、変化の速さの上限が実際に効いた回数 */
        var slewDiagLimited = 0
            private set
        /** 診断用: 前回の読み出し以降の、供給の1サンプルの変化の最大（浮動小数） */
        var slewDiagMaxStep = 0f
            private set

        fun reset() {
            neutralX = 0f
            neutralY = 0f
            neutralZ = 0f
            fixed = false
            sampleCount = 0
            head = 0
            sumX = 0f
            sumY = 0f
            sumZ = 0f
            freezePending = false
            lastCounts = 0 to 0
            flickHold = 0
            prevRawX = 0f
            prevRawY = 0f
            prevOutX = 0f
            prevOutY = 0f
            slewPrimed = false
            slewDiagLimited = 0
            slewDiagMaxStep = 0f
        }

        /** 診断用: 変化の速さの上限が効いた回数と、その間の供給の変化の最大を
         *  読み出して数え直す。sensordiag phone の行を出すたびに呼び出し側が使う */
        fun drainSlewDiag(): Pair<Int, Int> {
            val r = slewDiagLimited to slewDiagMaxStep.toInt()
            slewDiagLimited = 0
            slewDiagMaxStep = 0f
            return r
        }

        /** サンプルを1つリングへ入れる。保留中の固定が窓の満ちで完了した瞬間だけ true を返す */
        fun offerRing(x: Float, y: Float, z: Float): Boolean {
            if (sampleCount == CENTRE_WINDOW_SAMPLES) {
                sumX -= ringX[head]
                sumY -= ringY[head]
                sumZ -= ringZ[head]
            } else {
                sampleCount++
            }
            ringX[head] = x
            ringY[head] = y
            ringZ[head] = z
            sumX += x
            sumY += y
            sumZ += z
            head = (head + 1) % CENTRE_WINDOW_SAMPLES
            if (freezePending && !fixed && sampleCount >= CENTRE_WINDOW_SAMPLES) {
                doFreeze()
                return true
            }
            return false
        }

        /** 中立を、リングにある直近サンプルの平均ベクトルに固定する。今回の呼び出しで
         *  固定できた場合だけ true を返す。サンプルが無い場合は保留にする */
        fun freeze(): Boolean {
            if (fixed) return false
            if (sampleCount == 0) {
                freezePending = true
                return false
            }
            doFreeze()
            return true
        }

        private fun doFreeze() {
            neutralX = sumX / sampleCount
            neutralY = sumY / sampleCount
            neutralZ = sumZ / sampleCount
            fixed = true
            freezePending = false
            // 固定し直したら、変化の速さの上限の起点も作り直す
            slewPrimed = false
        }

        /**
         * 現在の加速度（表示枠の3成分、m/s²）から、中立からの傾きの
         * カウント (cx, cy) を作る。中立が未固定なら (0, 0)。
         * 入力の枠は remapStandard3 で作る表示枠（画面右・画面上・画面の外向き）で、
         * 縦固定・横固定どちらのセッションでも、画面を基準にした傾きとして計算する。
         */
        fun counts(x: Float, y: Float, z: Float): Pair<Int, Int> {
            if (!fixed) return 0 to 0
            val gLen = kotlin.math.sqrt(x * x + y * y + z * z)
            val nLen = kotlin.math.sqrt(neutralX * neutralX + neutralY * neutralY + neutralZ * neutralZ)
            if (gLen < 1e-6f || nLen < 1e-6f) return lastCounts // 自由落下等で方向が定まらない間は前回値
            val gx = x / gLen
            val gy = y / gLen
            val gz = z / gLen
            val nx = neutralX / nLen
            val ny = neutralY / nLen
            val nz = neutralZ / nLen
            // 画面右方向 (1, 0, 0) を中立ベクトルに直交化して r' を作る。
            // 中立がちょうど ±X 方向で退化する場合は、画面外方向 (0, 0, 1) から作る
            var rx = 1f - nx * nx
            var ry = -nx * ny
            var rz = -nx * nz
            var rLen = kotlin.math.sqrt(rx * rx + ry * ry + rz * rz)
            if (rLen < 1e-6f) {
                rx = -nz * nx
                ry = -nz * ny
                rz = 1f - nz * nz
                rLen = kotlin.math.sqrt(rx * rx + ry * ry + rz * rz)
                if (rLen < 1e-6f) return lastCounts
            }
            rx /= rLen
            ry /= rLen
            rz /= rLen
            // 手前方向 f' = r' × n̂（縦持ちの中立では画面外向き +Z になる）
            val fx = ry * nz - rz * ny
            val fy = rz * nx - rx * nz
            val fz = rx * ny - ry * nx
            val gain = KIRBY_LIMIT / KIRBY_PHONE_FULL_SCALE_SIN
            val sinLR = gx * rx + gy * ry + gz * rz
            val sinFB = gx * fx + gy * fy + gz * fz
            val rawX = KIRBY_PHONE_SIGN_X * gain * sinLR
            val rawY = KIRBY_PHONE_SIGN_Y * gain * sinFB
            // はじき判定: |a|（= gLen）が中立の長さ（= nLen、静止時の重力）から
            // 大きく外れたら開き、少しの間開いたままにする。純粋な傾けでは
            // |a| は変わらないため開かず、タップ衝撃（画面法線方向）でも
            // 外れがしきい値に届かない（定数の注記に計算値）
            if (kotlin.math.abs(gLen - nLen) >= KIRBY_PHONE_FLICK_DEV_RATIO * nLen) {
                flickHold = KIRBY_PHONE_FLICK_HOLD_SAMPLES
            } else if (flickHold > 0) {
                flickHold--
            }
            // 大きさの丸め: 通常は実機の傾け上限（112）まで。はじきの間だけ
            // 全範囲（224）まで開く。丸めは方向を保ったまま比例で縮める。
            // ここまでが供給の目標 (tx, ty)
            var tx = rawX
            var ty = rawY
            val cap = if (flickHold > 0) KIRBY_LIMIT else KIRBY_PHONE_NORMAL_LIMIT
            val mag = kotlin.math.sqrt(tx * tx + ty * ty)
            if (mag > cap) {
                val scale = cap / mag
                tx *= scale
                ty *= scale
            }
            // 変化の速さの上限: はじき判定が開いている間は抑えない（はじく操作
            // そのものを鈍らせない）。それ以外は、供給の1サンプルの変化を、
            // 丸め前の値がそのサンプルで動いた大きさの半分（= 1倍の効きが同じ
            // 動きで出す変化）に追いつき分を足した値までに抑える。目標だけが
            // 動く場合（はじき判定が閉じて上限が 224 から 112 へ戻る瞬間など）は、
            // 丸め前の値が動かないため上限は追いつき分だけになり、供給は
            // 小さい段差で目標へ戻る
            var outX = tx
            var outY = ty
            if (flickHold > 0 || !slewPrimed) {
                slewPrimed = true
            } else {
                val stepX = tx - prevOutX
                val stepY = ty - prevOutY
                val stepMag = kotlin.math.sqrt(stepX * stepX + stepY * stepY)
                val dRawX = rawX - prevRawX
                val dRawY = rawY - prevRawY
                val dRaw = kotlin.math.sqrt(dRawX * dRawX + dRawY * dRawY)
                // 追いつき分は、丸め前の値の変化が小さいときだけ効かせる
                val fade = (1f - dRaw / KIRBY_PHONE_SLEW_FADE).coerceIn(0f, 1f)
                val limit = dRaw / 2f + KIRBY_PHONE_SLEW_FLOOR * fade
                if (stepMag > limit) {
                    val scale = limit / stepMag
                    outX = prevOutX + stepX * scale
                    outY = prevOutY + stepY * scale
                    slewDiagLimited++
                }
            }
            // 診断用: このサンプルで実際に供給した変化の大きさを数える
            val actX = outX - prevOutX
            val actY = outY - prevOutY
            val actMag = kotlin.math.sqrt(actX * actX + actY * actY)
            if (actMag > slewDiagMaxStep) slewDiagMaxStep = actMag
            prevRawX = rawX
            prevRawY = rawY
            prevOutX = outX
            prevOutY = outY
            val cx = outX.toInt().coerceIn(-KIRBY_LIMIT, KIRBY_LIMIT)
            val cy = outY.toInt().coerceIn(-KIRBY_LIMIT, KIRBY_LIMIT)
            lastCounts = cx to cy
            return lastCounts
        }
    }

    /**
     * カービィ用の付け替え: 端末座標の傾き (x, y) を、その時点の表示回転に合わせて付け替える。
     * Imagine フレームワークの ApplicationContext::remapSensorValuesForDeviceRotation の
     * 表そのまま（回転は android.view.Surface と同じ数）:
     *   回転0: ( x,  y) / 回転90: (-y,  x) / 回転180: ( x, -y) / 回転270: ( y,  x)
     * 回転180・270 は Android 標準の remapCoordinateSystem と符号が違うが、
     * 参考実装の表をそのまま使う。
     */
    fun remapGbaEmu(x: Float, y: Float, rotation: Int): Pair<Float, Float> = when (rotation) {
        1 -> -y to x
        2 -> x to -y
        3 -> y to x
        else -> x to y
    }

    // ---------- GBA 傾き（コロコロパズル・ヨッシー等）: GBE+ のモデル ----------

    /**
     * GBE+ AGB_GamePad::process_gyroscope の傾き側（src/gba/gamepad.cpp）の移植。
     * sensor_x / sensor_y は u16 で、初期値は X = 0x392 / Y = 0x3A0（同ファイルの初期化）。
     * scaler と deadzone は MBC7 と同じ config 既定値（10.0 / 1.0）。
     * 値の消費はコア側のパッチ（gpio.c）が、ゲームのラッチ要求の時点で現在値を写す形で行う
     * （GBE+ のレジスタ像の形とは作業指示の D8 のとおり）。
     */
    class GbaTilt {
        var sensorX = 0x392
            private set
        var sensorY = 0x3A0
            private set

        /** ゲーム読み込みのたびに、GBE+ のゲームパッド初期化と同じ初期値へ戻す */
        fun reset() {
            sensorX = 0x392
            sensorY = 0x3A0
        }

        fun processGyroscope(x: Float, y: Float) {
            val xAbs = if (x < 0) -x else x
            val yAbs = if (y < 0) -y else y
            val scaler = 10.0f
            val deadzone = 1.0f

            // When not tilting, put the sensors in neutral
            if (xAbs < deadzone && sensorX > 0x392) { sensorX = 0x392 }
            else if (xAbs < deadzone && sensorX < 0x392) { sensorX = 0x392 }
            else if (xAbs >= deadzone) {
                if (x > 0) { sensorX = (0x392 + xAbs * scaler).toInt() }
                else { sensorX = (0x392 - xAbs * scaler).toInt() }

                // Limit X min-max
                if (sensorX < 0x2AF) { sensorX = 0x2AF }
                if (sensorX > 0x477) { sensorX = 0x477 }
            }

            // When not tilting, put the sensors in neutral
            if (yAbs < deadzone && sensorY > 0x3A0) { sensorY = 0x3A0 }
            else if (yAbs < deadzone && sensorY < 0x3A0) { sensorY = 0x3A0 }
            else if (yAbs >= deadzone) {
                if (y > 0) { sensorY = (0x3A0 + yAbs * scaler).toInt() }
                else { sensorY = (0x3A0 - yAbs * scaler).toInt() }

                // Limit Y min-max
                if (sensorY < 0x2C3) { sensorY = 0x2C3 }
                if (sensorY > 0x480) { sensorY = 0x480 }
            }
        }
    }

    /** 端末の自然な向きが横かどうか（今の表示回転と画面の縦横から逆算する。
     *  センサー診断の記録で使う表示向きの補助で、センサー値の変換ではない） */
    fun isNaturalLandscape(rotation: Int, landscapeNow: Boolean): Boolean = when (rotation) {
        0, 2 -> landscapeNow
        else -> !landscapeNow
    }
}

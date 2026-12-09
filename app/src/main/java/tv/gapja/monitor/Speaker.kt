package tv.gapja.monitor

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.util.Log
import java.io.File
import java.util.Locale
import tv.gapja.monitor.core.Predictor
import tv.gapja.monitor.core.StatTiers

/**
 * 음성 안내.
 *
 * PC판의 4단 폴백을 폰에 맞게 2단으로 줄였다.
 *   ① `voices/{보스}.mp3` 가 있으면 그 파일을 재생한다
 *      (PC에서 쓰던 MP3를 그대로 복사해 두면 같은 목소리가 난다)
 *   ② 없으면 안드로이드 내장 TTS로 읽는다
 *
 * 폰에는 애저·엣지 TTS를 쓸 이유가 없다. 내장 TTS가 네트워크 없이 즉시 나오고
 * 403 같은 문제도 없다. PC판에서 403으로 고생했던 부분이 폰에서는 사라진다.
 *
 * 한 번에 하나만 재생한다 (겹쳐 나오면 알아들을 수 없다).
 * 재생 중에 새 안내가 오면 끊지 않고 순서대로 이어서 재생한다. (PC판 음성 큐와 같다)
 * 위험 경보는 타이밍이 중요해서 줄 맨 앞에 끼워 넣는다.
 *
 * 🔊 v4.3 — 소리가 안 나는 일을 줄이기 위한 보강
 *    · 등록된 MP3 가 있으면 항상 MP3 를 먼저 재생하고, MP3 가 없거나 재생이 실패하면 내장 TTS 로 읽는다.
 *    · 재생이 멈춰 버린 플레이어는 시간이 지나면 스스로 풀고 다음 소리로 넘어간다 (예전에는 한 번 멈추면 이후 소리가 모두 사라졌다).
 *    · TTS 가 아직 준비되기 전에 온 안내는 잠깐 모았다가 준비되면 읽고, 준비에 실패했으면 다시 시도한다.
 *    · 무엇을 재생했는지 / 왜 못 읽었는지 로그에 남긴다.
 *
 * 🔊 소리 크기 (v2.7): MP3·내장 TTS 모두 '미디어' 소리로 낸다.
 *    예전에는 음성비서용 소리(USAGE_ASSISTANT)로 내서, 기기에 따라 폰 볼륨을 줄여도 크게 나왔다.
 *    이제 폰 옆 볼륨 버튼(미디어 볼륨)을 따라 커지고 작아지며, 0 이면 소리가 나지 않는다.
 */
class Speaker(private val ctx: Context) {

    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    private var player: MediaPlayer? = null

    /** 재생을 기다리는 MP3 (앞쪽이 먼저) — fallback 은 MP3 재생이 실패했을 때 대신 읽을 말 */
    private class Item(val file: File, val fallback: String?, val keep: Boolean = false)
    private val queue = ArrayDeque<Item>()
    private val lock = Any()
    private val handler = Handler(Looper.getMainLooper())

    /** TTS 준비 전에 온 안내 (말, 받은 시각) — 준비되면 읽는다 */
    private val pending = ArrayDeque<Pair<String, Long>>()
    @Volatile private var initFailed = false
    private var lastRetryMs = 0L
    private var lastNotReadyLogMs = 0L

    private val voiceDir: File by lazy {
        File(ctx.filesDir, "voices").apply { mkdirs() }
    }

    /** 기본 엔진으로 준비에 실패했을 때 구글 엔진으로 한 번 더 시도했는지 (v3.9) */
    private var triedGoogle = false

    init {
        createTts(null)
    }

    /**
     * 내장 TTS 를 만든다. engine 이 null 이면 기기 기본 엔진, 아니면 그 엔진.
     * v3.9: 기본 엔진으로 실패하면 구글 엔진(com.google.android.tts)으로 한 번 더 시도하고,
     *       실패 원인(상태 코드)과 찾은 엔진 목록을 로그에 남긴다.
     */
    private fun createTts(engine: String?) {
        try {
            val onInit = TextToSpeech.OnInitListener { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ready = true
                    // 내장 TTS 도 미디어 볼륨을 따르게 한다
                    try { tts?.setAudioAttributes(MEDIA_ATTRS) } catch (_: Exception) {}
                    val r = try { tts?.setLanguage(Locale.KOREA) } catch (_: Exception) { null }
                    if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                        Bus.log("⚠️ 내장 TTS 는 켜졌지만 한국어 음성 데이터가 없습니다. " +
                                "음성 엔진 설정에서 한국어 음성을 받아 주세요. (지금은 다른 언어 음성으로 읽을 수 있습니다)")
                    }
                    tts?.setSpeechRate(Prefs.speechRate(ctx))
                    Log.i(TAG, "TTS 준비됨 (엔진=${tts?.defaultEngine})")
                    Bus.log("🔈 내장 TTS 준비됨 (엔진: ${tts?.defaultEngine ?: "?"})")
                    initFailed = false
                    flushPending()
                } else {
                    ready = false
                    Log.w(TAG, "TTS 준비 실패 (status=$status, engine=${engine ?: "기본"})")
                    if (engine == null && !triedGoogle) {
                        // 기본 엔진이 안 되면 구글 엔진을 직접 지정해서 다시 시도
                        triedGoogle = true
                        try { tts?.shutdown() } catch (_: Exception) {}
                        tts = null
                        createTts(GOOGLE_TTS)
                    } else {
                        initFailed = true
                        Bus.log("⚠️ 내장 TTS를 쓸 수 없습니다. (오류 코드 $status · 엔진: ${engine ?: "기본"}) " +
                                "설정 → 언어에서 한국어 음성을 받아 주세요.")
                    }
                }
            }
            tts = if (engine == null) TextToSpeech(ctx, onInit) else TextToSpeech(ctx, onInit, engine)
        } catch (e: Exception) {
            Log.w(TAG, "TTS 생성 실패", e)
            initFailed = true
            Bus.log("⚠️ 내장 TTS를 만들지 못했습니다: ${e.javaClass.simpleName}")
        }
    }

    fun voiceDirPath(): String = voiceDir.absolutePath

    /** 등록된 MP3 개수 */
    fun voiceCount(): Int = voiceDir.listFiles { f -> f.name.endsWith(".mp3") }?.size ?: 0

    /**
     * 보스 이름을 알려준다 (MP3 우선).
     *
     * PC판 custom_texts 처럼 보스마다 읽을 말이 따로 있다. (고기슬라임 → "고기")
     * voices/{읽을 말}.mp3 → voices/{보스이름}.mp3 → 내장 TTS 순서로 시도한다.
     */
    fun sayBoss(name: String) {
        if (!Prefs.voiceEnabled(ctx)) return
        if (!Prefs.speakBossName(ctx)) return
        val text = PcDefaults.VOICE_TEXT[name] ?: name
        // ① [보스별 음성 바꾸기] 로 지정한 파일 ② 내가 적은 멘트(내장 TTS) ③ 보스이름.mp3 ④ 줄임말.mp3(기본 음성) ⑤ 내장 TTS
        val mine = userVoice(ctx, name)
        if (mine.exists() && mine.length() > MIN_AUDIO_BYTES) {
            Bus.log("🔊 [$name] 내가 지정한 MP3 재생 (${mine.name})")
            playFile(mine, fallback = Prefs.bossPhrase(ctx, name).ifBlank { text })
            return
        }
        val phrase = Prefs.bossPhrase(ctx, name)
        if (phrase.isNotBlank()) {
            Bus.log("💬 [$name] 내 멘트 읽기 \"$phrase\"")
            say(phrase); return
        }
        val cands = listOf(File(voiceDir, "$name.mp3"), File(voiceDir, "$text.mp3"))
        for (mp3 in cands) {
            if (mp3.exists() && mp3.length() > MIN_AUDIO_BYTES) {
                Bus.log("🔊 [$name] 등록된 MP3 재생 (${mp3.name})")
                playFile(mp3, fallback = text)   // v4.3: MP3 재생이 실패하면 내장 TTS 로 대신 읽는다
                return
            }
        }
        Bus.log("🔈 [$name] 등록된 MP3 없음 → 내장 TTS 로 \"$text\" 읽기")
        say(text)
    }

    /**
     * 침공 80R 예상보스 안내 (v4.7) — 저장된 보스 mp3 를 이어 붙여 알려준다. 퍼센트는 말하지 않는다.
     *
     *   [80라운드 예상보스는] + 남은 보스들(확률 높은 순) + [입니다] + 가장 유력한 보스 + [가장 높습니다]
     *
     * 이어 붙일 mp3 가 전부 있으면 mp3 로만 읽는다. (뮤뮤처럼 내장 TTS 가 안 되는 기기용)
     * 하나라도 없으면: 내장 TTS 가 준비돼 있으면 같은 말을 TTS 로 읽고,
     * 아니면 있는 조각만이라도 이어서 재생한다. (없는 조각은 로그에 남긴다)
     *
     * v4.8 — 안내 방식(Prefs.voice80Mode)
     *   · "tts": 내장 TTS 로 문장을 읽는다 (핸드폰). TTS 를 못 쓰는 상태(준비 실패)면 mp3 로 대신한다.
     *   · "mp3": 위 설명대로 mp3 먼저 (뮤뮤).
     * 앞·뒤 문구와 보스 목록 음성은 [보스별 음성 · 멘트 바꾸기] 에서 내 mp3 로 바꿀 수 있다.
     */
    fun sayRemaining(r: Predictor.ChanceResult) {
        if (!Prefs.voiceEnabled(ctx)) return
        val names = r.list.map { it.name }
        if (names.isEmpty()) return

        // 가장 유력한 보스 (공동 1위면 모두). 기록이 없거나 전부 같으면 말하지 않는다
        val tops: List<String> =
            if (!r.hasData) emptyList()
            else {
                val top = r.list.first()
                val t = r.list.filter { top.pct - it.pct < 0.05 }.map { it.name }
                if (t.size == names.size) emptyList() else t
            }

        // TTS 로 읽을 때의 문장 (퍼센트 없음)
        val sentence = buildString {
            append("80라운드 예상보스는 ${names.joinToString(", ")}입니다")
            if (tops.isNotEmpty()) append(". ${tops.joinToString(", ")}${Predictor.iga(tops.last())} 가장 높습니다")
        }

        // 내장 TTS 방식: TTS 가 살아 있으면(준비됨 또는 준비 중) 문장을 읽는다
        if (Prefs.voice80Mode(ctx) == Prefs.VOICE80_TTS) {
            if (!initFailed) {
                Bus.log("🔈 [80R 예상보스] 내장 TTS 로 읽기 — $sentence")
                ttsSpeak(sentence, "gapja")
                return
            }
            Bus.log("⚠️ [80R 예상보스] 내장 TTS 를 쓸 수 없어 mp3 로 대신합니다")
        }

        // 이어 붙일 조각: (파일, 못 틀었을 때 대신 읽을 말, 없을 때 로그에 쓸 이름)
        data class Piece(val file: File?, val text: String, val label: String)
        fun fixed(key: String, text: String) = Piece(slotFile(key), text, "$text.mp3")
        fun boss(n: String) = Piece(listVoiceFile(n), PcDefaults.VOICE_TEXT[n] ?: n, "$n 음성")

        val pieces = ArrayList<Piece>()
        pieces += fixed(SLOT_INTRO, PHRASE_REMAIN_INTRO)
        names.forEach { pieces += boss(it) }
        pieces += fixed(SLOT_END, PHRASE_REMAIN_END)
        if (tops.isNotEmpty()) {
            tops.forEach { pieces += boss(it) }
            pieces += fixed(SLOT_TOP, PHRASE_REMAIN_TOP)
        }

        val ok = pieces.filter { it.file != null && it.file.exists() && it.file.length() > MIN_AUDIO_BYTES }
        val missing = pieces.filter { p -> ok.none { it === p } }

        if (missing.isEmpty()) {
            Bus.log("🔊 [80R 예상보스] mp3 이어 붙여 재생 (조각 ${ok.size}개) — $sentence")
            playChain(ok.map { Item(it.file!!, it.text, keep = true) })
            return
        }
        val missText = missing.joinToString(", ") { it.label }.take(200)
        if (ready && !initFailed) {
            Bus.log("🔈 [80R 예상보스] 없는 mp3 조각이 있어 내장 TTS 로 읽습니다 — 없는 조각: $missText")
            say(sentence)
            return
        }
        if (ok.isNotEmpty()) {
            Bus.log("⚠️ [80R 예상보스] 내장 TTS 를 쓸 수 없어 있는 mp3 조각만 이어서 재생합니다 — 없는 조각: $missText")
            playChain(ok.map { Item(it.file!!, it.text, keep = true) })
            return
        }
        Bus.log("⚠️ [80R 예상보스] 재생할 mp3 조각이 하나도 없습니다 — 없는 조각: $missText")
        say(sentence)
    }

    /**
     * 태초 80R 보스 안내 (v4.8) — 나하투·반파이어·블랑카.
     *   · "mp3" 방식: 내가 바꿔 둔 mp3 → (내가 멘트를 적었으면 그 멘트를 TTS 로) → 기본 mp3 → TTS
     *   · "tts" 방식: 멘트를 TTS 로 읽는다. TTS 를 못 쓰는 상태면 mp3 로 대신한다.
     */
    fun sayNormal80(boss: String) {
        if (!Prefs.voiceEnabled(ctx)) return
        val phrase = Prefs.phrase80(ctx, boss)
        val custom = Prefs.bossPhrase80(ctx, boss).isNotBlank()
        val file = slotFile("$SLOT_R80$boss")
        val mine = slotUser(ctx, "$SLOT_R80$boss").let { it.exists() && it.length() > MIN_AUDIO_BYTES }

        if (Prefs.voice80Mode(ctx) == Prefs.VOICE80_TTS) {
            if (!initFailed) {
                Bus.log("🔈 [태초 80R] 내장 TTS 로 읽기 — \"$phrase\"")
                ttsSpeak(phrase, "gapja")
                return
            }
            Bus.log("⚠️ [태초 80R] 내장 TTS 를 쓸 수 없어 mp3 로 대신합니다")
            if (file != null) { playFile(file, fallback = phrase); return }
            ttsSpeak(phrase, "gapja"); return
        }
        // mp3 방식 — 내가 바꿔 둔 mp3 가 있으면 그것, 멘트를 따로 적었으면 그 멘트(TTS), 아니면 기본 mp3
        if (mine && file != null) {
            Bus.log("🔊 [태초 80R] 내가 지정한 mp3 재생 (${file.name})")
            playFile(file, fallback = phrase); return
        }
        if (custom) {
            Bus.log("💬 [태초 80R] 내 멘트 읽기 \"$phrase\"")
            ttsSpeak(phrase, "gapja"); return
        }
        if (file != null) {
            Bus.log("🔊 [태초 80R] 등록된 mp3 재생 (${file.name})")
            playFile(file, fallback = phrase); return
        }
        Bus.log("🔈 [태초 80R] 등록된 mp3 없음 → 내장 TTS 로 \"$phrase\" 읽기")
        ttsSpeak(phrase, "gapja")
    }

    /**
     * 내 mp3 로 바꿀 수 있는 80R 안내 음성 칸.
     *   intro / end / top        예상보스 앞 문구 · 뒤 문구("입니다") · 가장 유력("가장 높습니다")
     *   r80_{보스}               태초 80R 보스 안내
     *   list_{보스}              예상보스 목록에서 그 보스 이름을 읽는 소리
     * 칸마다 [내가 지정한 파일] → [앱에 들어 있는 기본 파일] 순서로 찾는다.
     */
    fun slotFile(key: String): File? {
        val mine = slotUser(ctx, key)
        if (mine.exists() && mine.length() > MIN_AUDIO_BYTES) return mine
        val d = slotDefaultName(key)?.let { File(voiceDir, "${sanitize(it)}.mp3") }
        if (d != null && d.exists() && d.length() > MIN_AUDIO_BYTES) return d
        return null
    }

    /** 예상보스 목록에서 보스 이름을 읽는 mp3 — 내 지정 → 목록용 기본(목록_보스) → 그 보스의 인식 음성 */
    fun listVoiceFile(boss: String): File? = slotFile("$SLOT_LIST$boss") ?: bossVoiceFile(boss)

    /** 침공 예상보스 안내를 지금 바로 들어 본다 (예시 4마리, 첫째가 가장 유력) */
    fun previewRemaining(names: List<String>) {
        stopPlayer()
        try { tts?.stop() } catch (_: Exception) {}
        val list = names.mapIndexed { i, n -> Predictor.BossChance(n, (names.size - i) * 10.0) }
        sayRemaining(Predictor.ChanceResult(list, Predictor.BASIS_SLOT, true))
    }

    /** 여러 mp3 를 빠짐없이 차례대로 재생한다 (줄이 길어도 조각을 버리지 않는다) */
    private fun playChain(items: List<Item>) {
        if (items.isEmpty()) return
        if (Prefs.bossVolume(ctx) == 0) {
            Bus.log("⚠️ 보스볼륨이 0% 라서 소리가 나지 않습니다. (위치조절 패널의 보스볼륨을 올려 주세요)")
            return
        }
        synchronized(lock) {
            for (item in items) queue.addLast(item)
            // 재생 중이 아니면 맨 앞 조각부터 시작한다 (시작이 실패해도 playNext 가 다음 조각으로 넘어간다)
            if (player == null) playNext()
        }
    }

    /** 문장을 읽어준다 */
    fun say(text: String) {
        if (!Prefs.voiceEnabled(ctx)) return
        if (text.isBlank()) return
        // 같은 문장의 MP3가 있으면 그것을 먼저 쓴다 (PC판과 같은 목소리 유지)
        val named = File(voiceDir, "${sanitize(text)}.mp3")
        if (named.exists() && named.length() > MIN_AUDIO_BYTES) { playFile(named, fallback = text); return }
        ttsSpeak(text, "gapja")
    }

    /**
     * 내장 TTS 로 읽는다 (v4.3).
     * 준비 전이면 잠깐 모아 두고(준비되면 읽는다), 준비에 실패한 상태면 다시 만들어 본다.
     * 읽지 못한 이유는 로그에 남긴다.
     */
    private fun ttsSpeak(text: String, id: String) {
        if (Prefs.bossVolume(ctx) == 0) {
            Bus.log("⚠️ 보스볼륨이 0% 라서 소리가 나지 않습니다. (위치조절 패널의 보스볼륨을 올려 주세요)")
            return
        }
        if (!ready) {
            synchronized(pending) {
                pending.addLast(text to SystemClock.elapsedRealtime())
                while (pending.size > 3) pending.removeFirst()
            }
            val now = SystemClock.elapsedRealtime()
            if (now - lastNotReadyLogMs > 20_000L) {
                lastNotReadyLogMs = now
                Bus.log("⚠️ 내장 TTS 가 아직 준비되지 않아 \"$text\" 를 읽지 못했습니다." +
                        if (initFailed) " (준비 실패 상태 → 다시 시도합니다)" else " (준비되면 읽습니다)")
            }
            retryTtsIfFailed()
            return
        }
        try {
            tts?.setSpeechRate(Prefs.speechRate(ctx))
            val r = tts?.speak(text, TextToSpeech.QUEUE_ADD, mediaParams(), id)
            if (r == TextToSpeech.ERROR) Bus.log("⚠️ 내장 TTS 가 \"$text\" 읽기를 거부했습니다. (오류)")
        } catch (e: Exception) {
            Log.w(TAG, "읽기 실패", e)
            Bus.log("⚠️ 내장 TTS 읽기 실패: ${e.javaClass.simpleName}")
        }
    }

    /** TTS 준비에 실패한 상태면 15초에 한 번까지 처음부터 다시 만든다 */
    private fun retryTtsIfFailed() {
        if (!initFailed) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRetryMs < 15_000L) return
        lastRetryMs = now
        initFailed = false
        triedGoogle = false
        try { tts?.shutdown() } catch (_: Exception) {}
        tts = null
        createTts(null)
    }

    /** 준비 전에 모아 둔 안내 중 8초 안에 받은 것만 읽는다 (너무 늦은 안내는 버린다) */
    private fun flushPending() {
        val now = SystemClock.elapsedRealtime()
        val items = synchronized(pending) { val l = pending.toList(); pending.clear(); l }
        for ((t, at) in items) if (now - at < 8_000L) ttsSpeak(t, "gapja")
    }

    /**
     * 위험 경보를 울린다 — PC schedule_warning 과 같은 순서.
     *   ① alarms/{보스}.mp3 (PC sounds 폴더의 경보음)
     *   ② 없으면 경보 멘트(예: "미티어대비") — voices/{멘트}.mp3 또는 내장 TTS
     * @return 무엇을 재생했는지 (로그용), 아무것도 없으면 null
     */
    fun playWarning(boss: String): String? {
        if (!Prefs.voiceEnabled(ctx)) return null
        // [보스별 음성 바꾸기] 로 지정한 경보 음성이 있으면 그것을 먼저
        val mine = userAlarm(ctx, boss)
        if (mine.exists() && mine.length() > MIN_AUDIO_BYTES) {
            playFile(mine, front = true)
            return "내 경보 음성"
        }
        val alarm = AssetInstaller.alarmFile(ctx, boss)
        if (alarm.exists() && alarm.length() > MIN_AUDIO_BYTES) {
            playFile(alarm, front = true)
            return "경보음"
        }
        val text = PcDefaults.WARN_TEXT[boss]?.takeIf { it.isNotBlank() } ?: return null
        val mp3 = File(voiceDir, "${sanitize(text)}.mp3")
        if (mp3.exists() && mp3.length() > MIN_AUDIO_BYTES) {
            playFile(mp3, front = true, fallback = text)
        } else {
            ttsSpeak(text, "gapja_warn")
        }
        return "멘트 \"$text\""
    }

    /** 기다리던 안내를 모두 버린다 (판이 끝났을 때 이전 판 안내가 뒤늦게 나오지 않게) */
    fun clearQueue() {
        synchronized(lock) { queue.clear() }
        try { tts?.stop() } catch (_: Exception) {}
    }

    private fun playFile(f: File, front: Boolean = false, fallback: String? = null) {
        synchronized(lock) {
            val item = Item(f, fallback)
            if (player != null) {
                // 재생 중이면 끊지 않고 줄을 세운다 (너무 밀리면 오래된 것부터 버린다)
                if (front) queue.addFirst(item) else queue.addLast(item)
                // v4.7: 이어 붙여 읽는 조각(keep)은 버리지 않는다 — 버릴 수 있는 것 중 가장 뒤의 것부터 버린다
                while (queue.size > 6) {
                    val idx = queue.indexOfLast { !it.keep }
                    if (idx < 0) break
                    queue.removeAt(idx)
                }
                return
            }
            startNow(item)
        }
    }

    private fun startNow(item: Item) {
        val f = item.file
        var mp: MediaPlayer? = null
        try {
            val p = MediaPlayer()
            mp = p
            // 미디어 소리로 재생 → 폰 볼륨(미디어 볼륨)에 따라 크기가 바뀐다
            p.setAudioAttributes(MEDIA_ATTRS)
            p.setDataSource(f.absolutePath)
            p.setOnCompletionListener { playNext(p) }
            p.setOnErrorListener { _, what, extra ->
                Bus.log("⚠️ MP3 재생 오류 (${f.name} · $what/$extra) → 내장 TTS 로 대신합니다")
                fallbackSpeak(item)
                playNext(p)
                true
            }
            // 보스볼륨 (v3.8) — 폰 미디어 볼륨에 곱해진다
            val v = volume()
            p.setVolume(v, v)
            p.prepare()
            player = p
            p.start()
            // v4.3: 끝났다는 신호가 안 오는 플레이어가 줄을 막지 않게, 길이 + 2.5초 뒤에 풀어 준다
            val dur = try { p.duration } catch (_: Exception) { 0 }
            val limit = (if (dur > 0) dur else 4000) + 2500L
            handler.postDelayed({
                synchronized(lock) {
                    if (player === p) {
                        Bus.log("⚠️ MP3 재생이 끝나지 않아 건너뜁니다 (${f.name})")
                        playNext(p)
                    }
                }
            }, limit)
        } catch (e: Exception) {
            Log.w(TAG, "MP3 재생 실패: ${f.name}", e)
            Bus.log("⚠️ MP3 재생 실패 (${f.name} · ${e.javaClass.simpleName}) → 내장 TTS 로 대신합니다")
            try { mp?.release() } catch (_: Exception) {}
            if (player === mp) player = null
            fallbackSpeak(item)
        }
    }

    /** MP3 를 못 틀었을 때 같은 말을 내장 TTS 로 읽는다 */
    private fun fallbackSpeak(item: Item) {
        item.fallback?.takeIf { it.isNotBlank() }?.let { ttsSpeak(it, "gapja_fb") }
    }

    /** 하나가 끝나면 다음 것을 재생한다 (mp: 끝난 플레이어 — 이미 다른 플레이어로 넘어갔으면 그것만 치운다) */
    private fun playNext(mp: MediaPlayer? = null) {
        synchronized(lock) {
            if (mp != null && player !== mp) {
                try { mp.release() } catch (_: Exception) {}
                return
            }
            try { player?.release() } catch (_: Exception) {}
            player = null
            while (queue.isNotEmpty()) {
                startNow(queue.removeFirst())
                if (player != null) break
            }
        }
    }

    private fun stopPlayer() {
        synchronized(lock) {
            queue.clear()
            try { player?.release() } catch (_: Exception) {}
            player = null
        }
    }

    /** 파일 이름에 쓸 수 없는 글자를 걸러낸다 */
    private fun sanitize(s: String): String =
        s.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(80)

    fun release() {
        stopPlayer()
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        tts = null
        ready = false
    }

    /** 미리 듣기 — 줄을 서지 않고 바로 재생 */
    fun preview(f: File?, fallbackText: String?) {
        stopPlayer()
        try { tts?.stop() } catch (_: Exception) {}
        if (f != null && f.exists() && f.length() > MIN_AUDIO_BYTES) playFile(f)
        else if (!fallbackText.isNullOrBlank()) say(fallbackText)
    }

    /** 이 보스가 나왔을 때 실제로 재생될 인식 음성 파일 (없으면 null = 내장 TTS) */
    fun bossVoiceFile(name: String): File? {
        val text = PcDefaults.VOICE_TEXT[name] ?: name
        return listOf(userVoice(ctx, name), File(voiceDir, "$name.mp3"), File(voiceDir, "$text.mp3"))
            .firstOrNull { it.exists() && it.length() > MIN_AUDIO_BYTES }
    }

    // ── 능력치 알림 (v5.3) ─────────────────────────────────────────

    /** 이 구간을 읽을 mp3 — 내가 바꾼 파일 → 앱에 넣어 둔 기본 파일 (없으면 null = 내장 TTS) */
    fun statVoiceFile(st: StatTiers.Stat, tier: Int): File? = statFile(statFileName(st, tier))

    /** 공증 터짐 mp3 */
    fun statCrashFile(): File? = statFile(STAT_CRASH_FILE)

    private fun statFile(name: String): File? =
        listOf(statUser(ctx, name), File(File(ctx.filesDir, "stat_voices"), name))
            .firstOrNull { it.exists() && it.length() > MIN_AUDIO_BYTES }

    /** 구간 소리 — "공증500.mp3" (없으면 TTS "공증 500") */
    fun sayStatTier(st: StatTiers.Stat, tier: Int) {
        val text = "${st.label} $tier"
        val f = statVoiceFile(st, tier)
        if (f != null) playFile(f, fallback = text) else ttsSpeak(text, "stat")
    }

    /** 공증 터짐 소리 — "공증_터짐.mp3" (없으면 TTS) */
    fun sayStatCrash() {
        val text = "공증 터짐"
        val f = statCrashFile()
        if (f != null) playFile(f, front = true, fallback = text) else ttsSpeak(text, "stat_crash")
    }

    /** 내장 TTS 에 '미디어 소리로 읽어라' 고 알려 주는 값 (setAudioAttributes 를 무시하는 엔진 대비) */
    private fun mediaParams(): Bundle = Bundle().apply {
        putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
        // 보스볼륨 (v3.8) — 내장 TTS 음량 (0.0 ~ 1.0)
        putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume())
    }

    /** 보스볼륨 (0.0 ~ 1.0) — 말할 때마다 설정값을 읽어서 바로 반영된다 */
    private fun volume(): Float = Prefs.bossVolume(ctx) / 100f

    companion object {
        private const val TAG = "Speaker"

        /** 구글 음성 엔진 패키지 (Speech Recognition & Synthesis) */
        private const val GOOGLE_TTS = "com.google.android.tts"

        /** 미디어 볼륨을 따르는 소리 설정 (MP3·TTS 공통) */
        private val MEDIA_ATTRS: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        /** [보스별 음성 바꾸기] 로 지정한 보스 인식 음성 (원본은 건드리지 않는다) */
        fun userVoice(ctx: Context, boss: String): File =
            File(File(ctx.filesDir, "voices_user").apply { mkdirs() }, "$boss.mp3")

        /** [보스별 음성 바꾸기] 로 지정한 경보 음성 */
        fun userAlarm(ctx: Context, boss: String): File =
            File(File(ctx.filesDir, "alarms_user").apply { mkdirs() }, "$boss.mp3")

        /** 침공 80R 예상보스를 mp3 로 이어 붙일 때 쓰는 고정 문구 (파일 이름 = 문구 + ".mp3", assets/voices 에 넣는다) */
        const val PHRASE_REMAIN_INTRO = "80라운드 예상보스는"
        const val PHRASE_REMAIN_END = "입니다"
        const val PHRASE_REMAIN_TOP = "가장 높습니다"

        /** 내 mp3 로 바꿀 수 있는 80R 안내 음성 칸 이름 (v4.8) */
        const val SLOT_INTRO = "intro"
        const val SLOT_END = "end"
        const val SLOT_TOP = "top"
        const val SLOT_R80 = "r80_"
        const val SLOT_LIST = "list_"

        /** 칸에 내가 지정한 mp3 (원본은 건드리지 않는다) */
        fun slotUser(ctx: Context, key: String): File =
            File(File(ctx.filesDir, "voices_slot").apply { mkdirs() }, "$key.mp3")

        /** 칸의 기본 mp3 이름 (assets/voices → voices) — 없으면 null */
        fun slotDefaultName(key: String): String? = when {
            key == SLOT_INTRO -> PHRASE_REMAIN_INTRO
            key == SLOT_END -> PHRASE_REMAIN_END
            key == SLOT_TOP -> PHRASE_REMAIN_TOP
            key.startsWith(SLOT_R80) -> Prefs.default80Phrase(key.removePrefix(SLOT_R80))
            key.startsWith(SLOT_LIST) -> "목록_" + key.removePrefix(SLOT_LIST)
            else -> null
        }

        /** 능력치 구간 mp3 이름 (assets/stat_voices 와 같은 규칙) — 공증500.mp3 */
        fun statFileName(st: StatTiers.Stat, tier: Int): String = "${st.label}$tier.mp3"

        /** 공증 터짐 mp3 이름 */
        const val STAT_CRASH_FILE = "공증_터짐.mp3"

        /** [능력치 알림 설정] 에서 내가 바꾼 mp3 (원본은 건드리지 않는다) */
        fun statUser(ctx: Context, name: String): File =
            File(File(ctx.filesDir, "stat_voices_user").apply { mkdirs() }, name)

        /** 이보다 작은 mp3는 깨진 파일로 본다 (PC판에서 0바이트 파일로 생긴 문제 방지) */
        private const val MIN_AUDIO_BYTES = 800L
    }
}

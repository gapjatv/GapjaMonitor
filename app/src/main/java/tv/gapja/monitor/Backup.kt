package tv.gapja.monitor

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File

/**
 * 내가 등록한 인식용 사진을 폰 '사진첩' (Pictures/운빨보스알림) 에도 한 장씩 남긴다.
 *
 *   • 사진첩(갤러리) 앱에서 바로 볼 수 있다 — 모아서 기본 사진으로 넣을 때 그대로 쓰면 된다
 *   • 앱을 지워도 남으므로, 다시 깐 뒤 메인 화면 [백업에서 되살리기] 로 한 번에 가져올 수 있다
 *   • 자른 사진은 '보스이름.png', 자르기 전 전체 화면은 '원본화면' 폴더에 날짜 이름으로 남긴다
 *   • 설정(위치·크기·볼륨·인식위치·멘트 등)은 '설정백업.png' 한 장에 담아 같은 폴더에 남긴다 (v4.6)
 *     — 사진첩에서 보이는 작은 안내 그림 뒤에 설정 글자를 붙여 둔 것이라, 사진처럼 같이 고르면 된다
 *     — 깃허브 열쇠·깃허브 상태는 사진첩에 남지 않도록 설정 백업에서 뺀다
 *
 * (Android 10 이상은 자기 앱이 만드는 사진에 별도 권한이 필요 없다)
 */
object Backup {

    private const val TAG = "Backup"
    private const val FOLDER = "운빨보스알림"
    private val RELATIVE = Environment.DIRECTORY_PICTURES + "/" + FOLDER + "/"
    private val RELATIVE_FULL = Environment.DIRECTORY_PICTURES + "/" + FOLDER + "/원본화면/"

    /** 사진 한 장을 사진첩 '운빨보스알림' 에 복사한다 (같은 이름이 있으면 바꿔 넣는다) */
    fun saveCopy(ctx: Context, src: File) {
        write(ctx, src.name) { out -> src.inputStream().use { it.copyTo(out) } }
    }

    /** 사진첩 '운빨보스알림' 폴더에 파일 하나를 쓴다 (같은 이름이 있으면 바꿔 넣는다) */
    private fun write(ctx: Context, name: String, body: (java.io.OutputStream) -> Unit): Boolean {
        try {
            val resolver = ctx.contentResolver
            val coll = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            // 이 앱이 예전에 남긴 같은 이름 사본은 지운다 (안 지우면 '이름 (1).png' 이 쌓인다)
            resolver.delete(
                coll,
                "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                arrayOf(name, RELATIVE)
            )
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(coll, values) ?: return false
            resolver.openOutputStream(uri)?.use { out -> body(out) }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return true
        } catch (e: Exception) {
            Log.w(TAG, "백업 실패: $name", e)
            return false
        }
    }

    // ── 설정 백업 (v4.6) ────────────────────────────────────────────

    /** 설정 백업 파일 이름 */
    const val SETTINGS_NAME = "설정백업.png"
    private const val MARK = "#BOSSALARM-SETTINGS-V1#"

    /**
     * 백업하지 않는 설정.
     *  • gh_* — 깃허브 열쇠·동기화 상태: 열쇠가 사진첩(다른 앱도 볼 수 있는 곳)에 남으면 안 된다.
     *  • 내장 자료 버전 · 사진 목록 · 새 버전 건너뛰기 · 접근성 사용 여부 — 설치마다 다른 값
     */
    private val NO_BACKUP = setOf(
        "assets_ver", "assets_stamp", "user_tpls", "update_skip", "use_a11y"
    )

    private fun skipKey(k: String) = k in NO_BACKUP || k.startsWith("gh_") || k.startsWith("lic_")

    fun isSettingsName(name: String): Boolean = name.startsWith("설정백업") && name.lowercase().endsWith(".png")

    private fun settingsJson(ctx: Context): String {
        val o = org.json.JSONObject()
        for ((k, v) in Prefs.raw(ctx).all) {
            if (skipKey(k)) continue
            val e = org.json.JSONObject()
            when (v) {
                is Boolean -> { e.put("t", "b"); e.put("v", v) }
                is Int -> { e.put("t", "i"); e.put("v", v) }
                is Long -> { e.put("t", "l"); e.put("v", v) }
                is Float -> { e.put("t", "f"); e.put("v", v.toDouble()) }
                is String -> { e.put("t", "s"); e.put("v", v) }
                is Set<*> -> { e.put("t", "set"); e.put("v", org.json.JSONArray(v.map { it.toString() })) }
                else -> continue
            }
            o.put(k, e)
        }
        return org.json.JSONObject().put("v", 1).put("prefs", o).toString()
    }

    @Volatile private var lastSettingsJson: String? = null

    /** 설정을 '설정백업.png' 로 남긴다 — 바뀐 게 없으면 다시 쓰지 않는다 (force 면 무조건) */
    @Synchronized
    fun saveSettings(ctx: Context, force: Boolean = false): Boolean {
        val json = try { settingsJson(ctx) } catch (e: Exception) { Log.w(TAG, "설정 읽기 실패", e); return false }
        if (!force && json == lastSettingsJson) return true
        val png = settingsCard()
        val ok = write(ctx, SETTINGS_NAME) { out ->
            out.write(png)
            out.write(("\n" + MARK + "\n").toByteArray(Charsets.US_ASCII))
            out.write(android.util.Base64.encode(json.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP))
        }
        if (ok) lastSettingsJson = json
        return ok
    }

    /** 사진첩에서 보이는 안내 그림 */
    private fun settingsCard(): ByteArray {
        val bmp = android.graphics.Bitmap.createBitmap(480, 240, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        c.drawColor(android.graphics.Color.parseColor("#FF18222C"))
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#FF1ABC9C"); textSize = 38f; isFakeBoldText = true
        }
        c.drawText("운빨보스알림 설정 백업", 28f, 70f, p)
        p.isFakeBoldText = false; p.textSize = 22f; p.color = android.graphics.Color.WHITE
        c.drawText("위치 · 크기 · 볼륨 · 인식위치 · 멘트", 28f, 120f, p)
        p.color = android.graphics.Color.parseColor("#FFF39C12")
        c.drawText("지우지 마세요 — 되살리기 때 함께 고르면", 28f, 170f, p)
        c.drawText("설정까지 그대로 돌아옵니다", 28f, 200f, p)
        val bos = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bos)
        bmp.recycle()
        return bos.toByteArray()
    }

    /** '설정백업.png' 의 내용으로 설정을 되살린다. 되살린 설정 수 (실패하면 -1) */
    fun restoreSettings(ctx: Context, bytes: ByteArray): Int = try {
        val s = String(bytes, Charsets.ISO_8859_1)
        val i = s.lastIndexOf(MARK)
        if (i < 0) -1 else {
            val json = String(android.util.Base64.decode(s.substring(i + MARK.length).trim(), android.util.Base64.DEFAULT), Charsets.UTF_8)
            val prefs = org.json.JSONObject(json).getJSONObject("prefs")
            val e = Prefs.raw(ctx).edit()
            var n = 0
            for (k in prefs.keys()) {
                if (skipKey(k)) continue   // 이 기기의 깃허브 열쇠 등은 건드리지 않는다
                val o = prefs.getJSONObject(k)
                when (o.getString("t")) {
                    "b" -> e.putBoolean(k, o.getBoolean("v"))
                    "i" -> e.putInt(k, o.getInt("v"))
                    "l" -> e.putLong(k, o.getLong("v"))
                    "f" -> e.putFloat(k, o.getDouble("v").toFloat())
                    "s" -> e.putString(k, o.getString("v"))
                    "set" -> {
                        val a = o.getJSONArray("v")
                        e.putStringSet(k, (0 until a.length()).map { a.getString(it) }.toSet())
                    }
                    else -> continue
                }
                n++
            }
            e.commit()
            n
        }
    } catch (ex: Exception) {
        Log.w(TAG, "설정 되살리기 실패", ex); -1
    }

    // ── 설정이 바뀌면 잠시 뒤 자동으로 설정 백업 ──
    private val handler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    @Volatile private var appCtx: Context? = null
    private var listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null
    private val saveLater = Runnable {
        val c = appCtx ?: return@Runnable
        Thread { saveSettings(c) }.start()
    }

    /** 앱·알림창이 켜질 때 한 번 부른다 (여러 번 불러도 한 번만 등록) */
    fun watchSettings(ctx: Context) {
        if (listener != null) return
        val app = ctx.applicationContext
        appCtx = app
        val l = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && skipKey(key)) return@OnSharedPreferenceChangeListener
            handler.removeCallbacks(saveLater)
            handler.postDelayed(saveLater, 8000)
        }
        listener = l
        Prefs.raw(app).registerOnSharedPreferenceChangeListener(l)
    }

    // ── 백업 상태 (v4.6) ────────────────────────────────────────────

    /** 지금 설치된 앱 기준 백업 상태 */
    data class Status(val tplTotal: Int, val tplMissing: Int, val settingsSaved: Boolean) {
        val allOk get() = tplMissing == 0 && settingsSaved
    }

    /**
     * 사진첩 '운빨보스알림' 에 이 앱이 남긴 파일 이름을 보고, 아직 백업 안 된 사진 수를 센다.
     * (안드로이드는 앱을 다시 깔면 예전 설치가 남긴 파일을 이 앱 것으로 보지 않는다 → 되살린 뒤엔 다시 백업해 둔다)
     */
    fun status(ctx: Context): Status {
        val have = HashSet<String>()
        try {
            ctx.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH}=?", arrayOf(RELATIVE), null
            )?.use { c ->
                while (c.moveToNext()) {
                    val n = c.getString(0) ?: continue
                    have.add(n.replace(Regex(" \\(\\d+\\)(?=\\.png$)", RegexOption.IGNORE_CASE), ""))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "백업 상태 읽기 실패", e)
        }
        val dir = File(ctx.filesDir, "templates")
        val tpls = Prefs.userTemplates(ctx).filter { File(dir, it).exists() }
        return Status(tpls.size, tpls.count { it !in have }, SETTINGS_NAME in have)
    }

    /** 자르기 전 전체 화면을 사진첩 '운빨보스알림/원본화면' 에 남긴다 (나중에 다시 자를 때 쓴다) */
    fun saveFullScreen(ctx: Context, bmp: android.graphics.Bitmap, label: String) {
        try {
            val resolver = ctx.contentResolver
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.KOREA).format(java.util.Date())
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "${label}_$stamp.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE_FULL)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
            resolver.openOutputStream(uri)?.use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            Log.w(TAG, "원본 화면 저장 실패", e)
        }
    }

    /** 내가 등록한 사진 전부와 설정을 다시 백업한다 (메인 화면 [지금 백업]) */
    fun saveAll(ctx: Context): Int {
        val dir = File(ctx.filesDir, "templates")
        var n = 0
        for (name in Prefs.userTemplates(ctx)) {
            val f = File(dir, name)
            if (f.exists()) { saveCopy(ctx, f); n++ }
        }
        // 설정도 함께 (사진 수에는 넣지 않는다)
        saveSettings(ctx, force = true)
        return n
    }

    /** 사진첩 '운빨보스알림' 폴더 (되살리기 화면을 이 폴더에서 바로 열 때 쓴다) */
    val FOLDER_URI: android.net.Uri = android.net.Uri.parse(
        "content://com.android.externalstorage.documents/document/primary%3A" +
                android.net.Uri.encode(RELATIVE.trimEnd('/')))

    /** 사용자에게 보여줄 백업 위치 */
    const val LOCATION = "사진첩 › 운빨보스알림"
}

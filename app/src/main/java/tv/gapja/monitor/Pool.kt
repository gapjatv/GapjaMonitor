package tv.gapja.monitor

import android.content.Context
import android.util.Log
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 전체 사용자 기록 가져오기 (v5.1) — 80R 확률을 더 믿을 만하게 만들기 위해
 * 배포용 '보스알림' 사용자들이 끝낸 판 기록의 합산을 받아 온다.
 *
 *   서버(구글 시트 Apps Script)가 배포용 사용자가 보낸 판 기록을 통계 모양(boss_mode_stats.json)으로 합쳐 둔다.
 *   이 앱은 그 합산(scope=dist)을 remote_stats/mode_dist.json 으로 받아 두고,
 *   기존 합산(내 통계 + 깃허브 PC·폰·뮤뮤)에 그대로 더한다 → StatsRepo.merged() 가 알아서 합친다.
 *
 * ● 개발자용의 PC·폰·뮤뮤 기록은 지금처럼 깃허브로 모이므로, 서버에는 보내지 않는다 (두 번 세지 않게).
 * ● 서버가 아직 새 버전이 아니거나 인터넷이 없으면 아무 일도 없었던 것처럼 지금 방식 그대로 계산한다.
 */
object Pool {

    private const val TAG = "Pool"

    /** 초대 코드·판 기록 서버 (Apps Script 웹 앱) — 배포용과 같은 서버 */
    const val SERVER_URL = "https://script.google.com/macros/s/AKfycbzhGsf_4pBrS7jF2CaWcD6Q97wtOc9-v71_woQyAhWFutAYwKP12vBqy7UXP1Y-IPuClg/exec"

    /** 받아 둔 배포용 사용자 합산 — StatsRepo 가 다른 기기 통계처럼 함께 더한다 */
    const val DIST_FILE = "mode_dist.json"

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true).followSslRedirects(true)   // Apps Script 는 한 번 다른 주소로 넘겨서 답한다
            .build()
    }
    private val exec = Executors.newSingleThreadExecutor()
    private val running = AtomicBoolean(false)
    @Volatile private var lastRunMs = 0L
    @Volatile private var lastGames = -1

    /** 뒤에서 한 번 받아 온다. 이미 하는 중이거나 방금 했으면(minGapMs 안) 건너뛴다. 실패해도 조용히 넘어간다 */
    fun refreshAsync(ctx: Context, force: Boolean = false, minGapMs: Long = 60_000L) {
        val app = ctx.applicationContext
        val now = System.currentTimeMillis()
        if (!force && now - lastRunMs < minGapMs) return
        if (!running.compareAndSet(false, true)) return
        exec.execute {
            try {
                lastRunMs = System.currentTimeMillis()
                fetch(app)
            } catch (e: Throwable) {
                Log.w(TAG, "전체 기록 받기 실패", e)
            } finally {
                running.set(false)
            }
        }
    }

    private fun fetch(app: Context) {
        val url = SERVER_URL.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("action", "sget")
            ?.addQueryParameter("scope", "dist")
            ?.build() ?: return
        val req = Request.Builder().url(url).header("User-Agent", "GapjaMonitor-Android").build()
        val body = try {
            http.newCall(req).execute().use { r -> if (r.code == 200) r.body?.string() else null }
        } catch (e: Exception) { null } ?: return
        val ok = try { JSONObject(body).optBoolean("ok") } catch (_: Exception) { false }
        if (!ok) return                                   // 서버가 아직 옛 버전이거나 바쁨 — 있던 것을 그대로 쓴다
        val st = StatsRepo.parse(body) ?: return          // 모양이 이상하면 버린다
        StatsRepo.saveRemote(app, DIST_FILE, body.toByteArray(Charsets.UTF_8))
        val n = st.invasion.games
        if (n != lastGames) {
            lastGames = n
            Bus.log("👥 [전체 기록] 배포용 사용자 침공 ${n}판을 80R 확률 계산에 함께 씁니다.")
            Bus.settingsChanged()
        }
    }
}

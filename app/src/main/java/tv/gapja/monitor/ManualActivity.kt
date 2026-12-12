package tv.gapja.monitor

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 자세한 사용설명서 (v6.0) — 메인 화면 맨 아래 [📖 자세한 사용설명서] 버튼으로 연다.
 *
 * 메인 화면에는 꼭 필요한 짧은 글만 두고, 설명은 모두 여기에 모은다.
 *   • 맨 위에 제목 버튼(목차) — 누르면 그 설명으로 바로 내려간다
 *   • 설명마다 아래에 [▲ 목차로] — 맨 위로 돌아간다
 *   • 다른 화면에서 EXTRA_SECTION 으로 특정 설명을 바로 열 수 있다
 * 중요한 것(처음 시작 · 게임 위 버튼 · 위치조절)부터 위에 둔다.
 */
class ManualActivity : AppCompatActivity() {

    private class Sec(val key: String, val title: String, val color: String, val body: String)

    private lateinit var scroll: ScrollView
    private lateinit var col: LinearLayout
    private val anchors = HashMap<String, View>()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private val sections: List<Sec> by lazy {
        listOf(
            Sec("start", "🚀 처음 시작하기", "#FF1ABC9C",
                "1. 메인 화면 [① 다른 앱 위에 표시] 를 눌러 허용합니다.\n2. [② 접근성] 을 눌러 '운빨보스알림' 을 켭니다.\n3. 큰 [시작] 버튼을 누르고 게임(운빨존많겜)을 켭니다.\n\n보스가 나오면 음성으로 알려 주고, 게임 위에 보스 사진이 뜹니다.\n\n• [⏸ 일시정지]: 감시 중에만 보입니다. 화면 공유는 그대로 두고 보스 인식만 잠깐 멈춥니다. 다시 누르면 [▶ 재개].\n• [↩️ 되돌리기]: 방금 인식된 보스를 하나 취소합니다.\n• [🔄 판 종료]: 이번 판을 끝내고 처음부터 다시 셉니다."),
            Sec("method", "📺 인식 방식 (화면 공유 · 접근성)", "#FF5DADE2",
                "• 📺 화면 공유: [시작] 할 때마다 '화면을 공유하시겠습니까?' 창에서 허용을 누릅니다.\n• ♿ 접근성: 확인창 없이 바로 시작합니다. (안드로이드 11 이상)\n• 뮤뮤플레이어에서 화면 공유 때 화면이 어두워지고 멈추면 → 뒤로가기 → '접근성' 을 고르세요.\n\n화면 공유는 안드로이드 규칙 때문에\n  - 앱을 다시 켜면 동의를 다시 받아야 하고\n  - 상태바에 '화면 공유 중' 표시가 남고\n  - 화면이 꺼지면 끊깁니다. (게임 중에는 문제없음)"),
            Sec("chip", "🎮 게임 위 [보스설정] 버튼", "#FFF5B041",
                "짧게 누르면 메뉴가 열리고, 끌면 버튼을 옮깁니다. 1분 동안 안 쓰면 버튼이 흐려집니다.\n버튼 아래 한 줄: 마지막으로 인식된 보스 이름과 지금 배속 (예: 콜디스트, 2배). 2배 = 초록 · 1배 = 흰색 · 침공을 배속 고정으로 쓰면 '배속고정'. 이 글씨는 흐려지지 않고 버튼과 같이 움직입니다. 이름이 길면 옆으로 넓어지고, 버튼은 제자리에 있습니다.\n\n■ 메뉴 버튼\n• 시작: 보스 인식을 켭니다. (멈춰 있을 때)\n• 보스캡처: 지금 화면을 찍어 보스 사진을 등록합니다.\n• 위치조절: 보스 사진 · 80R 창 · 능력치 창의 자리와 크기를 바꿉니다.\n• 인식위치: 보스를 찾는 네모를 옮기고 크기를 바꿉니다.\n• 보스리셋: 이번 판에 인식된 보스를 모두 지웁니다.\n• 오인식: 방금 잘못 인식된 보스를 지웁니다.\n• 태초 / 침공: 모드를 손으로 바꿉니다. (보스 사진은 그대로)\n• 2배속고정 / 자동배속: 지금 배속 계산 방식이 글자로 보이고, 누르면 바뀝니다. (메인 화면 배속 버튼과 같음)\n• 음성만: 보스 사진을 숨기고 음성으로만 알립니다. (누른 뒤에는 [사진표시])\n• 홈앱이동: 운빨보스알림 메인 화면으로 갑니다.\n• 종료: 보스 인식을 끄고 버튼을 닫습니다.\n\n■ 메뉴에 보일 버튼 고르기\n메인 화면 '게임 위 [보스설정] 메뉴 버튼' 에서 체크한 버튼만 나옵니다. 일시정지 · 캡처함 · 저장보스는 처음에 꺼져 있으니, 쓰려면 체크하세요. 위치조절 · 홈앱이동 · 종료는 항상 있습니다.\n• 일시정지 / 재개: 보스 인식만 잠깐 멈춥니다. (메인 화면 [⏸ 일시정지] 와 같음 · 멈춰 있는 동안에는 체크와 상관없이 [재개] 가 보입니다)\n• 캡처함: 게임 중 찍어 둔 화면을 잘라 등록하는 화면을 엽니다.\n• 저장보스: 저장된 보스 사진 · 로비 화면 보기를 엽니다."),
            Sec("layout", "📐 위치조절", "#FF48C9B0",
                "[보스설정 → 위치조절] 을 누르면 화면 아래에 [✔ 완료 (저장)] 와 작은 [세부설정] 버튼이 나옵니다.\n\n• 보스 사진 · 80R 창 · 능력치 창을 손가락으로 끌어 옮깁니다.\n• 파란 테두리의 점 8개를 끌면 크기가 바뀝니다.\n• 회전 · 겹침 스타일은 점선 상자 안을 끌면 이동, 네 모서리 점을 끌면 크기 · 모양이 바뀝니다.\n   - 세로로 길면 세로 한 줄, 가로로 넓히면 가로 한 줄로 바뀝니다. (두 줄로는 나뉘지 않음)\n   - 상자가 두꺼울수록 원이 커지고, 길수록 보이는 칸이 많아집니다.\n• 능력치 숫자: '능력치 숫자' 점선 상자 안을 끌면 이동, 네 모서리 점으로 크기. (능력치 숫자 띄우기가 켜져 있을 때)\n• [세부설정]: 보스 사진 스타일 · 보스흐림 · 위아래 칸 수 · 겹침 정도 · 버튼 크기 같은 세부 설정 창이 열립니다.\n   - 설정 창 위쪽 줄을 끌면 이동, [－][＋] 로 작게/크게, 오른쪽 아래 ◢ 를 끌면 크기 조절\n   - 다 맞췄으면 창 안의 [닫기] (세부설정만 닫힘)\n• [✔ 완료 (저장)] 를 눌러야 위치조절이 끝나고 저장됩니다.\n\n태초와 침공은 자리를 따로 저장합니다. 처음 한 번은 태초 → 침공 순서로 둘 다 맞추고, 그 뒤에는 지금 모드만 조절합니다."),
            Sec("show", "🖼 보스 사진 표시 · 스타일", "#FF85C1E9",
                "• 보스 사진 전체 표시: 끄면 음성만 나옵니다.\n\n■ 사진 스타일 — 메인 화면 '사진 스타일' 또는 [위치조절 → 세부설정] 에서 고릅니다.\n\n🎯 회전 스타일 (새로 깔면 기본)\n• 지금 보스가 가운데 큰 원으로 보이고, 원 위쪽에 지금 라운드(예: 70R)가 나옵니다.\n• 큰 원 테두리 = 위험 경보까지 남은 시간. 12시부터 시계 방향으로 줄어들고, 다 없어지면 경보가 울립니다. (태초 초록 · 침공 주황 · 배속이 바뀌면 그만큼 빨라지거나 느려집니다 · 경보가 없는 보스는 꽉 찬 채로)\n• 새 보스가 나오면 지난 보스는 위로 한 칸씩 올라가며 작아지고 흐려집니다. 보스가 바뀔 때만 움직이고, 계속 돌지 않습니다.\n• 4번째 보스부터는 위 · 아래 개수를 맞추려고, 오래된 보스(10R부터)가 돌아서 아래쪽에서 나타나 올라옵니다. 그래서 그 판에 나온 보스가 모두 보입니다.\n• 가운데 바로 아래: '예상'(침공 · 70R 보스 뒤 가장 확률이 높은 80R 보스) / '확정'(태초 80R 보스). 그 아래: '시공'(지금 시공보스).\n• 나머지 원은 글씨 없이 사진만 보입니다. 가운데에서 멀수록 조금씩 작아집니다.\n• 위 · 아래 칸 수는 4 · 5 · 6칸 중에서 고릅니다. 칸보다 보스가 많으면 가장 오래된 보스부터 숨깁니다.\n• 판이 끝나면 아래 원부터 위로 차례차례 흐려지며 사라집니다.\n• 손가락은 늘 통과해서 게임이 눌립니다. 옮기기 · 크기는 [보스설정 → 위치조절] 에서.\n\n■ 회전 · 겹침 스타일 공통 (상자)\n• [위치조절] 에서 네 모서리 점으로 상자 모양을 바꿉니다. 세로로 길면 세로 한 줄(지난 보스는 위), 가로로 넓히면 가로 한 줄(지난 보스는 왼쪽 · 예상 · 시공은 오른쪽).\n• 겹침 정도: [위치조절 → 세부설정] 의 막대로 원끼리 겹치는 정도만 따로 바꿉니다. (0% = 딱 붙음 · 60% = 많이 겹침, 스타일마다 따로 기억)\n• 상자는 태초 · 침공, 세로 · 가로 화면마다 따로 기억합니다.\n\n🧱 겹침 스타일\n• 지금 보스는 가운데 큰 원(회전 스타일보다 아주 살짝 작게).\n• 지난 보스는 크기가 줄지 않고 모두 같은 크기로 겹쳐서 한 칸씩 위로 올라갑니다. 아래에서 올라오는 보스도 같은 크기.\n• 글씨 · 테두리 · 경보 테두리 · 예상 · 시공 · 판이 끝날 때 사라지는 모습은 회전 스타일과 같습니다.\n\n📏 기존 스타일 (사진 줄)\n• 침공 특수보스 사진 표시: 끄면 사진만 숨기고 인식 · 80R 안내는 그대로.\n• 자동 축소: 켜면 화면에 맞게 줄입니다. 끄면 정한 크기 그대로, 넘치면 다음 줄로. (기본 끔)\n• 사진 터치 통과: 켜면 사진 위도 게임이 눌립니다. 끄면 사진을 손가락으로 끌어 옮길 수 있습니다.\n• 가로 / 세로 배치, 사진 최대 크기."),
            Sec("zone", "🎯 인식위치 (보스를 찾는 네모)", "#FF76D7C4",
                "[보스설정 → 인식위치] 를 누르면 보스를 찾는 네모(전체보스 · 시공보스)가 보입니다.\n\n• 네모 안을 끌면 이동, 모서리 점을 끌면 크기가 바뀝니다.\n• 화면 아래 [✔ 완료 (저장)] 를 누르면 저장하고 부드럽게 사라집니다.\n• 조절하는 동안은 인식을 잠시 쉽니다.\n• 세로 화면과 가로 화면은 따로 저장합니다."),
            Sec("register", "📸 보스 사진 등록", "#FF5499C7",
                "1. [시작] 을 누르고 게임을 켭니다.\n2. 보스가 나오면 게임 위 [보스설정 → 보스캡처] 를 누릅니다.\n3. 두 손가락으로 확대해서 주황 네모로 보스만 감싸고, 보스 이름을 고른 뒤 [저장].\n4. 로비 화면(태초로비 · 침공로비)과 '다시하기' 화면(공통로비 1·2·3)도 같은 방법으로 등록하면, 판이 끝날 때 보스 사진이 자동으로 초기화되고 태초 · 침공이 자동으로 바뀝니다.\n   (등록하지 않았거나 잘 안 맞아도 화면의 '마계 포탈' · '고대 사원' 글자와 랭킹 깃발로 로비를 알아봅니다. 등록한 사진이 먼저입니다.)\n5. 침공 양술사는 직접 찍지 않아도 알아봅니다. 직접 찍어 등록하면 내 사진이 먼저 쓰입니다.\n\n• 태초와 침공은 보스 그림이 조금 달라서 각각 등록합니다.\n• 내가 등록한 사진은 기본 사진보다 먼저 쓰입니다.\n• '캡처하면 바로 자르기 화면 열기' 를 끄면 캡처함에 저장만 하고 게임에 머뭅니다 (게임 튕김 방지). 나중에 메인 화면 캡처함에서 잘라 등록하세요.\n• 등록 현황은 [저장된 보스 사진 보기] 맨 위에 나옵니다."),
            Sec("speed", "⏩ 모드 · 배속", "#FFAF7AC5",
                "■ 모드 (태초 / 침공)\n로비 화면이 보이면 자동으로 바뀝니다. 손으로 바꿀 때는 메인 화면 모드 버튼이나 게임 위 [보스설정 → 태초/침공].\n\n■ 배속\n• 🔒 배속 고정 (기본): 태초는 2배속, 침공은 앞 ${PcDefaults.INVASION_EARLY_2X_PCT}% 구간만 2배속으로 계산합니다.\n• 🔓 배속 자동 인식: 인구수(예: 19/32) 오른쪽의 ▶x2 버튼 색을 읽습니다.\n   - 초록 = 2배속, 회색 = 1배속\n   - 버튼을 누른 뒤 시계 방향으로 도는 그림자 중에도 바뀐 배속으로 읽습니다.\n   - 그림자가 걷힌 각도로 '언제 눌렀는지' 를 계산해서(약 0.2초 안), 조금 늦게 알아챈 만큼 경보 시간을 거꾸로 맞춥니다. 그래서 배속을 바꿔도 경보가 빨라지거나 늦어지지 않습니다.\n   - 룰렛 · 창에 가려지거나 보스 등장으로 화면이 어두워지면 마지막 배속을 그대로 씁니다.\n   - 태초도 1배속으로 하면 1배속으로 계산합니다.\n   - 경보 시간은 읽은 배속대로 흐릅니다.\n   - 버튼을 못 찾을 때만 등록한 배속 사진(1배속상태 · 2배속상태)을 보조로 씁니다.\n\n• 게임 위 [보스설정 → 2배속고정 / 자동배속] 으로도 바꿀 수 있습니다.\n• 지금 배속은 [보스설정] 아래 한 줄에 보입니다. (예: 콜디스트, 2배)"),
            Sec("warn", "⏰ 보스 위험 경보", "#FFEC7063",
                "보스가 인식되고 정해 둔 시간(게임 안 시간, 초)이 지나면 경보음이나 경보 멘트가 나옵니다.\n\n• 실제로는 배속만큼 빨리 흐릅니다. (2배속이면 절반 시간에 알림)\n• 일반(태초) · 침공 기본 시간과 특수 보스 개별 시간을 따로 정할 수 있습니다.\n• 경보음이 없는 보스는 경보 멘트(준비 · 변신주의 · 미티어대비 등)를 읽어 줍니다.\n• 회전 스타일이면 가운데 큰 원 테두리가 경보까지 남은 시간만큼 줄어듭니다.\n• [↺ 기본값으로 되돌리기] 로 처음 값으로 돌아갑니다."),
            Sec("r80", "🔮 80R 안내", "#FFF4D03F",
                "■ 침공 — 남은 보스 4마리 예측\n70R 보스가 나와 남은 후보가 4마리가 되면 그 4마리 사진을 보여 주고 \"80라운드 예상보스는 …\" 처럼 읽어 줍니다.\n\n■ 태초 — 80R 보스 확정\n30 · 60 · 80라운드에는 태초 전용 보스(나하투 · 반파이어 · 블랑카)가 돌아가며 나옵니다. 2마리가 확인되면 남은 1마리 사진을 잠깐 띄우고 \"80라운드 보스 블랑카입니다\" 처럼 읽어 줍니다. 나하투일 때는 \"80라운드 나하투 로카 또는 우치 준비하세요\" 라고 읽어 줍니다.\n\n• 읽는 문장은 [🎵 보스별 음성 · 멘트 바꾸기] 의 '80R' 줄에서 바꿉니다.\n• 켜고 끄기, 안내까지 걸리는 시간, 보여 주는 시간은 [고급 설정] 에 있습니다.\n• 사진 크기 · 위치는 [보스설정 → 위치조절]."),
            Sec("stat", "📊 능력치 알림", "#FFE59866",
                "게임 화면 아래쪽 능력치 줄(방깍 · 공증 · 공속 · 마법회복)을 1초에 한 번 읽습니다.\n\n• 숫자가 체크한 구간 '이상' 이 되면 그 구간 소리를 한 번 읽어요. 예) 마법회복 250 이상 ~ 300 미만 → \"마법회복250\"\n• 같은 숫자를 2번 연속 읽어야 확정합니다. (바뀌는 순간 튀는 숫자는 거름)\n• 룰렛 등에 가려지면 이전 값을 두고, 다시 보였을 때 바뀌었으면 그때 알립니다.\n• 떨어졌다가 다시 올라오면 그 구간을 또 알려 줍니다.\n• 🏅 목표 이상이면 게임 위 능력치 창의 숫자가 금색으로 바뀝니다. (기본: 방깍 700 · 공증 1200 · 공속 120 · 마법회복 550)\n• 💥 공증 터짐: 공증이 한 번에 정해 둔 만큼(기본 250%) 이상 떨어지면 알리고, 숫자가 잠깐 빨갛게 바뀝니다.\n\n■ 능력치 숫자 띄우기 (기본 켬)\n• 구간 소리(MP3 · TTS)가 울릴 때, 그때 읽은 숫자를 아이콘과 함께 한 번 띄우고 부드럽게 사라집니다. 예) 방깍 400 구간에서 420을 읽었으면 '420'\n• 목표 이상이면 금색 숫자. 공증 터짐 때는 같은 자리에 떨어진 만큼 빨간 숫자(예: -250%).\n• 여러 개가 한꺼번에 오면 한 자리에서 차례로 보여 줍니다.\n• 처음 자리는 능력치 줄 바로 위. [보스설정 → 위치조절] 에서 옮기고 모서리 점 4개로 크기를 바꾸면 기억합니다.\n• 끄기: [능력치 알림] 화면의 '알릴 때 숫자 띄우기'.\n\n• 구간마다 ▶ 미리 듣기 · [변경] 내 MP3 · [원본] 되돌리기 · 구간 추가/삭제를 할 수 있습니다.\n• 뮤뮤는 세로 화면에서 가장 잘 읽힙니다."),
            Sec("voice", "🔊 음성 · 소리", "#FF7FB3D5",
                "• 보스 인식 음성을 켜고 끄고, 소리 크기를 막대로 맞춥니다. (막대에서 손을 떼면 샘플 음성)\n• [🎵 보스별 음성 · 멘트 바꾸기]: 보스를 고르고 파일만 지정하면 됩니다. (인식 · 경보 · 멘트 · 80R)\n\n■ [MP3 추가] — 파일 이름으로 여러 개를 한꺼번에 넣기 (이름이 정확히 같아야 적용)\n• 보스 인식 음성: 보스이름.mp3  예) 그런트.mp3 · 샤먼.mp3 · 사신.mp3\n• 특수보스는 '거대 전기로봇.mp3' 처럼 띄어쓰기까지 똑같이\n• 경보 멘트: 준비.mp3 · 변신주의.mp3 · 미티어대비.mp3 · 삭제대비.mp3 · 반파주의.mp3\n• 같은 이름이 이미 있으면 새 파일로 바뀝니다."),
            Sec("heat", "🔥 발열 줄이기 · 성능", "#FFF0B27A",
                "• 발열 줄이기(절전)를 켜 두는 것을 권장합니다. 검사를 최소 0.3초 간격으로 하고, 보스를 찾은 직후와 로비에서는 더 천천히 합니다.\n• 그래도 뜨거우면 [고급 설정 → 화면 축소] 를 40% 로 낮춰 보세요.\n• 버벅이면 화면 축소율을 낮추고 검사 간격을 늘리세요. (다음 [시작] 부터 적용)"),
            Sec("backup", "📦 백업 · 되살리기", "#FF73C6B6",
                "• 직접 캡처한 사진은 앱을 껐다 켜도, 업데이트해도 그대로 남습니다. 앱을 '삭제' 할 때만 지워집니다.\n• 그래서 등록할 때마다 사진첩 › 운빨보스알림 폴더에 자동으로 한 장씩 남겨 둡니다.\n• 설정(위치 · 크기 · 볼륨 · 인식위치 · 멘트)도 '설정백업' 한 장으로 자동 저장됩니다.\n• 앱을 다시 깔았다면 [♻️ 백업에서 되살리기] 에서 여러 장을 한꺼번에 골라 되살리세요."),
            Sec("trouble", "🛠 문제 해결", "#FFBB8FCE",
                "■ 접근성 목록에서 '운빨보스알림' 이 회색이라 안 눌릴 때\n회색 운빨보스알림 을 한 번 누르고 [확인] → 휴대폰 설정 → 애플리케이션 → 운빨보스알림 → 오른쪽 위 ⋮ → '제한된 설정 허용' → 다시 접근성에서 켜기. (플레이스토어 밖에서 받은 앱이라 휴대폰이 한 번 막아 둔 것이고, 고장이 아닙니다)\n\n■ 접근성이 자꾸 꺼질 때\n메인 화면 [🔋 배터리 절전에서 빼기] → 갤럭시는 운빨보스알림 → 배터리 → '제한 없음'.\n\n■ 게임 위에 아무것도 안 보일 때\n'다른 앱 위에 표시' 권한을 확인하고, [🖥 화면 진단] 을 눌러 로그를 보세요.\n\n■ 게임 화면을 못 찾을 때 (접근성)\n게임을 켜 둔 채 [🔍 게임 화면 다시 찾기].\n\n■ 뮤뮤플레이어에서 화면 공유 확인창 없애기\n루트 권한을 켠 뒤 [고급 설정 → 확인창 없애기 (루트)]. (안드로이드 13 이하, 기기에 따라 안 될 수 있음)")
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#FF18222C")) }
        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(32))
        }
        scroll.addView(col)
        setContentView(scroll)
        UiInsets.apply(scroll)
        build()
        intent?.getStringExtra(EXTRA_SECTION)?.let { key -> scroll.post { jumpTo(key, smooth = false) } }
    }

    private fun build() {
        col.addView(UiInsets.backButton(this))
        col.addView(TextView(this).apply {
            text = "📖 자세한 사용설명서"
            setTextColor(Color.parseColor("#FF1ABC9C")); textSize = 21f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(2))
        })
        col.addView(TextView(this).apply {
            text = "궁금한 제목을 누르면 그 설명으로 바로 이동합니다."
            setTextColor(Color.parseColor("#FF95A5A6")); textSize = 12f
            setPadding(0, 0, 0, dp(8))
        })

        // ── 목차 (제목 버튼, 두 줄씩) ──
        var row: LinearLayout? = null
        for ((i, s) in sections.withIndex()) {
            if (i % 2 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                col.addView(row, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            row?.addView(tocButton(s), LinearLayout.LayoutParams(0, dp(46), 1f).also { it.setMargins(dp(3), dp(3), dp(3), dp(3)) })
        }
        if (sections.size % 2 == 1) row?.addView(View(this), LinearLayout.LayoutParams(0, dp(46), 1f).also { it.setMargins(dp(3), dp(3), dp(3), dp(3)) })

        // ── 설명 ──
        for (s in sections) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.parseColor("#FF223040"))
                    setStroke(dp(1), (Color.parseColor(s.color) and 0x00FFFFFF) or 0x66000000)
                }
            }
            card.addView(TextView(this).apply {
                text = s.title
                setTextColor(Color.parseColor(s.color)); textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, 0, 0, dp(8))
            })
            card.addView(TextView(this).apply {
                text = s.body
                setTextColor(Color.parseColor("#FFE5ECF0")); textSize = 14f
                setLineSpacing(0f, 1.35f)
            })
            card.addView(TextView(this).apply {
                text = "▲ 목차로"
                setTextColor(Color.parseColor("#FF8C9BA6")); textSize = 12f
                gravity = Gravity.END
                setPadding(dp(8), dp(10), 0, dp(2))
                setOnClickListener { scroll.smoothScrollTo(0, 0) }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            col.addView(card, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).also { it.topMargin = dp(14) })
            anchors[s.key] = card
        }
    }

    private fun tocButton(s: Sec) = TextView(this).apply {
        text = s.title
        setTextColor(Color.WHITE); textSize = 13f
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        maxLines = 2
        setPadding(dp(6), 0, dp(6), 0)
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(Color.parseColor("#FF2C3E50"))
            setStroke(dp(1), Color.parseColor(s.color))
        }
        setOnClickListener { jumpTo(s.key, smooth = true) }
    }

    /** 그 설명이 화면 맨 위에 오도록 내려간다 */
    private fun jumpTo(key: String, smooth: Boolean) {
        val v = anchors[key] ?: return
        val y = (col.top + v.top - dp(8)).coerceAtLeast(0)
        if (smooth) scroll.smoothScrollTo(0, y) else scroll.scrollTo(0, y)
    }

    companion object {
        /** 열자마자 보여 줄 설명 (start · method · chip · layout · show · zone · register · speed · warn · r80 · stat · voice · heat · backup · trouble) */
        const val EXTRA_SECTION = "section"
    }
}

package com.limbus.giftoverlay.service

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process

/**
 * 림버스가 화면에 떠 있는지 '사용 기록 접근' 권한으로 알아낸다.
 *
 * 전체 화면 캡처는 무엇이 찍히든 프레임이 계속 들어와서, 림버스를 홈으로 보냈는지
 * 그림만으로는 알 수 없다(게임 안의 낯선 화면도 '모르는 화면' 이다). 단일 앱 캡처는
 * 안드로이드가 직접 알려 주지만(onCapturedContentVisibilityChanged) 전체 화면은 아니다.
 * 그래서 앱 사용 기록에서 림버스 화면이 열렸는지(RESUMED) 닫혔는지(STOPPED)를 본다.
 *
 * 권한은 사용자가 설정에서 직접 켠다. 없으면 [isGameVisible] 이 null 이고 앞뒤를
 * 가리지 않는다(예전처럼 동작한다).
 */
class GameForeground(private val context: Context) {

    private val usm = context.getSystemService(UsageStatsManager::class.java)
    private var lastQueryEnd = 0L
    private var visible: Boolean? = null
    private var permissionCheckedAt = 0L
    private var permission = false

    fun hasPermission(): Boolean = hasUsageAccess(context)

    /**
     * 지금 림버스 화면이 떠 있는지. 권한이 없거나 아직 림버스 기록을 못 봤으면 null.
     * 1초에 한 번쯤 부른다. 지난번 이후의 사용 기록만 읽는다.
     */
    fun isGameVisible(now: Long = System.currentTimeMillis()): Boolean? {
        if (now - permissionCheckedAt > PERMISSION_RECHECK_MS) {
            permissionCheckedAt = now
            permission = hasUsageAccess(context)
            if (!permission) {
                lastQueryEnd = 0L
                visible = null
            }
        }
        if (!permission || usm == null) return null
        val from = if (lastQueryEnd == 0L) now - FIRST_LOOKBACK_MS else lastQueryEnd
        val events = runCatching { usm.queryEvents(from, now) }.getOrNull() ?: return visible
        lastQueryEnd = now
        val seen = ArrayList<Pair<String, Int>>()
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            seen += (e.packageName ?: continue) to e.eventType
        }
        visible = fold(visible, seen)
        return visible
    }

    companion object {
        /** 림버스 패키지(구글 플레이 com.ProjectMoon.LimbusCompany). 스토어별 이름 차이를 생각해 앞부분으로 본다. */
        const val GAME_PACKAGE_PREFIX = "com.ProjectMoon"
        private const val FIRST_LOOKBACK_MS = 6L * 60 * 60 * 1000
        private const val PERMISSION_RECHECK_MS = 10_000L

        /** UsageEvents.Event 값. 단위 테스트에서 안드로이드 없이 쓰려고 숫자로 둔다. */
        const val ACTIVITY_RESUMED = 1
        const val ACTIVITY_STOPPED = 23

        /**
         * 사용 기록을 순서대로 보며 림버스가 떠 있는지 갱신한다. 림버스 화면이 열리면
         * true, 닫히면(STOPPED) false. 다른 앱 기록과 PAUSED 는 보지 않는다
         * (알림창을 내리거나 잠깐 가려지는 것은 STOPPED 가 아니다).
         */
        fun fold(start: Boolean?, events: List<Pair<String, Int>>): Boolean? {
            var v = start
            for ((pkg, type) in events) {
                if (!pkg.startsWith(GAME_PACKAGE_PREFIX)) continue
                when (type) {
                    ACTIVITY_RESUMED -> v = true
                    ACTIVITY_STOPPED -> v = false
                }
            }
            return v
        }

        fun hasUsageAccess(context: Context): Boolean {
            val ops = context.getSystemService(AppOpsManager::class.java) ?: return false
            val mode = runCatching {
                ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            }.getOrDefault(AppOpsManager.MODE_ERRORED)
            return mode == AppOpsManager.MODE_ALLOWED
        }
    }
}

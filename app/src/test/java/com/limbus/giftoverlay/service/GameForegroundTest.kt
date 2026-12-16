package com.limbus.giftoverlay.service

import com.limbus.giftoverlay.service.GameForeground.Companion.ACTIVITY_RESUMED
import com.limbus.giftoverlay.service.GameForeground.Companion.ACTIVITY_STOPPED
import org.junit.Assert.assertEquals
import org.junit.Test

class GameForegroundTest {

    private val game = "com.ProjectMoon.LimbusCompany"
    private val home = "com.sec.android.app.launcher"
    private val paused = 2

    @Test
    fun `홈으로 보내면 꺼지고 돌아오면 켜진다`() {
        val v1 = GameForeground.fold(true, listOf(game to paused, home to ACTIVITY_RESUMED, game to ACTIVITY_STOPPED))
        assertEquals(false, v1)
        val v2 = GameForeground.fold(v1, listOf(home to paused, game to ACTIVITY_RESUMED))
        assertEquals(true, v2)
    }

    @Test
    fun `잠깐 가려지기만 하면(PAUSED) 그대로`() {
        assertEquals(true, GameForeground.fold(true, listOf(game to paused)))
    }

    @Test
    fun `다른 앱 기록은 보지 않는다`() {
        assertEquals(true, GameForeground.fold(true, listOf(home to ACTIVITY_STOPPED, home to ACTIVITY_RESUMED)))
    }

    @Test
    fun `림버스 기록을 못 봤으면 모름`() {
        assertEquals(null, GameForeground.fold(null, listOf(home to ACTIVITY_RESUMED)))
    }
}

package com.limbus.giftoverlay.service

/**
 * 덱 편성 화면 프레임을 기록용 덱 그림으로 받을지.
 *
 * 마지막으로 다 그려진(화면이 멈춘) 편성이 그 판의 덱이다. 프리셋을 넘겨 보다가
 * 고르면 고른 것이 마지막에 남는다.
 *
 * 예전에는 밝기로 골랐다. 들어올 때 까만 프레임을 거르려고 '가진 것보다 어두우면
 * 버린다'였는데, 덱 그림 자체가 어두운 프리셋으로 바꾸면 그것까지 버려져 먼저 본 밝은
 * 프리셋이 기록에 남았다(2026-12-16, 엄지 덱이 다른 덱으로 찍힘). 들어오는 중인지는
 * 밝기 대신 화면이 움직이는지로 가린다.
 */
object DeckGridChoice {

    /** 덱 화면은 40 언저리, 확인창이 덮이면 140 언저리(실측). */
    const val DIALOG_LUMA = 90

    enum class Verdict { TAKE, SKIP_DIALOG, SKIP_MOVING }

    /**
     * @param luma 가운데 판의 밝기
     * @param frameStill 이 프레임이 앞 프레임과 거의 같은지(다 그려졌는지)
     * @param havePending 이미 떠 둔 그림이 있는지
     * @param pendingStill 떠 둔 그림이 멈춘 화면에서 뜬 것인지
     */
    fun decide(luma: Int, frameStill: Boolean, havePending: Boolean, pendingStill: Boolean): Verdict = when {
        luma > DIALOG_LUMA -> Verdict.SKIP_DIALOG
        frameStill -> Verdict.TAKE
        // 움직이는 프레임은 아직 멈춘 그림이 없을 때만 임시로 받는다
        !havePending || !pendingStill -> Verdict.TAKE
        else -> Verdict.SKIP_MOVING
    }
}

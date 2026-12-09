package com.limbus.giftoverlay.model

/**
 * 수감자 12명. 게임의 수감자 번호 순서이며, 상점 아래 줄의 초상화도 이 순서로 놓인다.
 */
object Sinners {
    val NAMES = listOf(
        "이상", "파우스트", "돈키호테", "료슈", "뫼르소", "홍루",
        "히스클리프", "이스마엘", "로쟈", "싱클레어", "오티스", "그레고르"
    )
    val COUNT = NAMES.size

    /** 인격 하나가 가진 스킬 수의 합. 게임 기본은 1스킬 3, 2스킬 2, 3스킬 1 이다. */
    const val SKILL_TOTAL = 6
    val DEFAULT_SKILLS = listOf(3, 2, 1)

    /** 1·2·3스킬 갯수로 쓸 수 있는 값인지. 셋이고, 0 이상이고, 합이 6 이어야 한다. */
    fun isValidSkills(counts: List<Int>?): Boolean =
        counts != null && counts.size == 3 && counts.all { it >= 0 } && counts.sum() == SKILL_TOTAL
}

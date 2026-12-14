package com.limbus.giftoverlay.data

import com.limbus.giftoverlay.model.Difficulty
import com.limbus.giftoverlay.model.PackData

/** 팩이 어느 층·난이도에 나오는지. 안드로이드에 기대지 않는다. */
object PackRules {

    /** 그 난이도에서 이 팩이 나올 수 있는 층. 난이도를 모르면 합집합. */
    fun floorsOf(pack: PackData, difficulty: Difficulty): List<Int> = when (difficulty) {
        Difficulty.NORMAL -> pack.floorsNormal.ifEmpty { pack.floors }
        Difficulty.HARD -> pack.floorsHard.ifEmpty { pack.floors }
        Difficulty.UNKNOWN -> pack.floors
    }

    fun canAppearOn(pack: PackData, floor: Int, difficulty: Difficulty): Boolean {
        val fl = floorsOf(pack, difficulty)
        return fl.isEmpty() || floor in fl
    }

    /**
     * 이 층에서 이 팩을 만났다는 것이 어느 난이도를 가리키는지.
     * 한쪽에서만 나올 수 있으면 그쪽, 아니면 UNKNOWN.
     */
    fun difficultyHint(pack: PackData, floor: Int): Difficulty {
        val n = pack.floorsNormal
        val h = pack.floorsHard
        if (n.isEmpty() && h.isEmpty()) return Difficulty.UNKNOWN
        val inN = n.isNotEmpty() && floor in n
        val inH = h.isNotEmpty() && floor in h
        return when {
            inN && !inH -> Difficulty.NORMAL
            inH && !inN -> Difficulty.HARD
            else -> Difficulty.UNKNOWN
        }
    }
}

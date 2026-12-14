package com.limbus.giftoverlay

import com.google.gson.Gson
import com.limbus.giftoverlay.model.PackConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PackChaptersTest {

    private val packNames = Gson().fromJson(
        File("src/main/assets/LimbusOverlay/packs.json").readText(),
        PackConfig::class.java
    ).packs.map { it.packName }.toSet()

    @Test fun everyMappedPackExistsInData() {
        // 표의 이름이 packs.json 과 한 글자라도 다르면 그 팩은 '기타' 로 떨어진다
        val missing = PackChapters.BY_PACK_NAME.keys.filter { it !in packNames }
        assertTrue("packs.json 에 없는 이름: $missing", missing.isEmpty())
    }

    @Test fun everyChapterIsOrdered() {
        val stray = PackChapters.BY_PACK_NAME.values.toSet() - PackChapters.ORDER.toSet()
        assertTrue("ORDER 에 없는 장: $stray", stray.isEmpty())
        assertEquals(PackChapters.OTHER, PackChapters.ORDER.last())
    }

    @Test fun unknownPackIsOther() {
        assertEquals(PackChapters.OTHER, PackChapters.chapterOf("없는 팩"))
    }
}

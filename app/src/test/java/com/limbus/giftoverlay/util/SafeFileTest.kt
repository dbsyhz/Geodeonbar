package com.limbus.giftoverlay.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SafeFileTest {

    @get:Rule val tmp = TemporaryFolder()

    @Test fun writeReplacesWholeFileAndLeavesNoTemp() {
        val f = tmp.newFile("run_records.json")
        f.writeText("old")
        SafeFile.writeText(f, "{\"records\":[]}")
        assertEquals("{\"records\":[]}", f.readText())
        assertFalse(java.io.File(f.parentFile, "run_records.json.tmp").exists())
    }

    @Test fun writeCreatesMissingFolder() {
        val f = java.io.File(tmp.root, "LimbusOverlay/routes.json")
        SafeFile.writeText(f, "x")
        assertEquals("x", f.readText())
    }

    @Test fun brokenFileIsMovedAsideInsteadOfOverwritten() {
        val f = tmp.newFile("run_records.json")
        f.writeText("{\"records\":[{\"id\":")   // 쓰다 만 파일
        val parsed = SafeFile.readOrQuarantine(f) { text ->
            if (text.trim().endsWith("}")) text else null
        }
        assertNull(parsed)
        assertFalse(f.exists())
        val moved = tmp.root.listFiles()!!.single { it.name.startsWith("run_records.json.broken-") }
        assertTrue(moved.readText().startsWith("{\"records\""))
    }

    @Test fun goodFileIsParsedAndKept() {
        val f = tmp.newFile("routes.json")
        f.writeText("ok")
        assertEquals("ok", SafeFile.readOrQuarantine(f) { it })
        assertTrue(f.exists())
    }

    @Test fun missingFileIsNull() {
        assertNull(SafeFile.readOrQuarantine(java.io.File(tmp.root, "none.json")) { it })
    }
}

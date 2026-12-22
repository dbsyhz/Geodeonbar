package com.limbus.giftoverlay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.model.Difficulty
import com.limbus.giftoverlay.ocr.ScreenAnalyzer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 인식 성적표.
 *
 * 테스트 자료(androidTest/assets/testdata: 스크린샷 + labels.json)를 한 장씩 실제
 * ScreenAnalyzer 에 넣고 정답과 비교한다. 정답률이 낮아도 실패시키지 않는다.
 * 숫자를 재는 것이 목적이기 때문이다. 자료가 없거나 분석 중 예외가 나면 실패한다.
 *
 * 결과는 앱 외부 파일 폴더의 recognition-report/ 에 report.md, report.json 으로 남기고,
 * logcat 태그 GDB_REPORT 로도 찍는다.
 *
 * 실행 인자(-e 이름 값):
 *  - cases: 돌릴 장면의 파일 이름 앞부분을 쉼표로. 예) "048,067,101". 비우면 전부.
 *  - dump: OCR 에 넣은 그림을 recognition-report/ocr/ 에 남길 범위. fail(기본, 틀린 장면만)
 *    / all / none. 장면마다 폴더 하나, 그림마다 'NN_x_y_wxh.png', 읽은 글자는 trace.txt.
 */
@RunWith(AndroidJUnit4::class)
class RecognitionReportTest {

    private data class CaseResult(
        val file: String,
        val kind: String,
        val device: String,
        val checks: Map<String, Boolean>,
        val detail: String,
        val millis: Long,
        /** 이 장면에서 OCR 을 돌린 횟수. 기기와 상관없는 속도 지표다. */
        val ocrCalls: Int = 0,
        /** 획득 장면에서 맞힌 기프트를 한 번 읽기로 확정했는지(null 이면 해당 없음) */
        val oneRead: Boolean? = null
    )

    @Test
    fun recognitionReport() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val testAssets = inst.context.assets
        val target = inst.targetContext

        val labels = JSONObject(
            testAssets.open("testdata/labels.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        )
        val args = InstrumentationRegistry.getArguments()
        val only = args.getString("cases").orEmpty()
            .split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        val dumpMode = args.getString("dump")?.trim()?.lowercase().takeUnless { it.isNullOrEmpty() } ?: "fail"
        val allCases = labels.getJSONArray("cases")
        val cases = JSONArray()
        for (i in 0 until allCases.length()) {
            val c = allCases.getJSONObject(i)
            if (only.isEmpty() || only.any { c.getString("file").startsWith(it) }) cases.put(c)
        }
        assertTrue("테스트 자료가 없습니다 (cases=${only.joinToString(",")})", cases.length() > 0)
        val outDir = File(target.getExternalFilesDir(null), "recognition-report").apply {
            deleteRecursively(); mkdirs()
        }
        val dumpDir = File(outDir, "ocr")

        val repo = PackRepository(target).also { it.ensureDefaultFilesAndLoad() }
        val analyzer = ScreenAnalyzer(repo)
        val packs = repo.getAllPacks()
        val packIdByName = packs.associate { it.packName to it.packId }
        val packNameById = packs.associate { it.packId to it.packName }
        // 테마팩 고유가 아닌 기프트('g<게임 id>')까지. 앱이 기록하는 범위와 같다.
        val allGifts = repo.allGiftsForNameMatch()
        val giftIdByName = allGifts.associate { it.name to it.id }
        val giftNameById = allGifts.associate { it.id to it.name }

        val results = mutableListOf<CaseResult>()
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val file = c.getString("file")
            val bmp = testAssets.open("testdata/images/$file").use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                })
            } ?: error("그림을 열 수 없습니다: $file")

            val ctxPack = c.optString("ctx_pack", "").takeIf { it.isNotEmpty() }?.let { packIdByName[it] }
            val ctxFloor = c.optInt("ctx_floor", -1).takeIf { it > 0 }
            val trace = mutableListOf<String>()
            analyzer.ocrTrace = trace
            // OCR 에 넣은 그림. 원본은 곧 해제되니 복사해 두고, PNG 저장은 시간을 잰 뒤에 한다.
            val inputs = mutableListOf<Pair<String, Bitmap>>()
            analyzer.ocrInputHook = null
            if (dumpMode != "none") analyzer.ocrInputHook = { rect, input, text ->
                val n = inputs.size + 1
                input.copy(Bitmap.Config.ARGB_8888, false)?.let { copy ->
                    inputs += "%02d_%d_%d_%dx%d|%s".format(n, rect.left, rect.top, rect.width(), rect.height(),
                        text.replace("\n", "/")) to copy
                }
            }
            val t0 = SystemClock.elapsedRealtime()
            val r = runBlocking {
                analyzer.analyzeFrame(
                    frame = bmp, safeLeft = 0, safeRight = 0,
                    // 앱은 판이 시작된 뒤(층·팩·보유 기프트 중 하나라도 있으면)에만
                    // 이벤트·노드·전투 결과 화면을 검사한다. 장면마다 그 상태를 맞춰 준다.
                    skipObsCheck = c.optBoolean("in_dungeon", true),
                    currentPackId = ctxPack, currentFloor = ctxFloor,
                    difficulty = Difficulty.UNKNOWN,
                    // 진단에서 뽑은 움직이는 프레임(전투·컷신, 열리는 팝업)은 앱처럼 움직이는 중으로 본다
                    frameMoving = c.optBoolean("moving", false)
                )
            }
            val ms = SystemClock.elapsedRealtime() - t0
            bmp.recycle()

            val checks = linkedMapOf<String, Boolean>()
            val notes = mutableListOf<String>()
            val got = r.screen.name
            c.optJSONArray("screen")?.let { arr ->
                val ok = (0 until arr.length()).any { arr.getString(it) == got }
                checks["screen"] = ok
                if (!ok) notes += "화면 ${got} (정답 ${arr.join("/")})"
            }
            c.optJSONArray("screen_not")?.let { arr ->
                val ok = (0 until arr.length()).none { arr.getString(it) == got }
                checks["screen_not"] = ok
                if (!ok) notes += "나오면 안 되는 화면 ${got}"
            }
            if (c.has("floor")) {
                val ok = r.detectedFloor == c.getInt("floor")
                checks["floor"] = ok
                if (!ok) notes += "층 ${r.detectedFloor} (정답 ${c.getInt("floor")})"
            }
            if (c.has("pack")) {
                val want = packIdByName[c.getString("pack")]
                val ok = want != null && r.detectedPackId == want
                checks["pack"] = ok
                if (!ok) notes += "팩 ${packNameById[r.detectedPackId] ?: r.detectedPackId} (정답 ${c.getString("pack")})"
            }
            c.optJSONArray("packs")?.let { arr ->
                val want = (0 until arr.length()).mapNotNull { packIdByName[arr.getString(it)] }.toSet()
                val seen = r.visiblePackSlots.map { it.packId }.toSet()
                val ok = want.isNotEmpty() && seen == want
                checks["packs"] = ok
                if (!ok) {
                    val missed = (want - seen).map { packNameById[it] }
                    val extra = (seen - want).map { packNameById[it] ?: it }
                    notes += "팩 칸 놓침 $missed 잘못 $extra"
                }
            }
            if (c.has("acquire")) {
                val name = c.getString("acquire")
                val want = giftIdByName[name]
                val gotNames = r.newlyAcquiredGiftIds.map { giftNameById[it] ?: it }
                if (want == null) {
                    // 팩 기프트가 아니거나 아무것도 얻지 않는 장면: 무엇도 잡으면 안 된다
                    val ok = r.newlyAcquiredGiftIds.isEmpty()
                    checks["acquire_none"] = ok
                    if (!ok) notes += "잘못 잡음 $gotNames"
                } else {
                    val ok = want in r.newlyAcquiredGiftIds
                    checks["acquire"] = ok
                    // 이름과 똑같이 읽어 한 장으로 확정하는지(두 번째 읽기를 기다리지 않는지)
                    if (c.optBoolean("exact", false)) {
                        val exact = want in r.exactGiftIds
                        checks["acquire_exact"] = exact
                        if (ok && !exact) notes += "맞혔지만 이름과 똑같이는 못 읽음"
                    }
                    val extra = gotNames.filter { it != name }
                    if (!ok) notes += "놓침 '$name'" + if (gotNames.isNotEmpty()) " 대신 $gotNames" else ""
                    if (extra.isNotEmpty()) {
                        checks["acquire_extra"] = false
                        if (ok) notes += "덤으로 잘못 잡음 $extra"
                    }
                }
            }
            if (c.has("owned_include")) {
                val name = c.getString("owned_include")
                val want = giftIdByName[name]
                if (want != null) {
                    val ok = want in r.newlyAcquiredGiftIds
                    checks["owned_include"] = ok
                    if (!ok) notes += "보유 목록에서 '$name' 놓침 (읽은 것 ${r.newlyAcquiredGiftIds.map { giftNameById[it] ?: it }})"
                }
            }
            // 보유 목록에 없는 팩의 기프트를 보유로 잡으면 틀림(아이콘 오대조).
            if (c.has("owned_exclude_pack")) {
                val pack = packs.firstOrNull { it.packName == c.getString("owned_exclude_pack") }
                if (pack != null) {
                    val packIds = pack.gifts.map { it.id }.toSet()
                    val wrong = r.newlyAcquiredGiftIds.filter { it in packIds }
                    checks["owned_exclude"] = wrong.isEmpty()
                    if (wrong.isNotEmpty()) notes += "보유 목록에 없는 '${pack.packName}' 기프트를 잡음 ${wrong.map { giftNameById[it] ?: it }}"
                }
            }
            analyzer.ocrTrace = null
            analyzer.ocrInputHook = null
            val failed = checks.values.any { !it }
            if (inputs.isNotEmpty() && (dumpMode == "all" || (dumpMode == "fail" && failed))) {
                val dir = File(dumpDir, file.substringBeforeLast('.') + "-" + c.getString("kind")).apply { mkdirs() }
                val lines = inputs.map { (key, bmp) ->
                    val name = key.substringBefore('|')
                    File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    "$name: '${key.substringAfter('|')}'"
                }
                File(dir, "trace.txt").writeText(
                    (listOf("# ${file} (${c.getString("kind")}) ${if (failed) "틀림" else "통과"}") + lines)
                        .joinToString("\n", postfix = "\n"), Charsets.UTF_8
                )
            }
            inputs.forEach { it.second.recycle() }
            // 한 번 읽기로 확정했는지. 예전 코드에는 이 값이 없어 리플렉션으로 읽는다
            // (바꾸기 전 코드에서도 같은 성적표를 돌려 비교하려고).
            val acquiredWant = c.optString("acquire", "").let { giftIdByName[it] }
            val oneRead: Boolean? = if (acquiredWant != null && acquiredWant in r.newlyAcquiredGiftIds) {
                val exact = runCatching {
                    r.javaClass.getMethod("getExactGiftIds").invoke(r) as? Set<*>
                }.getOrNull()
                exact?.contains(acquiredWant) ?: false
            } else null
            // 틀린 장면만 OCR 원문을 붙인다. 어디서 무엇을 잘못 읽었는지 보려고.
            val ocr = if (checks.values.any { !it }) " · OCR: " + trace.joinToString(" | ").take(3000) else ""
            val detail = (notes + listOf("[${r.debugSummary.take(300)}]")).joinToString(" · ") + ocr
            // OCR 횟수는 ML Kit 을 실제로 부른 횟수다(여러 칸을 한 장에 묶어 읽으면 1번).
            results += CaseResult(file, c.getString("kind"), c.getString("device"), checks, detail, ms, r.ocrCalls, oneRead)
            // 신뢰도 측정: 기프트 이름을 읽는 장면은 OCR 마다 글자와 ML Kit 신뢰도를 남긴다
            if (c.getString("kind") in setOf("acquire", "owned", "none", "event")) {
                val ok = checks.values.all { it }
                val want = c.optString("acquire", c.optJSONArray("owned_include")?.join("/") ?: "")
                val got = r.newlyAcquiredGiftIds.joinToString("/") { giftNameById[it] ?: it }
                Log.i("GDB_REPORT", "CONF|$file|${if (ok) "통과" else "틀림"}|정답=$want|잡음=$got|${r.debugSummary.take(60)}")
                trace.filter { "conf=" in it }.forEach { Log.i("GDB_REPORT", "CONF|$file|  $it".take(400)) }
            }
        }

        val baseline = runCatching {
            JSONObject(testAssets.open("testdata/speed_baseline.json").bufferedReader(Charsets.UTF_8).use { it.readText() })
        }.getOrNull()
        val md = buildReport(results, baseline, only)
        val json = JSONObject().apply {
            put("cases", JSONArray().apply {
                results.forEach { r ->
                    put(JSONObject().apply {
                        put("file", r.file); put("kind", r.kind); put("device", r.device)
                        put("ms", r.millis); put("detail", r.detail)
                        put("checks", JSONObject(r.checks as Map<*, *>))
                    })
                }
            })
        }
        File(outDir, "report.md").writeText(md, Charsets.UTF_8)
        File(outDir, "report.json").writeText(json.toString(1), Charsets.UTF_8)
        md.lines().forEach { Log.i(TAG, it) }
        Log.i(TAG, "saved to ${outDir.absolutePath}")
    }

    private fun buildReport(results: List<CaseResult>, baseline: JSONObject?, subset: List<String>): String {
        fun pct(ok: Int, n: Int) = if (n == 0) "-" else "${ok * 100 / n}% ($ok/$n)"
        val sb = StringBuilder()
        sb.appendLine("# 인식 성적표")
        sb.appendLine()
        if (subset.isNotEmpty()) {
            sb.appendLine("> 일부 장면만 돌림: ${subset.joinToString(", ")}. 전체 정답률과 비교하지 말 것.")
            sb.appendLine()
        }
        val allChecks = results.flatMap { it.checks.values }
        sb.appendLine("- 장면 ${results.size}장, 검사 ${allChecks.size}개, 통과 ${pct(allChecks.count { it }, allChecks.size)}")
        sb.appendLine("- 한 장 분석 시간: 평균 ${results.map { it.millis }.average().toLong()}ms, 최대 ${results.maxOf { it.millis }}ms")
        sb.appendLine()
        sb.appendLine("## 검사별")
        sb.appendLine()
        sb.appendLine("| 검사 | 전체 | 폰 | 폴드 |")
        sb.appendLine("|---|---|---|---|")
        val keys = results.flatMap { it.checks.keys }.distinct()
        for (k in keys) {
            fun row(dev: String?): String {
                val v = results.filter { dev == null || it.device == dev }.mapNotNull { it.checks[k] }
                return pct(v.count { it }, v.size)
            }
            sb.appendLine("| ${LABEL[k] ?: k} | ${row(null)} | ${row("phone")} | ${row("fold")} |")
        }
        sb.appendLine()
        sb.appendLine("## 화면 종류별 (모든 검사 통과한 장면)")
        sb.appendLine()
        sb.appendLine("| 종류 | 통과 |")
        sb.appendLine("|---|---|")
        results.groupBy { it.kind }.toSortedMap().forEach { (k, v) ->
            sb.appendLine("| $k | ${pct(v.count { r -> r.checks.values.all { it } }, v.size)} |")
        }
        sb.appendLine()
        appendSpeed(sb, results, baseline)
        sb.appendLine("## 틀린 장면")
        sb.appendLine()
        val fails = results.filter { r -> r.checks.values.any { !it } }
        if (fails.isEmpty()) sb.appendLine("없음")
        fails.forEach { sb.appendLine("- `${it.file}` ${it.detail}") }
        return sb.toString()
    }

    /**
     * 속도. 에뮬레이터(소프트웨어 렌더링, x86)의 시간은 휴대폰과 수십 배 달라 참고만 한다.
     * 기기와 상관없는 지표 두 가지를 본다.
     *  - 장면당 OCR 횟수: 휴대폰에서 시간의 대부분이 OCR 이다
     *  - 획득을 한 번 읽기로 확정한 비율: 아니면 다음 프레임(0.2초+분석 시간)을 더 기다린다
     * testdata/speed_baseline.json 이 있으면 그 값과 나란히 보인다.
     */
    private fun appendSpeed(sb: StringBuilder, results: List<CaseResult>, baseline: JSONObject?) {
        val byKind = results.groupBy { it.kind }.toSortedMap()
        val acq = results.filter { it.kind == "acquire" }
        val acqOcr = if (acq.isEmpty()) 0.0 else acq.map { it.ocrCalls }.average()
        val reads = acq.mapNotNull { it.oneRead }
        val oneReadPct = if (reads.isEmpty()) 0 else reads.count { it } * 100 / reads.size
        val base = baseline?.optJSONObject("kinds")
        fun fmt(v: Double) = "%.1f".format(v)
        fun vs(now: Double, key: String): String {
            val b = base?.optJSONObject(key)?.optDouble("ocr", Double.NaN) ?: Double.NaN
            return if (b.isNaN()) "" else " (기준 ${fmt(b)})"
        }
        sb.appendLine("## 속도")
        sb.appendLine()
        sb.appendLine("- 획득 팝업 장면당 OCR: 평균 ${fmt(acqOcr)}번${vs(acqOcr, "acquire")}, 최대 ${acq.maxOfOrNull { it.ocrCalls } ?: 0}번")
        val baseOne = baseline?.optInt("one_read_pct", -1) ?: -1
        sb.appendLine("- 획득을 한 번 읽기로 확정: ${reads.count { it }}/${reads.size} ($oneReadPct%)" +
            if (baseOne >= 0) " (기준 $baseOne%)" else "")
        sb.appendLine("- 에뮬레이터 시간(참고, 휴대폰 아님): 획득 장면 평균 ${acq.map { it.millis }.average().toLong()}ms")
        sb.appendLine()
        sb.appendLine("| 종류 | 장면 | OCR 평균 | 기준 | 에뮬레이터 ms |")
        sb.appendLine("|---|---|---|---|---|")
        val kindsJson = JSONObject()
        byKind.forEach { (k, v) ->
            val avg = v.map { it.ocrCalls }.average()
            val b = base?.optJSONObject(k)?.optDouble("ocr", Double.NaN) ?: Double.NaN
            sb.appendLine("| $k | ${v.size} | ${fmt(avg)} | ${if (b.isNaN()) "-" else fmt(b)} | ${v.map { it.millis }.average().toLong()} |")
            kindsJson.put(k, JSONObject().put("ocr", (avg * 10).toLong() / 10.0).put("n", v.size))
        }
        sb.appendLine()
        // 기준을 새로 잡을 때 이 줄을 testdata/speed_baseline.json 으로 옮긴다
        sb.appendLine("SPEED_JSON " + JSONObject().put("kinds", kindsJson).put("one_read_pct", oneReadPct).toString())
        sb.appendLine()
    }

    companion object {
        private const val TAG = "GDB_REPORT"
        private val LABEL = mapOf(
            "screen" to "화면 판정",
            "screen_not" to "엉뚱한 화면 아님",
            "floor" to "층",
            "pack" to "현재 팩",
            "packs" to "팩 선택 칸",
            "acquire" to "획득 기프트 맞힘",
            "acquire_exact" to "획득 이름 똑같이 읽음",
            "acquire_none" to "획득 아닌데 안 잡음",
            "acquire_extra" to "엉뚱한 기프트 안 섞임",
            "owned_include" to "보유 목록에서 찾음",
            "owned_exclude" to "보유 목록 오대조 없음"
        )
    }
}

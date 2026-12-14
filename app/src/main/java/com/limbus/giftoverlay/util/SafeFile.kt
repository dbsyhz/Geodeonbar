package com.limbus.giftoverlay.util

import java.io.File
import java.io.FileOutputStream

/**
 * 저장 파일을 깨지지 않게 쓰고, 못 읽는 파일은 덮어쓰기 전에 떼어 둔다.
 *
 * 예전에는 run_records.json·routes.json 을 writeText 로 바로 덮어썼다. 쓰는 도중에
 * 앱이 죽으면 반쯤 쓴 파일이 남고, 다음에 읽을 때 파싱이 실패해 빈 목록이 되며,
 * 그다음 저장이 그 빈 목록으로 파일을 덮어 기록 50판이 통째로 사라졌다.
 */
object SafeFile {

    /** 같은 폴더의 임시 파일에 다 쓰고 디스크에 내린 뒤 이름을 바꿔 한 번에 갈아 끼운다. */
    fun writeText(target: File, text: String) {
        val dir = target.absoluteFile.parentFile
        if (dir != null && !dir.exists()) dir.mkdirs()
        val tmp = File(dir, target.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw java.io.IOException("rename failed: ${target.name}")
        }
    }

    /**
     * 파일을 읽어 parse 한다. 파일이 있는데 못 읽으면 '<이름>.broken-<시각>' 으로 옮겨
     * 다음 저장이 덮어쓰지 못하게 하고 null 을 돌려준다. 없으면 null.
     */
    fun <T : Any> readOrQuarantine(file: File, parse: (String) -> T?): T? {
        if (!file.exists()) return null
        val parsed = runCatching { parse(file.readText(Charsets.UTF_8)) }.getOrNull()
        if (parsed == null) {
            runCatching {
                file.renameTo(File(file.parentFile, "${file.name}.broken-${System.currentTimeMillis()}"))
            }
        }
        return parsed
    }
}

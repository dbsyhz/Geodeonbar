package com.limbus.giftoverlay.preview

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.limbus.giftoverlay.R

/**
 * 하이브리드 UI 킷 미리보기.
 *
 * 실제 기능은 하나도 붙이지 않는다. 9-patch 가 늘어나는 모양, 눌림 상태, 폰트,
 * 여백이 기기에서 어떻게 보이는지만 확인하기 위한 화면이다.
 * 기존 화면과 리소스는 건드리지 않았고, 여기서 쓰는 리소스는 전부 새 파일이다.
 */
class HybridPreviewActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_hybrid_preview)

        val main = findViewById<View>(R.id.hybTabMain)
        val records = findViewById<View>(R.id.hybTabRecords)
        // 탭 배경이 바뀌는 느낌만 확인한다
        main.setOnClickListener {
            main.setBackgroundResource(R.drawable.sel_nav_tab_active)
            records.setBackgroundResource(R.drawable.sel_nav_tab_idle)
        }
        records.setOnClickListener {
            main.setBackgroundResource(R.drawable.sel_nav_tab_idle)
            records.setBackgroundResource(R.drawable.sel_nav_tab_active)
        }
    }
}

package com.limbus.giftoverlay.records

import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.limbus.giftoverlay.R
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.model.RunRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RunRecordAdapter(
    private val packRepository: PackRepository,
    private val scope: CoroutineScope,
    private val onClick: (RunRecord) -> Unit,
    private val onLongClick: (RunRecord) -> Unit
) : RecyclerView.Adapter<RunRecordAdapter.VH>() {

    private var items: List<RunRecord> = emptyList()
    private val dateFormat = SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA)

    fun submit(records: List<RunRecord>) {
        items = records
        notifyDataSetChanged()
    }

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.tvRecordTitle)
        val time: TextView = view.findViewById(R.id.tvRecordTime)
        val sub: TextView = view.findViewById(R.id.tvRecordSub)
        val strip: LinearLayout = view.findViewById(R.id.packStrip)
        val packScroll: HorizontalScrollView = view.findViewById(R.id.packScroll)
        val delete: ImageView = view.findViewById(R.id.btnDeleteRecord)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_run_record, parent, false)
        val lp = RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = (parent.resources.displayMetrics.density * 10).toInt()
        view.layoutParams = lp
        return VH(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val record = items[position]
        val ctx = holder.itemView.context
        val density = ctx.resources.displayMetrics.density

        holder.title.text = record.title
        holder.time.text = RunRecord.formatElapsed(record.elapsedMs)

        val state = if (record.cleared) "클리어" else "중단됨"
        holder.sub.text = "$state · 기프트 ${record.totalGiftCount()}개 · " +
            dateFormat.format(Date(record.startedAtEpochMs))

        // 팩 띠는 가로 스크롤이라 그 위를 누르면 행까지 눌림이 가지 않는다.
        // 띠와 그 안쪽에도 같은 동작을 달아 어디를 눌러도 들어가게 한다.
        val open = View.OnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            onClick(record)
        }
        val remove = View.OnLongClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onLongClick(record)
            true
        }
        for (v in arrayOf(holder.itemView, holder.packScroll, holder.strip)) {
            v.setOnClickListener(open)
            v.setOnLongClickListener(remove)
        }
        holder.delete.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            onLongClick(record)
        }

        // 팩 커버는 195x360 세로 비율이다. 그 비율을 유지한 작은 썸네일로 줄 세운다.
        val thumbH = (density * 35f).toInt()
        val thumbW = (thumbH * 195f / 360f).toInt()
        holder.strip.removeAllViews()

        // 재활용된 뷰에 엉뚱한 이미지가 들어가지 않도록 토큰으로 막는다
        val token = record.id
        holder.itemView.tag = token

        for (entry in record.floorsInOrder()) {
            val iv = ImageView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(thumbW, thumbH).also {
                    it.marginEnd = (density * 4f).toInt()
                }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(0xFF1E1E26.toInt())
                contentDescription = "${entry.floor}층"
                setOnClickListener(open)
                setOnLongClickListener(remove)
            }
            holder.strip.addView(iv)

            val packId = entry.packId ?: continue
            scope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    packRepository.getPackById(packId)?.let { packRepository.loadPackImage(it) }
                }
                if (holder.itemView.tag == token && bmp != null) {
                    iv.setImageBitmap(bmp)
                }
            }
        }
    }
}

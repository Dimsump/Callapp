package com.example.call.admin

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.Switch
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.call.AutoCallSchedule
import com.example.call.R
import java.util.Calendar

class AutoCallScheduleAdapter(
    private val onToggle: (AutoCallSchedule, Boolean) -> Unit,
    private val onEdit: (AutoCallSchedule) -> Unit,
    private val onDelete: (AutoCallSchedule) -> Unit
) : RecyclerView.Adapter<AutoCallScheduleAdapter.ViewHolder>() {

    private var items: List<AutoCallSchedule> = emptyList()

    fun submitList(newItems: List<AutoCallSchedule>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_auto_call_schedule, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val tvTitle: TextView = view.findViewById(R.id.tv_schedule_title)
        private val tvSubtitle: TextView = view.findViewById(R.id.tv_schedule_subtitle)
        private val tvState: TextView = view.findViewById(R.id.tv_schedule_state)
        private val switchEnabled: Switch = view.findViewById(R.id.switch_schedule_enabled)
        private val btnEdit: ImageButton = view.findViewById(R.id.btn_edit_schedule)
        private val btnDelete: ImageButton = view.findViewById(R.id.btn_delete_schedule)

        fun bind(item: AutoCallSchedule) {
            tvTitle.text = "${item.startTime} - ${item.endTime}"
            tvSubtitle.text = buildSubtitle(item)
            tvState.text = when {
                item.enabled -> "Đang áp dụng"
                item.scheduleEnabled -> "Đang chờ đến giờ"
                else -> "Đang tắt"
            }
            switchEnabled.setOnCheckedChangeListener(null)
            switchEnabled.isChecked = item.scheduleEnabled
            switchEnabled.setOnCheckedChangeListener { _, checked ->
                onToggle(item, checked)
            }
            btnEdit.setOnClickListener { onEdit(item) }
            btnDelete.setOnClickListener { onDelete(item) }
        }

        private fun buildSubtitle(item: AutoCallSchedule): String {
            val scopeText = when (item.scope) {
                "system" -> "Toàn hệ thống"
                "all_groups" -> "Tất cả nhóm"
                "specific_group" -> "Nhóm ${item.targetGroupId}"
                else -> item.scope
            }
            val isEveryDay = item.runOnDate.isNotEmpty() || item.daysOfWeek.toSet().containsAll(
                setOf(
                    Calendar.MONDAY,
                    Calendar.TUESDAY,
                    Calendar.WEDNESDAY,
                    Calendar.THURSDAY,
                    Calendar.FRIDAY,
                    Calendar.SATURDAY,
                    Calendar.SUNDAY
                )
            )
            val dateText = if (isEveryDay) {
                "Mỗi ngày"
            } else {
                item.daysOfWeek.mapNotNull {
                    when (it) {
                        Calendar.MONDAY -> "T2"
                        Calendar.TUESDAY -> "T3"
                        Calendar.WEDNESDAY -> "T4"
                        Calendar.THURSDAY -> "T5"
                        Calendar.FRIDAY -> "T6"
                        Calendar.SATURDAY -> "T7"
                        Calendar.SUNDAY -> "CN"
                        else -> null
                    }
                }.joinToString(", ")
            }
            return "$scopeText | $dateText"
        }
    }
}

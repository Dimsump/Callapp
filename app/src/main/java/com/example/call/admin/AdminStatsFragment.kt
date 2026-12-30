package com.example.call.admin

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.call.AuthRepository
import com.example.call.repository.DataListenerRegistration
import com.example.call.models.CallStat
import com.example.call.R

class AdminStatsFragment : Fragment() {

    private lateinit var repo: AuthRepository
    private var statsListener: DataListenerRegistration? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        val view = inflater.inflate(R.layout.fragment_admin_stats, container, false)
        repo = AuthRepository.getInstance(requireContext())

        // Adapter and RecyclerView moved to AdminStatsDetailDialog
        val tvFilterActive = view.findViewById<android.widget.TextView>(R.id.tv_filter_active_summary)
        val btnOpenFilter = view.findViewById<android.widget.Button>(R.id.btn_open_filter)

        // Date format helper
        val dateOnlyFmt = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.getDefault())
        fun setSimpleDateText(ts: Long): String {
            return if (ts <= 0L) "" else dateOnlyFmt.format(java.util.Date(ts))
        }

        // State
        var currentFrom: Long = 0L
        var currentTo: Long = 0L

        val llSummaryCards = view.findViewById<View>(R.id.ll_stats_summary_cards)
        val tvSummaryTotalCalls = view.findViewById<android.widget.TextView>(R.id.tv_summary_total_calls)
        val tvSummaryTotalDuration = view.findViewById<android.widget.TextView>(R.id.tv_summary_total_duration)
        val tvSummaryAvgDuration = view.findViewById<android.widget.TextView>(R.id.tv_summary_avg_duration)
        
        val chartCalls = view.findViewById<com.example.call.admin.BarChartView>(R.id.chart_calls)
        val chartTotalDuration = view.findViewById<com.example.call.admin.BarChartView>(R.id.chart_total_duration)
        val chartAvgDuration = view.findViewById<com.example.call.admin.BarChartView>(R.id.chart_avg_duration)
        
        val btnToggleDetails = view.findViewById<android.widget.Button>(R.id.btn_toggle_details)
        
        btnToggleDetails.setOnClickListener {
            parentFragmentManager.beginTransaction()
                .replace(R.id.admin_container, AdminStatsDetailFragment())
                .addToBackStack(null)
                .commit()
        }

        fun updateSummaryCards(list: List<CallStat>) {
            if (list.isEmpty()) {
                llSummaryCards.visibility = View.GONE
                btnToggleDetails.visibility = View.GONE
                return
            }
            llSummaryCards.visibility = View.VISIBLE
            btnToggleDetails.visibility = View.VISIBLE
            btnToggleDetails.text = "Xem chi tiết danh sách"
            
            val totalCalls = list.size
            var totalDurationSec = 0L
            var missedCalls = 0
            
            for (stat in list) {
                if (stat.endTs > stat.startTs) {
                    val duration = (stat.endTs - stat.startTs) / 1000
                    if (duration > 0) totalDurationSec += duration else missedCalls++
                } else missedCalls++
            }
            
            val answeredCalls = totalCalls - missedCalls
            val avgDurationSec = if (answeredCalls > 0) (totalDurationSec / answeredCalls) else 0L
            
            tvSummaryTotalCalls.text = "Tổng số cuộc gọi: $totalCalls (Thành công: $answeredCalls, Nhỡ: $missedCalls)"
            
            fun formatDuration(seconds: Long): String {
                if (seconds < 60) return "${seconds}s"
                val m = seconds / 60
                val s = seconds % 60
                if (m < 60) return "${m}phút ${s}giây"
                val h = m / 60
                val remM = m % 60
                return "${h}giờ ${remM}phút ${s}giây"
            }
            tvSummaryTotalDuration.text = "Tổng thời lượng: " + formatDuration(totalDurationSec)
            tvSummaryAvgDuration.text = "Thời lượng trung bình: " + formatDuration(avgDurationSec)
            
            // Build charts data
            val delta = currentTo - currentFrom
            val groupingType = when {
                delta <= 24L * 60 * 60 * 1000L -> 1 // Hour
                delta <= 32L * 24 * 60 * 60 * 1000L -> 2 // Day
                else -> 3 // Month
            }

            val mapGroups = java.util.TreeMap<Long, MutableList<CallStat>>()
            for (stat in list) {
                val cal = java.util.Calendar.getInstance()
                cal.timeInMillis = stat.startTs
                when (groupingType) {
                    1 -> { cal.set(java.util.Calendar.MINUTE, 0); cal.set(java.util.Calendar.SECOND, 0); cal.set(java.util.Calendar.MILLISECOND, 0) }
                    2 -> { cal.set(java.util.Calendar.HOUR_OF_DAY, 0); cal.set(java.util.Calendar.MINUTE, 0); cal.set(java.util.Calendar.SECOND, 0); cal.set(java.util.Calendar.MILLISECOND, 0) }
                    3 -> { cal.set(java.util.Calendar.DAY_OF_MONTH, 1); cal.set(java.util.Calendar.HOUR_OF_DAY, 0); cal.set(java.util.Calendar.MINUTE, 0); cal.set(java.util.Calendar.SECOND, 0); cal.set(java.util.Calendar.MILLISECOND, 0) }
                }
                val k = cal.timeInMillis
                if (!mapGroups.containsKey(k)) mapGroups[k] = mutableListOf()
                mapGroups[k]?.add(stat)
            }

            val callsData = mutableListOf<com.example.call.admin.BarChartView.BarData>()
            val durData = mutableListOf<com.example.call.admin.BarChartView.BarData>()
            val avgData = mutableListOf<com.example.call.admin.BarChartView.BarData>()

            val fmtHour = java.text.SimpleDateFormat("HH:00", java.util.Locale.getDefault())
            val fmtDay = java.text.SimpleDateFormat("dd/MM", java.util.Locale.getDefault())
            val fmtMonth = java.text.SimpleDateFormat("MM/yy", java.util.Locale.getDefault())

            for ((k, v) in mapGroups) {
                val label = when (groupingType) {
                    1 -> fmtHour.format(java.util.Date(k))
                    2 -> fmtDay.format(java.util.Date(k))
                    else -> fmtMonth.format(java.util.Date(k))
                }
                
                var succ = 0
                var miss = 0
                var totDur = 0L
                for (s in v) {
                    if (s.endTs > s.startTs) {
                        val d = (s.endTs - s.startTs)/1000
                        if (d > 0) {
                            succ++
                            totDur += d
                        } else miss++
                    } else miss++
                }
                val avgDur = if (succ > 0) totDur.toFloat() / succ else 0f
                
                val cSucc = android.graphics.Color.parseColor("#16A34A")
                val cMiss = android.graphics.Color.parseColor("#EF4444")
                val cDur = android.graphics.Color.parseColor("#3B82F6")
                val cAvg = android.graphics.Color.parseColor("#F59E0B")
                
                callsData.add(com.example.call.admin.BarChartView.BarData(label, listOf(succ.toFloat(), miss.toFloat()), listOf(cSucc, cMiss)))
                durData.add(com.example.call.admin.BarChartView.BarData(label, listOf(totDur.toFloat()), listOf(cDur)))
                avgData.add(com.example.call.admin.BarChartView.BarData(label, listOf(avgDur), listOf(cAvg)))
            }

            chartCalls.stacked = true
            chartCalls.setData(callsData)
            
            chartTotalDuration.stacked = false
            chartTotalDuration.setData(durData)
            
            chartAvgDuration.stacked = false
            chartAvgDuration.setData(avgData)
        }

        fun applyRange(fromTs: Long, toTs: Long) {
            currentFrom = fromTs
            currentTo = toTs
            if (fromTs > 0L && toTs > 0L) {
                tvFilterActive.text = "Hiển thị: ${dateOnlyFmt.format(java.util.Date(fromTs))} - ${dateOnlyFmt.format(java.util.Date(toTs))}"
                tvFilterActive.visibility = android.view.View.VISIBLE
            } else {
                tvFilterActive.text = ""
                tvFilterActive.visibility = android.view.View.GONE
            }

            // Query filtered data directly from DB (Firestore/Supabase):
            repo.getCallStatsRange(fromTs, toTs) { list ->
                activity?.runOnUiThread {
                    val viewModel = androidx.lifecycle.ViewModelProvider(requireActivity()).get(AdminViewModel::class.java)
                    viewModel.currentStatsList = list
                    updateSummaryCards(list)
                }
            }
        }

        fun pickDate(initialTs: Long, onPicked: (Long) -> Unit) {
            val c = java.util.Calendar.getInstance(); if (initialTs > 0L) c.timeInMillis = initialTs
            val dp = android.app.DatePickerDialog(requireContext(), { _, y, m, d ->
                val cal = java.util.Calendar.getInstance(); cal.set(y, m, d, 0, 0, 0); cal.set(java.util.Calendar.MILLISECOND, 0)
                onPicked(cal.timeInMillis)
            }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH))
            
            // Giới hạn không cho phép chọn ngày cũ hơn 1 năm
            val oneYearAgo = java.util.Calendar.getInstance()
            oneYearAgo.add(java.util.Calendar.DAY_OF_YEAR, -365)
            dp.datePicker.minDate = oneYearAgo.timeInMillis
            // Cũng có thể giới hạn maxDate là ngày hiện tại cho logic thống kê
            dp.datePicker.maxDate = System.currentTimeMillis()
            
            dp.show()
        }

        fun showFilterDialog() {
            val dialogView = layoutInflater.inflate(R.layout.dialog_filter_stats, null)
            val spinner = dialogView.findViewById<android.widget.Spinner>(R.id.spinner_filter_presets)
            val btnApply = dialogView.findViewById<android.widget.Button>(R.id.btn_apply_filter)
            val tvFrom = dialogView.findViewById<android.widget.TextView>(R.id.tv_filter_from)
            val tvTo = dialogView.findViewById<android.widget.TextView>(R.id.tv_filter_to)
            val tvSummary = dialogView.findViewById<android.widget.TextView>(R.id.tv_filter_summary)

            val presets = listOf("Mỗi ngày", "7 ngày", "Tháng này", "Năm này", "Tùy chọn")
            val adapterSpinner = android.widget.ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, presets)
            adapterSpinner.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            spinner.adapter = adapterSpinner

            fun setDateTextDialog(tv: android.widget.TextView, ts: Long) {
                tv.text = if (ts <= 0L) if (tv.id==R.id.tv_filter_from) "Từ: --/--/----" else "Đến: --/--/----"
                    else "${if (tv.id==R.id.tv_filter_from) "Từ: " else "Đến: "}${dateOnlyFmt.format(java.util.Date(ts))}"
            }

            spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    val now = java.util.Calendar.getInstance()
                    when (position) {
                        0 -> { // Mỗi ngày
                            now.set(java.util.Calendar.HOUR_OF_DAY, 0); now.set(java.util.Calendar.MINUTE, 0); now.set(java.util.Calendar.SECOND, 0); now.set(java.util.Calendar.MILLISECOND, 0)
                            val from = now.timeInMillis
                            now.set(java.util.Calendar.HOUR_OF_DAY, 23); now.set(java.util.Calendar.MINUTE, 59); now.set(java.util.Calendar.SECOND, 59); now.set(java.util.Calendar.MILLISECOND, 999)
                            val to = now.timeInMillis
                            currentFrom = from; currentTo = to
                            setDateTextDialog(tvFrom, from); setDateTextDialog(tvTo, to)
                            tvSummary.text = "Hiển thị: ${dateOnlyFmt.format(java.util.Date(from))} - ${dateOnlyFmt.format(java.util.Date(to))}"
                        }
                        1 -> { // 7 days
                            val end = java.util.Calendar.getInstance()
                            end.set(java.util.Calendar.HOUR_OF_DAY, 23); end.set(java.util.Calendar.MINUTE, 59); end.set(java.util.Calendar.SECOND, 59); end.set(java.util.Calendar.MILLISECOND, 999)
                            val start = java.util.Calendar.getInstance(); start.add(java.util.Calendar.DAY_OF_MONTH, -6); start.set(java.util.Calendar.HOUR_OF_DAY, 0); start.set(java.util.Calendar.MINUTE, 0); start.set(java.util.Calendar.SECOND, 0); start.set(java.util.Calendar.MILLISECOND, 0)
                            currentFrom = start.timeInMillis; currentTo = end.timeInMillis
                            setDateTextDialog(tvFrom, currentFrom); setDateTextDialog(tvTo, currentTo)
                            tvSummary.text = "Hiển thị: ${dateOnlyFmt.format(java.util.Date(currentFrom))} - ${dateOnlyFmt.format(java.util.Date(currentTo))}"
                        }
                        2 -> { // Month
                            val start = java.util.Calendar.getInstance(); start.set(java.util.Calendar.DAY_OF_MONTH, 1); start.set(java.util.Calendar.HOUR_OF_DAY, 0); start.set(java.util.Calendar.MINUTE, 0); start.set(java.util.Calendar.SECOND, 0); start.set(java.util.Calendar.MILLISECOND, 0)
                            val end = java.util.Calendar.getInstance(); end.set(java.util.Calendar.DAY_OF_MONTH, end.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)); end.set(java.util.Calendar.HOUR_OF_DAY, 23); end.set(java.util.Calendar.MINUTE, 59); end.set(java.util.Calendar.SECOND, 59); end.set(java.util.Calendar.MILLISECOND, 999)
                            currentFrom = start.timeInMillis; currentTo = end.timeInMillis
                            setDateTextDialog(tvFrom, currentFrom); setDateTextDialog(tvTo, currentTo)
                            tvSummary.text = "Hiển thị: ${dateOnlyFmt.format(java.util.Date(currentFrom))} - ${dateOnlyFmt.format(java.util.Date(currentTo))}"
                        }
                        3 -> { // Year
                            val start = java.util.Calendar.getInstance(); start.set(java.util.Calendar.DAY_OF_YEAR, 1); start.set(java.util.Calendar.HOUR_OF_DAY, 0); start.set(java.util.Calendar.MINUTE, 0); start.set(java.util.Calendar.SECOND, 0); start.set(java.util.Calendar.MILLISECOND, 0)
                            val end = java.util.Calendar.getInstance(); end.set(java.util.Calendar.DAY_OF_YEAR, end.getActualMaximum(java.util.Calendar.DAY_OF_YEAR)); end.set(java.util.Calendar.HOUR_OF_DAY, 23); end.set(java.util.Calendar.MINUTE, 59); end.set(java.util.Calendar.SECOND, 59); end.set(java.util.Calendar.MILLISECOND, 999)
                            currentFrom = start.timeInMillis; currentTo = end.timeInMillis
                            setDateTextDialog(tvFrom, currentFrom); setDateTextDialog(tvTo, currentTo)
                            tvSummary.text = "Hiển thị: ${dateOnlyFmt.format(java.util.Date(currentFrom))} - ${dateOnlyFmt.format(java.util.Date(currentTo))}"
                        }
                        4 -> { // Custom
                            currentFrom = 0L; currentTo = 0L
                            setDateTextDialog(tvFrom, 0L); setDateTextDialog(tvTo, 0L)
                            tvSummary.text = "Chọn ngày Từ - Đến, nhấn Áp dụng"
                        }
                    }
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            }

            tvFrom.setOnClickListener { pickDate(currentFrom) { ts -> currentFrom = ts; setDateTextDialog(tvFrom, ts) } }
            tvTo.setOnClickListener { pickDate(currentTo) { ts -> currentTo = ts; setDateTextDialog(tvTo, ts) } }

            val alert = androidx.appcompat.app.AlertDialog.Builder(requireContext()).setView(dialogView).create()
            btnApply.setOnClickListener {
                val pos = spinner.selectedItemPosition
                if (pos == 4) {
                    if (currentFrom <= 0L || currentTo <= 0L) {
                        android.widget.Toast.makeText(requireContext(), "Vui lòng chọn cả Từ và Đến", android.widget.Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    val cal = java.util.Calendar.getInstance(); cal.timeInMillis = currentTo; cal.set(java.util.Calendar.HOUR_OF_DAY, 23); cal.set(java.util.Calendar.MINUTE, 59); cal.set(java.util.Calendar.SECOND, 59); cal.set(java.util.Calendar.MILLISECOND, 999)
                    applyRange(currentFrom, cal.timeInMillis)
                } else {
                    if (currentFrom > 0L && currentTo > 0L) applyRange(currentFrom, currentTo)
                }
                alert.dismiss()
            }

            // Initialize dialog values
            if (currentFrom > 0L && currentTo > 0L) {
                setDateTextDialog(tvFrom, currentFrom); setDateTextDialog(tvTo, currentTo)
            } else {
                spinner.setSelection(1)
            }

            alert.show()
        }

        btnOpenFilter.setOnClickListener { showFilterDialog() }

        fun autoLoadData(step: Int = 0) {
            val endInit = java.util.Calendar.getInstance()
            endInit.set(java.util.Calendar.HOUR_OF_DAY, 23); endInit.set(java.util.Calendar.MINUTE, 59); endInit.set(java.util.Calendar.SECOND, 59); endInit.set(java.util.Calendar.MILLISECOND, 999)
            val toTs = endInit.timeInMillis
            
            val startInit = java.util.Calendar.getInstance()
            startInit.set(java.util.Calendar.HOUR_OF_DAY, 0); startInit.set(java.util.Calendar.MINUTE, 0); startInit.set(java.util.Calendar.SECOND, 0); startInit.set(java.util.Calendar.MILLISECOND, 0)
            
            when (step) {
                0 -> { /* Hôm nay */ }
                1 -> { startInit.add(java.util.Calendar.DAY_OF_MONTH, -6) } // 7 ngày
                2 -> { startInit.set(java.util.Calendar.DAY_OF_MONTH, 1) } // Tháng này
                3 -> { startInit.set(java.util.Calendar.DAY_OF_YEAR, 1) } // Năm này
                else -> {
                    // Mặc định lại về hôm nay nếu đến năm vẫn trống
                    startInit.timeInMillis = System.currentTimeMillis()
                    startInit.set(java.util.Calendar.HOUR_OF_DAY, 0); startInit.set(java.util.Calendar.MINUTE, 0); startInit.set(java.util.Calendar.SECOND, 0); startInit.set(java.util.Calendar.MILLISECOND, 0)
                    applyRange(startInit.timeInMillis, toTs)
                    return
                }
            }
            
            val fromTs = startInit.timeInMillis

            repo.getCallStatsRange(fromTs, toTs) { list ->
                activity?.runOnUiThread {
                    if (list.isNotEmpty() || step == 3) {
                        currentFrom = fromTs
                        currentTo = toTs
                        tvFilterActive.text = "Hiển thị: ${dateOnlyFmt.format(java.util.Date(fromTs))} - ${dateOnlyFmt.format(java.util.Date(toTs))}"
                        tvFilterActive.visibility = android.view.View.VISIBLE
                        
                        val viewModel = androidx.lifecycle.ViewModelProvider(requireActivity()).get(AdminViewModel::class.java)
                        viewModel.currentStatsList = list
                        updateSummaryCards(list)
                    } else {
                        autoLoadData(step + 1)
                    }
                }
            }
        }

        // Bắt đầu tự động quét dữ liệu (Hôm nay -> 7 ngày -> Tháng này -> Năm này)
        autoLoadData(0)

        // Export CSS logic is moved to AdminStatsDetailFragment

        return view
    }

    override fun onDestroyView() {
        super.onDestroyView()
        try { statsListener?.remove() } catch (_: Exception) {}
    }
}
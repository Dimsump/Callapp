package com.example.call.admin

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.app.TimePickerDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import android.view.accessibility.AccessibilityManager
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.call.AutoCallSchedule
import com.example.call.CallAutoAnswerService
import com.example.call.R
import com.example.call.models.Group
import java.util.Calendar
import java.util.UUID

class AdminScheduleFragment : Fragment() {
    companion object {
        private const val MIN_SCHEDULE_GAP_MINUTES = 2
        private const val DAY_MINUTES = 24 * 60
    }

    private lateinit var viewModel: AdminViewModel
    private lateinit var tvScheduleStatus: TextView
    private lateinit var btnAddSchedule: Button
    private lateinit var rvSchedules: RecyclerView
    private lateinit var emptyView: TextView
    private lateinit var adapter: AutoCallScheduleAdapter
    private var groups: List<Group> = emptyList()
    private var currentSchedules: List<AutoCallSchedule> = emptyList()
    private var scheduleListener: com.example.call.repository.DataListenerRegistration? = null
    private var pendingPermissionAction: (() -> Unit)? = null
    private val permissionCheckHandler = Handler(Looper.getMainLooper())
    private var isWaitingForPermission = false
    private val permissionCheckRunnable = object : Runnable {
        override fun run() {
            if (!isAdded) {
                isWaitingForPermission = false
                return
            }
            if (isWaitingForPermission && collectMissingPermissions().isEmpty()) {
                isWaitingForPermission = false
                bringAdminAppToFront()
            } else if (isWaitingForPermission) {
                permissionCheckHandler.postDelayed(this, 1000)
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val view = inflater.inflate(R.layout.fragment_admin_schedule, container, false)
        viewModel = ViewModelProvider(requireActivity())[AdminViewModel::class.java]

        tvScheduleStatus = view.findViewById(R.id.tv_schedule_status)
        btnAddSchedule = view.findViewById(R.id.btn_add_schedule)
        rvSchedules = view.findViewById(R.id.rv_auto_call_schedules)
        emptyView = view.findViewById(R.id.tv_empty_schedules)

        adapter = AutoCallScheduleAdapter(
            onToggle = { schedule, enabled ->
                if (enabled) {
                    ensureAdminPermissionsForSchedule("bật lịch") {
                        val conflictMessage = findConflictMessage(schedule)
                        if (conflictMessage != null) {
                            Toast.makeText(context, conflictMessage, Toast.LENGTH_LONG).show()
                            adapter.submitList(currentSchedules)
                        } else {
                            viewModel.setAutoCallScheduleEnabled(schedule.id, true)
                        }
                    }
                } else {
                    viewModel.setAutoCallScheduleEnabled(schedule.id, false)
                }
            },
            onEdit = { schedule ->
                showScheduleDialog(schedule)
            },
            onDelete = { schedule ->
                AlertDialog.Builder(requireContext())
                    .setTitle("Xoa lich")
                    .setMessage("Ban muon xoa lich ${schedule.startTime} - ${schedule.endTime}?")
                    .setPositiveButton("Xoa") { _, _ -> viewModel.deleteAutoCallSchedule(schedule.id) }
                    .setNegativeButton("Huy", null)
                    .show()
            }
        )

        rvSchedules.layoutManager = LinearLayoutManager(requireContext())
        rvSchedules.adapter = adapter

        btnAddSchedule.setOnClickListener {
            ensureAdminPermissionsForSchedule("thêm lịch") {
                showScheduleDialog(null)
            }
        }

        viewModel.getAllGroups { loadedGroups ->
            groups = loadedGroups
            if (isAdded) {
                bindSchedules()
            }
        }

        return view
    }

    private fun bindSchedules() {
        scheduleListener?.remove()
        scheduleListener = viewModel.listenAutoCallSchedules { schedules ->
            if (!isAdded) return@listenAutoCallSchedules
            activity?.runOnUiThread {
                val sorted = schedules.sortedWith(
                    compareByDescending<AutoCallSchedule> { it.enabled }
                        .thenByDescending { it.scheduleEnabled }
                        .thenBy { it.startTime }
                )
                currentSchedules = sorted
                adapter.submitList(sorted)
                emptyView.visibility = if (sorted.isEmpty()) View.VISIBLE else View.GONE
                updateScheduleStatusCard(sorted)
            }
        }
        viewModel.loadAutoCallSchedules { schedules ->
            if (!isAdded) return@loadAutoCallSchedules
            activity?.runOnUiThread {
                val sorted = schedules.sortedWith(
                    compareByDescending<AutoCallSchedule> { it.enabled }
                        .thenByDescending { it.scheduleEnabled }
                        .thenBy { it.startTime }
                )
                currentSchedules = sorted
                adapter.submitList(sorted)
                emptyView.visibility = if (sorted.isEmpty()) View.VISIBLE else View.GONE
                updateScheduleStatusCard(sorted)
            }
        }
    }

    private fun showScheduleDialog(existing: AutoCallSchedule?) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_auto_call_schedule, null)
        val editStart = dialogView.findViewById<EditText>(R.id.edit_schedule_start)
        val editEnd = dialogView.findViewById<EditText>(R.id.edit_schedule_end)
        val spinnerScope = dialogView.findViewById<Spinner>(R.id.spinner_schedule_scope)
        val layoutGroup = dialogView.findViewById<LinearLayout>(R.id.layout_schedule_group)
        val spinnerGroup = dialogView.findViewById<Spinner>(R.id.spinner_schedule_group)
        val radioRepeatType = dialogView.findViewById<RadioGroup>(R.id.radio_repeat_type)
        val layoutWeekdays = dialogView.findViewById<LinearLayout>(R.id.layout_weekdays)

        val weekdayChecks = listOf(
            dialogView.findViewById<CheckBox>(R.id.cb_mon),
            dialogView.findViewById<CheckBox>(R.id.cb_tue),
            dialogView.findViewById<CheckBox>(R.id.cb_wed),
            dialogView.findViewById<CheckBox>(R.id.cb_thu),
            dialogView.findViewById<CheckBox>(R.id.cb_fri),
            dialogView.findViewById<CheckBox>(R.id.cb_sat),
            dialogView.findViewById<CheckBox>(R.id.cb_sun)
        )
        val weekdayValues = listOf(
            Calendar.MONDAY,
            Calendar.TUESDAY,
            Calendar.WEDNESDAY,
            Calendar.THURSDAY,
            Calendar.FRIDAY,
            Calendar.SATURDAY,
            Calendar.SUNDAY
        )

        editStart.setOnClickListener { showTimePicker(editStart) }
        editEnd.setOnClickListener { showTimePicker(editEnd) }

        val scopeItems = listOf("Toàn hệ thống", "ất cả nhóm", "Nhóm cụ thể")
        spinnerScope.adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, scopeItems)
        spinnerGroup.adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, groups.map { it.name })

        spinnerScope.setSelection(
            when (existing?.scope) {
                "all_groups" -> 1
                "specific_group" -> 2
                else -> 0
            }
        )
        spinnerScope.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                layoutGroup.visibility = if (position == 2) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        layoutGroup.visibility = if (spinnerScope.selectedItemPosition == 2) View.VISIBLE else View.GONE

        existing?.let { schedule ->
            editStart.setText(schedule.startTime)
            editEnd.setText(schedule.endTime)
            val groupIndex = groups.indexOfFirst { it.id == schedule.targetGroupId }
            if (groupIndex >= 0) spinnerGroup.setSelection(groupIndex)

            if (isEveryDaySchedule(schedule)) {
                radioRepeatType.check(R.id.rb_today_only)
                layoutWeekdays.visibility = View.GONE
            } else {
                radioRepeatType.check(R.id.rb_weekly)
                layoutWeekdays.visibility = View.VISIBLE
                weekdayValues.forEachIndexed { index, value ->
                    weekdayChecks[index].isChecked = schedule.daysOfWeek.contains(value)
                }
            }
        } ?: run {
            radioRepeatType.check(R.id.rb_today_only)
            layoutWeekdays.visibility = View.GONE
        }

        radioRepeatType.setOnCheckedChangeListener { _, checkedId ->
            layoutWeekdays.visibility = if (checkedId == R.id.rb_weekly) View.VISIBLE else View.GONE
        }

        AlertDialog.Builder(requireContext())
            .setTitle(if (existing == null) "Them lich tu dong goi" else "Sua lich tu dong goi")
            .setView(dialogView)
            .setNegativeButton("Huy", null)
            .setPositiveButton(if (existing == null) "Them" else "Luu", null)
            .create()
            .also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val start = editStart.text.toString().trim()
                        val end = editEnd.text.toString().trim()
                        if (start.isEmpty() || end.isEmpty()) {
                            Toast.makeText(context, "Vui long chon thoi gian bat dau va ket thuc", Toast.LENGTH_SHORT).show()
                            return@setOnClickListener
                        }

                        val selectedScope = when (spinnerScope.selectedItemPosition) {
                            1 -> "all_groups"
                            2 -> "specific_group"
                            else -> "system"
                        }
                        val targetGroupId = if (selectedScope == "specific_group") {
                            groups.getOrNull(spinnerGroup.selectedItemPosition)?.id.orEmpty()
                        } else {
                            ""
                        }
                        if (selectedScope == "specific_group" && targetGroupId.isEmpty()) {
                            Toast.makeText(context, "Vui long chon nhom ap dung", Toast.LENGTH_SHORT).show()
                            return@setOnClickListener
                        }

                        val isEveryDay = radioRepeatType.checkedRadioButtonId == R.id.rb_today_only
                        val selectedDays = weekdayValues.filterIndexed { index, _ -> weekdayChecks[index].isChecked }
                        if (!isEveryDay && selectedDays.isEmpty()) {
                            Toast.makeText(context, "Vui long chon it nhat mot thu trong tuan", Toast.LENGTH_SHORT).show()
                            return@setOnClickListener
                        }

                        val startVal = parseTime(start)
                        val endVal = parseTime(end)
                        if (endVal < startVal) {
                            // Overnight schedule (endTime < startTime) is only allowed when at least
                            // two consecutive days are selected, so the period spanning midnight is covered.
                            // "Every day" (rb_today_only) always qualifies.
                            val overnightAllowed = isEveryDay || hasConsecutiveDayPair(selectedDays)
                            if (!overnightAllowed) {
                                Toast.makeText(
                                    context,
                                    "Thời gian kết thúc phải sau thời gian bắt đầu khi lịch chỉ áp dụng cho 1 ngày hoặc các ngày không liên tiếp",
                                    Toast.LENGTH_LONG
                                ).show()
                                return@setOnClickListener
                            }
                        }

                        val schedule = AutoCallSchedule(
                            id = existing?.id ?: UUID.randomUUID().toString(),
                            startTime = start,
                            endTime = end,
                            scope = selectedScope,
                            targetGroupId = targetGroupId,
                            scheduleEnabled = existing?.scheduleEnabled ?: false,
                            enabled = false,
                            daysOfWeek = if (isEveryDay) weekdayValues else selectedDays,
                            runOnDate = "",
                            lastUpdated = System.currentTimeMillis()
                        )
                        if (schedule.scheduleEnabled) {
                            val conflictMessage = findConflictMessage(schedule)
                            if (conflictMessage != null) {
                                Toast.makeText(context, conflictMessage, Toast.LENGTH_LONG).show()
                                return@setOnClickListener
                            }
                        }
                        ensureAdminPermissionsForSchedule("lưu lịch") {
                            viewModel.saveAutoCallSchedule(schedule)
                            dialog.dismiss()
                        }
                    }
                }
                dialog.show()
            }
    }

    private fun ensureAdminPermissionsForSchedule(actionName: String, onGranted: () -> Unit) {
        val missing = collectMissingPermissions()
        if (missing.isEmpty()) {
            pendingPermissionAction = null
            onGranted()
            return
        }

        AlertDialog.Builder(requireContext())
            .setTitle("Thiếu quyền hệ thống")
            .setMessage(
                "Cần cấp quyền trước khi $actionName:\n\n" +
                    missing.joinToString(separator = "\n") { "- $it" }
            )
            .setNegativeButton("Để sau", null)
            .setPositiveButton("Mở cài đặt") { _, _ ->
                pendingPermissionAction = onGranted
                openPermissionSettings()
            }
            .show()
    }

    private fun collectMissingPermissions(): List<String> {
        val ctx = requireContext()
        val missing = mutableListOf<String>()

        if (!isAccessibilityServiceEnabled()) {
            missing.add("Trợ năng (Accessibility)")
        }
        if (!Settings.canDrawOverlays(ctx)) {
            missing.add("Hiển thị trên ứng dụng khác (Overlay)")
        }
        return missing
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        return try {
            val ctx = requireContext()
            val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
            val expected = "${ctx.packageName}/${CallAutoAnswerService::class.java.name}"
            val enabledList = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            if (enabledList.any { it.id == expected }) return true
            val enabledServices = Settings.Secure.getString(
                ctx.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
            enabledServices?.contains(expected) == true
        } catch (_: Exception) {
            false
        }
    }

    private fun openPermissionSettings() {
        val ctx = requireContext()
        val missing = collectMissingPermissions()
        when {
            missing.any { it.contains("Trợ năng") } -> {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                startPermissionCheckLoop()
            }
            missing.any { it.contains("Overlay") } -> {
                val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                startActivity(intent)
                startPermissionCheckLoop()
            }
            else -> {
                startActivity(Intent(ctx, AdminActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                })
            }
        }
    }

    private fun startPermissionCheckLoop() {
        isWaitingForPermission = true
        permissionCheckHandler.removeCallbacks(permissionCheckRunnable)
        permissionCheckHandler.postDelayed(permissionCheckRunnable, 1000)
    }

    private fun bringAdminAppToFront() {
        val ctx = context ?: return
        try {
            startActivity(Intent(ctx, AdminActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        } catch (_: Exception) {
        }
    }

    private fun updateScheduleStatusCard(schedules: List<AutoCallSchedule>) {
        if (schedules.isEmpty()) {
            tvScheduleStatus.text = "Trạng thái: chưa có lịch"
            return
        }

        val now = Calendar.getInstance()
        val current = schedules.firstOrNull { isActive(it, now) }
        if (current != null) {
            tvScheduleStatus.text = "Trạng thái: Đang áp dụng\n${describeSchedule(current)}"
            return
        }

        val next = schedules
            .filter { it.scheduleEnabled }
            .minByOrNull { nextTriggerMinutes(it, now) ?: Int.MAX_VALUE }

        tvScheduleStatus.text = if (next != null) {
            val mins = nextTriggerMinutes(next, now) ?: 0
            "Trạng thái: Lịch gần nhất\n${describeSchedule(next)}\nBắt đầu sau ${formatMinutes(mins)}"
        } else {
            "Trạng thái: chưa có lịch đang bật"
        }
    }

    private fun isActive(schedule: AutoCallSchedule, now: Calendar): Boolean {
        if (!schedule.scheduleEnabled) return false
        if (!isEveryDaySchedule(schedule) && !schedule.daysOfWeek.contains(now.get(Calendar.DAY_OF_WEEK))) return false

        val currentVal = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val startVal = parseTime(schedule.startTime)
        val endVal = parseTime(schedule.endTime)
        return if (startVal <= endVal) currentVal in startVal until endVal else currentVal >= startVal || currentVal < endVal
    }

    private fun nextTriggerMinutes(schedule: AutoCallSchedule, now: Calendar): Int? {
        if (!schedule.scheduleEnabled) return null
        val currentDay = now.get(Calendar.DAY_OF_WEEK)
        val currentMinutes = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val startMinutes = parseTime(schedule.startTime)
        if (isEveryDaySchedule(schedule)) {
            val minutesUntilToday = startMinutes - currentMinutes
            return if (minutesUntilToday >= 0) minutesUntilToday else minutesUntilToday + 24 * 60
        }

        for (offset in 0..7) {
            val day = ((currentDay - Calendar.SUNDAY + offset) % 7) + Calendar.SUNDAY
            if (!schedule.daysOfWeek.contains(day)) continue
            val minutes = offset * 24 * 60 + (startMinutes - currentMinutes)
            if (minutes >= 0) return minutes
        }
        return null
    }

    private fun formatMinutes(total: Int): String {
        val hours = total / 60
        val minutes = total % 60
        return if (hours > 0) "${hours}h ${minutes}m" else "${minutes}m"
    }

    private fun parseTime(value: String): Int {
        return try {
            val parts = value.split(":")
            (parts.getOrNull(0)?.toIntOrNull() ?: 0) * 60 + (parts.getOrNull(1)?.toIntOrNull() ?: 0)
        } catch (_: Exception) {
            0
        }
    }

    private fun isEveryDaySchedule(schedule: AutoCallSchedule): Boolean {
        return schedule.runOnDate.isNotEmpty() || schedule.daysOfWeek.toSet().containsAll(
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
    }

    private fun findConflictMessage(candidate: AutoCallSchedule): String? {
        val conflictingSchedule = currentSchedules.firstOrNull { other ->
            other.id != candidate.id &&
                other.scheduleEnabled &&
                schedulesConflict(candidate, other)
        } ?: return null

        return "Khong the bat lich nay vi trung gio voi lich ${conflictingSchedule.startTime} - ${conflictingSchedule.endTime}"
    }

    private fun schedulesConflict(first: AutoCallSchedule, second: AutoCallSchedule): Boolean {
        if (!scheduleDaysOverlap(first, second)) return false
        return timeRangesOverlap(first.startTime, first.endTime, second.startTime, second.endTime)
    }

    private fun scheduleDaysOverlap(first: AutoCallSchedule, second: AutoCallSchedule): Boolean {
        if (isEveryDaySchedule(first) || isEveryDaySchedule(second)) {
            return true
        }
        return first.daysOfWeek.any { it in second.daysOfWeek }
    }

    private fun timeRangesOverlap(
        firstStart: String,
        firstEnd: String,
        secondStart: String,
        secondEnd: String
    ): Boolean {
        val firstSegments = expandTimeRange(firstStart, firstEnd)
        val secondSegments = expandTimeRange(secondStart, secondEnd)
        return firstSegments.any { first ->
            secondSegments.any { second ->
                hasConflictWithMinimumGap(first, second)
            }
        }
    }

    private fun expandTimeRange(start: String, end: String): List<Pair<Int, Int>> {
        val startValue = parseTime(start)
        val endValue = parseTime(end)
        if (startValue == endValue) {
            return listOf(0 to DAY_MINUTES)
        }
        return if (startValue < endValue) {
            listOf(startValue to endValue)
        } else {
            listOf(startValue to DAY_MINUTES, 0 to endValue)
        }
    }

    private fun hasConflictWithMinimumGap(first: Pair<Int, Int>, second: Pair<Int, Int>): Boolean {
        return first.first < second.second + MIN_SCHEDULE_GAP_MINUTES &&
            second.first < first.second + MIN_SCHEDULE_GAP_MINUTES
    }

    /**
     * Returns true if the list of Calendar day-of-week values contains at least one pair
     * of consecutive days (including the Saturday→Sunday wrap-around).
     * Used to decide whether an overnight schedule (endTime < startTime) is valid.
     */
    private fun hasConsecutiveDayPair(days: List<Int>): Boolean {
        if (days.size < 2) return false
        val sorted = days.sorted()
        for (i in 0 until sorted.size - 1) {
            if (sorted[i + 1] - sorted[i] == 1) return true
        }
        // Wrap-around: Saturday (7) and Sunday (1)
        return sorted.first() == Calendar.SUNDAY && sorted.last() == Calendar.SATURDAY
    }

    private fun describeSchedule(schedule: AutoCallSchedule): String {
        val scopeText = when (schedule.scope) {
            "system" -> "Toàn hệ thống"
            "all_groups" -> "Tất cả nhóm"
            "specific_group" -> "Nhóm ${groups.find { it.id == schedule.targetGroupId }?.name ?: schedule.targetGroupId}"
            else -> schedule.scope
        }
        val dateText = if (isEveryDaySchedule(schedule)) {
            "Mỗi ngày"
        } else {
            val dayNames = schedule.daysOfWeek.mapNotNull {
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
            }
            dayNames.joinToString(", ")
        }
        return "${schedule.startTime} - ${schedule.endTime}\nPhạm vi: $scopeText\nLặp lại: $dateText"
    }

    private fun showTimePicker(target: EditText) {
        val existingValue = target.text?.toString()?.trim().orEmpty()
        val parsed = existingValue.split(":")
        val parsedHour = parsed.getOrNull(0)?.toIntOrNull()
        val parsedMinute = parsed.getOrNull(1)?.toIntOrNull()
        val now = Calendar.getInstance()
        val initialHour = parsedHour ?: now.get(Calendar.HOUR_OF_DAY)
        val initialMinute = parsedMinute ?: now.get(Calendar.MINUTE)
        TimePickerDialog(
            requireContext(),
            { _, hourOfDay, minute -> target.setText(String.format("%02d:%02d", hourOfDay, minute)) },
            initialHour,
            initialMinute,
            true
        ).show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        scheduleListener?.remove()
        scheduleListener = null
        isWaitingForPermission = false
        permissionCheckHandler.removeCallbacks(permissionCheckRunnable)
    }

    override fun onResume() {
        super.onResume()
        val action = pendingPermissionAction
        if (action != null && collectMissingPermissions().isEmpty()) {
            pendingPermissionAction = null
            action.invoke()
        }
    }
}

package com.example.call.handlers

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.call.AuthRepository
import com.example.call.AutoCallSchedule
import com.example.call.repository.DataListenerRegistration
import java.util.Calendar

class ScheduleHandler(
    private val repository: AuthRepository,
    private val onLog: (String) -> Unit,
    private val actionApplier: (String, String, Boolean) -> Unit
) {
    private var scheduleListener: DataListenerRegistration? = null
    private var scheduleHandler: Handler? = null
    private var scheduleRunnable: Runnable? = null
    private var lastAppliedSchedule: AutoCallSchedule? = null

    fun startScheduleWatcher() {
        if (scheduleHandler != null) return
        scheduleHandler = Handler(Looper.getMainLooper())
        scheduleRunnable = object : Runnable {
            override fun run() {
                checkAndApplySchedules()
                scheduleHandler?.postDelayed(this, 60000)
            }
        }
        scheduleHandler?.post(scheduleRunnable!!)
        startScheduleListener()
    }

    fun stopScheduleWatcher() {
        scheduleRunnable?.let { scheduleHandler?.removeCallbacks(it) }
        scheduleHandler = null
        scheduleRunnable = null
        scheduleListener?.remove()
        scheduleListener = null
        lastAppliedSchedule = null
    }

    private fun startScheduleListener() {
        scheduleListener?.remove()
        scheduleListener = repository.listenAutoCallSchedules { schedules ->
            checkAndApplySchedules(schedules)
        }
    }

    fun checkAndApplySchedules(providedSchedules: List<AutoCallSchedule>? = null) {
        if (providedSchedules != null) {
            processSchedules(providedSchedules)
        } else {
            repository.getAutoCallSchedules { schedules ->
                processSchedules(schedules)
            }
        }
    }

    private fun processSchedules(schedules: List<AutoCallSchedule>) {
        val now = Calendar.getInstance()
        val activeSchedules = mutableListOf<AutoCallSchedule>()

        schedules.forEach { schedule ->
            val shouldBeEnabled = shouldScheduleBeActive(schedule, now)
            if (schedule.enabled != shouldBeEnabled && schedule.id.isNotEmpty()) {
                repository.updateAutoCallScheduleRuntimeEnabled(schedule.id, shouldBeEnabled) { success ->
                    if (!success) {
                        Log.e("ScheduleHandler", "Failed to update runtime state for schedule ${schedule.id}")
                    }
                }
            }
            if (shouldBeEnabled) {
                activeSchedules += schedule.copy(enabled = true)
            }
        }

        val nextApplied = activeSchedules
            .sortedWith(compareBy<AutoCallSchedule> { parseTimeValue(it.endTime) }.thenByDescending { it.lastUpdated })
            .firstOrNull()

        val previousApplied = lastAppliedSchedule
        if (previousApplied?.id == nextApplied?.id) {
            return
        }

        if (previousApplied != null) {
            Log.i("ScheduleHandler", "Stopping previous schedule ${previousApplied.id}")
            actionApplier(previousApplied.scope, previousApplied.targetGroupId, false)
        }

        if (nextApplied != null) {
            Log.i("ScheduleHandler", "Applying schedule ${nextApplied.id}")
            onLog("Lich tu dong goi dang hoat dong: ${describeSchedule(nextApplied)}")
            actionApplier(nextApplied.scope, nextApplied.targetGroupId, true)
        }

        lastAppliedSchedule = nextApplied
    }

    private fun shouldScheduleBeActive(schedule: AutoCallSchedule, now: Calendar): Boolean {
        if (!schedule.scheduleEnabled) return false
        if (schedule.startTime.isEmpty() || schedule.endTime.isEmpty()) return false
        if (!matchesDateRule(schedule, now)) return false

        val currentVal = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val startVal = parseTimeValue(schedule.startTime)
        val endVal = parseTimeValue(schedule.endTime)

        return if (startVal <= endVal) {
            currentVal in startVal until endVal
        } else {
            currentVal >= startVal || currentVal < endVal
        }
    }

    private fun matchesDateRule(schedule: AutoCallSchedule, now: Calendar): Boolean {
        if (schedule.runOnDate.isNotEmpty()) {
            return true
        }
        if (schedule.daysOfWeek.isEmpty()) {
            return false
        }
        return schedule.daysOfWeek.contains(now.get(Calendar.DAY_OF_WEEK))
    }

    private fun parseTimeValue(timeStr: String): Int {
        return try {
            val parts = timeStr.split(":")
            val h = parts.getOrNull(0)?.trim()?.toInt() ?: 0
            val m = parts.getOrNull(1)?.trim()?.toInt() ?: 0
            h * 60 + m
        } catch (_: Exception) {
            0
        }
    }

    private fun describeSchedule(schedule: AutoCallSchedule): String {
        val scopeLabel = when (schedule.scope) {
            "system" -> "Toàn hệ thống"
            "all_groups" -> "Tất cả nhóm"
            "specific_group" -> "Nhóm ${schedule.targetGroupId}"
            else -> schedule.scope
        }
        return "${schedule.startTime} - ${schedule.endTime} | $scopeLabel"
    }
}

package com.example.call.models

data class AutoCallSchedule(
    val id: String = "",
    val startTime: String,
    val endTime: String,
    val scope: String,
    val targetGroupId: String = "",
    val scheduleEnabled: Boolean = false,
    val enabled: Boolean = false,
    val daysOfWeek: List<Int> = emptyList(),
    val runOnDate: String = "",
    val lastUpdated: Long = 0L
)

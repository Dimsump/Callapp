package com.example.call.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AutoCallScheduleConfig(
    val id: String = "",
    @SerialName("room_code") val roomCode: String = "",
    @SerialName("start_time") val startTime: String = "",
    @SerialName("end_time") val endTime: String = "",
    val scope: String = "system",
    @SerialName("target_group_id") val targetGroupId: String = "",
    @SerialName("schedule_enabled") val scheduleEnabled: Boolean = false,
    val enabled: Boolean = false,
    @SerialName("days_of_week") val daysOfWeek: String = "",
    @SerialName("run_on_date") val runOnDate: String = "",
    @SerialName("last_updated") val lastUpdated: Long = 0L
)

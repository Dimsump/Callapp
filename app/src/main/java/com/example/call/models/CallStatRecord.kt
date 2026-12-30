package com.example.call.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

@Serializable
data class CallStatRecord(
    val id: String = "",
    val from: String = "",
    val to: String = "",
    @SerialName("room_code") val roomCode: String = "",
    @SerialName("start_ts") val startTs: Long = 0L,
    @SerialName("end_ts") val endTs: Long = 0L
)

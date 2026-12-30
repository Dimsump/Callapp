package com.example.call.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

@Serializable
data class CallNotification(
    val id: String = "",
    val from: String = "",
    val to: String = "",
    @SerialName("room_code") val roomCode: String = "",
    val type: String = "",
    val timestamp: Long = 0L,
    val message: String = ""
)

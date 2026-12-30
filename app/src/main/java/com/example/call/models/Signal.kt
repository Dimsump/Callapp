package com.example.call.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

@Serializable
data class Signal(
    val id: String = "",
    val phone: String = "",
    @SerialName("phone_id") val phoneId: String = "",
    @SerialName("room_code") val roomCode: String = "",
    val to: String = "",
    val from: String = "",
    @SerialName("from_ip") val fromIp: String = "",
    val type: String = "",
    @SerialName("command_target") val commandTarget: String? = null,
    val timestamp: Long = 0L
)

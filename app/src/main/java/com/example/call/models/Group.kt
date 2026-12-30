package com.example.call.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

@Serializable
data class Group(
    val id: String = "",
    val name: String = "",
    val members: List<String> = emptyList(),
    @SerialName("auto_pairing_enabled") val autoPairingEnabled: Boolean = false,
    @SerialName("next_pairing_check_ts") val nextPairingCheckTs: Long = 0L,
    @SerialName("room_code") val roomCode: String = ""
)

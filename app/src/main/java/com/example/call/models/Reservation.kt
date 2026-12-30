package com.example.call.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

@Serializable
data class Reservation(
    @SerialName("pair_key") val pairKey: String = "",
    val phones: List<String> = emptyList(),
    @SerialName("room_code") val roomCode: String = "",
    @SerialName("created_ts") val createdTs: Long = 0L
)

package com.example.call.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

@Serializable
data class PairingHistoryEntry(
    val id: String = "",
    @SerialName("scope_type") val scopeType: String = "global",
    @SerialName("scope_id") val scopeId: String = "",
    @SerialName("room_code") val roomCode: String = "",
    @SerialName("pair_key") val pairKey: String = "",
    @SerialName("created_at") val createdAt: Long = 0L
)

@Serializable
data class PairingHistoryWrite(
    @SerialName("scope_type") val scopeType: String,
    @SerialName("scope_id") val scopeId: String,
    @SerialName("room_code") val roomCode: String = "",
    @SerialName("pair_key") val pairKey: String,
    @SerialName("created_at") val createdAt: Long
)

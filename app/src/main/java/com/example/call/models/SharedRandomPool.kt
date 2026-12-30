package com.example.call.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

@Serializable
data class SharedRandomPool(
    @SerialName("room_code") val roomCode: String = "",
    @SerialName("random_hangup_delay_sec") val randomHangupDelaySec: String = "",   // "<base>_<max>"
    @SerialName("random_recall_delay_sec") val randomRecallDelaySec: String = "",   // "<base>_<max>"
    @SerialName("used_values_hangup") val usedValuesHangup: String = "",            // CSV: "10,12,15"
    @SerialName("used_values_recall") val usedValuesRecall: String = "",            // CSV: "7,9"
    @SerialName("list_users") val listUsers: String = "",                            // CSV phones, empty = all paired users
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = ""
)

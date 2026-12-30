package com.example.call.models

import com.example.call.Constants
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

@Serializable
data class User(
    val phone: String,
    val role: String,
    val ip: String,
    @SerialName("last_active") val lastActive: Long = 0L,
    @SerialName("hangup_delay_sec") val hangupDelay: Int = 0,
    @SerialName("recall_delay_sec") val recallDelay: Int = 0,
    @SerialName("max_hangup_delay_sec") val maxHangupDelay: Int = 0,
    @SerialName("max_recall_delay_sec") val maxRecallDelay: Int = 0,
    @SerialName("group_id") val groupId: String = "",
    @SerialName("current_partner") val currentPartner: String = "",
    @SerialName("pair_role") val pairRole: String = "",
    @SerialName("call_mode") val callMode: String = Constants.CALL_MODE_BIDIRECTIONAL,
    @SerialName("pair_timestamp") val pairTimestamp: Long = 0L,
    val status: String = "",
    @SerialName("recall_timestamp") val recallTimestamp: Long = 0L,
    @SerialName("bidirectional_completed") val bidirectionalCompleted: Boolean = false,
    @SerialName("status_timestamp") val statusTimestamp: Long = 0L,
    @SerialName("status_paring") val status_paring: Boolean = false,
    val disconnected: Boolean = false,
    @SerialName("account_balance") val accountBalance: Long = -1L,
    @SerialName("insufficient_balance") val insufficientBalance: Boolean = false,
    @SerialName("always_pair_zero_balance") val alwaysPairZeroBalance: Boolean = false
    ,
    @SerialName("reservation") val reservation: String = "",
    @SerialName("reservation_ts") val reservation_ts: Long = 0L,
    @SerialName("room_code") val roomCode: String = ""
)

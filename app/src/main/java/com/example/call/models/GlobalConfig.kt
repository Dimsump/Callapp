package com.example.call.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

@Serializable
data class GlobalConfig(
    @SerialName("room_code") val roomCode: String = "",
    @SerialName("default_hangup_delay_sec") val defaultHangupDelaySec: Int = 10,
    @SerialName("default_recall_delay_sec") val defaultRecallDelaySec: Int = 7,
    @SerialName("default_max_hangup_delay_sec") val defaultMaxHangupDelaySec: Int = 0,
    @SerialName("default_max_recall_delay_sec") val defaultMaxRecallDelaySec: Int = 0,
    @SerialName("master_auto_call_enabled") val masterAutoCallEnabled: Boolean = false
)

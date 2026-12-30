package com.example.call.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

@Serializable
data class AutoPairing(
    val id: String = "global",
    val enabled: Boolean = false,
    @SerialName("next_pairing_check_ts") val nextPairingCheckTs: Long = 0L,
    @SerialName("controller_id") val controllerId: String = "",
    @SerialName("controller_ts") val controllerTs: Long = 0L,
    @SerialName("test_mode") val testMode: Boolean = false
)

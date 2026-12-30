package com.example.call.models

data class CallStat(
    val id: String,
    val from: String,
    val to: String,
    val startTs: Long,
    val endTs: Long
)

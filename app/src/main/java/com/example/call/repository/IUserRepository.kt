package com.example.call.repository

import com.example.call.models.User

interface IUserRepository {
    fun registerUser(phone: String, role: String, defaultSettings: Pair<Triple<Int, Int, Int>, Int>, roomCode: String = "", callback: (Boolean, String?) -> Unit)
    fun createUser(phone: String, role: String, hangupDelay: Int, recallDelay: Int, maxHangup: Int, maxRecall: Int, callMode: String, roomCode: String = "", callback: (Boolean, String?) -> Unit)
    fun loginUser(phone: String, callback: (Boolean, String?, Int, Int, Int, Int, String?) -> Unit)
    fun checkUserExists(phone: String, callback: (Boolean) -> Unit)
    fun getUser(phone: String, forceRefresh: Boolean = false, callback: (User?) -> Unit)
    fun listenUser(phone: String, onUpdate: (User?) -> Unit): DataListenerRegistration?
    fun getAllUsers(callback: (List<User>) -> Unit)
    fun listenAllUsers(onUpdate: (List<User>) -> Unit): DataListenerRegistration?
    fun getUsersByGroup(groupId: String, role: String = "user", callback: (List<User>) -> Unit)
    fun getUsersByRoomCode(roomCode: String, callback: (List<User>) -> Unit)
    fun listenUsersByRoomCode(roomCode: String, onUpdate: (List<User>) -> Unit): DataListenerRegistration?
    fun validateRoomCode(roomCode: String, callback: (Boolean) -> Unit)
    fun getConnectedUsersDirect(callback: (List<User>) -> Unit)
    fun getReadyUsersDirect(callback: (List<User>) -> Unit)
    fun batchResetStatusParing(phones: List<String>, onComplete: (() -> Unit)? = null)
    fun getActivePairedUsers(callback: (List<User>) -> Unit)
    fun getUsersByStatus(status: String, callback: (List<User>) -> Unit)
    fun getUsersByRole(role: String, callback: (List<User>) -> Unit)
    
    fun updateStatusParing(phone: String, status: Boolean)
    fun updateAccountBalance(phone: String, balance: Long)
    fun updateInsufficientBalance(phone: String, value: Boolean)
    fun updateDisconnected(phone: String, disconnected: Boolean)
    fun updateStatus(phone: String, ip: String)
    fun updateSessionKey(phone: String, sessionKey: String, callback: (Boolean) -> Unit)
    fun clearSessionKeyIfMatch(phone: String, expectedSessionKey: String, callback: (Boolean) -> Unit)
    fun updateUserRole(phone: String, newRole: String, callback: (Boolean) -> Unit)
    fun updateUserHangupDelay(phone: String, delay: Int, callback: (Boolean) -> Unit)
    fun updateUserMaxHangupDelay(phone: String, delay: Int, callback: (Boolean) -> Unit)
    fun updateUserRecallDelay(phone: String, delay: Int, callback: (Boolean) -> Unit)
    fun updateUserMaxRecallDelay(phone: String, delay: Int, callback: (Boolean) -> Unit)
    fun updateUserCallMode(phone: String, mode: String, callback: (Boolean) -> Unit)
    fun updateUserAlwaysPairZeroBalance(phone: String, enabled: Boolean, callback: (Boolean) -> Unit)
    fun updateUserSettings(phone: String, hDelay: Int, rDelay: Int, maxHangup: Int, maxRecall: Int, alwaysPair: Boolean, callback: (Boolean) -> Unit)
    fun deleteUser(phone: String, callback: (Boolean) -> Unit)
    fun updateUserStatus(phone: String, status: String, recallTimestamp: Long = 0L)
    
    fun markBidirectionalCompleted(phone: String)
    fun resetBidirectionalCompleted(phone: String)
    fun updateUserPair(phone: String, partner: String, role: String)
    
    fun tryReserveUsers(phones: List<String>, pairKey: String, callback: (Boolean, String?) -> Unit)
    fun clearReservation(phone: String)
    fun tryReserveUsersCentralized(phones: List<String>, pairKey: String, callback: (Boolean, String?) -> Unit)
    fun clearReservationByPairKey(pairKey: String)
    fun clearAutoPairingState(phone: String)
    fun batchHangupAndClear(phones: List<String>)
    fun resetAllPairingData(roomCode: String)
    fun resetGroupPairingData(groupId: String, roomCode: String)
}

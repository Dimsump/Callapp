package com.example.call

import android.util.Log
import io.ktor.client.*
import io.ktor.client.engine.android.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

object TursoClient {
    private const val TAG = "TursoClient"

    // Flag to stop making network calls when offline
    @Volatile var isOfflineMode: Boolean = false

    // Dynamic polling configuration (Adjusted by Service/ViewModel)
    @Volatile var pollingIntervalMs: Long = 500L // Default active - reduced from 3000ms for faster UI updates
    @Volatile var isUIPollingMode: Boolean = false // Flag to prevent AutoPairingService from overriding UI polling
    const val IDLE_POLLING_INTERVAL_MS = 30000L // 30s when idle
    const val ACTIVE_POLLING_INTERVAL_MS = 500L // 500ms when active (reduced from 3000ms for responsive UI)
    const val UI_POLLING_INTERVAL_MS = 300L // 300ms for real-time admin UI updates
    
    interface ConnectionErrorListener {
        fun onConnectionError(e: Throwable)
    }
    
    private var errorListener: ConnectionErrorListener? = null
    
    fun setListener(listener: ConnectionErrorListener?) {
        this.errorListener = listener
    }

    fun enableUIPolling() {
        isUIPollingMode = true
        pollingIntervalMs = UI_POLLING_INTERVAL_MS
    }

    fun disableUIPolling() {
        isUIPollingMode = false
        pollingIntervalMs = ACTIVE_POLLING_INTERVAL_MS
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val client = HttpClient(Android) {
        install(ContentNegotiation) {
            json(json)
        }
    }

    private val baseUrl: String
        get() {
            val raw = Constants.TURSO_URL
            return if (raw.startsWith("libsql://")) {
                "https://" + raw.removePrefix("libsql://")
            } else raw
        }

    private val token: String get() = Constants.TURSO_AUTH_TOKEN

    data class TursoValue(val type: String, val value: String)

    private fun buildStmtJson(sql: String, args: List<TursoValue> = emptyList()): JsonObject {
        return buildJsonObject {
            put("sql", sql)
            if (args.isNotEmpty()) {
                putJsonArray("args") {
                    args.forEach { arg ->
                        addJsonObject {
                            put("type", arg.type)
                            put("value", arg.value)
                        }
                    }
                }
            }
        }
    }

    private fun buildPipelineBody(statements: List<JsonObject>): JsonObject {
        return buildJsonObject {
            putJsonArray("requests") {
                statements.forEach { stmt ->
                    addJsonObject {
                        put("type", "execute")
                        put("stmt", stmt)
                    }
                }
                addJsonObject {
                    put("type", "close")
                }
            }
        }
    }

    private suspend fun postPipeline(body: JsonObject): JsonObject {
        if (isOfflineMode) {
            Log.d(TAG, "Database is closed (Offline Mode). Skipping request.")
            throw Exception("Network is offline")
        }
        
        Log.d(TAG, ">>> Opening database collection/session for SQL operation")
        try {
            val response = client.post("$baseUrl/v2/pipeline") {
                contentType(ContentType.Application.Json)
                header("Authorization", "Bearer $token")
                setBody(body.toString())
            }
            val text = response.bodyAsText()
            val result = json.parseToJsonElement(text).jsonObject
            Log.d(TAG, "<<< Database collection/session closed successfully")
            return result
        } catch (e: Exception) {
            Log.e(TAG, "!!! Database collection/session error during operation", e)
            errorListener?.onConnectionError(e)
            throw e
        }
    }

    suspend fun execute(sql: String, args: List<TursoValue> = emptyList()): JsonObject = withContext(Dispatchers.IO) {
        val stmt = buildStmtJson(sql, args)
        val body = buildPipelineBody(listOf(stmt))
        postPipeline(body)
    }

    suspend fun executeBatch(statements: List<Pair<String, List<TursoValue>>>): JsonObject = withContext(Dispatchers.IO) {
        val stmts = statements.map { (sql, args) -> buildStmtJson(sql, args) }
        val body = buildPipelineBody(stmts)
        postPipeline(body)
    }

    suspend fun query(sql: String, args: List<TursoValue> = emptyList()): List<Map<String, Any?>> = withContext(Dispatchers.IO) {
        val stmt = buildStmtJson(sql, args)
        val body = buildPipelineBody(listOf(stmt))
        val response = postPipeline(body)
        parseRows(response, 0)
    }

    suspend fun transaction(statements: List<Pair<String, List<TursoValue>>>): JsonObject = withContext(Dispatchers.IO) {
        val allStmts = mutableListOf<Pair<String, List<TursoValue>>>()
        allStmts.add("BEGIN" to emptyList())
        allStmts.addAll(statements)
        allStmts.add("COMMIT" to emptyList())
        executeBatch(allStmts)
    }

    fun parseRows(response: JsonObject, resultIndex: Int = 0): List<Map<String, Any?>> {
        try {
            val results = response["results"]?.jsonArray ?: return emptyList()
            if (resultIndex >= results.size) return emptyList()

            val resultObj = results[resultIndex].jsonObject
            val responseObj = resultObj["response"]?.jsonObject ?: return emptyList()
            val resultInner = responseObj["result"]?.jsonObject ?: return emptyList()

            val cols = resultInner["cols"]?.jsonArray ?: return emptyList()
            val rows = resultInner["rows"]?.jsonArray ?: return emptyList()

            val columnNames = cols.map { it.jsonObject["name"]?.jsonPrimitive?.content ?: "" }

            return rows.map { rowElement ->
                val row = rowElement.jsonArray
                val map = mutableMapOf<String, Any?>()
                columnNames.forEachIndexed { i, colName ->
                    if (i < row.size) {
                        val cell = row[i].jsonObject
                        val type = cell["type"]?.jsonPrimitive?.content
                        val value = cell["value"]
                        map[colName] = when (type) {
                            "null" -> null
                            "integer" -> value?.jsonPrimitive?.content?.toLongOrNull()
                            "float" -> value?.jsonPrimitive?.content?.toDoubleOrNull()
                            "text" -> value?.jsonPrimitive?.content
                            "blob" -> value?.jsonPrimitive?.content
                            else -> value?.jsonPrimitive?.contentOrNull
                        }
                    }
                }
                map
            }
        } catch (e: Exception) {
            Log.e(TAG, "parseRows failed", e)
            return emptyList()
        }
    }

    fun textArg(value: String) = TursoValue("text", value)
    fun intArg(value: Long) = TursoValue("integer", value.toString())
    fun intArg(value: Int) = TursoValue("integer", value.toString())
    fun intArg(value: Boolean) = TursoValue("integer", if (value) "1" else "0")

    suspend fun delayPolling() {
        kotlinx.coroutines.delay(pollingIntervalMs)
    }
}

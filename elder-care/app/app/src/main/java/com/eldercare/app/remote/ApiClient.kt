package com.eldercare.app.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 极简网络层：不引 OkHttp/Retrofit，用平台自带 HttpURLConnection。
 *
 * 安全约定：这里只存**用户自己的 x-token**，
 * DeepSeek 的 API Key 永远只在云函数环境变量里，不出现在客户端任何地方。
 */
object ApiClient {

    /** 带状态码的异常：SyncWorker 据此区分"token错了(停止重试)"和"网络抖动(重试)" */
    class ApiException(val httpCode: Int) : IllegalStateException("HTTP $httpCode")

    data class Report(
        val headline: String,
        val paragraphs: List<String>,
        val concerns: List<String>,
        val suggestions: List<String>,
        val seeDoctor: Boolean,
        val generatedAt: String,
        val cached: Boolean
    )

    data class RemoteSample(val metric: String, val ts: String, val valueNum: Double?)

    data class RemoteAlert(
        val id: String,
        val ruleId: String,
        val severity: String,
        val metric: String,
        val value: Double?,
        val unit: String,
        val label: String,
        val reason: String,
        val firedAt: String,
        val state: String,
        val deferred: Boolean
    )

    data class QueryResult(
        val subjectName: String,
        val samples: List<RemoteSample>,
        val alerts: List<RemoteAlert>,
        val lastReportAt: String?
    )

    fun configured(baseUrl: String, token: String): Boolean =
        baseUrl.isNotBlank() && token.isNotBlank() &&
            (baseUrl.startsWith("http://") || baseUrl.startsWith("https://"))

    private fun request(urlStr: String, token: String, body: String?): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 25_000
            setRequestProperty("x-token", token)
            if (body != null) {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            } else {
                requestMethod = "GET"
            }
        }

        try {
            if (body != null) {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw ApiException(code)
            }
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun strings(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).map { arr.optString(it, "") }.filter { it.isNotBlank() }
    }

    private fun Double?.orNull(): Double? = this?.takeIf { !it.isNaN() }

    /** 上报样本到 POST /ingest，返回本次新写入的条数 */
    suspend fun upload(
        baseUrl: String,
        token: String,
        subjectId: String,
        samples: List<com.eldercare.app.health.Sample>,
        name: String = "",
        birthYear: Int = 0,
        conditions: Set<String> = emptySet(),
        batteryPct: Int? = null,
        charging: Boolean? = null
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val arr = JSONArray()
            samples.forEach { s ->
                arr.put(
                    JSONObject()
                        .put("metric", s.metric)
                        .put("ts", s.ts)
                        .put("value", s.value)
                        .put("source", s.source)
                )
            }
            // 档案随样本一起上报（云端已改为合并更新，不会抹掉基线）
            val profile = JSONObject()
            if (name.isNotBlank()) profile.put("name", name)
            if (birthYear > 0) profile.put("birthYear", birthYear)
            profile.put("conditions", JSONArray(conditions.toList()))

            val payload = JSONObject()
                .put("subjectId", subjectId)
                .put("samples", arr)
                .put("profile", profile)
            if (batteryPct != null) {
                payload.put("device", JSONObject().put("batteryPct", batteryPct).put("charging", charging == true))
            }

            val raw = request("${baseUrl.trimEnd('/')}/ingest", token, payload.toString())
            val root = JSONObject(raw)
            if (!root.optBoolean("ok", false)) {
                throw IllegalStateException(root.optString("error", "unknown error"))
            }
            root.optInt("saved", 0)
        }
    }

    /** GET /query：家属端拉真实样本 + 告警 + 档案 */
    suspend fun query(
        baseUrl: String,
        token: String,
        subjectId: String,
        limit: Int = 300
    ): Result<QueryResult> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = request("${baseUrl.trimEnd('/')}/query?subjectId=$subjectId&limit=$limit", token, null)
            val root = JSONObject(raw)
            if (!root.optBoolean("ok", false)) {
                throw IllegalStateException(root.optString("error", "unknown error"))
            }

            val samples = mutableListOf<RemoteSample>()
            val sArr = root.optJSONArray("samples") ?: JSONArray()
            for (i in 0 until sArr.length()) {
                val o = sArr.getJSONObject(i)
                samples += RemoteSample(
                    metric = o.optString("metric", ""),
                    ts = o.optString("ts", ""),
                    valueNum = o.optDouble("valueNum").orNull()
                )
            }

            val alerts = mutableListOf<RemoteAlert>()
            val aArr = root.optJSONArray("alerts") ?: JSONArray()
            for (i in 0 until aArr.length()) {
                val o = aArr.getJSONObject(i)
                alerts += RemoteAlert(
                    id = o.optString("_id", ""),
                    ruleId = o.optString("ruleId", ""),
                    severity = o.optString("severity", "L2"),
                    metric = o.optString("metric", ""),
                    value = o.optDouble("value").orNull(),
                    unit = o.optString("unit", ""),
                    label = o.optString("label", ""),
                    reason = o.optString("reason", ""),
                    firedAt = o.optString("firedAt", ""),
                    state = o.optString("state", "open"),
                    deferred = o.optBoolean("deferred", false)
                )
            }

            val subject = root.optJSONObject("subject")
            val device = root.optJSONObject("device")
            QueryResult(
                subjectName = subject?.optString("name", "") ?: "",
                samples = samples,
                alerts = alerts,
                lastReportAt = device?.optString("lastReportAt")?.takeIf { it.isNotBlank() }
            )
        }
    }

    /** POST /alert/ack：确认或忽略告警 */
    suspend fun ack(baseUrl: String, token: String, alertId: String, state: String): Result<Boolean> =
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = JSONObject().put("alertId", alertId).put("state", state).toString()
                val raw = request("${baseUrl.trimEnd('/')}/alert/ack", token, payload)
                JSONObject(raw).optBoolean("ok", false)
            }
        }

    /** 调 POST /analyze 取 AI 小结 */
    suspend fun analyze(
        baseUrl: String,
        token: String,
        subjectId: String,
        period: String,
        force: Boolean = false
    ): Result<Report> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject()
                .put("subjectId", subjectId)
                .put("period", period)
                .put("force", force)
                .toString()

            val raw = request("${baseUrl.trimEnd('/')}/analyze", token, payload)
            val root = JSONObject(raw)
            if (!root.optBoolean("ok", false)) {
                throw IllegalStateException(root.optString("error", "unknown error"))
            }

            val r = root.getJSONObject("report")
            Report(
                headline = r.optString("headline", ""),
                paragraphs = strings(r.optJSONArray("paragraphs")),
                concerns = strings(r.optJSONArray("concerns")),
                suggestions = strings(r.optJSONArray("suggestions")),
                seeDoctor = r.optBoolean("seeDoctor", false),
                generatedAt = r.optString("generatedAt", ""),
                cached = root.optBoolean("cached", false)
            )
        }
    }
}

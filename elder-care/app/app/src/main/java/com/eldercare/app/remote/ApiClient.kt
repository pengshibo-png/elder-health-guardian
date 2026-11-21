package com.eldercare.app.remote

import android.os.Build
import com.eldercare.app.health.Sample
import com.eldercare.app.usage.AppUsageItem
import com.eldercare.app.usage.MemorySnapshot
import com.eldercare.app.usage.PhoneUsageSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 极简网络层：不引 OkHttp/Retrofit，用平台自带 HttpURLConnection。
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

    data class RemoteSubject(
        val name: String,
        val birthYear: Int?,
        val conditions: Set<String>,
        val customConditions: Set<String>,
        val customMeds: Set<String>,
        val homeMetrics: List<String>,
        val familyPhone: String?,
        val profileUpdatedAt: String?
    )

    data class RemoteDevice(
        val brand: String,
        val model: String,
        val batteryPct: Int?,
        val charging: Boolean?,
        val hcLatestTs: String?,
        val lastReportAt: String?,
        val memory: MemorySnapshot?,
        val appUsage: PhoneUsageSnapshot?
    )

    data class QueryResult(
        val subjectName: String,
        val subject: RemoteSubject?,
        val samples: List<RemoteSample>,
        val alerts: List<RemoteAlert>,
        val device: RemoteDevice?,
        val lastReportAt: String?,
        val aiReport: Report?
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

    private fun Double?.orNull(): Double? = this?.takeIf { !it.isNaN() && it.isFinite() }

    private fun parseReport(r: JSONObject, cached: Boolean): Report = Report(
        headline = r.optString("headline", ""),
        paragraphs = strings(r.optJSONArray("paragraphs")),
        concerns = strings(r.optJSONArray("concerns")),
        suggestions = strings(r.optJSONArray("suggestions")),
        seeDoctor = r.optBoolean("seeDoctor", false),
        generatedAt = r.optString("generatedAt", ""),
        cached = cached
    )

    /** 上报样本 + 设备电量/分应用时长/内存存储快照到 POST /ingest */
    suspend fun upload(
        baseUrl: String,
        token: String,
        subjectId: String,
        samples: List<Sample>,
        name: String = "",
        birthYear: Int = 0,
        conditions: Set<String> = emptySet(),
        customConditions: Set<String> = emptySet(),
        customMeds: Set<String> = emptySet(),
        homeMetrics: List<String> = emptyList(),
        familyPhone: String = "",
        profileUpdatedAt: String = "",
        batteryPct: Int? = null,
        charging: Boolean? = null,
        hcLatestTs: String? = null,
        memory: MemorySnapshot? = null,
        appUsage: PhoneUsageSnapshot? = null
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

            val profile = JSONObject()
            if (name.isNotBlank()) profile.put("name", name)
            if (birthYear > 0) profile.put("birthYear", birthYear)
            profile.put("conditions", JSONArray(conditions.toList()))
            profile.put("customConditions", JSONArray(customConditions.toList()))
            profile.put("customMeds", JSONArray(customMeds.toList()))
            if (homeMetrics.isNotEmpty()) profile.put("homeMetrics", JSONArray(homeMetrics))
            if (familyPhone.isNotBlank()) profile.put("familyPhone", familyPhone)
            if (profileUpdatedAt.isNotBlank()) profile.put("profileUpdatedAt", profileUpdatedAt)

            val devObj = JSONObject()
                .put("brand", Build.BRAND ?: "")
                .put("model", Build.MODEL ?: "")
                .put("androidInt", Build.VERSION.SDK_INT)
            if (batteryPct != null) devObj.put("batteryPct", batteryPct)
            if (charging != null) devObj.put("charging", charging)
            if (!hcLatestTs.isNullOrBlank()) devObj.put("hcLatestTs", hcLatestTs)
            if (memory != null) {
                devObj.put(
                    "memory",
                    JSONObject()
                        .put("storageTotalGb", memory.storageTotalGb)
                        .put("storageUsedGb", memory.storageUsedGb)
                        .put("storageFreeGb", memory.storageFreeGb)
                        .put("storageUsedPct", memory.storageUsedPct)
                        .put("ramTotalGb", memory.ramTotalGb)
                        .put("ramUsedGb", memory.ramUsedGb)
                        .put("ramAvailGb", memory.ramAvailGb)
                        .put("ramUsedPct", memory.ramUsedPct)
                )
            }
            if (appUsage != null) {
                val appsArr = JSONArray()
                appUsage.apps.forEach { a ->
                    appsArr.put(
                        JSONObject()
                            .put("pkg", a.pkg)
                            .put("name", a.name)
                            .put("minutes", a.minutes)
                    )
                }
                devObj.put(
                    "appUsage",
                    JSONObject()
                        .put("date", appUsage.date)
                        .put("screenMinutes", appUsage.screenMinutes)
                        .put("unlockCount", appUsage.unlockCount)
                        .put("apps", appsArr)
                )
            }

            val payload = JSONObject()
                .put("subjectId", subjectId)
                .put("samples", arr)
                .put("profile", profile)
                .put("device", devObj)

            val raw = request("${baseUrl.trimEnd('/')}/ingest", token, payload.toString())
            val root = JSONObject(raw)
            if (!root.optBoolean("ok", false)) {
                throw IllegalStateException(root.optString("error", "unknown error"))
            }
            root.optInt("saved", 0)
        }
    }

    /** POST /profile：家属端或采集端主动修改健康档案后立即同步到云端 */
    suspend fun saveProfile(
        baseUrl: String,
        token: String,
        subjectId: String,
        name: String,
        birthYear: Int,
        conditions: Set<String>,
        customConditions: Set<String>,
        customMeds: Set<String>,
        homeMetrics: List<String>,
        familyPhone: String,
        profileUpdatedAt: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject()
                .put("subjectId", subjectId)
                .put("name", name)
                .put("birthYear", birthYear)
                .put("conditions", JSONArray(conditions.toList()))
                .put("customConditions", JSONArray(customConditions.toList()))
                .put("customMeds", JSONArray(customMeds.toList()))
                .put("homeMetrics", JSONArray(homeMetrics))
                .put("familyPhone", familyPhone)
                .put("profileUpdatedAt", profileUpdatedAt)
                .toString()
            val raw = request("${baseUrl.trimEnd('/')}/profile", token, payload)
            JSONObject(raw).optBoolean("ok", false)
        }
    }

    /** GET /query：拉真实样本 + 告警 + 完整档案 + 手机使用/存储快照 + 最近 AI 小结 */
    suspend fun query(
        baseUrl: String,
        token: String,
        subjectId: String,
        limit: Int = 300
    ): Result<QueryResult> = withContext(Dispatchers.IO) {
        runCatching {
            val encodedId = URLEncoder.encode(subjectId, "UTF-8")
            val raw = request("${baseUrl.trimEnd('/')}/query?subjectId=$encodedId&limit=$limit", token, null)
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

            val subjObj = root.optJSONObject("subject")
            val remoteSubject = subjObj?.let {
                RemoteSubject(
                    name = it.optString("name", ""),
                    birthYear = if (it.has("birthYear") && !it.isNull("birthYear")) it.optInt("birthYear", 1957) else null,
                    conditions = strings(it.optJSONArray("conditions")).toSet(),
                    customConditions = strings(it.optJSONArray("customConditions")).toSet(),
                    customMeds = strings(it.optJSONArray("customMeds")).toSet(),
                    homeMetrics = strings(it.optJSONArray("homeMetrics")),
                    familyPhone = it.optString("familyPhone", "").takeIf { p -> p.isNotBlank() },
                    profileUpdatedAt = it.optString("profileUpdatedAt", "").takeIf { ts -> ts.isNotBlank() }
                )
            }

            val devObj = root.optJSONObject("device")
            val remoteDevice = devObj?.let { d ->
                val memObj = d.optJSONObject("memory")
                val mem = memObj?.let { m ->
                    MemorySnapshot(
                        storageTotalGb = m.optDouble("storageTotalGb", 0.0),
                        storageUsedGb = m.optDouble("storageUsedGb", 0.0),
                        storageFreeGb = m.optDouble("storageFreeGb", 0.0),
                        storageUsedPct = m.optDouble("storageUsedPct", 0.0),
                        ramTotalGb = m.optDouble("ramTotalGb", 0.0),
                        ramUsedGb = m.optDouble("ramUsedGb", 0.0),
                        ramAvailGb = m.optDouble("ramAvailGb", 0.0),
                        ramUsedPct = m.optDouble("ramUsedPct", 0.0)
                    )
                }
                val usageObj = d.optJSONObject("appUsage")
                val usage = usageObj?.let { u ->
                    val appsArr = u.optJSONArray("apps") ?: JSONArray()
                    val list = mutableListOf<AppUsageItem>()
                    for (i in 0 until appsArr.length()) {
                        val a = appsArr.getJSONObject(i)
                        list += AppUsageItem(
                            pkg = a.optString("pkg", ""),
                            name = a.optString("name", ""),
                            minutes = a.optDouble("minutes", 0.0)
                        )
                    }
                    PhoneUsageSnapshot(
                        date = u.optString("date", ""),
                        screenMinutes = u.optDouble("screenMinutes", 0.0),
                        unlockCount = u.optInt("unlockCount", 0),
                        apps = list
                    )
                }
                RemoteDevice(
                    brand = d.optString("brand", ""),
                    model = d.optString("model", ""),
                    batteryPct = if (d.has("batteryPct") && !d.isNull("batteryPct")) d.optInt("batteryPct") else null,
                    charging = if (d.has("charging") && !d.isNull("charging")) d.optBoolean("charging") else null,
                    hcLatestTs = d.optString("hcLatestTs", "").takeIf { s -> s.isNotBlank() },
                    lastReportAt = d.optString("lastReportAt", "").takeIf { s -> s.isNotBlank() },
                    memory = mem,
                    appUsage = usage
                )
            }

            val aiObj = root.optJSONObject("aiReport")
            val aiReport = aiObj?.let { parseReport(it, cached = true) }

            QueryResult(
                subjectName = remoteSubject?.name ?: "",
                subject = remoteSubject,
                samples = samples,
                alerts = alerts,
                device = remoteDevice,
                lastReportAt = remoteDevice?.lastReportAt,
                aiReport = aiReport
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
            parseReport(r, cached = root.optBoolean("cached", false))
        }
    }
}

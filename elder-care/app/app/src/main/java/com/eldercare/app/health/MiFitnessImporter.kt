package com.eldercare.app.health

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 小米运动健康（Mi Fitness / com.mi.health）数据融合导入器。
 *
 * 采用纯 Kotlin 解析（不依赖 android.jar 的 org.json 桩类），JVM 单测与 Android 真机行为 100% 一致。
 * 支持两种正规文件来源（通过系统标准文件选择器导入）：
 *   1. tools/export-mi-fitness-all.js 导出的结构化 `all_data.json`
 *   2. 小米运动健康日志目录下的原始 `XiaomiFit.*.log` 文本文件
 */
object MiFitnessImporter {

    private val CN_OFFSET: ZoneOffset = ZoneOffset.ofHours(8)
    private val DT_MIN_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    private val SLEEP_DAO_RE = Regex(
        """^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d+)\|[^|]*\|[^|]*\|[^|]*\|\[DailyReportDao\] >> queryDailyReportEntitySync: dataType = SLEEP, time = (\d+), entity = FitnessDailyReportEntity\(.*?value='(\{.*?\})'"""
    )
    private val ALLDAY_SLEEP_RE = Regex("""AllDaySleepReport\{([^}]+)\}""")
    private val GOAL_ITEM_RE = Regex("""GoalItem\(type=\d+, type=([a-z_]+), goal=(\d+), achieved=(\d+)\)""")
    private val HR_ITEM_RE = Regex("""HrItem\(sid=([^,]+), time=(\d+), hr=(\d+)\)""")
    private val WEIGHT_ITEM_RE = Regex("""WeightItem\(time=(\d+), sid=([^,]+), weight=([0-9.]+)(?:, bmi=([0-9.]+))?\)""")

    private fun numProp(body: String, key: String): Double? {
        val m = Regex("""\b$key\s*=\s*(-?\d+(?:\.\d+)?)""").find(body) ?: return null
        return m.groupValues[1].toDoubleOrNull()
    }

    private fun jsonNum(objText: String, key: String): Double? {
        val m = Regex(""""$key"\s*:\s*(-?\d+(?:\.\d+)?)""").find(objText) ?: return null
        return m.groupValues[1].toDoubleOrNull()
    }

    private fun jsonStr(objText: String, key: String): String? {
        val m = Regex(""""$key"\s*:\s*"([^"]*)"""").find(objText) ?: return null
        return m.groupValues[1].takeIf { it.isNotBlank() && it != "null" }
    }

    /** 提取 JSON 顶层数组中每个一层或嵌套对象的文本块 */
    private fun extractJsonArrayObjects(json: String, arrayKey: String): List<String> {
        val keyMatch = Regex(""""$arrayKey"\s*:\s*\[""").find(json) ?: return emptyList()
        var idx = keyMatch.range.last + 1
        val n = json.length
        val out = mutableListOf<String>()
        var depth = 0
        var objStart = -1
        var inStr = false
        var esc = false

        while (idx < n) {
            val c = json[idx]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
            } else {
                when (c) {
                    '"' -> inStr = true
                    '{' -> {
                        if (depth == 0) objStart = idx
                        depth++
                    }
                    '}' -> {
                        depth--
                        if (depth == 0 && objStart >= 0) {
                            out += json.substring(objStart, idx + 1)
                            objStart = -1
                        }
                    }
                    ']' -> if (depth == 0) break
                }
            }
            idx++
        }
        return out
    }

    private fun epochSecToCnDate(sec: Long, offsetSec: Int = 8 * 3600): String {
        return Instant.ofEpochSecond(sec).atOffset(ZoneOffset.ofTotalSeconds(offsetSec)).toLocalDate().toString()
    }

    private fun cnDateTimeToIso(dtStr: String?, fallbackDate: String, fallbackHour: Int, fallbackMin: Int, nowMs: Long): String {
        val ms = try {
            if (!dtStr.isNullOrBlank()) {
                LocalDateTime.parse(dtStr.trim().take(16), DT_MIN_FMT).toInstant(CN_OFFSET).toEpochMilli()
            } else {
                LocalDate.parse(fallbackDate).atTime(fallbackHour, fallbackMin).toInstant(CN_OFFSET).toEpochMilli()
            }
        } catch (_: Throwable) {
            nowMs
        }
        return Instant.ofEpochMilli(ms.coerceAtMost(nowMs)).toString()
    }

    /** 自动识别并解析单个或多个文件内容（all_data.json 或 XiaomiFit.*.log），去重后返回标准 Sample 列表 */
    fun parseContents(contents: List<String>, nowMs: Long = System.currentTimeMillis()): List<Sample> {
        val merged = linkedMapOf<String, Sample>()
        val rawLogChunks = mutableListOf<String>()

        for (raw in contents) {
            val trimmed = raw.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("{")) {
                for (s in parseAllDataJson(trimmed, nowMs)) {
                    merged["${s.metric}_${s.ts}"] = s
                }
            } else {
                rawLogChunks += raw
            }
        }

        if (rawLogChunks.isNotEmpty()) {
            for (s in parseRawLogs(rawLogChunks, nowMs)) {
                merged["${s.metric}_${s.ts}"] = s
            }
        }

        return merged.values.toList()
    }

    /** 解析 export-mi-fitness-all.js 生成的 all_data.json */
    fun parseAllDataJson(jsonText: String, nowMs: Long = System.currentTimeMillis()): List<Sample> {
        val out = mutableListOf<Sample>()

        for (d in extractJsonArrayObjects(jsonText, "dailySummary")) {
            val date = jsonStr(d, "date")?.takeIf { it.length == 10 } ?: continue
            val endIso = cnDateTimeToIso(null, date, 23, 59, nowMs)

            jsonNum(d, "steps")?.takeIf { it > 0 }?.let {
                out += Sample("steps", endIso, it, "mi_fitness")
            }
            jsonNum(d, "distanceMeters")?.takeIf { it > 0 }?.let { distM ->
                val km = (distM / 100.0).roundToInt() / 10.0
                if (km > 0) out += Sample("distance", endIso, km, "mi_fitness")
            }
            jsonNum(d, "calories")?.takeIf { it > 0 }?.let {
                out += Sample("total_calories", endIso, it, "mi_fitness")
            }
            jsonNum(d, "sleepTotalMinutes")?.takeIf { it > 0 }?.let { sleepMin ->
                val wakeStr = jsonStr(d, "sleepWakeUpTime")
                val sleepIso = cnDateTimeToIso(wakeStr, date, 8, 0, nowMs)
                val hours = (sleepMin / 60.0 * 100.0).roundToInt() / 100.0
                out += Sample("sleep_duration", sleepIso, hours, "mi_fitness")
            }
            jsonNum(d, "restHrBpm")?.takeIf { it > 0 }?.let {
                out += Sample("resting_heart_rate", cnDateTimeToIso(null, date, 8, 0, nowMs), it, "mi_fitness")
            }
            jsonNum(d, "avgHrBpm")?.takeIf { it > 0 }?.let {
                out += Sample("heart_rate", cnDateTimeToIso(null, date, 12, 0, nowMs), it, "mi_fitness")
            }
        }

        for (h in extractJsonArrayObjects(jsonText, "hr")) {
            val date = jsonStr(h, "date")?.takeIf { it.length == 10 } ?: continue
            val latestBpm = jsonNum(h, "latestHrBpm")
            val latestTime = jsonStr(h, "latestTime")
            if (latestBpm != null && latestBpm > 0 && latestTime != null) {
                out += Sample("heart_rate", cnDateTimeToIso(latestTime, date, 12, 0, nowMs), latestBpm, "mi_fitness")
            }
        }

        for (w in extractJsonArrayObjects(jsonText, "weightRecords")) {
            val epoch = jsonNum(w, "epoch")?.toLong() ?: 0L
            val kg = jsonNum(w, "weightKg") ?: 0.0
            if (epoch > 0L && kg > 0.0) {
                val ts = Instant.ofEpochMilli((epoch * 1000L).coerceAtMost(nowMs)).toString()
                out += Sample("weight", ts, kg, "mi_fitness")
            }
        }

        return out
    }

    /** 直接解析原始 XiaomiFit.*.log 文本（与 export-mi-fitness-all.js 算法严格对齐） */
    fun parseRawLogs(logTexts: List<String>, nowMs: Long = System.currentTimeMillis()): List<Sample> {
        data class SleepRec(val date: String, val totalMin: Double, val wakeIso: String, val hasSegments: Boolean, val logTs: String)
        data class HrRec(val date: String, val restBpm: Double?, val avgBpm: Double, val latestBpm: Double?, val latestIso: String?)

        val sleepByDate = mutableMapOf<String, SleepRec>()
        val stepsByDate = mutableMapOf<String, Double>()
        val distMetersByDate = mutableMapOf<String, Double>()
        val calByDate = mutableMapOf<String, Double>()
        val hrByDate = mutableMapOf<String, HrRec>()
        val weightByEpoch = mutableMapOf<Long, Double>()

        val wakeTimeRe = Regex(""""wake_up_time"\s*:\s*(\d+)""")

        for (text in logTexts) {
            for (line in text.lineSequence()) {
                if (line.isBlank()) continue

                // 1. 睡眠 DailyReportDao JSON
                if (line.contains("queryDailyReportEntitySync: dataType = SLEEP")) {
                    val m = SLEEP_DAO_RE.find(line)
                    if (m != null) {
                        val logTs = m.groupValues[1]
                        val epoch = m.groupValues[2].toLongOrNull()
                        val valJson = m.groupValues[3]
                        val totalMin = jsonNum(valJson, "total_duration") ?: 0.0
                        if (epoch != null && totalMin > 0) {
                            val offsetSec = jsonNum(valJson, "zone_offset")?.toInt() ?: (8 * 3600)
                            val date = epochSecToCnDate(epoch, offsetSec)
                            val wakes = wakeTimeRe.findAll(valJson).mapNotNull { it.groupValues[1].toLongOrNull() }.toList()
                            val lastWake = wakes.maxOrNull() ?: 0L
                            val wakeIso = if (lastWake > 0L) {
                                Instant.ofEpochMilli((lastWake * 1000L).coerceAtMost(nowMs)).toString()
                            } else {
                                cnDateTimeToIso(null, date, 8, 0, nowMs)
                            }
                            val cand = SleepRec(date, totalMin, wakeIso, wakes.isNotEmpty(), logTs)
                            val prev = sleepByDate[date]
                            if (prev == null || (cand.hasSegments && !prev.hasSegments) ||
                                (cand.hasSegments == prev.hasSegments && cand.totalMin >= prev.totalMin)
                            ) {
                                sleepByDate[date] = cand
                            }
                        }
                    }
                } else if (line.contains("AllDaySleepReport{")) {
                    val m = ALLDAY_SLEEP_RE.find(line)
                    if (m != null) {
                        val body = m.groupValues[1]
                        val totalMin = numProp(body, "totalDuration") ?: 0.0
                        val timeSec = numProp(body, "time")?.toLong()
                        val tsStr = Regex("""timestamp\s*=\s*(\d{4}-\d{2}-\d{2})""").find(body)?.groupValues?.get(1)
                        val date = tsStr ?: timeSec?.let { epochSecToCnDate(it) }
                        if (date != null && totalMin > 0) {
                            val cand = SleepRec(date, totalMin, cnDateTimeToIso(null, date, 8, 0, nowMs), false, "")
                            val prev = sleepByDate[date]
                            if (prev == null || (!prev.hasSegments && cand.totalMin > prev.totalMin)) {
                                sleepByDate[date] = cand
                            }
                        }
                    }
                }

                // 2. 步数与距离 DailyStepReport
                if (line.contains("DailyStepReport(")) {
                    val body = line.substring(line.indexOf("DailyStepReport("))
                    val t = numProp(body, "time")?.toLong()
                    val steps = numProp(body, "steps")
                    if (t != null && steps != null && steps > 0) {
                        val date = epochSecToCnDate(t)
                        stepsByDate[date] = max(stepsByDate[date] ?: 0.0, steps)
                        numProp(body, "distance")?.takeIf { it > 0 }?.let { d ->
                            distMetersByDate[date] = max(distMetersByDate[date] ?: 0.0, d)
                        }
                        numProp(body, "calories")?.takeIf { it > 0 }?.let { c ->
                            calByDate[date] = max(calByDate[date] ?: 0.0, c)
                        }
                    }
                }

                // 3. 热量 DailyCalorieReport
                if (line.contains("DailyCalorieReport(")) {
                    val body = line.substring(line.indexOf("DailyCalorieReport("))
                    val t = numProp(body, "time")?.toLong()
                    val cal = numProp(body, "calories")
                    if (t != null && cal != null && cal > 0) {
                        val date = epochSecToCnDate(t)
                        calByDate[date] = max(calByDate[date] ?: 0.0, cal)
                    }
                }

                // 4. 每日目标达成 DailyGoalReport
                if (line.contains("DailyGoalReport(") && !line.contains("goals=[]")) {
                    val body = line.substring(line.indexOf("DailyGoalReport("))
                    val t = numProp(body, "time")?.toLong()
                    if (t != null) {
                        val date = epochSecToCnDate(t)
                        for (gm in GOAL_ITEM_RE.findAll(body)) {
                            val gType = gm.groupValues[1]
                            val achieved = gm.groupValues[3].toDoubleOrNull() ?: 0.0
                            if (achieved > 0) {
                                if (gType == "step") stepsByDate[date] = max(stepsByDate[date] ?: 0.0, achieved)
                                if (gType == "calorie") calByDate[date] = max(calByDate[date] ?: 0.0, achieved)
                            }
                        }
                    }
                }

                // 5. 心率 DailyHrReport（日志内数值为 bpm * 5）
                if (line.contains("DailyHrReport(") && !line.contains("avgHr=0,")) {
                    val body = line.substring(line.indexOf("DailyHrReport("))
                    val t = numProp(body, "time")?.toLong()
                    val avgRaw = numProp(body, "avgHr")
                    if (t != null && avgRaw != null && avgRaw > 0) {
                        val date = epochSecToCnDate(t)
                        val restRaw = numProp(body, "restHr")
                        val hm = HR_ITEM_RE.find(body)
                        val latestEpoch = hm?.groupValues?.get(2)?.toLongOrNull()
                        val latestRaw = hm?.groupValues?.get(3)?.toDoubleOrNull()
                        hrByDate[date] = HrRec(
                            date = date,
                            restBpm = restRaw?.takeIf { it > 0 }?.let { (it / 5.0).roundToInt().toDouble() },
                            avgBpm = (avgRaw / 5.0).roundToInt().toDouble(),
                            latestBpm = latestRaw?.takeIf { it > 0 }?.let { (it / 5.0).roundToInt().toDouble() },
                            latestIso = latestEpoch?.let { Instant.ofEpochMilli((it * 1000L).coerceAtMost(nowMs)).toString() }
                        )
                    }
                }

                // 6. 体重 DailyWeightReport
                if (line.contains("DailyWeightReport(") && !line.contains("weightRecordList=null")) {
                    val body = line.substring(line.indexOf("DailyWeightReport("))
                    for (wm in WEIGHT_ITEM_RE.findAll(body)) {
                        val epoch = wm.groupValues[1].toLongOrNull() ?: continue
                        val kg = wm.groupValues[3].toDoubleOrNull() ?: continue
                        if (epoch > 0L && kg > 0.0) weightByEpoch[epoch] = kg
                    }
                }
            }
        }

        val out = mutableListOf<Sample>()
        val allDates = (sleepByDate.keys + stepsByDate.keys + distMetersByDate.keys + calByDate.keys + hrByDate.keys).sorted()
        for (date in allDates) {
            val endIso = cnDateTimeToIso(null, date, 23, 59, nowMs)
            stepsByDate[date]?.takeIf { it > 0 }?.let { out += Sample("steps", endIso, it, "mi_fitness") }
            distMetersByDate[date]?.takeIf { it > 0 }?.let { m ->
                val km = (m / 100.0).roundToInt() / 10.0
                if (km > 0) out += Sample("distance", endIso, km, "mi_fitness")
            }
            calByDate[date]?.takeIf { it > 0 }?.let { out += Sample("total_calories", endIso, it, "mi_fitness") }
            sleepByDate[date]?.let { sl ->
                val hours = (sl.totalMin / 60.0 * 100.0).roundToInt() / 100.0
                out += Sample("sleep_duration", sl.wakeIso, hours, "mi_fitness")
            }
            hrByDate[date]?.let { hr ->
                hr.restBpm?.let { out += Sample("resting_heart_rate", cnDateTimeToIso(null, date, 8, 0, nowMs), it, "mi_fitness") }
                val bpm = hr.latestBpm ?: hr.avgBpm
                val ts = hr.latestIso ?: cnDateTimeToIso(null, date, 12, 0, nowMs)
                out += Sample("heart_rate", ts, bpm, "mi_fitness")
            }
        }
        for ((epoch, kg) in weightByEpoch.entries.sortedBy { it.key }) {
            val ts = Instant.ofEpochMilli((epoch * 1000L).coerceAtMost(nowMs)).toString()
            out += Sample("weight", ts, kg, "mi_fitness")
        }
        return out
    }
}

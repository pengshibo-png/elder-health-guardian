package com.eldercare.app

import com.eldercare.app.health.MiFitnessImporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 小米运动健康（all_data.json 与原始日志文本）解析测试 */
class MiFitnessImporterTest {

    private val nowMs = java.time.Instant.parse("2026-11-21T10:00:00Z").toEpochMilli()

    @Test
    fun parseAllDataJson_extractsStepsSleepHrAndWeight() {
        val json = """
        {
          "dailySummary": [
            {
              "date": "2026-11-21",
              "steps": 2472,
              "distanceMeters": 885,
              "calories": 98,
              "sleepTotalMinutes": 448,
              "sleepWakeUpTime": "2026-11-21 08:48",
              "restHrBpm": 67,
              "avgHrBpm": 80
            }
          ],
          "weightRecords": [
            { "epoch": 1795254596, "weightKg": 60.0 }
          ]
        }
        """.trimIndent()

        val samples = MiFitnessImporter.parseContents(listOf(json), nowMs)
        val byMetric = samples.associateBy { it.metric }

        assertEquals(2472.0, byMetric["steps"]!!.value, 0.01)
        assertEquals(0.9, byMetric["distance"]!!.value, 0.01)
        assertEquals(98.0, byMetric["total_calories"]!!.value, 0.01)
        assertEquals(7.47, byMetric["sleep_duration"]!!.value, 0.01)
        assertEquals(67.0, byMetric["resting_heart_rate"]!!.value, 0.01)
        assertEquals(80.0, byMetric["heart_rate"]!!.value, 0.01)
        assertEquals(60.0, byMetric["weight"]!!.value, 0.01)
        assertTrue(samples.all { it.source == "mi_fitness" })
    }

    @Test
    fun parseRawLogs_extractsSleepStepsHrDiv5AndWeight() {
        val log = """
        2026-11-21 17:49:43.999|3.59.2|I|fitness_6039_18046|[DailyReportDao] >> queryDailyReportEntitySync: dataType = SLEEP, time = 1795190400, entity = FitnessDailyReportEntity(sid=default, viewTag='days', value='{"sleep_deep_duration":84,"sleep_light_duration":364,"segment_details":[{"bedtime":1795195204,"wake_up_time":1795222112,"duration":448}],"total_duration":448,"zone_offset":28800}')
        2026-11-21 12:00:00.000|3.59.2|I|RainbowWidget|DailyGoalReport(time=1795190400, goals=[GoalItem(type=2, type=calorie, goal=500, achieved=98), GoalItem(type=1, type=step, goal=10000, achieved=2472)])
        2026-11-10 20:00:00.000|3.59.2|I|fitness|DailyHrReport(time=1794240000, restHr=335, avgHr=400, maxHr=545, minHr=320, HrItem(sid=940123819, time=1794300000, hr=390))
        2026-11-21 17:50:00.000|3.59.2|I|fitness|DailyWeightReport(time=1756351787, weightRecordList=[WeightItem(time=1756351787, sid=xiaomiwear_app_manually, weight=63.0, bmi=22.59)])
        """.trimIndent()

        val samples = MiFitnessImporter.parseContents(listOf(log), nowMs)
        val byMetric = samples.associateBy { it.metric }

        assertEquals(2472.0, byMetric["steps"]!!.value, 0.01)
        assertEquals(98.0, byMetric["total_calories"]!!.value, 0.01)
        assertEquals(7.47, byMetric["sleep_duration"]!!.value, 0.01)
        assertEquals(67.0, byMetric["resting_heart_rate"]!!.value, 0.01) // 335 / 5
        assertEquals(78.0, byMetric["heart_rate"]!!.value, 0.01)         // 390 / 5
        assertEquals(63.0, byMetric["weight"]!!.value, 0.01)
    }
}

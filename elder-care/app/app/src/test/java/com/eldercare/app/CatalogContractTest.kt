package com.eldercare.app

import com.eldercare.app.catalog.MetricCatalog
import com.eldercare.app.health.HealthDataReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 契约一致性：读取器产出的每个指标都必须在字典里定义；字典无重复 id */
class CatalogContractTest {

    @Test
    fun readerMetrics_allDefinedInCatalog() {
        val missing = HealthDataReader.metricIds.filter { MetricCatalog.byId(it) == null }
        assertTrue("读取器产出了字典未定义的指标: $missing", missing.isEmpty())
    }

    @Test
    fun catalog_hasUsageAndBatteryMetrics() {
        assertNotNull(MetricCatalog.byId("phone_idle_hours"))
        assertNotNull(MetricCatalog.byId("phone_night_minutes"))
        assertNotNull(MetricCatalog.byId("phone_screen_minutes"))
        assertNotNull(MetricCatalog.byId("phone_unlock_count"))
        assertNotNull(MetricCatalog.byId("battery_level"))
    }

    @Test
    fun catalog_noDuplicateIds() {
        val ids = MetricCatalog.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }
}

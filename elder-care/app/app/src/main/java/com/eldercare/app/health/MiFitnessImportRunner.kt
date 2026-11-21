package com.eldercare.app.health

import android.content.Context
import android.net.Uri
import com.eldercare.app.data.ProfileStore
import com.eldercare.app.remote.ApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant

/**
 * 手机端文件选择器导入辅助：读取用户选中的 all_data.json 或 XiaomiFit.*.log，
 * 更新本地老人首页缓存，并在已配置接口时同步上传至云端 /ingest。
 */
object MiFitnessImportRunner {

    suspend fun importFromUris(
        context: Context,
        store: ProfileStore,
        uris: List<Uri>
    ): String = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext "未选择文件"
        val texts = mutableListOf<String>()
        for (u in uris) {
            try {
                context.contentResolver.openInputStream(u)?.bufferedReader(Charsets.UTF_8)?.use {
                    texts += it.readText()
                }
            } catch (_: Throwable) {
            }
        }
        if (texts.isEmpty()) return@withContext "无法读取所选文件"

        val samples = MiFitnessImporter.parseContents(texts)
        if (samples.isEmpty()) {
            return@withContext "未在文件中识别到小米运动健康记录（请选择 all_data.json 或 XiaomiFit.*.log）"
        }

        // 1) 更新本机最新值缓存，老人首页立即生效
        try {
            val root = if (store.lastValuesJson.isBlank()) JSONObject() else JSONObject(store.lastValuesJson)
            for (s in samples) {
                val tsMs = try { Instant.parse(s.ts).toEpochMilli() } catch (_: Throwable) { continue }
                val prev = root.optJSONObject(s.metric)
                if (prev == null || tsMs >= prev.optLong("ts", 0L)) {
                    root.put(s.metric, JSONObject().put("v", s.value).put("ts", tsMs))
                }
            }
            store.lastValuesJson = root.toString()
        } catch (_: Throwable) {
        }

        // 2) 若已配云端/联调地址，立即批量写入 /ingest
        val base = store.apiBaseUrl
        val token = store.apiToken
        val metricCount = samples.map { it.metric }.toSet().size
        if (!ApiClient.configured(base, token)) {
            val msg = "本地已导入 ${samples.size} 条记录（覆盖 $metricCount 项指标）；填好接口地址后可同步上云"
            store.lastSyncNote = msg
            return@withContext msg
        }

        val hcLatestTs = samples.maxOfOrNull { it.ts }
        val res = ApiClient.upload(
            baseUrl = base,
            token = token,
            subjectId = store.subjectId,
            samples = samples,
            hcLatestTs = hcLatestTs
        )
        res.fold(
            onSuccess = { saved ->
                val msg = "导入成功：解析 ${samples.size} 条（$metricCount 项指标），云端新增 $saved 条"
                store.lastSyncAt = System.currentTimeMillis()
                store.lastSyncNote = msg
                msg
            },
            onFailure = { e ->
                "本地已缓存 ${samples.size} 条，但上传云端失败：${e.message}"
            }
        )
    }
}

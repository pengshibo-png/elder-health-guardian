package com.eldercare.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eldercare.app.catalog.ConditionCatalog
import com.eldercare.app.catalog.MetricCatalog
import com.eldercare.app.data.ProfileStore
import com.eldercare.app.remote.ApiClient
import com.eldercare.app.ui.a.AChip
import com.eldercare.app.ui.a.AMetricLineOrEmpty
import com.eldercare.app.ui.a.ARule
import com.eldercare.app.ui.a.ASub
import com.eldercare.app.ui.a.ATabBar
import com.eldercare.app.ui.a.ATitle
import com.eldercare.app.ui.a.Kicker
import com.eldercare.app.ui.a.Quote
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 家属端 · A 方案（胭脂宣纸）
 *
 * 排版语言：衬线标题 + 1dp 细线 + 大留白 + 冷色数字，不用卡片和阴影。
 * 字号按真机适老化上调：正文 16–17sp、标签 14sp、触控 48dp+。
 */
@Composable
fun CaregiverHome() {
    var tab by remember { mutableIntStateOf(0) }
    val ctx = LocalContext.current
    val store = remember(ctx) { ProfileStore(ctx.applicationContext) }
    var remote by remember { mutableStateOf<ApiClient.QueryResult?>(null) }
    var remoteError by remember { mutableStateOf<String?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }

    // 每 60 秒拉一次 /query：真实样本 + 真实告警（配置好接口才轮询）
    LaunchedEffect(refreshKey) {
        while (true) {
            val base = store.apiBaseUrl
            val token = store.apiToken
            if (ApiClient.configured(base, token)) {
                ApiClient.query(base, token, store.subjectId)
                    .onSuccess { remote = it; remoteError = null }
                    .onFailure { remoteError = it.message ?: "连接失败" }
            } else {
                remote = null
                remoteError = null
            }
            delay(60_000)
        }
    }

    Column(Modifier.fillMaxSize().background(ScreenBg)) {
        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> HomeTab(store, remote, remoteError)
                1 -> MetricsTabA(remote)
                2 -> AlertTab(remote, store) { refreshKey++ }
                3 -> SummaryTabA()
                else -> ProfileTab(store)
            }
        }
        ARule()
        ATabBar(listOf("首页", "指标", "提醒", "小结", "档案"), tab) { tab = it }
    }
}

/** 从 /query 样本里取每指标最新值 */
private fun latestValues(remote: ApiClient.QueryResult?): Map<String, ApiClient.RemoteSample> {
    if (remote == null) return emptyMap()
    val out = mutableMapOf<String, ApiClient.RemoteSample>()
    for (s in remote.samples) {
        val prev = out[s.metric]
        if (prev == null || s.ts > prev.ts) out[s.metric] = s
    }
    return out
}

private fun fmtValue(v: Double?): String? = v?.let { ElderUiLogic.format(it) }

private fun fmtTime(iso: String): String {
    return try {
        Instant.parse(iso).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
    } catch (e: Throwable) { iso }
}

/** 顶部一句话：由真实告警推导，不再写死"今天很好" */
private fun headlineFor(name: String, remote: ApiClient.QueryResult?): String {
    if (remote == null) return "${name}今天\n很好。"
    val open = remote.alerts.filter { it.state == "open" || it.state == "deferred" }
    return when {
        open.any { it.severity == "L1" && it.category() == "health" } -> "${name}需要\n关注。"
        open.any { it.severity == "L1" } -> "监控中断，\n需要看看。"
        open.any { it.severity == "L2" } -> "${name}有点\n不对劲。"
        else -> "${name}今天\n很好。"
    }
}

private fun ApiClient.RemoteAlert.category(): String =
    if (metric == "data_freshness" || metric == "battery_level") "system" else "health"

private fun freshnessLine(remote: ApiClient.QueryResult?, error: String?): String {
    if (error != null) return "连接失败：$error"
    if (remote == null) return "演示数据 · 在「档案」里填接口地址即可连接"
    val newest = remote.samples.maxOfOrNull { it.ts } ?: remote.lastReportAt
    if (newest == null) return "还没有收到数据 · 确认采集端已配置并上报"
    return try {
        val gapMin = (System.currentTimeMillis() - Instant.parse(newest).toEpochMilli()) / 60000
        when {
            gapMin < 1 -> "刚刚更新"
            gapMin < 60 -> "$gapMin 分钟前刚更新"
            gapMin < 360 -> "上次更新在 ${gapMin / 60} 小时前"
            else -> "已 ${gapMin / 60} 小时没有数据 · 看看手表是否佩戴/有电"
        }
    } catch (e: Throwable) { "上次更新：${fmtTime(newest)}" }
}

/* ---------------- 首页 ---------------- */

/** 演示值：接入后端后由 /query 返回替换。没有数据的指标显示"暂无数据" */
private val demoValues: Map<String, String> = mapOf(
    "heart_rate" to "72",
    "resting_heart_rate" to "68",
    "spo2" to "96",
    "respiratory_rate" to "16",
    "steps" to "1240",
    "sleep_duration" to "7.2",
    "body_temperature" to "36.5",
    "blood_pressure_systolic" to "128",
    "blood_pressure_diastolic" to "78",
    "phone_screen_minutes" to "102",
)

@Composable
private fun HomeTab(store: ProfileStore, remote: ApiClient.QueryResult?, error: String?) {
    val homeIds = store.homeMetrics
    val latest = latestValues(remote)
    val isDemo = remote == null && error == null
    val openAlerts = remote?.alerts?.filter { it.state == "open" || it.state == "deferred" } ?: emptyList()

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp)
            .padding(top = 44.dp, bottom = 24.dp)
    ) {
        ATitle(headlineFor(store.subjectName, remote))
        Spacer(Modifier.height(12.dp))
        ASub(freshnessLine(remote, error))

        Spacer(Modifier.height(38.dp))

        homeIds.forEachIndexed { index, id ->
            val def = MetricCatalog.byId(id) ?: return@forEachIndexed
            val value = if (isDemo) demoValues[id] else fmtValue(latest[id]?.valueNum)
            AMetricLineOrEmpty(
                label = def.label,
                value = value,
                unit = def.unit,
                placeholder = "暂无数据"
            )
            ARule()
        }

        Spacer(Modifier.height(26.dp))
        ASub("这三项可在「档案」里更换")

        Spacer(Modifier.height(40.dp))

        if (openAlerts.isEmpty()) {
            Quote("都挺好，\n不用惦记。")
        } else {
            Quote("有 ${openAlerts.size} 条提醒，\n去「提醒」页看看。")
        }
    }
}

/* ---------------- 指标（全部列出，缺数据给占位） ---------------- */

@Composable
private fun MetricsTabA(remote: ApiClient.QueryResult?) {
    val total = MetricCatalog.all.size
    val latest = latestValues(remote)
    val isDemo = remote == null
    val withData = if (isDemo) MetricCatalog.all.count { demoValues.containsKey(it.id) }
        else MetricCatalog.all.count { latest[it.id]?.valueNum != null }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp)
            .padding(top = 44.dp, bottom = 24.dp)
    ) {
        ATitle("全部指标")
        Spacer(Modifier.height(12.dp))
        ASub("共 $total 项，其中 $withData 项有数据；其余显示「暂无数据」")

        Spacer(Modifier.height(30.dp))

        MetricCatalog.all.groupBy { it.group }.forEach { (group, metrics) ->
            Kicker(group.label)
            Spacer(Modifier.height(10.dp))
            ARule()
            metrics.forEach { m ->
                AMetricLineOrEmpty(
                    label = m.label,
                    value = if (isDemo) demoValues[m.id] else fmtValue(latest[m.id]?.valueNum),
                    unit = m.unit,
                    placeholder = if (m.hcRecord.isEmpty()) "本机统计" else "暂无数据"
                )
                ARule()
            }
            Spacer(Modifier.height(28.dp))
        }

        ASub("「暂无数据」表示设备没写入这类数据，或还没授权读取，不代表不正常。")
    }
}

/* ---------------- 提醒 ---------------- */

@Composable
private fun AlertTab(remote: ApiClient.QueryResult?, store: ProfileStore, onRefresh: () -> Unit) {
    val scope = rememberCoroutineScope()
    val isDemo = remote == null
    val active = remote?.alerts?.filter { it.state == "open" || it.state == "deferred" } ?: emptyList()

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp)
            .padding(top = 44.dp, bottom = 24.dp)
    ) {
        if (isDemo) {
            ATitle("有一次\n偏低")
            Spacer(Modifier.height(12.dp))
            ASub("演示数据 · 配置接口后显示真实告警")
            Spacer(Modifier.height(32.dp))
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                Box(Modifier.width(2.dp).fillMaxHeight().background(Pink))
                Column(Modifier.background(PinkWash).fillMaxWidth().padding(22.dp)) {
                    Text("血氧 92%", fontSize = 21.sp, color = Pink, letterSpacing = 1.sp)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "24小时内第3次落在90–94%区间。\n今晚睡前再测一次就好。",
                        fontSize = 16.sp, lineHeight = 26.sp, color = InkMuted
                    )
                }
            }
            Spacer(Modifier.height(44.dp))
            Quote("不需要现在做什么。", muted = true)
            return@Column
        }

        if (active.isEmpty()) {
            ATitle("今天没有\n告警")
            Spacer(Modifier.height(12.dp))
            ASub("规则引擎持续在跑，有事会出现在这里")
            Spacer(Modifier.height(44.dp))
            Quote("都挺好，\n不用惦记。")
            return@Column
        }

        ATitle("有 ${active.size} 条\n提醒")
        Spacer(Modifier.height(12.dp))
        ASub("L1 紧急 · L2 注意 · L3 趋势 · 系统提醒")
        Spacer(Modifier.height(32.dp))

        active.forEach { a ->
            val accent = when {
                a.metric == "data_freshness" || a.metric == "battery_level" -> AlertAmber
                a.severity == "L1" -> Danger
                a.severity == "L3" -> Cool
                else -> Pink
            }
            val wash = when {
                a.metric == "data_freshness" || a.metric == "battery_level" -> AlertAmberWash
                a.severity == "L3" -> Mist
                else -> PinkWash
            }
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                Box(Modifier.width(2.dp).fillMaxHeight().background(accent))
                Column(Modifier.background(wash).fillMaxWidth().padding(22.dp)) {
                    Text(
                        "[${a.severity}] ${a.label}" + (a.value?.let { " ${ElderUiLogic.format(it)}${a.unit}" } ?: ""),
                        fontSize = 20.sp, color = accent, letterSpacing = 0.5.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(a.reason, fontSize = 16.sp, lineHeight = 26.sp, color = InkMuted)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        fmtTime(a.firedAt) + if (a.deferred || a.state == "deferred") " · 夜间静默，早8点汇总" else "",
                        fontSize = 13.sp, color = InkMuted
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        TextButton(onClick = {
                            scope.launch {
                                ApiClient.ack(store.apiBaseUrl, store.apiToken, a.id, "acked")
                                onRefresh()
                            }
                        }) { Text("知道了", color = accent, fontSize = 15.sp) }
                        TextButton(onClick = {
                            scope.launch {
                                ApiClient.ack(store.apiBaseUrl, store.apiToken, a.id, "ignored")
                                onRefresh()
                            }
                        }) { Text("忽略", color = InkMuted, fontSize = 15.sp) }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }

        Quote("确认过的告警不会再重复刷屏。", muted = true)
    }
}

/* ---------------- 小结（AI 解释层） ---------------- */

/** 排版用的示例数据；配置好接口后由 /analyze 返回替换 */
private val demoReport = ApiClient.Report(
    headline = "这周比上周安静。",
    generatedAt = "",
    cached = false,
    paragraphs = listOf(
        "走路一共 8,640 步，比上周少了三成。",
        "血氧在周三夜里掉到 92%，持续十二分钟后回到 96%。",
        "睡眠平均 6 小时 40 分，比上周短了四十分钟。"
    ),
    concerns = listOf(
        "血氧出现过一次夜间下降",
        "活动量连续三天低于个人基线"
    ),
    suggestions = listOf(
        "今晚睡前再测一次血氧",
        "白天陪她在家门口走十分钟"
    ),
    seeDoctor = false
)

@Composable
private fun SummaryTabA() {
    val ctx = LocalContext.current
    val store = remember(ctx) { ProfileStore(ctx.applicationContext) }

    var report by remember { mutableStateOf(demoReport) }
    var isDemo by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(refreshKey) {
        val base = store.apiBaseUrl
        val token = store.apiToken
        if (!ApiClient.configured(base, token)) {
            report = demoReport
            isDemo = true
            errorText = null
            return@LaunchedEffect
        }
        loading = true
        errorText = null
        val result = ApiClient.analyze(base, token, store.subjectId, "week", force = refreshKey > 0)
        result
            .onSuccess { report = it; isDemo = false }
            .onFailure {
                errorText = it.message ?: "连接失败"
                // 失败时保留上一份结果，不留空白页
                if (report === demoReport) isDemo = true
            }
        loading = false
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp)
            .padding(top = 44.dp, bottom = 24.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Kicker("AI 小结")
                Spacer(Modifier.height(10.dp))
                ATitle("这一周")
            }
            Text(
                if (loading) "生成中…" else "重新生成",
                fontSize = 15.sp,
                color = Pink,
                modifier = Modifier.clickable(enabled = !loading) { refreshKey += 1 }
            )
        }

        Spacer(Modifier.height(10.dp))
        ASub(
            when {
                errorText != null -> "连接失败：$errorText · 已保留上次结果"
                isDemo -> "演示数据 · 在「档案」里填接口地址即可连接"
                loading -> "正在读取本期数据…"
                else -> "基于最近 7 天数据 · ${if (report.cached) "缓存结果" else "新生成"}"
            }
        )

        Spacer(Modifier.height(30.dp))

        // 一句话结论：衬线大字，和"都挺好"同一层级
        Text(
            report.headline,
            fontFamily = Serif,
            fontSize = 25.sp,
            lineHeight = 38.sp,
            letterSpacing = 1.5.sp,
            color = Ink
        )

        Spacer(Modifier.height(22.dp))
        ARule()
        Spacer(Modifier.height(22.dp))

        report.paragraphs.forEach { p ->
            Text(p, fontSize = 17.sp, lineHeight = 31.sp, color = Ink.copy(alpha = 0.86f))
            Spacer(Modifier.height(14.dp))
        }

        if (report.concerns.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Kicker("要留意")
            Spacer(Modifier.height(14.dp))
            report.concerns.forEach { c ->
                Row(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
                    Box(Modifier.padding(top = 10.dp).width(5.dp).height(5.dp).background(Pink, CircleShape))
                    Spacer(Modifier.width(12.dp))
                    Text(c, fontSize = 16.sp, lineHeight = 26.sp, color = Ink.copy(alpha = 0.86f))
                }
            }
        }

        if (report.suggestions.isNotEmpty()) {
            Spacer(Modifier.height(26.dp))
            Kicker("可以做的")
            Spacer(Modifier.height(14.dp))
            report.suggestions.forEach { s ->
                Row(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
                    Box(Modifier.padding(top = 10.dp).width(5.dp).height(5.dp).background(Cool, CircleShape))
                    Spacer(Modifier.width(12.dp))
                    Text(s, fontSize = 16.sp, lineHeight = 26.sp, color = Ink.copy(alpha = 0.86f))
                }
            }
        }

        if (report.seeDoctor) {
            Spacer(Modifier.height(28.dp))
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                Box(Modifier.width(2.dp).fillMaxHeight().background(AlertAmber))
                Column(Modifier.background(AlertAmberWash).fillMaxWidth().padding(20.dp)) {
                    Text("建议就医确认", fontSize = 17.sp, color = AlertAmber)
                    Spacer(Modifier.height(8.dp))
                    Text("这不是诊断，只是提示把这几项数据带给医生看。", fontSize = 15.sp, lineHeight = 24.sp, color = InkMuted)
                }
            }
        }

        Spacer(Modifier.height(36.dp))
        ARule()
        Spacer(Modifier.height(16.dp))
        ASub("由 AI 根据本期数据生成，仅供参考，不构成医疗建议。数据本身由设备测量，未经修改。")
    }
}

/* ---------------- 档案：首页三项 + 基础病 + 自定义 ---------------- */

private val homeCandidates = listOf(
    "heart_rate", "spo2", "steps",
    "resting_heart_rate", "respiratory_rate", "sleep_duration"
)

private val medIds = listOf("antihypertensive", "beta_blocker", "anticoagulant", "insulin", "diuretic", "steroid")
private val diseaseIds = listOf(
    "hypertension", "chf_placeholder", "afib", "diabetes", "copd",
    "arthritis", "osteoporosis", "stroke", "alzheimer", "ckd"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileTab(store: ProfileStore) {
    var homeIds by remember { mutableStateOf(store.homeMetrics) }
    var selected by remember { mutableStateOf(store.conditions) }
    var customDiseases by remember { mutableStateOf(store.customConditions) }
    var customMeds by remember { mutableStateOf(store.customMeds) }

    var name by remember { mutableStateOf(store.subjectName) }
    var diseaseInput by remember { mutableStateOf("") }
    var medInput by remember { mutableStateOf("") }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp)
            .padding(top = 44.dp, bottom = 24.dp)
    ) {
        ATitle("健康档案")
        Spacer(Modifier.height(12.dp))
        ASub("第一个输入框是称呼，首页标题会用它")

        // 称呼：首页标题直接用这个
        Spacer(Modifier.height(24.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it
                    store.subjectName = it
                },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("称呼", fontSize = 14.sp) }
            )
        }

        // 首页三项
        Spacer(Modifier.height(28.dp))
        Kicker("首页显示（最多三项）")
        Spacer(Modifier.height(12.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            homeCandidates.forEach { id ->
                val def = MetricCatalog.byId(id) ?: return@forEach
                AChip(def.label, homeIds.contains(id)) {
                    homeIds = when {
                        homeIds.contains(id) -> homeIds - id
                        homeIds.size < 3 -> homeIds + id
                        else -> homeIds
                    }
                    store.homeMetrics = homeIds
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        ASub("默认给的是心率、血氧、步数：两项生命体征 + 一项功能状态")

        // 基础病
        Spacer(Modifier.height(34.dp))
        Kicker("基础病")
        Spacer(Modifier.height(12.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            diseaseIds.forEach { id ->
                val def = ConditionCatalog.byId(id)
                val label = def?.label?.substringBefore(" /") ?: when (id) {
                    "chf_placeholder" -> "心力衰竭"
                    else -> id
                }
                AChip(label, selected.contains(id)) {
                    selected = if (selected.contains(id)) selected - id else selected + id
                    store.conditions = selected
                }
            }
        }

        // 自定义基础病
        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = diseaseInput,
                onValueChange = { diseaseInput = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("其他疾病，如：慢性胃炎", fontSize = 15.sp) }
            )
            TextButton(onClick = {
                val v = diseaseInput.trim()
                if (v.isNotEmpty()) {
                    customDiseases = customDiseases + v
                    store.customConditions = customDiseases
                    diseaseInput = ""
                }
            }) { Text("添加", color = Pink, fontSize = 16.sp) }
        }

        if (customDiseases.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                customDiseases.forEach { name ->
                    AChip("$name  ×", true) {
                        customDiseases = customDiseases - name
                        store.customConditions = customDiseases
                    }
                }
            }
        }

        // 长期用药
        Spacer(Modifier.height(34.dp))
        Kicker("长期用药")
        Spacer(Modifier.height(12.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            medIds.forEach { id ->
                val def = ConditionCatalog.byId(id) ?: return@forEach
                AChip(def.label.substringBefore("（"), selected.contains(id)) {
                    selected = if (selected.contains(id)) selected - id else selected + id
                    store.conditions = selected
                }
            }
        }

        // 自定义用药
        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = medInput,
                onValueChange = { medInput = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("其他药名，如：阿司匹林", fontSize = 15.sp) }
            )
            TextButton(onClick = {
                val v = medInput.trim()
                if (v.isNotEmpty()) {
                    customMeds = customMeds + v
                    store.customMeds = customMeds
                    medInput = ""
                }
            }) { Text("添加", color = Pink, fontSize = 16.sp) }
        }

        if (customMeds.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                customMeds.forEach { name ->
                    AChip("$name  ×", true) {
                        customMeds = customMeds - name
                        store.customMeds = customMeds
                    }
                }
            }
        }

        Spacer(Modifier.height(36.dp))
        ARule()
        Spacer(Modifier.height(26.dp))
        Kicker("接口连接")
        Spacer(Modifier.height(12.dp))

        var apiUrl by remember { mutableStateOf(store.apiBaseUrl) }
        var apiToken by remember { mutableStateOf(store.apiToken) }
        var subjectId by remember { mutableStateOf(store.subjectId) }

        OutlinedTextField(
            value = subjectId,
            onValueChange = { subjectId = it; store.subjectId = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("档案 ID（subjectId）", fontSize = 14.sp) },
            placeholder = { Text("grandma", fontSize = 14.sp) }
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = apiUrl,
            onValueChange = { apiUrl = it; store.apiBaseUrl = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("接口地址", fontSize = 14.sp) },
            placeholder = { Text("https://xxx.app.tcloudbase.com/api", fontSize = 14.sp) }
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = apiToken,
            onValueChange = { apiToken = it; store.apiToken = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("x-token", fontSize = 14.sp) },
            placeholder = { Text("ec_...", fontSize = 14.sp) }
        )
        Spacer(Modifier.height(12.dp))
        ASub("填好后回到「小结」页点刷新。这里填的是自家 token，DeepSeek 的 key 不进手机。")

        Spacer(Modifier.height(28.dp))
        ARule()
        Spacer(Modifier.height(18.dp))
        ASub("服用β受体阻滞剂会让心率整体偏低，不勾选容易漏报；自己填的药名会一起保存。")
    }
}

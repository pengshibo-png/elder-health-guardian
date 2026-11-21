package com.eldercare.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.rememberCoroutineScope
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
import com.eldercare.app.health.MiFitnessImportRunner
import com.eldercare.app.remote.ApiClient
import com.eldercare.app.ui.a.AChip
import com.eldercare.app.ui.a.AMetricLineOrEmpty
import com.eldercare.app.ui.a.ARule
import com.eldercare.app.ui.a.ASub
import com.eldercare.app.ui.a.ATabBar
import com.eldercare.app.ui.a.ATitle
import com.eldercare.app.ui.a.Kicker
import com.eldercare.app.ui.a.Quote
import com.eldercare.app.usage.AppUsageItem
import com.eldercare.app.usage.MemorySnapshot
import com.eldercare.app.usage.PhoneUsageSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/**
 * 家属端 · A 方案（胭脂宣纸）
 *
 * 六个标签页：首页 / 手机（分软件时长+解锁+内存存储） / 指标 / 提醒 / 小结 / 档案
 */
@Composable
fun CaregiverHome(onSwitchRole: () -> Unit = {}) {
    var tab by remember { mutableIntStateOf(0) }
    val ctx = LocalContext.current
    val store = remember(ctx) { ProfileStore(ctx.applicationContext) }
    var remote by remember { mutableStateOf<ApiClient.QueryResult?>(null) }
    var remoteError by remember { mutableStateOf<String?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }

    // 每 60 秒（或手动触发 refreshKey）拉一次 /query，并自动同步云端最新档案到本地
    LaunchedEffect(refreshKey) {
        while (true) {
            val base = store.apiBaseUrl
            val token = store.apiToken
            if (ApiClient.configured(base, token)) {
                ApiClient.query(base, token, store.subjectId)
                    .onSuccess { res ->
                        remote = res
                        remoteError = null
                        syncCloudSubjectIntoStore(store, res.subject)
                    }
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
                0 -> HomeTab(store, remote, remoteError, onOpenPhone = { tab = 1 }, onOpenAlerts = { tab = 3 })
                1 -> PhoneTabA(store, remote, remoteError) { refreshKey++ }
                2 -> MetricsTabA(remote)
                3 -> AlertTab(remote, store) { refreshKey++ }
                4 -> SummaryTabA(remote)
                else -> ProfileTab(store, onSaved = { refreshKey++ }, onSwitchRole = onSwitchRole)
            }
        }
        ARule()
        ATabBar(listOf("首页", "手机", "指标", "提醒", "小结", "档案"), tab) { tab = it }
    }
}

/** 若云端档案更新时间比本地新（或本地尚未改过档案），自动合并云端档案到本地 */
private fun syncCloudSubjectIntoStore(store: ProfileStore, subj: ApiClient.RemoteSubject?) {
    if (subj == null) return
    val cloudTs = subj.profileUpdatedAt ?: ""
    val localTs = store.profileUpdatedAt
    if (localTs.isBlank() || (cloudTs.isNotBlank() && cloudTs > localTs)) {
        if (subj.name.isNotBlank()) store.subjectName = subj.name
        if (subj.birthYear != null && subj.birthYear > 1900) store.birthYear = subj.birthYear
        store.conditions = subj.conditions
        store.customConditions = subj.customConditions
        store.customMeds = subj.customMeds
        if (subj.homeMetrics.isNotEmpty()) store.homeMetrics = subj.homeMetrics
        if (!subj.familyPhone.isNullOrBlank()) store.familyPhone = subj.familyPhone
        if (cloudTs.isNotBlank()) store.profileUpdatedAt = cloudTs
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

private fun fmtDurationMin(minutes: Double?): String {
    if (minutes == null || minutes.isNaN()) return "—"
    val total = minutes.roundToInt()
    if (total < 60) return "$total 分钟"
    val h = total / 60
    val m = total % 60
    return if (m > 0) "${h}小时${m}分" else "${h}小时"
}

private fun fmtTime(iso: String): String {
    return try {
        Instant.parse(iso).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
    } catch (_: Throwable) { iso }
}

/** 顶部一句话：由真实告警推导 */
private fun headlineFor(name: String, remote: ApiClient.QueryResult?): String {
    if (remote == null) return "${name}今天\n很好。"
    val open = remote.alerts.filter { it.state == "open" || it.state == "deferred" }
    return when {
        open.any { it.severity == "L1" && it.category() == "health" } -> "${name}需要\n关注。"
        open.any { it.severity == "L1" } -> "监控中断，\n需要看看。"
        open.any { it.severity == "L2" && it.category() == "health" } -> "${name}有点\n不对劲。"
        open.any { it.severity == "L2" } -> "有设备提醒，\n留意一下。"
        else -> "${name}今天\n很好。"
    }
}

private fun ApiClient.RemoteAlert.category(): String =
    if (metric == "data_freshness" || metric == "battery_level" || metric == "storage_used_pct") "system" else "health"

/** 穿戴数据新鲜度与手机本机统计分离，避免屏幕/内存上报掩盖手表断连 */
private fun freshnessLine(remote: ApiClient.QueryResult?, error: String?): String {
    if (error != null) return "连接失败：$error"
    if (remote == null) return "演示数据 · 在「档案」里填接口地址即可连接"
    val wearableNewest = remote.samples
        .filter { it.metric !in ElderUiLogic.PHONE_METRICS }
        .maxOfOrNull { it.ts }
        ?: remote.device?.hcLatestTs
    val anyNewest = wearableNewest ?: remote.samples.maxOfOrNull { it.ts } ?: remote.lastReportAt
    if (anyNewest == null) return "还没有收到数据 · 确认老人手机采集端已配置并上报"
    val prefix = if (wearableNewest != null) "手表数据" else "手机状态"
    return try {
        val gapMin = ((System.currentTimeMillis() - Instant.parse(anyNewest).toEpochMilli()) / 60000).coerceAtLeast(0)
        when {
            gapMin < 1 -> "$prefix · 刚刚更新"
            gapMin < 60 -> "$prefix · $gapMin 分钟前更新"
            gapMin < 360 -> "$prefix · ${gapMin / 60} 小时前更新"
            else -> "已 ${gapMin / 60} 小时没有新的$prefix · 看看设备是否佩戴/有电"
        }
    } catch (_: Throwable) { "上次更新：${fmtTime(anyNewest)}" }
}

/* ---------------- 演示数据 ---------------- */

private val demoValues: Map<String, String> = mapOf(
    "heart_rate" to "72",
    "resting_heart_rate" to "68",
    "spo2" to "96",
    "respiratory_rate" to "16",
    "steps" to "3,240",
    "sleep_duration" to "7.2",
    "body_temperature" to "36.5",
    "blood_pressure_systolic" to "128",
    "blood_pressure_diastolic" to "78",
    "phone_screen_minutes" to "115",
    "phone_unlock_count" to "26",
    "storage_used_pct" to "67.5",
    "storage_free_gb" to "41.6",
    "ram_used_pct" to "61.3"
)

private val demoPhoneUsage = PhoneUsageSnapshot(
    date = "今日演示",
    screenMinutes = 115.0,
    unlockCount = 26,
    apps = listOf(
        AppUsageItem("com.tencent.mm", "微信", 64.0),
        AppUsageItem("com.ss.android.ugc.aweme", "抖音", 28.0),
        AppUsageItem("com.ss.android.article.news", "今日头条", 14.0),
        AppUsageItem("com.miui.gallery", "相册", 5.0),
        AppUsageItem("com.android.contacts", "电话", 4.0)
    )
)

private val demoMemory = MemorySnapshot(
    storageTotalGb = 128.0,
    storageUsedGb = 86.4,
    storageFreeGb = 41.6,
    storageUsedPct = 67.5,
    ramTotalGb = 8.0,
    ramUsedGb = 4.9,
    ramAvailGb = 3.1,
    ramUsedPct = 61.3
)

/* ---------------- 0. 首页 ---------------- */

@Composable
private fun HomeTab(
    store: ProfileStore,
    remote: ApiClient.QueryResult?,
    error: String?,
    onOpenPhone: () -> Unit,
    onOpenAlerts: () -> Unit
) {
    val homeIds = store.homeMetrics
    val latest = latestValues(remote)
    val isDemo = remote == null && error == null
    val openAlerts = remote?.alerts?.filter { it.state == "open" || it.state == "deferred" } ?: emptyList()
    val displayName = remote?.subjectName?.takeIf { it.isNotBlank() } ?: store.subjectName

    val screenMin = if (isDemo) 115.0 else (remote?.device?.appUsage?.screenMinutes ?: latest["phone_screen_minutes"]?.valueNum)
    val unlockCnt = if (isDemo) 26 else (remote?.device?.appUsage?.unlockCount ?: latest["phone_unlock_count"]?.valueNum?.roundToInt())

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp)
            .padding(top = 44.dp, bottom = 24.dp)
    ) {
        ATitle(headlineFor(displayName, remote))
        Spacer(Modifier.height(12.dp))
        ASub(freshnessLine(remote, error))

        Spacer(Modifier.height(36.dp))

        homeIds.forEach { id ->
            val def = MetricCatalog.byId(id) ?: return@forEach
            val value = if (isDemo) demoValues[id] else fmtValue(latest[id]?.valueNum)
            AMetricLineOrEmpty(
                label = def.label,
                value = value,
                unit = def.unit,
                placeholder = "暂无数据"
            )
            ARule()
        }

        // 首页手机屏幕简报入口：一眼看到今日亮屏总时长与解锁次数，点击直达「手机」详情页
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { onOpenPhone() }
                .padding(vertical = 18.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("手机屏幕与存储", fontSize = 16.sp, color = InkMuted, letterSpacing = 1.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (screenMin != null) "今日亮屏 ${fmtDurationMin(screenMin)} · 解锁 ${unlockCnt ?: 0} 次"
                    else "点此查看用了哪些软件与内存存储",
                    fontSize = 14.sp,
                    color = Cool
                )
            }
            Text("查看明细 →", fontSize = 14.sp, color = Pink)
        }
        ARule()

        Spacer(Modifier.height(22.dp))
        ASub("上方三项健康指标可在「档案」里自由更换")

        Spacer(Modifier.height(34.dp))

        if (openAlerts.isEmpty()) {
            Quote("都挺好，\n不用惦记。")
        } else {
            Box(Modifier.clickable { onOpenAlerts() }) {
                Quote("有 ${openAlerts.size} 条提醒，\n点此去「提醒」页看看。")
            }
        }
    }
}

/* ---------------- 1. 手机（分软件时长排行 + 解锁次数 + 内存与存储） ---------------- */

@Composable
private fun PhoneTabA(
    store: ProfileStore,
    remote: ApiClient.QueryResult?,
    error: String?,
    onRefresh: () -> Unit
) {
    val isDemo = remote == null && error == null
    val latest = latestValues(remote)
    val displayName = remote?.subjectName?.takeIf { it.isNotBlank() } ?: store.subjectName

    val dev = remote?.device
    val usage = if (isDemo) demoPhoneUsage else dev?.appUsage
    val mem = if (isDemo) demoMemory else dev?.memory

    val screenMinutes = usage?.screenMinutes ?: latest["phone_screen_minutes"]?.valueNum
    val unlockCount = usage?.unlockCount ?: latest["phone_unlock_count"]?.valueNum?.roundToInt()
    val idleHours = if (isDemo) 0.4 else latest["phone_idle_hours"]?.valueNum
    val nightMinutes = if (isDemo) 0.0 else latest["phone_night_minutes"]?.valueNum
    val batteryPct = if (isDemo) 78 else dev?.batteryPct
    val charging = if (isDemo) false else dev?.charging

    val storagePct = mem?.storageUsedPct ?: latest["storage_used_pct"]?.valueNum
    val ramPct = mem?.ramUsedPct ?: latest["ram_used_pct"]?.valueNum

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp)
            .padding(top = 44.dp, bottom = 28.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Kicker("手机使用与系统存储")
                Spacer(Modifier.height(10.dp))
                ATitle("${displayName}的手机")
            }
            if (!isDemo) {
                Text(
                    "刷新",
                    fontSize = 15.sp,
                    color = Pink,
                    modifier = Modifier.clickable { onRefresh() }.padding(vertical = 6.dp)
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        val modelLine = listOfNotNull(
            if (isDemo) "演示数据（Xiaomi Redmi Note 13）" else listOf(dev?.brand ?: "", dev?.model ?: "").filter { it.isNotBlank() }.joinToString(" ").ifBlank { null },
            batteryPct?.let { "电量 $it%${if (charging == true) "（充电中）" else ""}" },
            dev?.lastReportAt?.let { "更新于 ${fmtTime(it)}" }
        ).joinToString(" · ")
        ASub(if (error != null) "连接失败：$error" else modelLine.ifBlank { "等待采集端上报设备信息" })

        Spacer(Modifier.height(30.dp))
        ARule()

        // 核心三数：今日总亮屏时长、今日共解锁次数、距上次操作手机
        AMetricLineOrEmpty(
            label = "今日屏幕使用时长",
            value = screenMinutes?.let { fmtDurationMin(it) },
            unit = screenMinutes?.let { "（共 ${it.roundToInt()} 分钟）" } ?: "",
            placeholder = "待开启使用统计权限"
        )
        ARule()
        AMetricLineOrEmpty(
            label = "今日解锁屏幕",
            value = unlockCount?.toString(),
            unit = "次",
            placeholder = "待开启使用统计权限"
        )
        ARule()
        AMetricLineOrEmpty(
            label = "距上次操作手机",
            value = idleHours?.let { String.format("%.1f", it) },
            unit = "小时",
            placeholder = "暂无记录"
        )
        ARule()
        if (nightMinutes != null && nightMinutes > 0.0) {
            AMetricLineOrEmpty(
                label = "昨夜 0–5 点使用",
                value = nightMinutes.roundToInt().toString(),
                unit = "分钟",
                placeholder = "0 分钟"
            )
            ARule()
        }

        // 各软件使用时长排行
        Spacer(Modifier.height(34.dp))
        Kicker("今日用了哪些软件（按使用时长排序）")
        Spacer(Modifier.height(12.dp))
        ARule()

        val apps = usage?.apps ?: emptyList()
        if (apps.isEmpty()) {
            Spacer(Modifier.height(16.dp))
            ASub(
                if (screenMinutes != null && screenMinutes == 0.0) "今天还没有长时间使用过具体软件。"
                else "暂未收到分软件使用明细。请在老人手机「采集端设置 → 状态」里点击开启「软件时长与解锁权限」。"
            )
        } else {
            val maxMin = (apps.maxOfOrNull { it.minutes } ?: 1.0).coerceAtLeast(1.0)
            apps.forEach { app ->
                val ratio = (app.minutes / maxMin).toFloat().coerceIn(0.03f, 1f)
                Column(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom
                    ) {
                        Text(app.name.ifBlank { app.pkg }, fontSize = 17.sp, color = Ink, fontWeight = FontWeight.Normal)
                        Text(fmtDurationMin(app.minutes), fontSize = 16.sp, color = Cool)
                    }
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .background(Line, RoundedCornerShape(2.dp))
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(ratio)
                                .height(4.dp)
                                .background(Pink, RoundedCornerShape(2.dp))
                        )
                    }
                }
                ARule()
            }
        }

        // 机身存储空间（ROM）与运行内存（RAM）
        Spacer(Modifier.height(36.dp))
        Kicker("内存与存储情况")
        Spacer(Modifier.height(14.dp))
        ARule()

        // 1) 机身内部存储（ROM）
        val stWarn = (storagePct ?: 0.0) >= 90.0
        val stColor = if (stWarn) AlertAmber else Cool
        Column(Modifier.fillMaxWidth().padding(vertical = 18.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                Text("机身储存空间（内部存储）", fontSize = 17.sp, color = Ink)
                Text(
                    storagePct?.let { "${String.format("%.1f", it)}%" } ?: "暂无数据",
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Light,
                    color = if (storagePct != null) stColor else InkMuted
                )
            }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(6.dp).background(Line, RoundedCornerShape(3.dp))) {
                val frac = ((storagePct ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
                Box(Modifier.fillMaxWidth(frac).height(6.dp).background(stColor, RoundedCornerShape(3.dp)))
            }
            Spacer(Modifier.height(10.dp))
            Text(
                if (mem != null && mem.storageTotalGb > 0) {
                    "已用 ${mem.storageUsedGb} GB / 共 ${mem.storageTotalGb} GB · 剩余可用 ${mem.storageFreeGb} GB"
                } else {
                    "等待采集端上报具体存储容量"
                },
                fontSize = 15.sp,
                color = InkMuted
            )
            if (stWarn) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "存储空间剩余不足 10%，微信聊天视频可能塞满，建议下次回家帮老人清理缓存。",
                    fontSize = 14.sp,
                    color = AlertAmber,
                    lineHeight = 21.sp
                )
            }
        }
        ARule()

        // 2) 运行内存（RAM）
        Column(Modifier.fillMaxWidth().padding(vertical = 18.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                Text("运行内存（RAM）", fontSize = 17.sp, color = Ink)
                Text(
                    ramPct?.let { "${String.format("%.1f", it)}%" } ?: "暂无数据",
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Light,
                    color = if (ramPct != null) Cool else InkMuted
                )
            }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(6.dp).background(Line, RoundedCornerShape(3.dp))) {
                val frac = ((ramPct ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
                Box(Modifier.fillMaxWidth(frac).height(6.dp).background(Cool, RoundedCornerShape(3.dp)))
            }
            Spacer(Modifier.height(10.dp))
            Text(
                if (mem != null && mem.ramTotalGb > 0) {
                    "已用 ${mem.ramUsedGb} GB / 共 ${mem.ramTotalGb} GB · 当前可用 ${mem.ramAvailGb} GB"
                } else {
                    "等待采集端上报运行内存状态"
                },
                fontSize = 15.sp,
                color = InkMuted
            )
        }
        ARule()

        Spacer(Modifier.height(22.dp))
        ASub("说明：只统计软件名称与前台使用时长，不读取任何聊天内容或个人照片隐私。")
    }
}

/* ---------------- 2. 指标（全部列出，缺数据给占位） ---------------- */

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

        ASub("「暂无数据」表示设备没写入这类数据，或还没授权读取，不代表身体不正常。")
    }
}

/* ---------------- 3. 提醒 ---------------- */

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
            ASub("规则引擎持续在跑，有异常或存储不足会出现在这里")
            Spacer(Modifier.height(44.dp))
            Quote("都挺好，\n不用惦记。")
            return@Column
        }

        ATitle("有 ${active.size} 条\n提醒")
        Spacer(Modifier.height(12.dp))
        ASub("L1 紧急 · L2 注意 · L3 趋势 · 系统与存储提醒")
        Spacer(Modifier.height(32.dp))

        active.forEach { a ->
            val isSys = a.metric == "data_freshness" || a.metric == "battery_level" || a.metric == "storage_used_pct"
            val accent = when {
                isSys -> AlertAmber
                a.severity == "L1" -> Danger
                a.severity == "L3" -> Cool
                else -> Pink
            }
            val wash = when {
                isSys -> AlertAmberWash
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

/* ---------------- 4. 小结（AI 解释层） ---------------- */

private val demoReport = ApiClient.Report(
    headline = "这周比上周安静。",
    generatedAt = "",
    cached = false,
    paragraphs = listOf(
        "走路日均 3,240 步，整体活动节奏平稳。",
        "血氧在周三夜里掉到 92%，随后回到 96%。",
        "今天手机主要用了微信 64 分钟、抖音 28 分钟，存储空间还剩 41.6 GB。"
    ),
    concerns = listOf(
        "血氧出现过一次夜间下降",
        "留意夜间手环佩戴松紧"
    ),
    suggestions = listOf(
        "今晚睡前再测一次血氧",
        "白天陪她在家门口走十分钟"
    ),
    seeDoctor = false
)

@Composable
private fun SummaryTabA(remote: ApiClient.QueryResult?) {
    val ctx = LocalContext.current
    val store = remember(ctx) { ProfileStore(ctx.applicationContext) }

    var report by remember(remote?.aiReport) { mutableStateOf(remote?.aiReport ?: demoReport) }
    var isDemo by remember(remote) { mutableStateOf(remote == null) }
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
        // 若 /query 已带回今日缓存报告且未点"重新生成"，直接展示，不白烧 Token
        if (refreshKey == 0 && remote?.aiReport != null) {
            report = remote.aiReport
            isDemo = false
            return@LaunchedEffect
        }
        loading = true
        errorText = null
        val result = ApiClient.analyze(base, token, store.subjectId, "week", force = refreshKey > 0)
        result
            .onSuccess { report = it; isDemo = false }
            .onFailure {
                errorText = it.message ?: "连接失败"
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
                else -> "基于最近 7 天数据 · ${if (report.cached) "今日缓存" else "最新生成"}"
            }
        )

        Spacer(Modifier.height(30.dp))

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

/* ---------------- 5. 档案：双向云同步 + 首页三项 + 基础病 + 接口配置 ---------------- */

private val homeCandidates = listOf(
    "heart_rate", "spo2", "steps",
    "resting_heart_rate", "respiratory_rate", "sleep_duration"
)

private val medIds = listOf("antihypertensive", "beta_blocker", "anticoagulant", "insulin", "diuretic", "steroid")
// 修复旧版将 heart_failure 错写成 chf_placeholder 的 Bug，并加入起搏器等关键项
private val diseaseIds = listOf(
    "hypertension", "heart_failure", "afib", "pacemaker", "diabetes", "copd",
    "sleep_apnea", "arthritis", "osteoporosis", "stroke", "alzheimer", "ckd"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileTab(
    store: ProfileStore,
    onSaved: () -> Unit,
    onSwitchRole: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var importNote by remember { mutableStateOf<String?>(null) }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            importNote = "正在解析并填入小米运动健康数据…"
            scope.launch {
                importNote = MiFitnessImportRunner.importFromUris(ctx, store, uris)
                onSaved()
            }
        }
    }

    var homeIds by remember { mutableStateOf(store.homeMetrics) }
    var selected by remember { mutableStateOf(store.conditions) }
    var customDiseases by remember { mutableStateOf(store.customConditions) }
    var customMeds by remember { mutableStateOf(store.customMeds) }

    var name by remember { mutableStateOf(store.subjectName) }
    var birthYearText by remember { mutableStateOf(store.birthYear.toString()) }
    var familyPhone by remember { mutableStateOf(store.familyPhone) }
    var diseaseInput by remember { mutableStateOf("") }
    var medInput by remember { mutableStateOf("") }
    var syncStatus by remember { mutableStateOf<String?>(null) }

    var apiUrl by remember { mutableStateOf(store.apiBaseUrl) }
    var apiToken by remember { mutableStateOf(store.apiToken) }
    var subjectId by remember { mutableStateOf(store.subjectId) }

    fun pushProfileToCloud(showFeedback: Boolean = false) {
        val ts = store.touchProfileUpdatedAt()
        if (!ApiClient.configured(store.apiBaseUrl, store.apiToken)) {
            if (showFeedback) syncStatus = "已保存在本机（填好下方接口地址与 x-token 后将同步上云）"
            onSaved()
            return
        }
        if (showFeedback) syncStatus = "正在同步档案到云端…"
        scope.launch {
            val res = ApiClient.saveProfile(
                baseUrl = store.apiBaseUrl,
                token = store.apiToken,
                subjectId = store.subjectId,
                name = store.subjectName,
                birthYear = store.birthYear,
                conditions = store.conditions,
                customConditions = store.customConditions,
                customMeds = store.customMeds,
                homeMetrics = store.homeMetrics,
                familyPhone = store.familyPhone,
                profileUpdatedAt = ts
            )
            res.fold(
                onSuccess = {
                    syncStatus = "已同步到云端（老人端与规则引擎将自动生效）"
                    onSaved()
                },
                onFailure = {
                    syncStatus = "云端同步失败：${it.message}"
                }
            )
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp)
            .padding(top = 44.dp, bottom = 24.dp)
    ) {
        ATitle("健康档案")
        Spacer(Modifier.height(12.dp))
        ASub("档案统一保存在云端，家属端或采集端修改后自动同步")

        Spacer(Modifier.height(24.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it
                    store.subjectName = it
                    store.touchProfileUpdatedAt()
                },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("称呼", fontSize = 14.sp) }
            )
            OutlinedTextField(
                value = birthYearText,
                onValueChange = {
                    birthYearText = it
                    it.toIntOrNull()?.takeIf { y -> y in 1900..2025 }?.let { y ->
                        store.birthYear = y
                        store.touchProfileUpdatedAt()
                    }
                },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("出生年份", fontSize = 14.sp) }
            )
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = familyPhone,
            onValueChange = {
                familyPhone = it
                store.familyPhone = it
                store.touchProfileUpdatedAt()
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("家人联系电话（供老人端一键拨打）", fontSize = 14.sp) },
            placeholder = { Text("13800000000", fontSize = 14.sp) }
        )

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
                    pushProfileToCloud()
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
                val def = ConditionCatalog.byId(id) ?: return@forEach
                val label = def.label.substringBefore(" /").substringBefore("（")
                AChip(label, selected.contains(id)) {
                    selected = if (selected.contains(id)) selected - id else selected + id
                    store.conditions = selected
                    pushProfileToCloud()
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
                    pushProfileToCloud()
                }
            }) { Text("添加", color = Pink, fontSize = 16.sp) }
        }

        if (customDiseases.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                customDiseases.forEach { item ->
                    AChip("$item  ×", true) {
                        customDiseases = customDiseases - item
                        store.customConditions = customDiseases
                        pushProfileToCloud()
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
                    pushProfileToCloud()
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
                    pushProfileToCloud()
                }
            }) { Text("添加", color = Pink, fontSize = 16.sp) }
        }

        if (customMeds.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                customMeds.forEach { item ->
                    AChip("$item  ×", true) {
                        customMeds = customMeds - item
                        store.customMeds = customMeds
                        pushProfileToCloud()
                    }
                }
            }
        }

        Spacer(Modifier.height(36.dp))
        ARule()
        Spacer(Modifier.height(26.dp))
        Kicker("接口连接")
        Spacer(Modifier.height(12.dp))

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
        Spacer(Modifier.height(14.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = { pushProfileToCloud(showFeedback = true) }) {
                Text("保存并同步档案到云端", color = Pink, fontSize = 16.sp)
            }
            Text(
                "切换角色（改为采集端）",
                fontSize = 14.sp,
                color = InkMuted,
                modifier = Modifier.clickable { onSwitchRole() }.padding(8.dp)
            )
        }
        if (syncStatus != null) {
            Spacer(Modifier.height(6.dp))
            Text(syncStatus!!, fontSize = 14.sp, color = Cool)
        }

        Spacer(Modifier.height(16.dp))
        ASub("填好后点击「保存并同步档案到云端」，首页与手机页会自动拉取最新数据。DeepSeek 的 key 只存云函数，不进手机。")

        Spacer(Modifier.height(24.dp))
        ARule()
        Spacer(Modifier.height(20.dp))
        Kicker("小米运动健康数据导入")
        Spacer(Modifier.height(8.dp))
        ASub("支持直接选择导出的 mi_fitness_all_data.json 或 XiaomiFit.*.log 日志文件，自动解析睡眠、步数、心率、体重并填入本软件。")
        Spacer(Modifier.height(10.dp))
        TextButton(onClick = { importLauncher.launch(arrayOf("*/*")) }) {
            Text("选择文件导入（JSON / 日志）", color = Pink, fontSize = 16.sp)
        }
        if (importNote != null) {
            Text(importNote!!, fontSize = 14.sp, color = Cool)
            Spacer(Modifier.height(8.dp))
        }

        Spacer(Modifier.height(18.dp))
        ARule()
        Spacer(Modifier.height(16.dp))
        ASub("服用β受体阻滞剂会让心率整体偏低，勾选后上下限都会自动调整；自己填的药名也会同步上云供周报参考。")
    }
}

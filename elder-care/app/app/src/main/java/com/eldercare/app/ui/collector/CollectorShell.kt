package com.eldercare.app.ui.collector

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.eldercare.app.catalog.MetricCatalog
import com.eldercare.app.data.ProfileStore
import com.eldercare.app.health.Capability
import com.eldercare.app.health.MiFitnessImportRunner
import com.eldercare.app.sync.SyncScheduler
import com.eldercare.app.ui.Cool
import com.eldercare.app.ui.Ink
import com.eldercare.app.ui.InkMuted
import com.eldercare.app.ui.Pink
import com.eldercare.app.ui.ScreenBg
import com.eldercare.app.ui.a.ARule
import com.eldercare.app.ui.a.ASub
import com.eldercare.app.ui.a.ATabBar
import com.eldercare.app.ui.a.ATitle
import com.eldercare.app.ui.a.Kicker
import com.eldercare.app.ui.a.Quote
import com.eldercare.app.usage.SystemStatsCollector
import com.eldercare.app.usage.UsageStatsCollector
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 采集端设置页（家属 setup 用）· A 方案细线排版。
 * 老人日常看到的是 ElderHome；这一页从首页"设置"进入。
 */
@Composable
fun CollectorShell(
    capabilities: List<Capability>?,
    probing: Boolean,
    conditions: Set<String>,
    metricsWithData: Int,
    onRequestPermissions: () -> Unit,
    onProbe: () -> Unit,
    onToggleCondition: (String) -> Unit,
    onCall: () -> Unit,
    onOpenUsageSettings: () -> Unit,
    onSwitchRole: () -> Unit,
    onBack: () -> Unit
) {
    var tab by remember { mutableIntStateOf(0) }

    Column(Modifier.fillMaxSize().background(ScreenBg)) {
        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> StatusTab(
                    capabilities = capabilities,
                    probing = probing,
                    metricsWithData = metricsWithData,
                    onRequestPermissions = onRequestPermissions,
                    onProbe = onProbe,
                    onCall = onCall,
                    onOpenUsageSettings = onOpenUsageSettings,
                    onGoProfile = { tab = 2 },
                    onSwitchRole = onSwitchRole,
                    onBack = onBack
                )
                1 -> MetricsTab(capabilities, onProbe)
                else -> ConditionsTab(conditions, onToggleCondition, onSwitchRole)
            }
        }
        ARule()
        ATabBar(listOf("状态", "指标", "档案"), tab) { tab = it }
    }
}

@Composable
private fun KvRow(label: String, value: String, valueColor: androidx.compose.ui.graphics.Color = Ink) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 15.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, fontSize = 16.sp, color = InkMuted)
        Text(value, fontSize = 16.sp, color = valueColor)
    }
}

@Composable
private fun StatusTab(
    capabilities: List<Capability>?,
    probing: Boolean,
    metricsWithData: Int,
    onRequestPermissions: () -> Unit,
    onProbe: () -> Unit,
    onCall: () -> Unit,
    onOpenUsageSettings: () -> Unit,
    onGoProfile: () -> Unit,
    onSwitchRole: () -> Unit,
    onBack: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val store = remember(ctx) { ProfileStore(ctx.applicationContext) }
    var resumeTick by remember { mutableIntStateOf(0) }
    var syncNote by remember { mutableStateOf(store.lastSyncNote) }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            syncNote = "正在导入小米运动健康文件…"
            scope.launch {
                syncNote = MiFitnessImportRunner.importFromUris(ctx, store, uris)
            }
        }
    }

    // 从系统设置（如使用情况访问权限页）返回时自动刷新权限状态
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
                syncNote = store.lastSyncNote
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 轮询显示最近一次同步结果，点击"立即同步"后无需退出重进即可看到变化
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_500)
            syncNote = store.lastSyncNote
        }
    }

    val usageOk = remember(ctx, resumeTick) { UsageStatsCollector(ctx.applicationContext).hasPermission() }
    val memSnap = remember(ctx, resumeTick) { SystemStatsCollector(ctx.applicationContext).collect().second }
    val missing = capabilities?.count { it.state == Capability.State.PERMISSION_MISSING } ?: 0
    val statusText = when {
        probing -> "正在检查设备能力…"
        capabilities == null -> "本机统计已就绪（未装 Health Connect 也可传手机数据）"
        missing > 0 -> "还有 $missing 项健康权限待开启"
        else -> "采集正常"
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp).padding(top = 44.dp, bottom = 24.dp)
    ) {
        Text("← 回到老人首页", fontSize = 16.sp, color = Pink,
            modifier = Modifier.clickable { onBack() }.padding(vertical = 8.dp))
        Spacer(Modifier.height(12.dp))
        ATitle("采集端设置")
        Spacer(Modifier.height(12.dp))
        ASub("这台手机负责读取手表健康数据、屏幕各软件时长及机身存储并上传")

        Spacer(Modifier.height(32.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).background(if (missing > 0) Pink else Cool, CircleShape))
            Spacer(Modifier.width(12.dp))
            Text(statusText, fontSize = 19.sp, color = if (missing > 0) Pink else Ink)
        }
        Spacer(Modifier.height(10.dp))
        ASub(
            if (capabilities == null) "若配有手表，请安装/更新 Health Connect 后点「重新检查」"
            else "已发现 $metricsWithData 项穿戴指标有数据"
        )

        Spacer(Modifier.height(30.dp))
        ARule()
        Spacer(Modifier.height(6.dp))

        KvRow("采集频率", "每 15 分钟自动上报")
        ARule()
        KvRow("指标总数", "${MetricCatalog.all.size} 项")
        ARule()
        KvRow("穿戴指标有数据", "$metricsWithData 项", if (metricsWithData > 0) Cool else InkMuted)
        ARule()
        if (memSnap != null) {
            KvRow(
                "本机存储 / 内存",
                "已用 ${memSnap.storageUsedPct.toInt()}%（剩 ${memSnap.storageFreeGb}G） · RAM ${memSnap.ramUsedPct.toInt()}%",
                Cool
            )
            ARule()
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = 15.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("接口连接", fontSize = 16.sp, color = InkMuted)
            Text(
                if (store.apiBaseUrl.isBlank() || store.apiToken.isBlank()) "去「档案」页配置 →" else "已配置（${store.subjectId}）",
                fontSize = 16.sp,
                color = if (store.apiBaseUrl.isBlank() || store.apiToken.isBlank()) Pink else Cool,
                modifier = Modifier.clickable { onGoProfile() }
            )
        }
        ARule()
        KvRow("家人电话", store.familyPhone.ifBlank { "去「档案」里填写" }, if (store.familyPhone.isBlank()) Pink else Ink)
        ARule()
        Row(
            Modifier.fillMaxWidth().padding(vertical = 15.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("软件时长与解锁权限", fontSize = 16.sp, color = InkMuted)
            Text(
                if (usageOk) "已允许（正在统计各软件时长）" else "去开启（看用了哪些软件）",
                fontSize = 16.sp,
                color = if (usageOk) Cool else Pink,
                modifier = if (usageOk) Modifier else Modifier.clickable { onOpenUsageSettings() }
            )
        }
        ARule()
        KvRow("上次上报", syncNote)

        Spacer(Modifier.height(34.dp))
        Kicker("快捷操作")
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            Text("健康数据授权", fontSize = 16.sp, color = Pink,
                modifier = Modifier.clickable { onRequestPermissions() }.padding(vertical = 6.dp))
            Text("立即同步一次", fontSize = 16.sp, color = Cool,
                modifier = Modifier.clickable {
                    syncNote = "正在采集并上报…"
                    SyncScheduler.triggerOnce(ctx)
                }.padding(vertical = 6.dp))
            Text("重新检查", fontSize = 16.sp, color = InkMuted,
                modifier = Modifier.clickable { onProbe() }.padding(vertical = 6.dp))
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "导入小米运动健康文件（JSON / 日志）",
            fontSize = 15.sp,
            color = Pink,
            modifier = Modifier.clickable { importLauncher.launch(arrayOf("*/*")) }.padding(vertical = 6.dp)
        )

        Spacer(Modifier.height(32.dp))
        Quote("授权只做一次，\n之后不会再打扰。")

        Spacer(Modifier.height(28.dp))
        ARule()
        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("测试拨打家人电话", fontSize = 15.sp, color = Pink,
                modifier = Modifier.clickable { onCall() }.padding(vertical = 6.dp))
            Text("切换角色（改为家属端）", fontSize = 15.sp, color = InkMuted,
                modifier = Modifier.clickable { onSwitchRole() }.padding(vertical = 6.dp))
        }
    }
}

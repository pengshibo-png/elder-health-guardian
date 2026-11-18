package com.eldercare.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import com.eldercare.app.data.ProfileStore
import com.eldercare.app.health.Capability
import com.eldercare.app.health.CapabilityProbe
import com.eldercare.app.sync.SyncScheduler
import com.eldercare.app.ui.CaregiverHome
import com.eldercare.app.ui.ElderCareTheme
import com.eldercare.app.ui.ElderHome
import com.eldercare.app.ui.ElderUiLogic
import com.eldercare.app.ui.Forest
import com.eldercare.app.ui.ForestSoft
import com.eldercare.app.ui.Ink
import com.eldercare.app.ui.InkMuted
import com.eldercare.app.ui.MetricValue
import com.eldercare.app.ui.Mist
import com.eldercare.app.ui.collector.CollectorShell
import kotlinx.coroutines.delay
import org.json.JSONObject

class MainActivity : ComponentActivity() {

    private val store by lazy { ProfileStore(this) }

    /** 递增即触发重新探测；授权返回后 +1 */
    private val probeTrigger = mutableIntStateOf(0)

    private val permissionLauncher =
        registerForActivityResult(PermissionController.createRequestPermissionResultContract()) {
            probeTrigger.intValue += 1
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            ElderCareTheme {
                // 角色持久化：进程被杀/重启后直接回到对应界面（采集端不再卡在角色选择页）
                var role by remember { mutableStateOf(store.role.ifBlank { null }) }
                val appCtx = this@MainActivity.applicationContext

                LaunchedEffect(role) {
                    if (role == "collector") SyncScheduler.schedule(appCtx)
                }

                Surface(Modifier.fillMaxSize(), color = Mist) {
                    when (role) {
                        "care" -> CaregiverHome()
                        "collector" -> CollectorRoot()
                        else -> RolePicker(onPick = {
                            store.role = it
                            role = it
                        })
                    }
                }
            }
        }
    }

    /** 采集端 = 老人手机：默认是老人首页，设置页给家属 setup 用 */
    @Composable
    private fun CollectorRoot() {
        val ctx = LocalContext.current
        var showSettings by remember { mutableStateOf(false) }
        var tick by remember { mutableIntStateOf(0) }

        // 每 60 秒重读一次缓存（SyncWorker 每 15 分钟写入新值）
        LaunchedEffect(Unit) {
            while (true) {
                delay(60_000)
                tick++
            }
        }

        if (showSettings) {
            CollectorScreen(onBack = { showSettings = false })
        } else {
            val state = remember(tick) {
                ElderUiLogic.derive(
                    name = store.subjectName,
                    values = readCachedValues(store.lastValuesJson),
                    homeMetrics = store.homeMetrics,
                    nowMs = System.currentTimeMillis()
                )
            }
            ElderHome(
                state = state,
                onCall = {
                    // 修复：旧版写死拨打 10010（联通客服）。现在拨家人设置的号码；
                    // 没设置就打开拨号盘，绝不拨错号码。
                    val phone = store.familyPhone
                    ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
                },
                onOpenSettings = { showSettings = true }
            )
        }
    }

    @Composable
    private fun CollectorScreen(onBack: () -> Unit) {
        val ctx = LocalContext.current
        val trigger = probeTrigger.intValue
        var capabilities by remember(trigger) { mutableStateOf<List<Capability>?>(null) }
        var probing by remember(trigger) { mutableStateOf(true) }
        var conditions by remember { mutableStateOf(store.conditions) }

        LaunchedEffect(trigger) {
            probing = true
            capabilities = probeNow()
            probing = false
        }

        CollectorShell(
            capabilities = capabilities,
            probing = probing,
            conditions = conditions,
            metricsWithData = capabilities?.count { it.state == Capability.State.DATA_AVAILABLE } ?: 0,
            onRequestPermissions = {
                val status = HealthConnectClient.getSdkStatus(this)
                if (status == HealthConnectClient.SDK_UNAVAILABLE) {
                    ctx.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata"))
                    )
                } else {
                    permissionLauncher.launch(CapabilityProbe.requiredPermissions)
                }
            },
            onProbe = { probeTrigger.intValue += 1 },
            onToggleCondition = { id ->
                val next = if (conditions.contains(id)) conditions - id else conditions + id
                conditions = next
                store.conditions = next
            },
            onCall = {
                val phone = store.familyPhone
                ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
            },
            onOpenUsageSettings = {
                ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            },
            onBack = onBack
        )
    }

    private suspend fun probeNow(): List<Capability>? {
        val status = HealthConnectClient.getSdkStatus(this)
        if (status == HealthConnectClient.SDK_UNAVAILABLE) return null
        return try {
            val client = HealthConnectClient.getOrCreate(this)
            CapabilityProbe.probe(client)
        } catch (e: Throwable) {
            null
        }
    }
}

/** 解析 SyncWorker 缓存的最新值（metric -> {v, ts}） */
internal fun readCachedValues(json: String): Map<String, MetricValue> {
    if (json.isBlank()) return emptyMap()
    return try {
        val root = JSONObject(json)
        val out = mutableMapOf<String, MetricValue>()
        for (key in root.keys()) {
            val o = root.optJSONObject(key) ?: continue
            out[key] = MetricValue(o.optDouble("v", Double.NaN), o.optLong("ts", 0L))
        }
        out.filterValues { !it.value.isNaN() }
    } catch (e: Throwable) {
        emptyMap()
    }
}

@Composable
private fun RolePicker(onPick: (String) -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text("这台手机是谁用？", style = MaterialTheme.typography.headlineMedium, color = Ink)
        Spacer(Modifier.height(10.dp))
        Text("选一次就好，之后可以改", fontSize = 16.sp, color = InkMuted)

        Spacer(Modifier.height(34.dp))

        RoleCard(
            title = "我是家属",
            desc = "看家人的健康数据，\n异常时收到提醒",
            accent = Forest,
            bg = ForestSoft,
            onClick = { onPick("care") }
        )

        Spacer(Modifier.height(14.dp))

        RoleCard(
            title = "这台手机是采集端",
            desc = "放在家人身边，\n负责读取手表数据并上传",
            accent = Ink,
            bg = Mist,
            onClick = { onPick("collector") }
        )
    }
}

@Composable
private fun RoleCard(
    title: String,
    desc: String,
    accent: Color,
    bg: Color,
    onClick: () -> Unit
) {
    Surface(
        color = bg,
        shape = RoundedCornerShape(24.dp),
        onClick = onClick,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(24.dp)) {
            Text(title, fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = accent)
            Spacer(Modifier.height(8.dp))
            Text(desc, fontSize = 16.sp, lineHeight = 24.sp, color = InkMuted)
        }
    }
}

package com.eldercare.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import com.eldercare.app.ui.Cool
import com.eldercare.app.ui.ElderCareTheme
import com.eldercare.app.ui.ElderHome
import com.eldercare.app.ui.ElderUiLogic
import com.eldercare.app.ui.Forest
import com.eldercare.app.ui.ForestSoft
import com.eldercare.app.ui.Ink
import com.eldercare.app.ui.InkMuted
import com.eldercare.app.ui.MetricValue
import com.eldercare.app.ui.Mist
import com.eldercare.app.ui.a.ARule
import com.eldercare.app.ui.a.ASub
import com.eldercare.app.ui.a.ATitle
import com.eldercare.app.ui.collector.CollectorShell
import kotlinx.coroutines.delay
import org.json.JSONObject

class MainActivity : ComponentActivity() {

    private val store by lazy { ProfileStore(this) }

    /** 递增即触发重新探测；授权返回后 +1 并立即触发一次同步 */
    private val probeTrigger = mutableIntStateOf(0)

    private val permissionLauncher =
        registerForActivityResult(PermissionController.createRequestPermissionResultContract()) {
            probeTrigger.intValue += 1
            SyncScheduler.triggerOnce(applicationContext)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val isRationaleIntent = intent?.action == "androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE" ||
            intent?.action == Intent.ACTION_VIEW_PERMISSION_USAGE

        setContent {
            ElderCareTheme {
                if (isRationaleIntent) {
                    PermissionsRationaleScreen(onClose = { finish() })
                    return@ElderCareTheme
                }

                var role by remember { mutableStateOf(store.role.ifBlank { null }) }
                val appCtx = this@MainActivity.applicationContext

                LaunchedEffect(role) {
                    if (role == "collector") {
                        SyncScheduler.schedule(appCtx)
                        SyncScheduler.triggerOnce(appCtx)
                    }
                }

                Surface(Modifier.fillMaxSize(), color = Mist) {
                    when (role) {
                        "care" -> CaregiverHome(
                            onSwitchRole = {
                                store.role = ""
                                role = null
                            }
                        )
                        "collector" -> CollectorRoot(
                            onSwitchRole = {
                                store.role = ""
                                role = null
                            }
                        )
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
    private fun CollectorRoot(onSwitchRole: () -> Unit) {
        val ctx = LocalContext.current
        var showSettings by remember { mutableStateOf(false) }
        var tick by remember { mutableIntStateOf(0) }

        // 每 15 秒刷新一次本地缓存展示，保证启动同步后老人首页迅速更新
        LaunchedEffect(showSettings) {
            while (true) {
                delay(15_000)
                tick++
            }
        }

        if (showSettings) {
            CollectorScreen(
                onSwitchRole = onSwitchRole,
                onBack = {
                    tick++
                    showSettings = false
                }
            )
        } else {
            val state = remember(tick, showSettings) {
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
                    val phone = store.familyPhone
                    try {
                        ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
                    } catch (_: Throwable) {
                        Toast.makeText(ctx, "无法打开拨号盘", Toast.LENGTH_SHORT).show()
                    }
                },
                onOpenSettings = { showSettings = true }
            )
        }
    }

    @Composable
    private fun CollectorScreen(onSwitchRole: () -> Unit, onBack: () -> Unit) {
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
                when (HealthConnectClient.getSdkStatus(this)) {
                    HealthConnectClient.SDK_AVAILABLE -> {
                        try {
                            permissionLauncher.launch(CapabilityProbe.requiredPermissions)
                        } catch (e: Throwable) {
                            Toast.makeText(ctx, "无法拉起健康权限页：${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                    HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> {
                        openHealthConnectInstallOrToast()
                    }
                    else -> {
                        Toast.makeText(
                            ctx,
                            "当前系统未内置 Health Connect，请先安装 Google Health Connect；手机屏幕使用与存储采集不受影响。",
                            Toast.LENGTH_LONG
                        ).show()
                        openHealthConnectInstallOrToast()
                    }
                }
            },
            onProbe = {
                probeTrigger.intValue += 1
                SyncScheduler.triggerOnce(applicationContext)
            },
            onToggleCondition = { id ->
                val next = if (conditions.contains(id)) conditions - id else conditions + id
                conditions = next
                store.conditions = next
            },
            onCall = {
                val phone = store.familyPhone
                try {
                    ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
                } catch (_: Throwable) {
                }
            },
            onOpenUsageSettings = {
                try {
                    ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                } catch (_: Throwable) {
                    ctx.startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            },
            onSwitchRole = onSwitchRole,
            onBack = onBack
        )
    }

    private fun openHealthConnectInstallOrToast() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata")))
        } catch (_: ActivityNotFoundException) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=com.google.android.apps.healthdata")))
            } catch (_: Throwable) {
                Toast.makeText(this, "未找到应用商店，请手动安装 Health Connect", Toast.LENGTH_LONG).show()
            }
        }
    }

    private suspend fun probeNow(): List<Capability>? {
        val status = HealthConnectClient.getSdkStatus(this)
        if (status != HealthConnectClient.SDK_AVAILABLE) return null
        return try {
            val client = HealthConnectClient.getOrCreate(this)
            CapabilityProbe.probe(client)
        } catch (_: Throwable) {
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
    } catch (_: Throwable) {
        emptyMap()
    }
}

/** 系统 Health Connect 调用的隐私与权限用途说明页 */
@Composable
private fun PermissionsRationaleScreen(onClose: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = Mist) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 48.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                ATitle("健康与手机数据使用说明")
                Spacer(Modifier.height(16.dp))
                ARule()
                Spacer(Modifier.height(20.dp))
                ASub(
                    "1. 银龄守护仅读取手环/手表写入 Health Connect 的心率、血氧、步数、睡眠、呼吸频率、血压、血糖、体温等数据，以及手机屏幕使用时长与存储状态。\n\n" +
                        "2. 数据仅通过加密连接上传到您家人自己配置的私有云环境，用于趋势记录与异常提醒，不提供医疗诊断，不接入任何第三方广告或商业分析 SDK。\n\n" +
                        "3. 您可以随时在系统设置中撤回任意一项权限。"
                )
            }
            Surface(
                color = Cool,
                shape = RoundedCornerShape(8.dp),
                onClick = onClose,
                modifier = Modifier.fillMaxWidth().height(54.dp)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.Center) {
                    Text("我知道了", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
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
        Text("选一次就好，之后可以在「档案」页随时切换", fontSize = 16.sp, color = InkMuted)

        Spacer(Modifier.height(34.dp))

        RoleCard(
            title = "我是家属",
            desc = "看家人的健康数据、用了哪些手机软件与存储情况，\n异常时收到提醒",
            accent = Forest,
            bg = ForestSoft,
            onClick = { onPick("care") }
        )

        Spacer(Modifier.height(14.dp))

        RoleCard(
            title = "这台手机是采集端",
            desc = "放在家人身边，\n负责读取手表数据、手机使用时长与存储并上传",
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

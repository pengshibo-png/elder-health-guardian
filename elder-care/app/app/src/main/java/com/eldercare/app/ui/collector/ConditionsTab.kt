package com.eldercare.app.ui.collector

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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eldercare.app.catalog.ConditionCatalog
import com.eldercare.app.data.ProfileStore
import com.eldercare.app.remote.ApiClient
import com.eldercare.app.sync.SyncScheduler
import com.eldercare.app.ui.Cool
import com.eldercare.app.ui.Ink
import com.eldercare.app.ui.InkMuted
import com.eldercare.app.ui.Line
import com.eldercare.app.ui.Pink
import com.eldercare.app.ui.a.ARule
import com.eldercare.app.ui.a.ASub
import com.eldercare.app.ui.a.ATitle
import com.eldercare.app.ui.a.Kicker
import kotlinx.coroutines.launch

/**
 * 采集端档案与配网设置页：
 * 修复旧版采集端完全没有接口地址/Token/subjectId 输入框的阻断级 Bug，并支持档案双端同步上云。
 */
@Composable
fun ConditionsTab(
    selected: Set<String>,
    onToggle: (String) -> Unit,
    onSwitchRole: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(ctx) { ProfileStore(ctx.applicationContext) }

    var name by remember { mutableStateOf(store.subjectName) }
    var birthYearText by remember { mutableStateOf(store.birthYear.toString()) }
    var phone by remember { mutableStateOf(store.familyPhone) }
    var subjectId by remember { mutableStateOf(store.subjectId) }
    var apiUrl by remember { mutableStateOf(store.apiBaseUrl) }
    var apiToken by remember { mutableStateOf(store.apiToken) }
    var syncHint by remember { mutableStateOf<String?>(null) }

    fun pushProfileAndSync() {
        val ts = store.touchProfileUpdatedAt()
        if (ApiClient.configured(store.apiBaseUrl, store.apiToken)) {
            syncHint = "正在同步到云端并立即上报数据…"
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
                SyncScheduler.triggerOnce(ctx)
                syncHint = res.fold(
                    onSuccess = { "已保存并同步到云端，后台已触发立即采集上报" },
                    onFailure = { "本地已保存，云端同步失败：${it.message}" }
                )
            }
        } else {
            SyncScheduler.triggerOnce(ctx)
            syncHint = "本地已保存（填入接口地址与密钥后即可上传到云端）"
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp).padding(top = 44.dp, bottom = 24.dp)
    ) {
        ATitle("档案与云端连接")
        Spacer(Modifier.height(12.dp))
        ASub("在老人手机填好一次即可，后续会自动与家属端同步")

        Spacer(Modifier.height(24.dp))
        Kicker("接口连接（必填，与家属端保持一致）")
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
            label = { Text("接口地址（CloudBase HTTP 访问服务）", fontSize = 14.sp) },
            placeholder = { Text("https://xxx.app.tcloudbase.com/api", fontSize = 14.sp) }
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = apiToken,
            onValueChange = { apiToken = it; store.apiToken = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("上报密钥 x-token", fontSize = 14.sp) },
            placeholder = { Text("ec_...", fontSize = 14.sp) }
        )

        Spacer(Modifier.height(26.dp))
        Kicker("基本资料与紧急联系电话")
        Spacer(Modifier.height(12.dp))

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it; store.subjectName = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("老人称呼", fontSize = 14.sp) }
            )
            OutlinedTextField(
                value = birthYearText,
                onValueChange = {
                    birthYearText = it
                    it.toIntOrNull()?.takeIf { y -> y in 1900..2025 }?.let { y -> store.birthYear = y }
                },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("出生年份", fontSize = 14.sp) },
                placeholder = { Text("1957", fontSize = 14.sp) }
            )
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = phone,
            onValueChange = { phone = it; store.familyPhone = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("家人电话（老人首页大按钮拨打）", fontSize = 14.sp) },
            placeholder = { Text("例如 13800000000", fontSize = 14.sp) }
        )

        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { pushProfileAndSync() }) {
                Text("保存配置并立即同步上云", color = Pink, fontSize = 16.sp)
            }
            Text("切换角色", fontSize = 14.sp, color = InkMuted,
                modifier = Modifier.clickable { onSwitchRole() }.padding(8.dp))
        }
        if (syncHint != null) {
            Text(syncHint!!, fontSize = 14.sp, color = Cool)
        }

        Spacer(Modifier.height(28.dp))
        ARule()
        Spacer(Modifier.height(24.dp))

        Kicker("基础病与长期用药（已选 ${selected.size} 项）")
        Spacer(Modifier.height(8.dp))
        ASub("勾选后会同步给云端规则引擎调整预警阈值；在家属端修改也会同步到这里。")

        Spacer(Modifier.height(24.dp))

        ConditionCatalog.byGroup().forEach { (group, list) ->
            Kicker(group.label)
            Spacer(Modifier.height(10.dp))
            ARule()
            list.forEach { c ->
                val checked = selected.contains(c.id)
                Row(
                    Modifier.fillMaxWidth()
                        .clickable {
                            onToggle(c.id)
                            store.touchProfileUpdatedAt()
                            if (ApiClient.configured(store.apiBaseUrl, store.apiToken)) {
                                scope.launch {
                                    ApiClient.saveProfile(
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
                                        profileUpdatedAt = store.profileUpdatedAt
                                    )
                                }
                            }
                        }
                        .padding(vertical = 15.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(8.dp).background(
                            if (checked) Pink else Line, CircleShape
                        )
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            c.label,
                            fontSize = 16.sp,
                            color = if (checked) Ink else InkMuted
                        )
                        if (c.affects.isNotEmpty()) {
                            Spacer(Modifier.height(3.dp))
                            Text("影响 ${c.affects.size} 项指标", fontSize = 13.sp, color = InkMuted)
                        }
                    }
                    if (checked) Text("已选", fontSize = 13.sp, color = Pink)
                }
                ARule()
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

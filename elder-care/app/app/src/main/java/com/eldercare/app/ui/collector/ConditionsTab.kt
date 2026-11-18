package com.eldercare.app.ui.collector

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eldercare.app.catalog.ConditionCatalog
import com.eldercare.app.data.ProfileStore
import com.eldercare.app.ui.Ink
import com.eldercare.app.ui.InkMuted
import com.eldercare.app.ui.Line
import com.eldercare.app.ui.Pink
import com.eldercare.app.ui.a.ARule
import com.eldercare.app.ui.a.ASub
import com.eldercare.app.ui.a.ATitle
import com.eldercare.app.ui.a.Kicker

/** 采集端档案页：基础病与用药勾选，细线分组 */
@Composable
fun ConditionsTab(selected: Set<String>, onToggle: (String) -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp).padding(top = 44.dp, bottom = 24.dp)
    ) {
        val ctx = LocalContext.current
        val store = remember(ctx) { ProfileStore(ctx.applicationContext) }
        var phone by remember { mutableStateOf(store.familyPhone) }

        ATitle("健康档案")
        Spacer(Modifier.height(12.dp))
        ASub("家人电话：老人端「打电话给家人」按钮拨打这个号码")
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = phone,
            onValueChange = { phone = it; store.familyPhone = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("家人电话", fontSize = 14.sp) },
            placeholder = { Text("例如 13800000000", fontSize = 14.sp) }
        )
        Spacer(Modifier.height(28.dp))
        Spacer(Modifier.height(12.dp))
        ASub("已选 ${selected.size} 项 · 勾选后会改变预警的松紧")

        Spacer(Modifier.height(28.dp))
        ASub("长期用药比疾病本身更容易改变指标，例如β受体阻滞剂会让心率整体偏低。")

        Spacer(Modifier.height(30.dp))

        ConditionCatalog.byGroup().forEach { (group, list) ->
            Kicker(group.label)
            Spacer(Modifier.height(10.dp))
            ARule()
            list.forEach { c ->
                val checked = selected.contains(c.id)
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { onToggle(c.id) }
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


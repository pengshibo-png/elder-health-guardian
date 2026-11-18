package com.eldercare.probe

import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.method.ScrollingMovementMethod
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * T-01 探针界面：三个按钮，跑一次就知道这台手机 + 这台设备能拿到什么数据。
 * 刻意不用 Compose：探针需要"能编过、装得上"，不需要好看。
 */
class MainActivity : ComponentActivity() {

    private lateinit var logView: TextView

    private val requestPermissions =
        registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
            val total = HealthReader.READ_PERMISSIONS.size
            appendLog("授权返回：${granted.size}/$total 项")
            val missing = HealthReader.READ_PERMISSIONS - granted
            if (missing.isNotEmpty()) {
                appendLog("未授权：\n" + missing.joinToString("\n") { "  - $it" })
            }
            appendLog("")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }

        fun button(text: String, onClick: () -> Unit): Button =
            Button(this).apply {
                setText(text)
                textSize = 15f
                setOnClickListener { onClick() }
            }

        root.addView(button("① 检查 Health Connect 可用性") { checkAvailability() })
        root.addView(button("② 申请健康数据权限") { requestPermissions.launch(HealthReader.READ_PERMISSIONS) })
        root.addView(button("③ 读取近 7 天数据 → 导出 CSV") { runProbe() })

        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(Color.parseColor("#1B1B1B"))
            setTextIsSelectable(true)
            movementMethod = ScrollingMovementMethod()
            setPadding(0, 32, 0, 0)
        }

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        }
        scroll.addView(logView, ViewGroup.LayoutParams(MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll)

        setContentView(root)

        appendLog("设备：${Build.BRAND} ${Build.MODEL} / Android ${Build.VERSION.SDK_INT}")
        appendLog("Health Connect 状态：" + statusText(HealthConnectClient.getSdkStatus(this)))
        appendLog("")
    }

    private fun statusText(status: Int): String = when (status) {
        HealthConnectClient.SDK_AVAILABLE -> "可用"
        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> "需要安装/更新 Health Connect 应用"
        else -> "不可用（系统版本过低，需 Android 9+）"
    }

    private fun checkAvailability() {
        val status = HealthConnectClient.getSdkStatus(this)
        appendLog("getSdkStatus = $status → ${statusText(status)}")
        appendLog("")
    }

    private fun runProbe() {
        val status = HealthConnectClient.getSdkStatus(this)
        if (status == HealthConnectClient.SDK_UNAVAILABLE) {
            appendLog("设备不支持 Health Connect，无法探查")
            appendLog("")
            return
        }

        lifecycleScope.launch {
            try {
                val client = HealthConnectClient.getOrCreate(this@MainActivity)
                val granted = client.permissionController.getGrantedPermissions()
                val missing = HealthReader.READ_PERMISSIONS - granted
                if (missing.isNotEmpty()) {
                    appendLog("缺少 ${missing.size} 项授权，请先点 ②")
                    appendLog("")
                    return@launch
                }

                appendLog("开始读取近 7 天数据…")
                val csv = withContext(Dispatchers.IO) { HealthReader.collect(client) }
                appendLog(csv)

                val file = File(getExternalFilesDir(null), "hc_probe_${System.currentTimeMillis()}.csv")
                withContext(Dispatchers.IO) { file.writeText(csv) }
                appendLog("已写入：${file.absolutePath}")
                appendLog("")
            } catch (e: Throwable) {
                appendLog("探查失败：${e.javaClass.simpleName}: ${e.message}")
                appendLog("")
            }
        }
    }

    private fun appendLog(line: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        logView.append("[$stamp] $line\n")
    }
}

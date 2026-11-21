package com.eldercare.app.data

import android.content.Context
import java.time.Instant

/**
 * 本地档案存储：基础病勾选、自定义疾病/用药、首页展示哪三个指标、接口参数与本地状态缓存。
 */
class ProfileStore(context: Context) {

    private val sp = context.getSharedPreferences("elder_care_profile", Context.MODE_PRIVATE)

    /** 称呼：首页会直接用它拼标题，所以必须可改（外婆 / 奶奶 / 妈） */
    var subjectName: String
        get() = sp.getString("name", "奶奶") ?: "奶奶"
        set(v) = sp.edit().putString("name", v).apply()

    var birthYear: Int
        get() = sp.getInt("birth_year", 1957)
        set(v) = sp.edit().putInt("birth_year", v).apply()

    /** 勾选的字典内基础病 / 用药 id */
    var conditions: Set<String>
        get() = sp.getStringSet("conditions", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("conditions", v).apply()

    /** 用户自己填的疾病（字典里没有的） */
    var customConditions: Set<String>
        get() = sp.getStringSet("custom_conditions", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("custom_conditions", v).apply()

    /** 用户自己填的药名 */
    var customMeds: Set<String>
        get() = sp.getStringSet("custom_meds", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("custom_meds", v).apply()

    /**
     * 首页展示的三个指标（有序，所以存 CSV 不存 Set）。
     * 默认：心率 / 血氧 / 步数 —— 两项 L1 级生命体征 + 一项功能状态。
     */
    var homeMetrics: List<String>
        get() = (sp.getString("home_metrics", "heart_rate,spo2,steps") ?: "heart_rate,spo2,steps")
            .split(",").filter { it.isNotBlank() }
        set(v) = sp.edit().putString("home_metrics", v.joinToString(",")).apply()

    /** 云端档案 id，必须与 CloudBase 里 subjects 的 _id 一致 */
    var subjectId: String
        get() = sp.getString("subject_id", "grandma") ?: "grandma"
        set(v) = sp.edit().putString("subject_id", v.trim().ifBlank { "grandma" }).apply()

    /** CloudBase HTTP 访问服务地址；空 = 用演示数据 */
    var apiBaseUrl: String
        get() = sp.getString("api_base_url", "") ?: ""
        set(v) = sp.edit().putString("api_base_url", v.trim()).apply()

    /** 自家的 x-token，不是 DeepSeek 的 key */
    var apiToken: String
        get() = sp.getString("api_token", "") ?: ""
        set(v) = sp.edit().putString("api_token", v.trim()).apply()

    /** 最近一次上报时间与结果摘要，显示在采集端状态页 */
    var lastSyncAt: Long
        get() = sp.getLong("last_sync_at", 0L)
        set(v) = sp.edit().putLong("last_sync_at", v).apply()

    var lastSyncNote: String
        get() = sp.getString("last_sync_note", "尚未上报") ?: "尚未上报"
        set(v) = sp.edit().putString("last_sync_note", v).apply()

    var onboardingDone: Boolean
        get() = sp.getBoolean("onboarding_done", false)
        set(v) = sp.edit().putBoolean("onboarding_done", v).apply()

    /** 角色：care / collector。持久化，进程被杀或重启后不再回到选择页 */
    var role: String
        get() = sp.getString("role", "") ?: ""
        set(v) = sp.edit().putString("role", v).apply()

    /** 家人电话：老人端大按钮拨打这个号码。空 = 打开拨号盘让用户自己按 */
    var familyPhone: String
        get() = sp.getString("family_phone", "") ?: ""
        set(v) = sp.edit().putString("family_phone", v.trim()).apply()

    /** 本地最近一次修改健康档案的 UTC ISO 时间，用于双端与云端冲突对比 */
    var profileUpdatedAt: String
        get() = sp.getString("profile_updated_at", "") ?: ""
        set(v) = sp.edit().putString("profile_updated_at", v).apply()

    /** 持久化上次手机亮屏/交互时间戳，修复超过 48h 未碰手机后 UsageEvents 被系统回收导致断报的 Bug */
    var lastInteractiveMs: Long
        get() = sp.getLong("last_interactive_ms", 0L)
        set(v) = sp.edit().putLong("last_interactive_ms", v).apply()

    /** 采集端最近一次读到的数值缓存（JSON: metric -> {v, ts}），老人端首页显示真实数据用 */
    var lastValuesJson: String
        get() = sp.getString("last_values", "") ?: ""
        set(v) = sp.edit().putString("last_values", v).apply()

    fun touchProfileUpdatedAt(): String {
        val now = Instant.now().toString()
        profileUpdatedAt = now
        return now
    }
}

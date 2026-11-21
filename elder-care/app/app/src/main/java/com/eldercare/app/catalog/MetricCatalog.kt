package com.eldercare.app.catalog

/**
 * 指标字典。
 *
 * 设计约束（对应需求 1、2、3）：
 * 1. 每个指标就是一个独立数据列，存库时按 metricId 分行存，渲染时转成宽表
 * 2. hcRecord 非空 = 该指标可从 Health Connect 读取，但**能不能读到要运行时探测**
 *    （设备是手表、戒指还是两者都有，App 不预设，见 CapabilityProbe）
 * 3. 阈值分三层：normal（正常）/ warn（L2 注意）/ critical（L1 紧急）
 *    null 表示"无绝对阈值，只能用个体基线"——这类指标绝不能写死数字
 *
 * 免责：数值为公开筛查参考值，不是诊断标准。文案不得出现"诊断/预警疾病"。
 */
enum class MetricGroup(val label: String) {
    VITALS("生命体征"),
    ACTIVITY("活动"),
    SLEEP("睡眠"),
    BODY("身体成分"),
    GLUCOSE("血糖"),
    PRESSURE("血压"),
    SYSTEM("设备状态")
}

/** 采样方式，直接决定"多久没数据算异常" */
enum class Sampling(val label: String, val staleHours: Int) {
    CONTINUOUS("连续", 3),
    SPOT("点测", 24),
    DAILY("日累计", 30),
    NIGHTLY("夜间批量", 30),
    EVENT("事件触发", 72)
}

/** 数据可信度：低可信度指标不允许单独触发 L1 */
enum class Reliability(val label: String) {
    HIGH("高"),
    MEDIUM("中"),
    LOW("低")
}

data class MetricDef(
    val id: String,
    val label: String,
    val unit: String,
    val group: MetricGroup,
    val sampling: Sampling,
    val reliability: Reliability,
    /** Health Connect 记录类简单名；空串表示系统类别（如手机使用时长） */
    val hcRecord: String,
    val normalLow: Double? = null,
    val normalHigh: Double? = null,
    val warnLow: Double? = null,
    val warnHigh: Double? = null,
    val criticalLow: Double? = null,
    val criticalHigh: Double? = null,
    /** 参与者：哪些基础病会改变这个指标的解释 */
    val affectedBy: List<String> = emptyList(),
    val note: String = ""
)

object MetricCatalog {

    val all: List<MetricDef> = listOf(

        // ---------- 生命体征 ----------
        MetricDef(
            id = "heart_rate", label = "心率", unit = "次/分", group = MetricGroup.VITALS,
            sampling = Sampling.CONTINUOUS, reliability = Reliability.MEDIUM, hcRecord = "HeartRateRecord",
            normalLow = 60.0, normalHigh = 100.0,
            warnLow = 50.0, warnHigh = 110.0,
            criticalLow = 45.0, criticalHigh = 130.0,
            affectedBy = listOf("hypertension", "chd", "heart_failure", "afib", "hyperthyroid", "hypothyroid", "anemia", "beta_blocker"),
            note = "服用β受体阻滞剂者静息心率整体偏低，阈值须下移；活动中心率升高属正常，判定前须排除运动"
        ),
        MetricDef(
            id = "resting_heart_rate", label = "静息心率", unit = "次/分", group = MetricGroup.VITALS,
            sampling = Sampling.DAILY, reliability = Reliability.HIGH, hcRecord = "RestingHeartRateRecord",
            normalLow = 60.0, normalHigh = 100.0,
            warnLow = 50.0, warnHigh = 100.0,
            criticalLow = 45.0, criticalHigh = 120.0,
            affectedBy = listOf("beta_blocker", "heart_failure", "anemia", "hyperthyroid"),
            note = "感染早期最敏感的软信号之一：较个人基线持续 +10~15"
        ),
        MetricDef(
            id = "hrv_rmssd", label = "心率变异性", unit = "ms", group = MetricGroup.VITALS,
            sampling = Sampling.NIGHTLY, reliability = Reliability.LOW, hcRecord = "HeartRateVariabilityRmssdRecord",
            affectedBy = listOf("afib", "depression", "sleep_apnea"),
            note = "无统一正常范围，不同设备算法差异巨大，只允许做个体趋势判定"
        ),
        MetricDef(
            id = "spo2", label = "血氧", unit = "%", group = MetricGroup.VITALS,
            sampling = Sampling.SPOT, reliability = Reliability.MEDIUM, hcRecord = "OxygenSaturationRecord",
            normalLow = 95.0, normalHigh = 100.0,
            warnLow = 90.0, warnHigh = null,
            criticalLow = 88.0, criticalHigh = null,
            affectedBy = listOf("copd", "asthma", "heart_failure", "pneumonia", "sleep_apnea"),
            note = "COPD 患者基线可能长期 88~92，必须用个人基线；腕式光学受佩戴松紧与末梢循环影响，会假性偏低"
        ),
        MetricDef(
            id = "respiratory_rate", label = "呼吸频率", unit = "次/分", group = MetricGroup.VITALS,
            sampling = Sampling.NIGHTLY, reliability = Reliability.MEDIUM, hcRecord = "RespiratoryRateRecord",
            normalLow = 12.0, normalHigh = 20.0,
            warnLow = 10.0, warnHigh = 22.0,
            criticalLow = 8.0, criticalHigh = 26.0,
            affectedBy = listOf("copd", "asthma", "heart_failure", "pneumonia", "sleep_apnea"),
            note = "感染最早信号（比发热更早），但很多设备不提供此字段，购买前必须验证"
        ),
        MetricDef(
            id = "body_temperature", label = "体温", unit = "℃", group = MetricGroup.VITALS,
            sampling = Sampling.SPOT, reliability = Reliability.LOW, hcRecord = "BodyTemperatureRecord",
            normalLow = 36.0, normalHigh = 37.2,
            warnLow = 35.5, warnHigh = 37.8,
            criticalLow = 35.0, criticalHigh = 38.5,
            affectedBy = listOf("pneumonia"),
            note = "手表多为腕温，不能等同核心体温，绝对阈值仅供参考，优先看相对基线偏移"
        ),
        MetricDef(
            id = "skin_temperature", label = "皮肤温度", unit = "℃", group = MetricGroup.VITALS,
            sampling = Sampling.NIGHTLY, reliability = Reliability.LOW, hcRecord = "SkinTemperatureRecord",
            affectedBy = listOf("pneumonia"),
            note = "仅支持相对基线偏移（如较 14 日夜间基线 +1℃），不支持绝对阈值"
        ),
        MetricDef(
            id = "basal_body_temperature", label = "基础体温", unit = "℃", group = MetricGroup.VITALS,
            sampling = Sampling.NIGHTLY, reliability = Reliability.LOW, hcRecord = "BasalBodyTemperatureRecord",
            note = "主要用于女性生理周期，老年人场景基本不用"
        ),

        // ---------- 血压 / 血糖 ----------
        MetricDef(
            id = "blood_pressure_systolic", label = "收缩压", unit = "mmHg", group = MetricGroup.PRESSURE,
            sampling = Sampling.SPOT, reliability = Reliability.MEDIUM, hcRecord = "BloodPressureRecord",
            normalLow = 90.0, normalHigh = 135.0,
            warnLow = 90.0, warnHigh = 160.0,
            criticalLow = 80.0, criticalHigh = 180.0,
            affectedBy = listOf("hypertension", "ckd", "diabetes", "antihypertensive"),
            note = "家庭自测标准；老年人目标可放宽至 150/90。多数手表/戒指无此能力，需设备支持"
        ),
        MetricDef(
            id = "blood_pressure_diastolic", label = "舒张压", unit = "mmHg", group = MetricGroup.PRESSURE,
            sampling = Sampling.SPOT, reliability = Reliability.MEDIUM, hcRecord = "BloodPressureRecord",
            normalLow = 60.0, normalHigh = 85.0,
            warnLow = 60.0, warnHigh = 100.0,
            criticalLow = 50.0, criticalHigh = 110.0,
            affectedBy = listOf("hypertension", "ckd", "antihypertensive"),
            note = "舒张压 <60 在老年人中提示体位性低血压与跌倒风险"
        ),
        MetricDef(
            id = "blood_glucose", label = "血糖", unit = "mmol/L", group = MetricGroup.GLUCOSE,
            sampling = Sampling.SPOT, reliability = Reliability.HIGH, hcRecord = "BloodGlucoseRecord",
            normalLow = 3.9, normalHigh = 7.8,
            warnLow = 3.9, warnHigh = 11.1,
            criticalLow = 3.0, criticalHigh = 16.7,
            affectedBy = listOf("diabetes", "insulin"),
            note = "手表基本不支持，需指尖血糖仪手动录入。低血糖比高血糖更危险，老年人易夜间发生"
        ),

        // ---------- 活动 ----------
        MetricDef(
            id = "steps", label = "步数", unit = "步", group = MetricGroup.ACTIVITY,
            sampling = Sampling.DAILY, reliability = Reliability.HIGH, hcRecord = "StepsRecord",
            affectedBy = listOf("arthritis", "parkinson", "stroke", "copd", "heart_failure", "depression"),
            note = "无临床绝对阈值，只能用个体基线：较 14 日均值 −40% 连续 3 天"
        ),
        MetricDef(
            id = "distance", label = "距离", unit = "km", group = MetricGroup.ACTIVITY,
            sampling = Sampling.DAILY, reliability = Reliability.HIGH, hcRecord = "DistanceRecord",
            note = "由步数派生，用于计算活动半径，异常下降提示活动范围缩小"
        ),
        MetricDef(
            id = "floors_climbed", label = "爬楼层数", unit = "层", group = MetricGroup.ACTIVITY,
            sampling = Sampling.DAILY, reliability = Reliability.MEDIUM, hcRecord = "FloorsClimbedRecord",
            affectedBy = listOf("copd", "heart_failure", "arthritis"),
            note = "突然归零提示居家不出门或关节疼痛"
        ),
        MetricDef(
            id = "total_calories", label = "总消耗", unit = "kcal", group = MetricGroup.ACTIVITY,
            sampling = Sampling.DAILY, reliability = Reliability.MEDIUM, hcRecord = "TotalCaloriesBurnedRecord"
        ),
        MetricDef(
            id = "active_calories", label = "活动消耗", unit = "kcal", group = MetricGroup.ACTIVITY,
            sampling = Sampling.DAILY, reliability = Reliability.MEDIUM, hcRecord = "ActiveCaloriesBurnedRecord"
        ),
        MetricDef(
            id = "exercise_session", label = "运动记录", unit = "次", group = MetricGroup.ACTIVITY,
            sampling = Sampling.EVENT, reliability = Reliability.HIGH, hcRecord = "ExerciseSessionRecord"
        ),

        // ---------- 睡眠 ----------
        MetricDef(
            id = "sleep_duration", label = "睡眠时长", unit = "小时", group = MetricGroup.SLEEP,
            sampling = Sampling.NIGHTLY, reliability = Reliability.MEDIUM, hcRecord = "SleepSessionRecord",
            normalLow = 7.0, normalHigh = 9.0,
            warnLow = 5.0, warnHigh = 10.0,
            criticalLow = 3.0, criticalHigh = null,
            affectedBy = listOf("depression", "sleep_apnea", "prostate", "reflux"),
            note = "只看时长与规律性，不看分期（分期准确率低）。<5h 连续 3 晚触发 L3"
        ),

        // ---------- 身体成分 ----------
        MetricDef(
            id = "weight", label = "体重", unit = "kg", group = MetricGroup.BODY,
            sampling = Sampling.DAILY, reliability = Reliability.MEDIUM, hcRecord = "WeightRecord",
            affectedBy = listOf("heart_failure", "ckd", "diabetes"),
            note = "**一个月内非主动减重 >5% 是衰弱与肿瘤的重要信号**；心衰患者短期 +2kg 提示水肿"
        ),
        MetricDef(
            id = "body_fat", label = "体脂率", unit = "%", group = MetricGroup.BODY,
            sampling = Sampling.DAILY, reliability = Reliability.LOW, hcRecord = "BodyFatRecord"
        ),
        MetricDef(
            id = "bone_mass", label = "骨量", unit = "kg", group = MetricGroup.BODY,
            sampling = Sampling.DAILY, reliability = Reliability.LOW, hcRecord = "BoneMassRecord",
            affectedBy = listOf("osteoporosis")
        ),
        MetricDef(
            id = "body_water", label = "体水分", unit = "kg", group = MetricGroup.BODY,
            sampling = Sampling.DAILY, reliability = Reliability.LOW, hcRecord = "BodyWaterMassRecord",
            note = "脱水风险参考，老年人渴感迟钝，夏季重点关注"
        ),
        MetricDef(
            id = "vo2_max", label = "最大摄氧量", unit = "ml/kg/min", group = MetricGroup.BODY,
            sampling = Sampling.DAILY, reliability = Reliability.LOW, hcRecord = "Vo2MaxRecord",
            note = "心肺适能指标，长期下降提示功能退化"
        ),

        // ---------- 系统状态（价值最高、几乎不误报）----------
        MetricDef(
            id = "phone_screen_minutes", label = "手机使用时长", unit = "分钟", group = MetricGroup.SYSTEM,
            sampling = Sampling.DAILY, reliability = Reliability.HIGH, hcRecord = "",
            note = "来自系统 UsageStats。深夜 0–5 点使用过长、或白天长时间无解锁，都是行为异常信号"
        ),
        MetricDef(
            id = "phone_unlock_count", label = "解锁次数", unit = "次", group = MetricGroup.SYSTEM,
            sampling = Sampling.DAILY, reliability = Reliability.HIGH, hcRecord = "",
            note = "骤降提示卧床或意识状态改变"
        ),
        MetricDef(
            id = "data_freshness", label = "数据新鲜度", unit = "小时", group = MetricGroup.SYSTEM,
            sampling = Sampling.CONTINUOUS, reliability = Reliability.HIGH, hcRecord = "",
            warnHigh = 6.0, criticalHigh = 12.0,
            note = "任一核心指标超过 6 小时无更新即触发"
        ),
        MetricDef(
            id = "wear_status", label = "佩戴状态", unit = "小时", group = MetricGroup.SYSTEM,
            sampling = Sampling.CONTINUOUS, reliability = Reliability.HIGH, hcRecord = "",
            warnHigh = 24.0,
            note = "超过 24 小时无数据视为未佩戴"
        ),
                    MetricDef(
            id = "phone_idle_hours", label = "白天无解锁时长", unit = "小时", group = MetricGroup.SYSTEM,
            sampling = Sampling.CONTINUOUS, reliability = Reliability.HIGH, hcRecord = "",
            warnHigh = 6.0,
            note = "白天连续6小时无解锁，可能卧床不起或手机没在身边；来自使用统计，无需手表"
        ),
        MetricDef(
            id = "phone_night_minutes", label = "深夜手机使用", unit = "分钟", group = MetricGroup.SYSTEM,
            sampling = Sampling.DAILY, reliability = Reliability.HIGH, hcRecord = "",
            warnHigh = 30.0,
            note = "0–5点使用时长；连续3天超标才提醒，避免偶尔失眠误报"
        ),
        MetricDef(
            id = "storage_used_pct", label = "存储空间占用", unit = "%", group = MetricGroup.SYSTEM,
            sampling = Sampling.DAILY, reliability = Reliability.HIGH, hcRecord = "",
            warnHigh = 90.0,
            note = "机身内部存储占用超过 90%（剩余不足 10%）时提醒家属帮老人清理缓存"
        ),
        MetricDef(
            id = "storage_free_gb", label = "剩余存储空间", unit = "GB", group = MetricGroup.SYSTEM,
            sampling = Sampling.DAILY, reliability = Reliability.HIGH, hcRecord = "",
            note = "机身剩余可用存储空间，过低会导致微信和系统异常"
        ),
        MetricDef(
            id = "ram_used_pct", label = "运行内存占用", unit = "%", group = MetricGroup.SYSTEM,
            sampling = Sampling.CONTINUOUS, reliability = Reliability.HIGH, hcRecord = "",
            note = "手机当前运行内存（RAM）使用比例"
        ),
        MetricDef(
            id = "battery_level", label = "设备电量", unit = "%", group = MetricGroup.SYSTEM,
            sampling = Sampling.CONTINUOUS, reliability = Reliability.HIGH, hcRecord = "",
            warnLow = 20.0, criticalLow = 10.0,
            note = "低于 20% 且未在充电，提前提醒，避免夜间断采"
        )
    )

    fun byId(id: String): MetricDef? = all.firstOrNull { it.id == id }

    /** 只有这些能被 Health Connect 直接读到，能力探测只针对它们 */
    val healthConnectBacked: List<MetricDef> = all.filter { it.hcRecord.isNotEmpty() }
}

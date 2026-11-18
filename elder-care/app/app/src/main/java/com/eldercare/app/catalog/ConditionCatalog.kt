package com.eldercare.app.catalog

/**
 * 基础病与用药字典（需求 4）。
 *
 * 三件事一次性解决：
 * 1. 覆盖老年常见病，供家属勾选（不是全科疾病库，只收"会改变指标解读"的）
 * 2. 每种病声明它影响哪些指标（affects）
 * 3. 声明阈值要怎么调整（ruleAdjust）——这是勾选后真正起作用的部分
 *
 * 用药单独成组，因为老年人多重用药对指标的影响常大于疾病本身。
 */
enum class ConditionGroup(val label: String) {
    CARDIO("心血管"),
    RESPIRATORY("呼吸"),
    METABOLIC("代谢与内分泌"),
    NEURO("神经与认知"),
    MUSCULO("骨骼与运动"),
    RENAL("肾脏与泌尿"),
    DIGESTIVE("消化"),
    MENTAL("精神心理"),
    SENSORY("感官"),
    MEDICATION("长期用药"),
    OTHER("其他")
}

data class ConditionDef(
    val id: String,
    val label: String,
    val group: ConditionGroup,
    /** 受影响的指标 id，与 MetricCatalog 对齐 */
    val affects: List<String> = emptyList(),
    /** 勾选后对规则的具体调整，直接写进规则引擎 */
    val ruleAdjust: String = "",
    val note: String = ""
)

object ConditionCatalog {

    val all: List<ConditionDef> = listOf(

        // ---------- 心血管 ----------
        ConditionDef("hypertension", "高血压", ConditionGroup.CARDIO,
            listOf("blood_pressure_systolic", "blood_pressure_diastolic", "resting_heart_rate"),
            "血压高阈值上调（老年人可放宽至 150/90）；低阈值不变，体位性低血压风险优先",
            "老年人降压过度导致的跌倒比高血压本身更常见"),
        ConditionDef("chd", "冠心病 / 心绞痛", ConditionGroup.CARDIO,
            listOf("heart_rate", "resting_heart_rate", "steps"),
            "活动相关心率升高不单独告警；活动量骤降需加权",
            ""),
        ConditionDef("heart_failure", "心力衰竭", ConditionGroup.CARDIO,
            listOf("spo2", "resting_heart_rate", "respiratory_rate", "weight", "steps"),
            "血氧阈值收紧（<92 即 L2）；体重短期 +2kg 触发水肿告警；静息心率基线整体上移",
            "心衰患者的体重变化是最可靠的居家恶化指标"),
        ConditionDef("afib", "房颤 / 心律失常", ConditionGroup.CARDIO,
            listOf("heart_rate", "resting_heart_rate", "hrv_rmssd"),
            "心率不规则性优先于绝对值；HRV 只做趋势，不设阈值",
            "部分手表有原生房颤提醒，本 App 拿不到该事件"),
        ConditionDef("pacemaker", "心脏起搏器植入", ConditionGroup.CARDIO,
            listOf("heart_rate", "resting_heart_rate", "hrv_rmssd"),
            "**心率类指标可信度降为低，禁止据此触发 L1**；HRV 无意义",
            "起搏器会接管心率，光学心率读数不可靠，这是硬约束"),
        ConditionDef("stroke", "脑卒中史", ConditionGroup.CARDIO,
            listOf("steps", "phone_screen_minutes", "phone_unlock_count"),
            "行为异常权重上调：解锁次数骤降、长时间无活动优先告警",
            "复发早期常表现为活动与反应的细微改变"),
        ConditionDef("hyperlipidemia", "高血脂", ConditionGroup.CARDIO,
            listOf(), "", "本身不改变指标解释，仅记录"),
        ConditionDef("angina", "心绞痛", ConditionGroup.CARDIO,
            listOf("heart_rate", "steps"), "活动中心率升高不单独告警", ""),

        // ---------- 呼吸 ----------
        ConditionDef("copd", "慢阻肺（COPD）", ConditionGroup.RESPIRATORY,
            listOf("spo2", "respiratory_rate", "steps"),
            "血氧基线可能长期 88–92，**改为相对个人基线判定**（较基线 −3 触发 L2）；呼吸频率权重最高",
            "COPD 患者用人群阈值会天天误报"),
        ConditionDef("asthma", "哮喘", ConditionGroup.RESPIRATORY,
            listOf("spo2", "respiratory_rate"), "夜间血氧与呼吸频率加权", ""),
        ConditionDef("chronic_bronchitis", "慢性支气管炎", ConditionGroup.RESPIRATORY,
            listOf("spo2", "respiratory_rate"), "同上", ""),
        ConditionDef("emphysema", "肺气肿", ConditionGroup.RESPIRATORY,
            listOf("spo2", "respiratory_rate"), "血氧基线整体下移", ""),
        ConditionDef("sleep_apnea", "睡眠呼吸暂停", ConditionGroup.RESPIRATORY,
            listOf("spo2", "hrv_rmssd", "sleep_duration"),
            "夜间血氧阵发性下降不算告警，只看夜间最低值与下降频次", ""),
        ConditionDef("pneumonia", "肺炎史 / 易感", ConditionGroup.RESPIRATORY,
            listOf("respiratory_rate", "body_temperature", "heart_rate"),
            "三联征（呼吸↑ + 心率↑ + 体温↑）联合判定，灵敏度上调", ""),

        // ---------- 代谢与内分泌 ----------
        ConditionDef("diabetes", "糖尿病（2 型）", ConditionGroup.METABOLIC,
            listOf("blood_glucose", "steps", "weight"),
            "低血糖阈值上调（<4.4 即 L2）；夜间低血糖风险单独设规则", "老年人低血糖比高血糖危险"),
        ConditionDef("diabetes_t1", "糖尿病（1 型）", ConditionGroup.METABOLIC,
            listOf("blood_glucose"), "同上，灵敏度更高", ""),
        ConditionDef("hyperthyroid", "甲亢", ConditionGroup.METABOLIC,
            listOf("heart_rate", "resting_heart_rate", "weight"),
            "静息心率基线整体上移，心率告警阈值上调 +10", ""),
        ConditionDef("hypothyroid", "甲减", ConditionGroup.METABOLIC,
            listOf("heart_rate", "resting_heart_rate", "weight"),
            "静息心率基线整体下移，心动过缓阈值下移", ""),
        ConditionDef("anemia", "贫血", ConditionGroup.METABOLIC,
            listOf("heart_rate", "resting_heart_rate", "steps"),
            "静息心率基线可高于常人，阈值上调", "贫血时心率代偿性增快"),
        ConditionDef("gout", "痛风", ConditionGroup.METABOLIC,
            listOf("steps"), "急性期步数下降属预期，不告警", ""),

        // ---------- 神经与认知 ----------
        ConditionDef("parkinson", "帕金森病", ConditionGroup.NEURO,
            listOf("steps", "phone_unlock_count"), "步数整体偏低，只用趋势；跌倒风险加权", ""),
        ConditionDef("alzheimer", "阿尔茨海默病 / 认知障碍", ConditionGroup.NEURO,
            listOf("steps", "phone_screen_minutes", "phone_unlock_count"),
            "行为异常判定放宽时长（6h→4h）；走失风险单独规则", "认知障碍者不会主动求助"),
        ConditionDef("dementia_vascular", "血管性痴呆", ConditionGroup.NEURO,
            listOf("steps", "phone_unlock_count"), "同上", ""),
        ConditionDef("epilepsy", "癫痫", ConditionGroup.NEURO,
            listOf("heart_rate", "data_freshness"), "发作后长时间无活动加权", ""),
        ConditionDef("insomnia", "失眠", ConditionGroup.NEURO,
            listOf("sleep_duration"), "睡眠告警阈值下调，避免长期误报", ""),
        ConditionDef("vertigo", "眩晕 / 梅尼埃病", ConditionGroup.NEURO,
            listOf("steps", "blood_pressure_systolic"), "跌倒风险加权；血压低值更敏感", ""),

        // ---------- 骨骼与运动 ----------
        ConditionDef("osteoporosis", "骨质疏松", ConditionGroup.MUSCULO,
            listOf("steps", "bone_mass"), "跌倒相关告警优先级上调", "跌倒后骨折风险显著升高"),
        ConditionDef("arthritis", "骨关节炎 / 类风湿", ConditionGroup.MUSCULO,
            listOf("steps", "floors_climbed"), "步数下降可能是疼痛而非恶化，需结合天气与主观反馈", ""),
        ConditionDef("sarcopenia", "肌少症", ConditionGroup.MUSCULO,
            listOf("weight", "steps"), "体重与活动量联合趋势，灵敏度上调", ""),
        ConditionDef("fracture_history", "骨折史", ConditionGroup.MUSCULO,
            listOf("steps"), "跌倒风险加权", ""),

        // ---------- 肾脏与泌尿 ----------
        ConditionDef("ckd", "慢性肾病", ConditionGroup.RENAL,
            listOf("blood_pressure_systolic", "weight", "body_water"),
            "血压与体重联合判定水肿；体水分指标权重上调", ""),
        ConditionDef("prostate", "前列腺增生", ConditionGroup.RENAL,
            listOf("sleep_duration"), "夜尿导致的睡眠碎片不算异常睡眠", ""),
        ConditionDef("uti", "反复泌尿系感染", ConditionGroup.RENAL,
            listOf("body_temperature", "respiratory_rate"), "发热相关规则灵敏度上调", ""),

        // ---------- 消化 ----------
        ConditionDef("reflux", "胃食管反流", ConditionGroup.DIGESTIVE,
            listOf("sleep_duration"), "夜间睡眠碎片属预期", ""),
        ConditionDef("constipation", "慢性便秘", ConditionGroup.DIGESTIVE,
            listOf(), "", "无对应指标，仅记录"),
        ConditionDef("liver_disease", "慢性肝病", ConditionGroup.DIGESTIVE,
            listOf("weight", "steps"), "体重下降权重上调", ""),

        // ---------- 精神心理 ----------
        ConditionDef("depression", "抑郁 / 情绪低落", ConditionGroup.MENTAL,
            listOf("sleep_duration", "steps", "hrv_rmssd", "phone_screen_minutes"),
            "活动与睡眠下降不作为单独告警，改入周报", "抑郁早期表现为活动量与社交减少"),
        ConditionDef("anxiety", "焦虑", ConditionGroup.MENTAL,
            listOf("heart_rate", "hrv_rmssd"), "心率升高需排除焦虑因素", ""),

        // ---------- 感官 ----------
        ConditionDef("cataract", "白内障 / 视力下降", ConditionGroup.SENSORY,
            listOf(), "", "影响交互设计：字号、对比度需上调"),
        ConditionDef("hearing_loss", "听力下降", ConditionGroup.SENSORY,
            listOf(), "", "告警必须同时有视觉呈现，不能只靠提示音"),

        // ---------- 长期用药（对指标影响常大于疾病本身）----------
        ConditionDef("beta_blocker", "β受体阻滞剂（如美托洛尔）", ConditionGroup.MEDICATION,
            listOf("heart_rate", "resting_heart_rate"),
            "**静息心率整体下移 10–20，心率告警阈值须下移**，否则漏报",
            "这类药会掩盖心动过速，感染时心率升不上去，是最容易漏报的场景"),
        ConditionDef("antihypertensive", "降压药", ConditionGroup.MEDICATION,
            listOf("blood_pressure_systolic", "blood_pressure_diastolic"),
            "体位性低血压风险上调；舒张压 <60 触发 L2", ""),
        ConditionDef("anticoagulant", "抗凝药（华法林/利伐沙班）", ConditionGroup.MEDICATION,
            listOf(), "跌倒告警优先级最高（出血风险）", ""),
        ConditionDef("insulin", "胰岛素 / 磺脲类", ConditionGroup.MEDICATION,
            listOf("blood_glucose"), "夜间低血糖规则必须开启", ""),
        ConditionDef("diuretic", "利尿剂", ConditionGroup.MEDICATION,
            listOf("body_water", "blood_pressure_systolic", "weight"),
            "脱水与低钾风险：体水分下降 + 血压低值联合告警", ""),
        ConditionDef("steroid", "长期糖皮质激素", ConditionGroup.MEDICATION,
            listOf("blood_glucose", "bone_mass", "body_temperature"),
            "血糖与骨量权重上调；感染时可能不发热（掩盖三联征）", ""),
        ConditionDef("sedative", "镇静催眠药", ConditionGroup.MEDICATION,
            listOf("steps", "phone_unlock_count"), "跌倒与白天嗜睡风险加权", ""),
        ConditionDef("antidepressant", "抗抑郁药", ConditionGroup.MEDICATION,
            listOf("hrv_rmssd", "heart_rate"), "HRV 解释需谨慎", ""),

        // ---------- 其他 ----------
        ConditionDef("cancer_history", "肿瘤病史", ConditionGroup.OTHER,
            listOf("weight", "steps"), "非主动体重下降阈值收紧（3 个月内 −5%）", ""),
        ConditionDef("post_covid", "新冠后遗症", ConditionGroup.OTHER,
            listOf("heart_rate", "hrv_rmssd", "steps"), "活动耐量下降属预期，阈值放宽", ""),
        ConditionDef("frailty", "衰弱（已评估）", ConditionGroup.OTHER,
            listOf("steps", "weight"), "所有告警阈值整体放宽，避免噪声淹没", "")
    )

    fun byId(id: String): ConditionDef? = all.firstOrNull { it.id == id }

    fun byGroup(): Map<ConditionGroup, List<ConditionDef>> = all.groupBy { it.group }
}

# 银龄守护 · 工作文档 v0.1

> 目标用户：69 岁老人（被看护者）+ 家属（看护者）。平台：Android。原则：**准确 > 功能多 > 好看**。
> 本文件是 Agent 编队的施工图：任何 Worker 只读自己任务单对应的章节，不读全文。

---

## 0. 边界（先划死，防止后期膨胀）

**做**
- 采集：健康手环/手表 + 智能戒指 → 统一读取 → 定时上报
- 采集：老人手机的使用时长 / 使用时段 / 解锁频次
- 看护端：实时看板、趋势图、数据中断告警、健康异常预警（推送 + 可选短信）
- 双端同一 APK，首次启动选角色

**不做**
- 不做诊断、不做治疗建议、不宣称医疗用途（避免落入二类医疗器械监管）
- 不做 iOS
- 不破解厂商 App / 私有云 API（原因见 §1.3）
- 不承诺"秒级实时"（技术不成立，见 §1.2）
- 不替代手表原生的跌倒检测 / SOS / 房颤提醒

---

## 1. 数据源可行性

### 1.1 三条获取路径

| 路径 | 说明 | 可行性 | 结论 |
|---|---|---|---|
| A. Health Connect | Android 官方健康数据仓库，厂商 App 主动写入 | 取决于厂商 | **首选**，零风险 |
| B. 厂商云 API | 华为 Health Kit / 小米运动健康开放平台 | 需企业资质或严格审核 | 个人项目大概率被拒，备选 |
| C. BLE 直连 | 手机直接与设备蓝牙通信，自解协议 | 部分型号已有开源实现（Gadgetbridge 覆盖部分小米/Amazfit） | 能用近实时心率，但**安装即脆弱**，仅作补充 |

### 1.2 关于"实时"的硬事实

Health Connect 是**数据仓库，不是数据流**。厂商 App 在后台按自己的节奏写入（常见 5 分钟 ~ 数小时），因此：

- 心率/步数：**分钟级到小时级**延迟，不可控
- 血氧：多为**点测**，非连续
- 睡眠：**次日批量**
- 跌倒/房颤：设备原生能力，**第三方拿不到**

→ 系统设计必须按"延迟不可控"来写，所有告警都要有"数据陈旧"判定，否则会把"没同步"误判成"健康出问题"或"健康没事"。

### 1.3 为什么不做破解（正面回答）

技术上：厂商云端 API 有签名 + 证书固定，BLE 有加密握手，破解 = 逆向 + 违反服务条款，且**固件一升级就失效**。这类代码的维护成本高于重写一个 App，而且一旦失效是在你最需要它的时候失效（老人夜里出事那晚）。

结论：**不走破解**。替代方案按优先级：
1. 买之前用「Health Connect 工具箱」类应用实测目标型号 → 能写入就买
2. 华为系若要接入，走 Health Kit 个人开发者申请（有被拒风险，不押注）
3. 极端情况才考虑 BLE 直连（方案 C）

### 1.4 采购验证清单（M0 阶段执行）

| 项目 | 验证方法 | 通过标准 |
|---|---|---|
| 手表写 Health Connect | 工具箱读取 7 天数据 | 心率/步数/睡眠/血氧至少 3 项有数据，且时间戳贴近真实 |
| 戒指写 Health Connect | 同上 | 心率、睡眠、SpO2、体温（如有）可读 |
| 延迟实测 | 记录"设备采样时间 vs HC 中出现时间" | 心率延迟 < 30 分钟为可接受 |
| 佩戴连续性 | 观察 24h 数据缺口 | 缺口 < 2 小时 |

**候选型号（需实测，不作推荐保证）**：三星 Galaxy Watch / Galaxy Ring（Samsung Health 对 Health Connect 支持最完整）、Amazfit 系列（Zepp 支持）、Oura / Ultrahuman 戒指（海外版支持 HC，国内购买需注意账号区服）、小米手环/手表（部分支持，字段有缺）。华为系按 §1.3 处理。

> 采购决策规则：**先验证、后下单**。手表 + 戒指各自过 §1.4，任一项不过就换型号，不改代码。

---

## 2. 系统架构

```
┌─────────────── 被看护者手机（采集端） ───────────────┐
│  WorkManager 每 15min ──→ HealthConnectReader        │
│  UsageStats 每小时   ──→ UsageCollector              │
│  前台服务(health)    ──→ 心跳 / 数据新鲜度自检        │
│         ↓ Room（本地队列，断网重传，幂等去重）        │
│    SyncWorker ──HTTPS──→ 后端                        │
└──────────────────────────────────────────────────────┘
                          ↓
              ┌─────── 后端（无状态 API + DB） ───────┐
              │ 鉴权 / 数据写入 / 幂等 / 保留策略      │
              │ 规则引擎（定时扫描 + 事件触发）        │
              │ 推送网关（聚合推送 + 短信兜底）        │
              └──────────────────────────────────────┘
                          ↓ 推送 / 拉取
┌─────────────── 家属手机（看护端） ───────────────────┐
│  看板：今日概览 / 趋势 / 数据新鲜度                   │
│  预警中心：待处理 / 已确认 / 已忽略（避免告警疲劳）    │
│  设置：阈值、静默时段、通知方式                       │
└──────────────────────────────────────────────────────┘
```

### 2.1 组件职责

| 组件 | 职责 | 关键约束 |
|---|---|---|
| HealthConnectReader | 增量读 HC，用 `getChangesToken` 拿变更，避免全量扫 | 权限不足要能降级并**明确告诉用户缺哪项** |
| UsageCollector | `UsageStatsManager` 统计前台时长/时段/解锁次数 | 需 `PACKAGE_USAGE_STATS` 特殊权限，引导文案要傻瓜化 |
| FreshnessMonitor | 每 30min 自检：HC 最近数据时间、设备连接、电量 | 输出"数据新鲜度"随包上报，供后端判定缺失告警 |
| SyncWorker | 批量上报，指数退避重试 | 幂等键 = `(subject_id, metric, ts, source)` |
| RuleEngine | 三级规则评估（§4） | 规则可配置，不硬编码在代码里 |
| PushGateway | 聚合推送 + 短信兜底 | 危急级别必须双通道 |

### 2.2 技术栈

| 层 | 选型 | 说明 |
|---|---|---|
| 客户端 | Kotlin + Compose + MVVM，单 Activity | 官方栈，包体小 |
| 健康数据 | `androidx.health.connect:connect-client`（1.1.x） | 唯一跨品牌官方通道 |
| 定时任务 | WorkManager（周期最小 15 分钟） | 不常驻，省电 |
| 本地库 | Room | 队列 + 去重 |
| 后端 | **待定**：腾讯云 CloudBase（国内直连、免运维、有免费额度）或 Supabase（Postgres + RLS + Realtime，国内偶有抽风） | 个人项目别自建运维 |
| 推送 | 聚合推送（个推/极光）或 CloudBase 厂商通道；**FCM 国内不可用** | 危急阈值 + 短信兜底 |
| 图表 | Compose Canvas 自绘或 Vico | 轻量优先 |

---

## 3. 数据契约（前后端唯一标准，改这里必须三方同步）

### 3.1 指标枚举

| metric | 单位 | 来源 | 采样特征 |
|---|---|---|---|
| `heart_rate` | bpm | HC `HeartRateRecord` | 多采样点/条，需展开 |
| `resting_heart_rate` | bpm | HC `RestingHeartRateRecord` | 每日 1 点 |
| `hrv` | ms | HC `HeartRateVariabilityRmssdRecord` | 每日/夜间 |
| `spo2` | % | HC `OxygenSaturationRecord` | 点测 |
| `respiratory_rate` | 次/分 | HC `RespiratoryRateRecord` | 夜间 |
| `skin_temperature` | ℃ | HC `SkinTemperatureRecord` | 夜间（需设备支持） |
| `body_temperature` | ℃ | HC `BodyTemperatureRecord` | 少见 |
| `sleep_session` | — | HC `SleepSessionRecord` | 整段，含分期 |
| `steps` | 步 | HC `StepsRecord` | 分段累计 |
| `blood_pressure` | mmHg | HC `BloodPressureRecord` | 点测（设备支持才有） |
| `usage_screen` | 分钟 | UsageStats | 每小时聚合 |
| `usage_unlock` | 次 | UsageStats | 每小时计数 |

### 3.2 上报 payload

```json
{
  "batch_id": "uuid-v4",
  "subject_id": "uuid",
  "device": { "brand": "Xiaomi", "model": "M2101K9C", "android": 14, "app_version": "0.1.0" },
  "freshness": {
    "hc_available": true,
    "hc_latest_ts": "2026-11-09T10:20:00Z",
    "usage_access": true,
    "battery": 0.62,
    "last_screen_unlock": "2026-11-09T10:25:00Z"
  },
  "samples": [
    { "metric": "heart_rate", "ts": "2026-11-09T10:00:00Z", "value": 72,
      "source": "health_connect", "extra": { "samples": [[1700000000000, 71], [1700000060000, 73]] } },
    { "metric": "steps", "ts": "2026-11-09T10:00:00Z", "value": 320, "source": "health_connect" },
    { "metric": "usage_screen", "ts": "2026-11-09T10:00:00Z", "value": 18, "source": "usagestats" }
  ]
}
```

契约铁律：
1. **时间一律 UTC ISO8601**，展示层再转本地时区（老年人不看时区，但服务端必须统一）
2. **幂等**：`(subject_id, metric, ts, source)` 唯一
3. **缺失 ≠ 0**：拿不到就不上报该条，由 `freshness` 表达"没数据"，禁止补 0

### 3.3 表结构草案

```sql
create table subject (
  id uuid primary key, name text, birth_year int,
  caregiver_ids uuid[], created_at timestamptz default now()
);

create table metric_sample (
  id bigserial primary key,
  subject_id uuid not null,
  metric text not null,
  ts timestamptz not null,
  value_num double precision,
  value_json jsonb,
  source text not null,
  device_id text,
  ingested_at timestamptz default now(),
  unique (subject_id, metric, ts, source)
);
create index on metric_sample (subject_id, metric, ts desc);

create table alert_event (
  id bigserial primary key,
  subject_id uuid not null,
  rule_id text not null,
  severity text not null,          -- critical / warning / info
  fired_at timestamptz not null,
  payload jsonb,
  state text default 'open',        -- open / acked / ignored / auto_resolved
  acked_by uuid, acked_at timestamptz
);

create table rule_config (
  subject_id uuid primary key,
  config jsonb not null,            -- 见 §4
  updated_at timestamptz default now()
);
```

---

## 4. 预警引擎规格

### 4.1 三级规则

| 级别 | 类型 | 例 | 动作 |
|---|---|---|---|
| L1 critical | 硬阈值 | SpO2 < 90%；静息心率 > 100 持续 30min；体温 > 38℃ | 立即推送 + 短信兜底 |
| L2 warning | 基线偏移 | 相对本人 7 日基线偏离 > 3σ | 推送（夜间静默，早 8 点汇总） |
| L3 info | 系统/行为 | 数据中断 > 6h；未佩戴 > 24h；深夜 2-5 点长时间无任何活动 | 推送（中等优先级） |

### 4.2 防误报（这是准确性的核心，别省）

1. **去抖**：同规则 4 小时内只报 1 次，避免刷屏
2. **静默时段**：L2/L3 在 22:00–07:00 不推送，攒到早上汇总；L1 不受静默限制
3. **陈旧数据屏蔽**：`hc_latest_ts` 超过 2 小时的样本不参与 L1 判定，改发"数据陈旧"告警
4. **个体基线**：L2 必须用本人基线，不用人群阈值（老年人个体差异极大）
5. **确认机制**：看护端可"已确认/已忽略"，忽略要记录，用于后续调参
6. **升级路径**：L1 推送后 15 分钟无确认 → 短信；再 15 分钟 → 电话（可选，后期）

### 4.3 规则配置示例

```json
{
  "silence": { "start": "22:00", "end": "07:00", "except": ["L1"] },
  "rules": [
    { "id": "spo2_low", "level": "L1", "metric": "spo2", "op": "lt", "value": 90, "duration_min": 1 },
    { "id": "rhr_high", "level": "L1", "metric": "resting_heart_rate", "op": "gt", "value": 100, "duration_min": 30 },
    { "id": "temp_high", "level": "L1", "metric": "body_temperature", "op": "gt", "value": 38.0, "duration_min": 1 },
    { "id": "hr_baseline_dev", "level": "L2", "metric": "resting_heart_rate", "op": "deviation", "sigma": 3, "window_days": 7 },
    { "id": "data_stale", "level": "L3", "type": "freshness", "max_gap_hour": 6 },
    { "id": "no_wear", "level": "L3", "type": "freshness", "max_gap_hour": 24 }
  ]
}
```

---

## 5. Agent 编队（协同方式）

沿用 `.codebuddy/agents/` 已建的四 Worker + 新增 1 个专用 Worker。

| 角色 | Agent | 职责 | 交付物 | 验收标准 |
|---|---|---|---|---|
| R0 编排 | `router` | 拆任务单、派发、验收、维护任务板 | `state/handoff/` 之外的 `STATE.md` 更新 | 任务单可执行、无歧义 |
| R1 数据源侦察 | `repro`（复用） | M0 实测：哪些字段能读到、延迟多少、缺口多大 | `handoff/T-01-repro.md` + 原始数据样本 | 每项都有实测数字，不接受"应该可以" |
| R2 采集端 | `impl` | HealthConnectReader / UsageCollector / SyncWorker | 代码 + `handoff/T-xx-impl.md` | 真机跑通，上报成功 |
| R3 后端 | `impl`（另一并行实例） | API、DB、规则引擎、保留策略 | 代码 + 接口自测记录 | 契约 §3 完全一致 |
| R4 看护端 | `impl`（另一并行实例） | 看板、趋势、预警中心、设置 | 代码 + 截图 | 老人端/看护端同一 APK 可切换 |
| R5 预警调参 | `impl` + `review` | 实现规则 + 阈值调优 | 规则配置 + 误报率报告 | 造 20 条模拟数据，误报 ≤ 2 |
| R6 质量闸门 | `review` | 只读审查，重点查"声称已验证"的假验证 | `handoff/T-xx-review.md` | 阻塞问题为 0 |
| R7 巡检 | `watchdog` | 查空转、偏离、僵尸任务 | `handoff/watchdog-<ts>.md` | 每 2 轮派发后跑一次 |

**并行边界（重要）**：R2 / R3 / R4 必须**分目录**推进，禁止同时改同一文件。建议结构：

```
elder-care/
  app/                 # 单 APK：采集端 + 看护端（同工程，不同包内模块）
  backend/             # 后端代码与迁移脚本
  docs/                # 契约、规则、实测记录
  state/handoff/       # Worker 交付物
```

### 5.1 任务单格式（Router 派发时必须用这个模板）

```
T-<编号> · <一句话标题>
背景：<Worker 看不到对话，必须自给自足>
范围：只能改 <具体目录/文件>
输入：<依赖的上游交付物路径>
产出：<代码路径 + handoff 路径>
验收：<可执行的检查项，不接受"看起来对">
禁止：<越界动作>
```

---

## 6. 里程碑与任务单

| 阶段 | 内容 | 预估 | 出口条件 |
|---|---|---|---|
| M0 | 数据源实测 | 2–3 天 | §1.4 全绿，才能下单买设备 |
| M1 | 采集端 MVP | 5 天 | 真机连续 24h 上报，数据无丢失 |
| M2 | 后端 + 契约 | 4 天 | 双端联调通过，幂等验证 |
| M3 | 看护端 + 推送 | 4 天 | 断网/杀进程后仍能收到 L1 |
| M4 | 预警引擎 + 调参 | 3 天 | 模拟数据误报 ≤ 2/20 |
| M5 | 适老化 + 保活 + 灰度 | 3 天 | 老人独立完成一次授权，7 天不掉线 |

### M0 任务单（先做这个）

| ID | 任务 | Agent | 验收 |
|---|---|---|---|
| T-01 | 写一个最小探针 APK：读 HC 全类型，打印字段/时间戳/延迟 | impl | 真机可安装，输出 CSV |
| T-02 | 用探针实测候选手表型号，产出延迟与缺口报告 | repro | 有数字、有缺口分布 |
| T-03 | 同法实测戒指 | repro | 同上 |
| T-04 | 实测 UsageStats 权限流程可用性 | impl | 能拿到近 24h 分应用时长 |
| T-05 | 汇总《数据源实测报告》，给出采购结论 | router + review | 结论明确：买 / 不买 / 换型号 |

### M1 任务单

| ID | 任务 | Agent |
|---|---|---|
| T-06 | 工程骨架 + 角色选择 + 导航 | impl |
| T-07 | HealthConnectReader（含 `getChangesToken` 增量、权限降级） | impl |
| T-08 | UsageCollector（特殊权限引导） | impl |
| T-09 | Room 队列 + 幂等去重 | impl |
| T-10 | SyncWorker（指数退避、断网重传） | impl |
| T-11 | FreshnessMonitor（数据新鲜度随包上报） | impl |
| T-12 | 采集端联调 + review | review |

### M2–M5

按 §6 表格逐阶段展开，每阶段开工前由 Router 生成具体任务单，此处不预先写死（避免计划过期）。

---

## 7. 老人端适老化与保活（最容易翻车的地方）

### 7.1 权限与引导（一次授权，之后不再打扰）

| 权限 | 获取方式 | 引导要点 |
|---|---|---|
| Health Connect 各数据读取 | 应用内弹系统授权页 | 逐项说明"这项用来做什么"，别一次全弹 |
| `PACKAGE_USAGE_STATS` | 跳系统设置手动开启 | **必须配图文步骤**，这是最容易被放弃的一步 |
| `POST_NOTIFICATIONS` | 运行时申请 | 老人端其实不需要通知，可跳过 |
| 电池优化白名单 | 跳系统设置 | 按品牌给不同文案（小米/华为/OPPO/vivo 路径不同） |
| 自启动 / 后台运行 | 各厂商独立设置 | 列清单让家属一次性帮设完 |

### 7.2 国产 ROM 保活清单

| 品牌 | 需设置项 |
|---|---|
| 小米 / Redmi | 自启动允许、省电策略"无限制"、锁定后台 |
| 华为 / 荣耀 | 应用启动管理改为手动、允许后台活动、忽略电池优化 |
| OPPO / 一加 | 允许自启动、允许关联启动、允许后台运行 |
| vivo | 后台高耗电允许、自启动、白名单 |

### 7.3 交互原则

- 首页只有三个东西：**"正在监测"状态灯**、最近一次数据时间、一个大按钮（"数据没更新？点这里"）
- 字号 ≥ 18sp，触控目标 ≥ 48dp，去掉所有红色以外的警示色（红色只留给真告警）
- 不显示专业名词：`HRV` → "心率变异性"，`SpO2` → "血氧"
- 老人端**不显示图表**（看不懂只会焦虑），图表留给家属端

---

## 8. 合规与隐私

1. 健康数据属于**敏感个人信息**，需单独同意；奶奶本人要知情（口头 + App 内首屏说明，留一个"我同意"按钮）
2. 只采集 §3.1 列出的字段，多一个都不采
3. 数据保留：原始样本 12 个月，超期聚合后删明细
4. 传输全程 HTTPS，token 短期有效 + refresh
5. **不得宣称**"监测疾病""预警心梗"等医疗功效文案，统一表述为"记录与提醒"
6. 不接入任何第三方广告 SDK

---

## 9. 风险登记

| 风险 | 概率 | 影响 | 缓解 |
|---|---|---|---|
| 买了的设备不写 Health Connect | 高 | 致命 | M0 先实测再买，不押注品牌 |
| 厂商后台同步间隔过大（数小时） | 中 | 高 | 告警全部带"数据陈旧"判定；不承诺实时 |
| 老人手机被杀后台导致断采 | 高 | 高 | 保活清单 + 缺失告警反向暴露问题 |
| 戒指数据字段远少于宣传 | 中 | 中 | 实测后降级为"辅助数据源"，不影响主链路 |
| 推送在国内机型上不达 | 中 | 高 | 双通道（推送 + 短信），L1 强制兜底 |
| 规则误报导致家属麻木 | 中 | 高 | 三级分级 + 去抖 + 个体基线 + 确认机制 |
| Token / 成本超支 | 低 | 中 | 个人项目量级极小，CloudBase 免费额度足够 |

---

## 10. 待决问题（需要人拍板）

1. 后端选 **CloudBase** 还是 **Supabase**？（决定后 R3 才能开工）
2. 手表/戒指具体型号 —— 等 M0 实测结论
3. 奶奶手机品牌型号（决定 §7.2 的保活文案）
4. 你自己手机品牌（决定推送通道选型）
5. 是否需要短信兜底（有费用，约几分钱一条）
6. 危急告警是否要加"电话呼叫"（后期）

---

## 附：与 Super-agent A 档的衔接

- 任务板：`elder-care/STATE.md`（结构同根目录那份）
- Hook：复用根目录 `.codebuddy/hooks/*`，路径变量 `$CODEBUDDY_PROJECT_DIR` 自动指向该工作区
- 派发口径：Router 按 §5.1 模板生成任务单，一条任务单 = 一次 `task` 调用，含 `背景/范围/输入/产出/验收/禁止` 六段
- 收工闸门：M0–M5 每阶段出口条件满足才允许把任务从「进行中」移到「已完成」

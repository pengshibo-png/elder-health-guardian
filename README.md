# 银龄守护（Elder Health Guardian / `elder-care`）

面向高龄/独居老人与远方家属的 **Android 健康与行为监护系统**：通过**穿戴设备健康数据（Health Connect + 小米运动健康离线数据导入）**与**零硬件手机行为统计（亮屏时长、分软件使用、解锁频次、存储/内存/电量）**，结合云端**低误报规则引擎**与 **DeepSeek AI 摘要解释层**，帮助家属及时感知老人的亚急性健康变化与长期功能退化。

> **免责声明**：本系统所有指标阈值均采用公开健康筛查参考值，仅作日常照护参考，**不做任何疾病诊断、治疗建议或医疗用途宣称**，也不替代专业医生及手表原生的跌倒检测 / SOS 求救功能。

---

## 一、项目用途：解决什么问题？

远方子女照护高龄老人时，通常面临三个痛点：
1. **老人不会用复杂软件**：常见健康 App 充满图表、广告与专业术语，老人看不懂、也不愿点。
2. **传统阈值方案误报极多**：手腕光学传感器存在佩戴松紧、低温、批处理延迟等噪声，如果单次异常就报警，家属很快会关闭通知，系统形同虚设。
3. **缺少统一的数据整合与解释**：不同品牌手表/手环生态封闭，且即使没有佩戴手表，老人日常手机使用规律（是否整晚未睡、是否白天长时间未解锁、手机存储是否爆满影响联系）同样反映生活状态。

**银龄守护**通过「**一个 APK、三种角色**」解决上述问题：
- **老人端首页（`ElderHome`）**：极简「胭脂宣纸」排版，不放任何图表，只展示 **3 个核心数字（默认心率 / 血氧 / 今日步数）+ 一句人话状态 + 一个大号一键拨打家人电话按钮**。
- **采集端（`CollectorShell`）**：隐藏在设置内供家属初始化，负责 Health Connect 权限引导、设备能力探测、UsageStats 授权、CloudBase/本地服务器配网、小米运动健康离线数据导入，以及 WorkManager 每 15 分钟后台周期同步。
- **家属端看板（`CaregiverHome`）**：包含 6 个标签页（**首页 / 手机 / 指标 / 提醒 / 小结 / 档案**），支持查看真实生理指标趋势、手机分应用使用时长与存储/RAM 详情、分级告警确认与忽略、AI 日报/周报阅读，以及被看护人基础病与用药同步。
- **电脑端网页看板（`dashboard/index.html`）**：免部署单 HTML 文件，双击即可浏览演示数据或填入云端地址查看全部 33 项指标与原始样本。

---

## 二、核心设计思路与工程权衡

项目的核心技术与产品决策沉淀在 [`elder-care/PLAN.md`](elder-care/PLAN.md)、[`elder-care/docs/METRICS.md`](elder-care/docs/METRICS.md) 和 [`elder-care/direction-approved.md`](elder-care/direction-approved.md) 中：

### 1. 第一性原理：回答三个核心问题
指标体系不是“设备支持什么就堆什么”，而是围绕三个照护问题分层（`MetricCatalog.kt` 共定义 **33 项指标**）：
- **Q1 · 他现在安全吗？（分钟~小时级）**：血氧 SpO₂、心率、呼吸频率、体温、白天长时间无活动兜底。
- **Q2 · 他在变坏吗？（天~周级）**：步数趋势、睡眠时长、静息心率漂移、HRV、手机深夜使用模式。
- **Q3 · 监控本身还可靠吗？（持续自检）**：穿戴数据新鲜度、佩戴状态、手机电量、机身剩余存储空间。

> **定位边界**：主战场是**亚急性恶化**（如感染早期的心率↑ + 呼吸↑ + 体温↑三联征、低氧趋势）与**长期功能退化**；急救类能力明确交由设备原生跌倒检测 / SOS 兜底，不承诺技术上不成立的“秒级实时”。

### 2. 低误报优先的 4 级规则引擎（`rules.js v2.1`）
规则设计遵循公式：`告警价值 = 严重程度 × 时效性 × 可操作性 ÷ 误报成本`。因为误报成本是平方级惩罚，系统宁可保守也不乱报：
- **四级告警分级**：
  - `L1 紧急`：如血氧 <90% 持续 ≥1min（且样本新鲜）、静息心率持续严重异常、体温相对基线偏移 ≥+1.5℃ → 立即告警，夜间照常推送。
  - `L2 注意`：如血氧 90%–94% 24h 内反复 ≥3 次、静息心率较个体基线 +15 持续 2 天、白天连续 ≥6h 无解锁 → 当日提醒，夜间静默并延迟至次日 08:00 释放。
  - `L3 趋势`：如步数较 14 日去极值均值下降 ≥40% 连续 3 天、睡眠 <5h 连续 3 晚、深夜使用手机 >30min 连续 3 天。
  - `L0 系统`：穿戴数据中断 >6h（夜间 >12h）、未佩戴 >24h、手机电量 <20%、**机身存储空间剩余 <10%（已用 ≥90%）**。
- **七重防误报与工程防护**：
  1. **数据陈旧屏蔽**：样本距离当前 >2 小时不参与 L1 紧急判定，转为 L0 提示，防止历史异常反复触发紧急告警。
  2. **持续性/复测确认**：单点异常不报警；连续指标要求跨度与相邻点间隔合理，点测指标要求 24h 内多次复测。
  3. **个体基线 + 7 天学习期**：新档案前 7 天仅记录不触发 L2/L3（结合档案 `createdAt` 与样本时间，避免窗口截断导致永久卡在学习期）。
  4. **基础病与用药修正（`CONDITION_ADJUST`）**：内置 16 种基础病/用药动态修正（如 COPD 改用血氧基线偏移、心衰敏感化血氧与体重增长监控、起搏器禁用常规心率/HRV 告警、β受体阻滞剂下移心率阈值等）。
  5. **冷却与人工反馈抑制**：所有规则至少 4h 冷却；L2/L3 经家属点击「已确认/忽略」后 12h–24h 内不再重复打扰。
  6. **穿戴与手机新鲜度严格隔离**：规则引擎区分 `PHONE_METRICS` 与穿戴生理指标，避免手机正常使用统计掩盖手表断连。
  7. **云端聚合修正**：步数按本地日取 `MAX`（适配增量累计快照）、睡眠主睡+午睡按日 `SUM`；CloudBase 分流查询近期 1000 条 + 多日历史 1000 条，突破单次 1000 条上限导致高心率挤掉 14 天步数的问题。

### 3. 数据源务实路线：不破解、可降级、先探针验货
- **首选 Android 官方 Health Connect**：统一增量/分页读取 20 项衍生指标（覆盖 18+ 种 HC Record），步数/距离调用 `HealthConnectClient.aggregate()` 按日去重，避免手机计步与手表写入叠加翻倍。
- **零硬件兜底（UsageStats + 系统状态）**：基于 `UsageEvents` 前后台/亮屏/解锁状态机做毫秒级窗口裁剪（修复 `queryUsageStats` 预聚合桶跨天污染深夜时长的 Bug），无手表也可监控独居老人作息、分软件时长排行及手机存储内存。
- **小米运动健康兼容链路**：提供无 Root ADB 导出脚本（`export-mi-fitness-all.js`）与 App 内纯 Kotlin 离线导入器（`MiFitnessImporter.kt`），支持直接读取导出的 `all_data.json` 或 `XiaomiFit.*.log`。
- **买表前先验货（`probe/` 探针 APK）**：独立极简探针 App，用于实地测试目标手表/戒指到底能向 Health Connect 写入哪些字段以及同步延迟，验证通过再采购。

### 4. AI 解释层边界：代码算数字，模型翻译人话
- `DEEPSEEK_API_KEY` 严格仅存储在云函数环境变量中，绝不下发至客户端。
- `ai.js` 不把原始庞大时序直接喂给大模型，而是先用纯 JS 计算结构化指标摘要、手机使用快照与规则层事件，再交由 DeepSeek 生成受控 JSON（含 `headline`、`paragraphs`、`concerns`、`suggestions`、`seeDoctor`），严格禁止诊断或编造数值。

### 5. 适老化视觉设计：「A · 胭脂宣纸」
- 宣纸底色（`#FAF5F3` / `#FDFBFA`）、胭脂红批注（`#D2657F`）、冷灰蓝数字（`#3A505C`）、衬线标题 + 1dp 细线分隔，摒弃厚重卡片与阴影，兼顾大字号与 ≥48dp 触控区。

---

## 三、系统架构与目录结构

```text
┌─────────────────── 被看护者手机（采集端 / 老人端） ───────────────────┐
│  WorkManager (每15min) ──→ HealthDataReader (Health Connect 分页/聚合) │
│                        ──→ UsageStatsCollector (UsageEvents 精准裁剪) │
│                        ──→ SystemStatsCollector (ROM / RAM / 电量)    │
│  可选离线导入            ──→ MiFitnessImporter (all_data.json / .log)  │
│         │ 本地缓存（未配网也能在老人首页实时查看）                      │
│         ▼ HTTPS (x-token 鉴权)                                         │
└───────────────────────────────────────────────────────────────────────┘
          │
          ▼
┌─────────────────── 后端 API（CloudBase 云函数 / 本地联调服务） ────────┐
│  index.js   路由鉴权、幂等入库 (_id 确定性拼接)、冷却/夜间延迟释放     │
│  rules.js   4 级规则引擎 v2.1（基线、学习期、基础病修正、防误报）      │
│  db.js      分流查询（突破1000条截断）、update() 合并档案、设备快照     │
│  ai.js      DeepSeek 日报/周报摘要与缓存                               │
└───────────────────────────────────────────────────────────────────────┘
          │
          ▼ GET /query · POST /alert/ack · POST /profile · POST /analyze
┌─────────────────── 家属手机（看护端） & 电脑端看板 ───────────────────┐
│  CaregiverHome (6 Tabs: 首页 / 手机 / 指标 / 提醒 / 小结 / 档案)       │
│  dashboard/index.html (免构建单页数据后台)                             │
└───────────────────────────────────────────────────────────────────────┘
```

### 目录说明

```text
elder-care/
├── PLAN.md                         # 整体技术架构、数据源可行性与 M0-M5 施工图
├── STATE.md                        # 项目任务板与工程踩坑备忘
├── direction-approved.md           # 视觉方向确认记录（A · 胭脂宣纸）
├── docs/
│   └── METRICS.md                  # 指标与预警规格书（规则引擎唯一规格源）
├── app/                            # Android 客户端（Kotlin + Jetpack Compose，单 APK 三角色）
│   └── app/src/
│       ├── main/java/com/eldercare/app/
│       │   ├── MainActivity.kt     # 角色引导、Health Connect 权限与后台读取授权
│       │   ├── catalog/            # MetricCatalog (33 项指标) & ConditionCatalog (基础病字典)
│       │   ├── health/             # HealthDataReader, CapabilityProbe, MiFitnessImporter
│       │   ├── usage/              # UsageStats (UsageEvents 窗口裁剪) & SystemStats (ROM/RAM)
│       │   ├── sync/               # SyncWorker (15min 周期采集与本地缓存)
│       │   ├── remote/             # ApiClient (HTTPS 客户端)
│       │   ├── data/               # ProfileStore (SharedPreferences 本地档案与缓存)
│       │   └── ui/                 # ElderHome / CaregiverHome / CollectorShell / AStyle
│       └── test/java/com/eldercare/app/ # JVM 单元测试（22 项）
├── backend/
│   ├── DEPLOY.md                   # CloudBase 云函数部署与校验指南
│   ├── cloudfunctions/api/         # Node.js 18 云函数后端
│   │   ├── index.js                # HTTP 路由 + 定时触发入口
│   │   ├── lib/                    # rules.js, db.js, ai.js
│   │   └── test/                   # 规则规格/集成/契约漂移守卫测试（41 项）
│   └── dashboard/                  # 电脑端静态数据看板（index.html）
├── probe/                          # 手表/戒指 Health Connect 能力探针 APK（独立工程）
├── tools/
│   ├── local-dev-server.js         # 本地内存版 API 服务器（免云部署真机全链路联调）
│   ├── export-mi-fitness-all.js    # 小米运动健康全量历史导出（CSV/JSON/直推后端）
│   ├── export-mi-fitness-sleep.js  # 小米运动健康睡眠专项导出脚本
│   ├── build-api-zip.ps1           # 后端自测 + 打包 api.zip（含 node_modules）
│   ├── build-apk.ps1               # 客户端构建脚本
│   └── setup-android.ps1           # Windows Android 构建环境辅助脚本
└── design-demos/                   # 早期三套视觉设计稿（HTML + 截图）
```

---

## 四、使用指南（Quick Start）

### 方式 1：本机全链路联调（推荐最快体验，无需先配云端）

后端提供与 `@cloudbase/database` 1.4.3 语义严格对齐的内存数据库联调服务，可直接配合真机或模拟器验证全流程：

```powershell
# 1. 启动本地联调服务（默认端口 8787，默认 token: ec_local_dev_token）
node elder-care/tools/local-dev-server.js

# 2. 若使用 USB 连接 Android 真机，建立端口转发
adb reverse tcp:8787 tcp:8787

# 3. 灌入演示数据验证（可选）
curl -X POST "http://127.0.0.1:8787/api/demo" -H "x-token: ec_local_dev_token" -H "Content-Type: application/json" -d '{"subjectId":"grandma"}'
```

在手机 App 的**「档案 / 配网」**页填写：
- **接口地址**：`http://127.0.0.1:8787/api`（Android 模拟器填 `http://10.0.2.2:8787/api`；`network_security_config.xml` 已专门放行本地明文调试地址）
- **访问密钥（x-token）**：`ec_local_dev_token`
- **档案 ID**：`grandma`

### 方式 2：构建 Android 客户端与探针 APK

环境要求：JDK 17、Android SDK（工程已在 `gradle.properties` 中通过 `android.overridePathCheck=true` 兼容中文工作目录）。

```powershell
# 运行客户端单测并构建主 App Debug APK
cd elder-care\app
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
# 输出路径: elder-care\app\app\build\outputs\apk\debug\app-debug.apk

# 构建手表能力探针 APK（买表/换手机前验货用）
cd ..\probe
.\gradlew.bat :app:assembleDebug
```

### 方式 3：腾讯云 CloudBase 云端部署

1. 安装后端依赖并运行全套测试（打包脚本会强制先跑测试）：
   ```powershell
   cd elder-care\backend\cloudfunctions\api
   npm install --registry=https://registry.npmmirror.com
   npm test
   ```
2. 执行打包脚本生成 `elder-care/backend/dist/api.zip`（含 `node_modules`）：
   ```powershell
   .\elder-care\tools\build-api-zip.ps1
   ```
3. 登录 CloudBase 控制台创建 Nodejs 18 云函数 `api`、上传 `api.zip`、配置环境变量（`INGEST_TOKEN`、`DEFAULT_SUBJECT_ID`、可选 `DEEPSEEK_API_KEY`）、开启 HTTP 访问服务与 5 分钟定时触发。完整步骤见 [`elder-care/backend/DEPLOY.md`](elder-care/backend/DEPLOY.md)。

### 方式 4：小米运动健康数据导出与导入

当手环/手表尚未完整同步至 Health Connect 时，可通过无 Root ADB 从小米运动健康（`com.mi.health`）本地日志提取历史数据：

```powershell
# 导出全部可解析历史（生成 daily_summary.csv, sleep_records.csv, all_data.json 等）
node elder-care/tools/export-mi-fitness-all.js

# 解析后直接同步到后端，并推送一份 all_data.json 到手机 Download 目录
node elder-care/tools/export-mi-fitness-all.js --ingest http://127.0.0.1:8787/api --push-phone
```
也可以直接在 App 内点击**「导入小米运动健康数据」**，通过系统文件选择器挑选 `all_data.json` 或 `XiaomiFit.*.log`。

### 方式 5：电脑端数据看板

直接用浏览器打开 [`elder-care/backend/dashboard/index.html`](elder-care/backend/dashboard/index.html)：
- 默认展示完整演示数据；
- 点击右上角**「设置」**填入云端或本地 `接口地址`、`x-token` 与 `subjectId` 即可切换为真实监控数据（配置仅保存在浏览器 `localStorage`）。

---

## 五、API 接口一览

所有接口均通过请求头 `x-token` 进行固定密钥校验（使用 `crypto.timingSafeEqual`）：

| 方法与路径 | 用途 |
| :--- | :--- |
| `POST /setup` | 初始化 CloudBase 集合并写入被看护人档案 |
| `POST /profile` | 家属端 / 采集端双向同步被看护人姓名、出生年、基础病与用药 |
| `POST /ingest` | 采集端上报健康样本 + 手机分应用时长/解锁/ROM/RAM/电量快照，入库后触发规则评估 |
| `GET /query` | 拉取最新档案、分流聚合样本、告警列表、设备状态快照与最近一次 AI 小结 |
| `POST /analyze` | 生成或读取当日/近 7 天 DeepSeek AI 小结（支持 `period=day\|week` 与 `force=true`） |
| `POST /alert/ack` | 家属确认（`acked`）或忽略（`ignored`）告警 |
| `POST /demo` | 灌入涵盖血氧异常、手机应用使用与存储指标的演示数据 |

---

## 六、测试验证

- **后端测试（Node.js 原生测试框架，`41` 项）**：
  - `test/rules.test.js`：验证持续性、陈旧屏蔽、个体基线、7 天学习期、夜间静默、基础病修正、日步数 MAX、睡眠求和、低存储预警等规则规格。
  - `test/backend.test.js`：验证档案合并防覆盖、1200 条高频心率不挤掉 14 天步数、幂等入库、冷却与 ack 抑制、早 8 点释放、401 鉴权。
  - `test/contract.test.js`：前后端契约漂移守卫，确保 `rules.js` 与 `MetricCatalog.kt` 的指标 ID 严格对齐。
- **Android 客户端单测（JVM Unit Test，`22` 项）**：
  - `CatalogContractTest.kt`、`ElderUiLogicTest.kt`、`UsageWindowsTest.kt`、`MiFitnessImporterTest.kt`。

---

## 七、当前进度与待办

详见 [`elder-care/STATE.md`](elder-care/STATE.md)：
- **已完成**：规则引擎 v2.1、CloudBase 数据层与分流查询、客户端真实 Health Connect 20 项指标读取、UsageEvents 精确窗口裁剪、手机独立面板（分应用时长/ROM/RAM）、小米运动健康导出与离线导入、本地联调服务、前后端 63 项自动化测试全通过。
- **待推进**：CloudBase HTTP 访问地址线上全链路联调、真实推送通道（腾讯云短信 / TPNS）、老人真机 72 小时后台保活测试、目标穿戴设备实机探针验货。

---

## 作者与作品主页 / Author & Showcase

- **作品详情页**：[银龄守护 · Elder Health Guardian](https://pengshibo.com/works/elder-health-guardian/)
- **作者官网**：[柔水.DESIGN（彭世博） · pengshibo.com](https://pengshibo.com/)

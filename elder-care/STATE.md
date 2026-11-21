# 任务板 · 银龄守护

> 唯一事实来源。任务 ID 用 `T-<两位数字>`。
> 2026-11-18 大修后同步：后端选型早已定为 CloudBase（T-04 阻塞解除）；
> 规则引擎/客户端真实数据链路已修复并有测试覆盖。

## 进行中

| ID | 任务 | 状态 | 更新时间 |
|---|---|---|---|
| T-02 | 真机实测：装 APK 跑探针，产出延迟/缺口数据 | 等设备就位 | 11-10 |
| T-10 | 云端部署验证：上传新 api.zip(5.2MB含依赖) → /setup → /demo → /query 全链路 | 需要 HTTP 访问服务地址（DEPLOY.md 第3步） | 11-18 |
| T-11 | 真实推送通道（腾讯云短信或 TPNS）：告警落库≠通知到达 | 未开始，需短信签名/模板审批 | 11-18 |
| T-12 | 老人真机 72h 保活测试（WorkManager 15min 周期是否被厂商杀掉） | 等 T-10 | 11-18 |

## 待验收

| ID | 任务 | handoff | 更新时间 |
|---|---|---|---|
| T-01 | 探针 APK 构建 | APK 3.97MB | 11-10 |
| T-00 | 构建链落地（JDK17/Gradle 8.11.1/AGP 8.9.1/SDK36，D盘） | — | 11-10 |

## 已完成

| ID | 任务 | 结论 |
|---|---|---|
| T-00a | 数据源方案定型 | Health Connect 首选；不破解 |
| T-00b | 工作文档 | PLAN.md v0.1 |
| T-04 | 后端选型 | **CloudBase 已建好**（env forthcoming-limpet-d5cfx1b0b4c34），旧任务板误标"未定" |
| T-05 | 规则引擎 v2 重写 | 持续性/复测确认、个体基线、7天学习期、夜间静默、空数据L0兜底；21项规格测试全过 |
| T-06 | db.js 档案覆盖 bug | 核对 SDK 源码：set()=整体替换，每15min上报抹掉baseline；改 update() 合并 |
| T-07 | 后端集成修复 | 冷却/deferred晨间释放/ack状态白名单/空数据告警；10项集成测试全过 |
| T-08 | 客户端真实数据链路 | HC分页+日步数聚合+时间序列；UsageStats零硬件采集器；家属端轮询真实告警+确认；老人首页真实数值；10010拨号修复；角色持久化 |
| T-09 | 部署包重建 | api.zip 含 node_modules；tools/build-api-zip.ps1 先测试后打包（修复 PowerShell 5.1 编码报错） |
| T-13 | 审查 Bug 清零 + 手机分应用时长与存储 | 修复 Android 14/15+ HC 授权与后台读取、采集端配网与角色切换、CloudBase 1000条截断与SDK错误码/禁止_id更新、步数MAX与心衰条件守卫、穿戴新鲜度分离；新增分软件使用时长排行、解锁次数、机身存储(ROM,<10%提醒)与运行内存(RAM)及家属端「手机」面板；41项后端测试 + 客户端单测全过 |

## 阻塞

| ID | 阻塞原因 | 需要谁决策 |
|---|---|---|
| T-02 | 手表未购买 | 用户：按已交付的10款对比表选一款（独居防跌倒→Watch8/FE；同住防变坏→Balance 2；国产三合一→OPPO X2） |
| T-10 | 不知道 HTTP 访问服务地址 | 用户：CloudBase 控制台开 HTTP 访问服务，把地址填进 App 档案页 |
| P0 | 六个人的问题仍未回答（看护对象身份/居住/距离、她的手机型号与是否随身、基础病、佩戴意愿、响应链、家属手机品牌） | 用户：一个电话 |

## 事件记忆

- [11-10] 构建链全装 D 盘；AGP 硬拒中文路径，`android.overridePathCheck=true` 绕过（构建诡异报错第一嫌疑）
- [11-10] connect-client:1.1.0 要求 AGP≥8.9.1 + compileSdk 36
- [11-10] HC 单位属性 Kotlin 名 `inKilometers/inCelsius/inMillimetersOfMercury`（javap 核实）
- [11-18] 旧规则引擎跑 METRICS.md 规格测试：21项过6项 fail 15 → 重写 v2 全过
- [11-18] @cloudbase/database 1.4.3 源码核实：doc.set() merge:false 整体替换；doc.update() merge:true；doc.get() 非事务返回数组
- [11-18] npm 默认源不通，用 registry.npmmirror.com
- [11-18] Kotlin 字符串模板 `$name今天` 会把中文吃进变量名（汉字是合法标识符字符），必须 `${name}今天`
- [11-18] 多行文本插入锚点要先统一换行符（CRLF/LF），否则 .Replace 静默失配

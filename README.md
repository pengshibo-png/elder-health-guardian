# 银龄守护（elder-care）

给家里老人用的 Android 健康监护系统：**采集端**（老人手机）读手表数据 + 手机使用统计，
上报云端规则引擎；**家属端**看真实数据、收告警、读 AI 小结。

> 仓库历史名 `shizi-app`（识字APP）是早期壳，已废弃。实际项目以本 README 与 `elder-care/PLAN.md` 为准。

## 设计底线（docs/METRICS.md）

- 主战场是**亚急性恶化**（感染三联征、低氧趋势）和**长期功能退化**，不是急救。
- 急救兜底靠设备原生跌倒检测/SOS + 家属响应网络，App 不承诺做不到的事。
- **低误报优先**：误报 3 次家属关通知 = 系统不存在。单点异常不告警，必须持续/复测/连续 N 天确认。
- 不做医疗诊断表述；阈值是公开筛查参考值。

## 目录

```
elder-care/
  PLAN.md            施工图（M0–M5）
  docs/METRICS.md    指标与预警规格（规则引擎的唯一规格来源）
  app/               Android 应用（家属端 + 采集端 + 老人首页，单 APK 三角色）
  backend/           CloudBase 云函数（上报/查询/规则/AI小结）+ 电脑数据后台
  probe/             手表能力探针 APK（买表验货用：读全部 HC 类型→CSV）
  tools/             构建脚本（build-api-zip.ps1 等）
  design-demos/      设计稿（已选定 A·胭脂宣纸）
```

## 构建与测试

### 后端（Node 18+）

```powershell
cd elder-care\backend\cloudfunctions\api
npm install --registry=https://registry.npmmirror.com
npm test          # 33 项：规则引擎规格测试 + 集成测试 + 契约漂移守卫
```

部署包：`elder-care\tools\build-api-zip.ps1`（先跑测试，通过才打包；**含 node_modules**）。
部署步骤见 `elder-care\backend\DEPLOY.md`。

### Android（JDK 17）

```powershell
cd elder-care\app
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

APK 输出：`app\app\build\outputs\apk\debug\app-debug.apk`。
中文路径已用 `android.overridePathCheck=true` 绕过 AGP 检查。

## 当前状态（2026-11-18）

- 规则引擎 v2：持续性/复测确认、个体基线、7天学习期、夜间静默、数据中断兜底，33 项测试全过。
- 客户端：真实数据链路（HC 分页读取 + 日聚合 + 使用统计零硬件源）、老人首页真实数值、
  家属端轮询真实告警、家人电话可配置、角色持久化。
- **未完成**：云端部署验证（需要 HTTP 访问服务地址）、真实推送通道（短信/TPNS）、
  真机 72h 保活测试、手表采购验货（probe APK）。见 `elder-care\STATE.md`。

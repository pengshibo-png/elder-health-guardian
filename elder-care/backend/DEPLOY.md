# 后端部署（CloudBase）

环境 ID：`forthcoming-limpet-d5cfx1b0b4c34`

---

## 0. 先确认环境类型（10 秒）

控制台 → 数据库：

- 看到 **「集合」列表、文档记录** → 传统模式（文档型）→ **本代码可直接用**
- 看到 **SQL 表** → PG 模式 → 告诉我，我把 `lib/db.js` 换成 SQL 版

---

## 1. 上传云函数

控制台 → 云函数 → 新建 → 名称 `api` → 运行环境 **Nodejs 18** → 提交方式选 **上传 ZIP**：

```
backend/dist/api.zip
```

把**超时时间改成 20 秒**（默认 3 秒，调用 DeepSeek 会超）。

## 2. 环境变量

云函数 `api` → 函数配置 → 环境变量：

| Key | Value | 必须 |
|---|---|---|
| `INGEST_TOKEN` | `<自定义随机密钥，如 ec_xxxxxxxx>` | 是 |
| `DEFAULT_SUBJECT_ID` | `grandma` | 是 |
| `DEEPSEEK_API_KEY` | 你的 DeepSeek key | 用 `/analyze` 才要 |
| `DEEPSEEK_MODEL` | `deepseek-chat` | 可选 |

**API Key 只填这里，绝不写进 App。**

## 3. 开 HTTP 访问服务

控制台 → HTTP 访问服务 → 开启 → 路径 `/api` → 关联函数 `api` → 认证**不开启**（代码用 x-token 校验）。

拿到地址，形如：
```
https://forthcoming-limpet-d5cfx1b0b4c34-1257xxxxxx.ap-shanghai.app.tcloudbase.com/api
```

## 4. 建集合

调用一次 `/setup` 会自动建，或手动建这 5 个：

| 集合 | 用途 |
|---|---|
| `subjects` | 档案（姓名、出生年、基础病） |
| `metric_samples` | 每条样本一行，`_id` 确定性拼接，天然幂等 |
| `alert_events` | 告警与处理状态 |
| `device_status` | 电量、新鲜度、能力探测结果 |
| `ai_reports` | AI 小结缓存（同日同周期只生成一次） |

## 5. 验证

```bash
# 建集合 + 档案
curl -X POST "https://<地址>/setup" \
  -H "Content-Type: application/json" \
  -H "x-token: <你的INGEST_TOKEN>" \
  -d "{\"subjectId\":\"grandma\",\"name\":\"奶奶\",\"birthYear\":1957,\"conditions\":[\"hypertension\"]}"

# 灌演示数据（血氧 92% 会触发一条 L2）
curl -X POST "https://<地址>/demo" \
  -H "Content-Type: application/json" \
  -H "x-token: <你的INGEST_TOKEN>" \
  -d "{\"subjectId\":\"grandma\"}"

# 拉数据
curl "https://<地址>/query?subjectId=grandma" \
  -H "x-token: <你的INGEST_TOKEN>"

# AI 周报
curl -X POST "https://<地址>/analyze" \
  -H "Content-Type: application/json" \
  -H "x-token: <你的INGEST_TOKEN>" \
  -d "{\"subjectId\":\"grandma\",\"period\":\"week\"}"
```

## 6. 定时触发（建议）

云函数 `api` → 触发器 → 每 5 分钟。作用是即使老人手机没上报，也能定期跑一次"数据中断"判定。

---

## 数据后台（电脑上看数据）

打开 `backend/dashboard/index.html`（双击即可，不需要 server）：

- 默认是**演示数据**，能看到完整排版
- 右上「设置」填入 `接口地址` + `x-token` + `subjectId` → 保存，即连真实数据
- 配置只存浏览器 localStorage

页面包含：四数概览、告警、AI 小结、28 项指标全表、最近原始样本。
云函数已加 CORS 头并支持 OPTIONS 预检，所以本地 `file://` 打开也能调接口。

---

## 接口一览（全部要带 x-token）

```
POST /setup     建集合 + 写档案
POST /profile   双端（家属端/采集端）同步健康档案
POST /ingest    上报样本 + 手机各软件时长/解锁/存储内存快照，写完跑规则判定
GET  /query     拉样本 + 告警 + 档案 + 手机设备快照 + 最近一次AI小结
POST /analyze   AI 小结；body.period=day|week，body.force=true 可强制重生成
POST /alert/ack 确认/忽略告警
POST /demo      灌演示数据（含分软件使用时长与存储演示快照）
```

## 还没做的

- **推送**：告警只落库，未推送到手机（下一步接 TPNS 或短信）
- **鉴权**：目前是固定 token，个人项目够用；正式化需换 JWT
- **数据保留**：建议 12 个月后清理，暂未实现

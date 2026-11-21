/**
 * 数据访问层（云开发「云数据库 / 文档型」）
 *
 * 集合：
 *   metric_samples  — 一条样本一行，_id 用确定性拼接实现幂等
 *   alert_events    — 告警记录（state: open / deferred / acked / ignored）
 *   subjects        — 被看护者档案（含勾选的基础病、自定义病药与基线）
 *   device_status   — 设备状态（电量、内存存储、分应用使用时长、新鲜度、能力探测结果）
 *   ai_reports      — AI 分析缓存
 *
 * 重要语义（已核对 @cloudbase/database 1.4.3 源码）：
 *   1. 默认 throwOnCode=false 时，服务端错误不抛异常而是返回 { code, message }！必须显式 checkRes()
 *   2. doc.set(data) / doc.update(data) 若 data 含 _id 字段会直接返回 INVALID_PARAM（不能更新_id的值）！
 *   3. query.limit(n) 在 SDK 内部硬截断为 Math.min(n, 1000)！高频心率与低频日级指标必须分流查询
 *   4. doc.get() 非事务模式返回 { data: [doc] }（数组）
 */

const tcb = require('@cloudbase/node-sdk')

const COL = {
  samples: 'metric_samples',
  alerts: 'alert_events',
  subjects: 'subjects',
  device: 'device_status',
  aiReports: 'ai_reports'
}

/** 高频采样指标（每分钟~每15分钟写入），与日级/点测历史分流查询，防止挤爆 1000 条窗口 */
const HIGH_FREQ_METRICS = [
  'heart_rate',
  'phone_screen_minutes',
  'phone_unlock_count',
  'phone_idle_hours',
  'storage_used_pct',
  'storage_free_gb',
  'ram_used_pct'
]

// 延迟初始化：模块加载不触碰云环境，本地单测可注入假数据库
let _db = null
function getDb() {
  if (!_db) {
    const app = tcb.init({ env: tcb.SYMBOL_CURRENT_ENV })
    _db = app.database()
  }
  return _db
}
/** 仅测试用：注入内存假数据库 */
function __setDbForTests(db) { _db = db }

/** 统一拦截 @cloudbase/database 不抛异常而返回 { code, message } 的静默失败 */
function checkRes(res) {
  if (res && res.code) {
    const err = new Error(res.message || String(res.code))
    err.code = res.code
    throw err
  }
  return res
}

function isDuplicateError(e) {
  const msg = `${(e && e.code) || ''} ${(e && e.message) || ''}`
  return /DUPLICATE|DOCUMENT_ALREADY_EXIST|ALREADY_EXIST|E11000|duplicate key|conflict|INSERT_DOC_FAIL/i.test(msg)
}

function isCollectionNotExistError(e) {
  const msg = `${(e && e.code) || ''} ${(e && e.message) || ''}`
  return /COLLECTION_NOT_EXIST|DATABASE_COLLECTION_NOT_EXIST|collection.*not exist/i.test(msg)
}

/** 剥掉 _id，避免 doc(id).update / set 触发 SDK 的 INVALID_PARAM('不能更新_id的值') */
function stripId(obj) {
  if (!obj || typeof obj !== 'object') return {}
  const copy = { ...obj }
  delete copy._id
  return copy
}

/** 确定性 _id：同一 (人, 指标, 时间, 来源) 只可能写一次 → 天然幂等 */
function sampleId(s) {
  return `${s.subjectId}_${s.metric}_${s.ts}_${s.source || 'hc'}`
    .replace(/[^a-zA-Z0-9_\-]/g, '-')
    .slice(0, 200)
}

async function ensureCollections() {
  const db = getDb()
  const created = []
  for (const name of Object.values(COL)) {
    try {
      checkRes(await db.createCollection(name))
      created.push(name)
    } catch (e) {
      created.push(`${name}:exists`)
    }
  }
  return created
}

/** 通用合并式 upsert：先 update(merge:true)，不存在则 add，集合未建则自动建集合后重试 */
async function upsertDoc(colName, docId, patch) {
  const db = getDb()
  const now = new Date().toISOString()
  const body = { ...stripId(patch), updatedAt: now }

  const tryUpdateOrAdd = async () => {
    const res = checkRes(await db.collection(colName).doc(docId).update(body))
    if (res && res.updated === 0) {
      try {
        checkRes(await db.collection(colName).add({ _id: docId, createdAt: now, ...body }))
      } catch (eAdd) {
        if (isDuplicateError(eAdd)) {
          checkRes(await db.collection(colName).doc(docId).update(body))
        } else {
          throw eAdd
        }
      }
    }
  }

  try {
    await tryUpdateOrAdd()
    return true
  } catch (e) {
    if (isCollectionNotExistError(e)) {
      await ensureCollections()
      await tryUpdateOrAdd()
      return true
    }
    // 兼容部分环境对不存在文档 update 直接报错而非 updated=0
    try {
      checkRes(await db.collection(colName).add({ _id: docId, createdAt: now, ...body }))
      return true
    } catch (e2) {
      if (isDuplicateError(e2)) {
        checkRes(await db.collection(colName).doc(docId).update(body))
        return true
      }
      throw e2
    }
  }
}

async function saveSamples(subjectId, samples) {
  if (!samples || samples.length === 0) return { saved: 0, skipped: 0 }
  const db = getDb()
  let saved = 0
  let skipped = 0
  let retriedInit = false
  const CHUNK = 20

  const insertOne = async (doc) => {
    try {
      checkRes(await db.collection(COL.samples).add(doc))
      saved++
    } catch (e) {
      if (isDuplicateError(e)) {
        skipped++
        return
      }
      if (!retriedInit && isCollectionNotExistError(e)) {
        retriedInit = true
        await ensureCollections()
        try {
          checkRes(await db.collection(COL.samples).add(doc))
          saved++
          return
        } catch (e2) {
          if (isDuplicateError(e2)) {
            skipped++
            return
          }
          throw e2
        }
      }
      throw e
    }
  }

  for (let i = 0; i < samples.length; i += CHUNK) {
    const batch = samples.slice(i, i + CHUNK)
    await Promise.all(batch.map((s) => {
      const doc = {
        _id: sampleId({ ...s, subjectId }),
        subjectId,
        metric: s.metric,
        ts: s.ts,
        valueNum: typeof s.value === 'number' && isFinite(s.value) ? s.value : null,
        valueJson: s.extra || null,
        source: s.source || 'health_connect',
        deviceId: s.deviceId || null,
        ingestedAt: new Date().toISOString()
      }
      return insertOne(doc)
    }))
  }
  return { saved, skipped }
}

/**
 * 分流合并查询：突破 CloudBase 单次 limit<=1000 硬上限，防止高频心率把多日步数/睡眠/体重挤出窗口。
 * 1) 查全部指标最新 recentLimit 条（覆盖最近高频心率、手机实时统计）
 * 2) 查非高频指标最新 historyLimit 条（覆盖近 14+ 天日级/点测样本）
 */
async function queryLatest(subjectId, limit = 300, historyLimit = 600) {
  const db = getDb()
  const recentCap = Math.min(Math.max(1, Number(limit) || 300), 1000)
  const histCap = Math.min(Math.max(1, Number(historyLimit) || 600), 1000)

  let recent = []
  let history = []
  try {
    const r1 = checkRes(await db.collection(COL.samples)
      .where({ subjectId })
      .orderBy('ts', 'desc')
      .limit(recentCap)
      .get())
    recent = r1.data || []

    if (db.command && typeof db.command.nin === 'function') {
      const r2 = checkRes(await db.collection(COL.samples)
        .where({ subjectId, metric: db.command.nin(HIGH_FREQ_METRICS) })
        .orderBy('ts', 'desc')
        .limit(histCap)
        .get())
      history = r2.data || []
    }
  } catch (e) {
    if (isCollectionNotExistError(e)) return []
    throw e
  }

  const map = new Map()
  for (const d of recent) map.set(d._id || `${d.metric}_${d.ts}`, d)
  for (const d of history) {
    const k = d._id || `${d.metric}_${d.ts}`
    if (!map.has(k)) map.set(k, d)
  }
  return [...map.values()].sort((a, b) => (a.ts < b.ts ? 1 : a.ts > b.ts ? -1 : 0))
}

async function getSubject(subjectId) {
  try {
    const res = checkRes(await getDb().collection(COL.subjects).doc(subjectId).get())
    const data = res && res.data
    if (Array.isArray(data)) return data[0] || null
    return data || null
  } catch (e) {
    if (isCollectionNotExistError(e)) return null
    return null
  }
}

async function listSubjectIds() {
  try {
    const res = checkRes(await getDb().collection(COL.subjects).where({}).limit(100).get())
    return (res.data || []).map((d) => d._id || d.subjectId).filter(Boolean)
  } catch (e) {
    return []
  }
}

/** 合并式更新档案（绝不覆盖未传入的字段如 baseline / createdAt） */
async function upsertSubject(subjectId, patch) {
  return upsertDoc(COL.subjects, subjectId, { ...patch, subjectId })
}

/** 最近 N 小时内已发过的告警（用于冷却与已确认去重） */
async function recentAlerts(subjectId, hours = 24, nowMs = Date.now()) {
  const db = getDb()
  const since = new Date(nowMs - hours * 3600 * 1000).toISOString()
  try {
    const res = checkRes(await db.collection(COL.alerts)
      .where({ subjectId, firedAt: db.command.gte(since) })
      .orderBy('firedAt', 'desc')
      .limit(200)
      .get())
    return res.data || []
  } catch (e) {
    if (isCollectionNotExistError(e)) return []
    throw e
  }
}

async function saveAlerts(subjectId, alerts) {
  if (!alerts || alerts.length === 0) return 0
  const db = getDb()
  const docs = alerts.map((a) => ({
    subjectId,
    ruleId: a.ruleId,
    severity: a.severity,
    metric: a.metric,
    value: a.value,
    unit: a.unit,
    label: a.label,
    reason: a.reason,
    category: a.category || 'health',
    evidence: a.evidence || null,
    firedAt: a.firedAt,
    state: a.deferred ? 'deferred' : 'open',
    deferred: !!a.deferred,
    notified: false
  }))
  for (const d of docs) {
    try {
      checkRes(await db.collection(COL.alerts).add(d))
    } catch (e) {
      if (isCollectionNotExistError(e)) {
        await ensureCollections()
        checkRes(await db.collection(COL.alerts).add(d))
      } else {
        throw e
      }
    }
  }
  return docs.length
}

async function queryAlerts(subjectId, limit = 50) {
  try {
    const res = checkRes(await getDb().collection(COL.alerts)
      .where({ subjectId })
      .orderBy('firedAt', 'desc')
      .limit(Math.min(limit, 1000))
      .get())
    return res.data || []
  } catch (e) {
    if (isCollectionNotExistError(e)) return []
    throw e
  }
}

/** 早 8 点把夜间静默的 L2/L3 释放为 open（进入当日汇总） */
async function releaseDeferred(subjectId) {
  const db = getDb()
  try {
    const res = checkRes(await db.collection(COL.alerts)
      .where({ subjectId, state: 'deferred' })
      .orderBy('firedAt', 'desc')
      .limit(100)
      .get())
    const list = res.data || []
    for (const a of list) {
      checkRes(await db.collection(COL.alerts).doc(a._id).update({
        state: 'open',
        deferred: false,
        releasedAt: new Date().toISOString()
      }))
    }
    return list.length
  } catch (e) {
    if (isCollectionNotExistError(e)) return 0
    throw e
  }
}

async function ackAlert(alertId, state) {
  checkRes(await getDb().collection(COL.alerts).doc(alertId).update({
    state: state || 'acked',
    ackedAt: new Date().toISOString()
  }))
  return true
}

/**
 * 合并式保存设备状态：
 * 修复1：剥除 _id 改走 upsertDoc，修复旧版 doc.set({_id:...}) 在真实 CloudBase 静默报 INVALID_PARAM 不落库的致命 Bug
 * 修复2：合并更新，当本轮未携带 hcLatestTs / appUsage 时保留上次已知快照
 */
async function saveDeviceStatus(subjectId, status) {
  const clean = {}
  for (const [k, v] of Object.entries(status || {})) {
    if (v !== undefined && v !== null) clean[k] = v
  }
  return upsertDoc(COL.device, subjectId, { subjectId, ...clean })
}

async function getDeviceStatus(subjectId) {
  try {
    const res = checkRes(await getDb().collection(COL.device).doc(subjectId).get())
    const data = res && res.data
    if (Array.isArray(data)) return data[0] || null
    return data || null
  } catch (e) {
    return null
  }
}

async function getAiReport(docId) {
  try {
    const res = checkRes(await getDb().collection(COL.aiReports).doc(docId).get())
    const data = res && res.data
    return Array.isArray(data) ? (data[0] || null) : (data || null)
  } catch (e) {
    return null
  }
}

async function queryLatestAiReport(subjectId) {
  try {
    const res = checkRes(await getDb().collection(COL.aiReports)
      .where({ subjectId })
      .orderBy('generatedAt', 'desc')
      .limit(1)
      .get())
    const arr = res.data || []
    return arr[0] || null
  } catch (e) {
    return null
  }
}

async function saveAiReport(docId, doc) {
  return upsertDoc(COL.aiReports, docId, doc)
}

module.exports = {
  COL,
  HIGH_FREQ_METRICS,
  ensureCollections,
  saveSamples,
  queryLatest,
  getSubject,
  listSubjectIds,
  upsertSubject,
  recentAlerts,
  saveAlerts,
  queryAlerts,
  releaseDeferred,
  ackAlert,
  saveDeviceStatus,
  getDeviceStatus,
  getAiReport,
  queryLatestAiReport,
  saveAiReport,
  __setDbForTests
}

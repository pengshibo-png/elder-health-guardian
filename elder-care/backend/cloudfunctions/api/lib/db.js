/**
 * 数据访问层（云开发「云数据库 / 文档型」）
 *
 * 集合：
 *   metric_samples  — 一条样本一行，_id 用确定性拼接实现幂等
 *   alert_events    — 告警记录（state: open / deferred / acked / ignored）
 *   subjects        — 被看护者档案（含勾选的基础病与基线）
 *   device_status   — 设备状态（电量、新鲜度、能力探测结果）
 *   ai_reports      — AI 分析缓存
 *
 * 重要语义（已核对 @cloudbase/database 1.4.3 源码）：
 *   doc.set()    → merge:false，整体替换！部分更新绝不能用 set
 *   doc.update() → merge:true，字段合并；文档不存在时 updated=0
 *   doc.get()    → 非事务模式返回 { data: [doc] }（数组）
 */

const tcb = require('@cloudbase/node-sdk')

const COL = {
  samples: 'metric_samples',
  alerts: 'alert_events',
  subjects: 'subjects',
  device: 'device_status',
  aiReports: 'ai_reports'
}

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
      await db.createCollection(name)
      created.push(name)
    } catch (e) {
      created.push(`${name}:exists`)
    }
  }
  return created
}

async function saveSamples(subjectId, samples) {
  const db = getDb()
  let saved = 0
  let skipped = 0
  const CHUNK = 20

  for (let i = 0; i < samples.length; i += CHUNK) {
    const batch = samples.slice(i, i + CHUNK)
    await Promise.all(batch.map(async (s) => {
      const doc = {
        _id: sampleId({ ...s, subjectId }),
        subjectId,
        metric: s.metric,
        ts: s.ts,
        valueNum: typeof s.value === 'number' ? s.value : null,
        valueJson: s.extra || null,
        source: s.source || 'health_connect',
        deviceId: s.deviceId || null,
        ingestedAt: new Date().toISOString()
      }
      try {
        await db.collection(COL.samples).add(doc)
        saved++
      } catch (e) {
        skipped++ // 重复 _id = 已经存过，正常
      }
    }))
  }
  return { saved, skipped }
}

async function queryLatest(subjectId, limit = 200) {
  const res = await getDb().collection(COL.samples)
    .where({ subjectId })
    .orderBy('ts', 'desc')
    .limit(limit)
    .get()
  return res.data || []
}

async function getSubject(subjectId) {
  const res = await getDb().collection(COL.subjects).doc(subjectId).get()
  const data = res && res.data
  if (Array.isArray(data)) return data[0] || null
  return data || null // 兼容事务模式的对象返回
}

/**
 * 合并式更新档案。
 * 修复：旧版用 doc.set()（整体替换），每 15 分钟上报同步档案时
 * 会把 baseline 等未携带字段全部抹掉 → 个体基线规则永远失效。
 */
async function upsertSubject(subjectId, patch) {
  const db = getDb()
  const doc = { ...patch, subjectId, updatedAt: new Date().toISOString() }
  try {
    const res = await db.collection(COL.subjects).doc(subjectId).update(doc)
    if (res && res.updated === 0) {
      await db.collection(COL.subjects).add({ _id: subjectId, createdAt: new Date().toISOString(), ...doc })
    }
    return true
  } catch (e) {
    try {
      await db.collection(COL.subjects).add({ _id: subjectId, createdAt: new Date().toISOString(), ...doc })
      return true
    } catch (e2) {
      // 并发下已被别人创建 → 再合并一次
      try { await db.collection(COL.subjects).doc(subjectId).update(doc) } catch (_) { /* ignore */ }
      return true
    }
  }
}

/** 最近 N 小时内已发过的同类告警（用于冷却，防刷屏；deferred 也算已发） */
async function recentAlerts(subjectId, hours = 4) {
  const db = getDb()
  const since = new Date(Date.now() - hours * 3600 * 1000).toISOString()
  const res = await db.collection(COL.alerts)
    .where({ subjectId, firedAt: db.command.gte(since) })
    .orderBy('firedAt', 'desc')
    .limit(100)
    .get()
  return res.data || []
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
    await db.collection(COL.alerts).add(d)
  }
  return docs.length
}

async function queryAlerts(subjectId, limit = 50) {
  const res = await getDb().collection(COL.alerts)
    .where({ subjectId })
    .orderBy('firedAt', 'desc')
    .limit(limit)
    .get()
  return res.data || []
}

/** 早 8 点把夜间静默的 L2/L3 释放为 open（进入当日汇总） */
async function releaseDeferred(subjectId) {
  const db = getDb()
  const res = await db.collection(COL.alerts)
    .where({ subjectId, state: 'deferred' })
    .orderBy('firedAt', 'desc')
    .limit(100)
    .get()
  const list = res.data || []
  for (const a of list) {
    await db.collection(COL.alerts).doc(a._id).update({ state: 'open', deferred: false, releasedAt: new Date().toISOString() })
  }
  return list.length
}

async function ackAlert(alertId, state) {
  await getDb().collection(COL.alerts).doc(alertId).update({
    state: state || 'acked',
    ackedAt: new Date().toISOString()
  })
  return true
}

async function saveDeviceStatus(subjectId, status) {
  const db = getDb()
  const doc = { _id: subjectId, subjectId, ...status, updatedAt: new Date().toISOString() }
  // device_status 是整份状态快照，整体替换语义正确，用 set
  try {
    await db.collection(COL.device).doc(subjectId).set(doc)
  } catch (e) {
    try { await db.collection(COL.device).add(doc) } catch (_) { /* ignore */ }
  }
}

async function getDeviceStatus(subjectId) {
  const res = await getDb().collection(COL.device).doc(subjectId).get()
  const data = res && res.data
  if (Array.isArray(data)) return data[0] || null
  return data || null
}

async function getAiReport(docId) {
  try {
    const res = await getDb().collection(COL.aiReports).doc(docId).get()
    const data = res && res.data
    return Array.isArray(data) ? (data[0] || null) : (data || null)
  } catch (e) {
    return null
  }
}

async function saveAiReport(docId, doc) {
  try {
    await getDb().collection(COL.aiReports).add({ _id: docId, ...doc })
    return true
  } catch (e) {
    return false // 并发重复写忽略
  }
}

module.exports = {
  COL,
  ensureCollections,
  saveSamples,
  queryLatest,
  getSubject,
  upsertSubject,
  recentAlerts,
  saveAlerts,
  queryAlerts,
  releaseDeferred,
  ackAlert,
  saveDeviceStatus,
  getDeviceStatus,
  getAiReport,
  saveAiReport,
  __setDbForTests
}

/**
 * 云函数入口：一个函数承担全部 API（HTTP 访问服务 + 定时触发器）
 *
 * 路由：
 *   POST /ingest        采集端上报样本 + 手机分应用/存储电量快照（需 x-token）
 *   GET  /query         家属端/看板拉取样本 + 告警 + 档案 + 设备快照 + 最近AI小结（需 x-token）
 *   POST /profile       家属端/采集端同步修改健康档案（需 x-token）
 *   POST /setup         建集合 + 写入档案（需 x-token）
 *   POST /demo          灌一份演示数据（需 x-token）
 *   POST /alert/ack     确认/忽略告警（需 x-token）
 *   POST /analyze       AI 小结（需 x-token）
 *   定时触发             遍历全部被看护人跑规则判定 + 早8点释放夜间静默告警
 *
 * 环境变量：INGEST_TOKEN —— 不配则拒绝所有请求
 */

const crypto = require('node:crypto')
const dbx = require('./lib/db')
const ai = require('./lib/ai')
const { evaluate } = require('./lib/rules')

const TZ_OFFSET_H = 8
const HOUR = 3600 * 1000

const CORS = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Headers': 'Content-Type, x-token',
  'Access-Control-Allow-Methods': 'GET, POST, OPTIONS'
}

function json(statusCode, obj) {
  return {
    statusCode,
    headers: { 'Content-Type': 'application/json; charset=utf-8', ...CORS },
    body: JSON.stringify(obj)
  }
}

function parseBody(event) {
  let raw = event.body
  if (raw === undefined || raw === null || raw === '') return {}
  if (event.isBase64Encoded) raw = Buffer.from(raw, 'base64').toString('utf8')
  if (typeof raw === 'object') return raw
  try {
    return JSON.parse(raw)
  } catch (e) {
    return null
  }
}

function headerOf(event, name) {
  const h = event.headers || {}
  const key = Object.keys(h).find((k) => k.toLowerCase() === name.toLowerCase())
  return key ? String(h[key]) : ''
}

function authorized(event) {
  const token = process.env.INGEST_TOKEN || ''
  if (!token) return false
  const got = headerOf(event, 'x-token')
  const a = Buffer.from(got, 'utf8')
  const b = Buffer.from(token, 'utf8')
  if (a.length !== b.length) return false
  return crypto.timingSafeEqual(a, b)
}

function localHour(ms) {
  return new Date(ms + TZ_OFFSET_H * HOUR).getUTCHours()
}

function localDateKey(ms) {
  return new Date(ms + TZ_OFFSET_H * HOUR).toISOString().slice(0, 10)
}

/** 判断某条新告警是否处在冷却/已确认抑制窗口内 */
function isSuppressed(alert, recentList, nowMs) {
  for (const r of recentList) {
    if (r.ruleId !== alert.ruleId) continue
    const firedMs = Date.parse(r.firedAt)
    if (!isFinite(firedMs)) continue
    const ageH = (nowMs - firedMs) / HOUR
    const isAcked = r.state === 'acked' || r.state === 'ignored'

    // 所有规则至少 4h 冷却，防刷屏
    if (ageH < 4) return true
    // L3 日级趋势规则：12h 内不重发；若已确认/忽略则 24h 内不再打扰
    if (alert.severity === 'L3' && (ageH < 12 || (isAcked && ageH < 24))) return true
    // L2 提醒规则：若家属已点"知道了/忽略"，12h 内不再重复刷屏
    if (alert.severity === 'L2' && isAcked && ageH < 12) return true
  }
  return false
}

/**
 * 跑一轮判定：分流读取近期与多日历史样本 → 规则 → 冷却与已确认去重 → 落库。
 */
async function runEvaluate(subjectId, nowMs = Date.now()) {
  const samples = await dbx.queryLatest(subjectId, 1000, 1000)
  const device = await dbx.getDeviceStatus(subjectId)

  if (samples.length === 0 && !(device && device.lastReportAt)) {
    return { evaluated: 0, saved: 0, alerts: [] }
  }

  const profile = await dbx.getSubject(subjectId)
  const all = evaluate(samples, profile || {}, { nowMs, device })

  const recent = await dbx.recentAlerts(subjectId, 24, nowMs)
  const fresh = all.filter((a) => !isSuppressed(a, recent, nowMs))

  const saved = await dbx.saveAlerts(subjectId, fresh)

  // 早 8 点–22 点：把夜间静默的告警释放进当日汇总
  let released = 0
  const h = localHour(nowMs)
  if (h >= 8 && h < 22) {
    released = await dbx.releaseDeferred(subjectId)
  }

  return { evaluated: all.length, saved, released, alerts: fresh }
}

function sanitizeProfilePatch(p) {
  if (!p || typeof p !== 'object') return {}
  const patch = {}
  if (typeof p.name === 'string' && p.name.trim()) patch.name = p.name.trim().slice(0, 40)
  if (p.birthYear !== undefined && p.birthYear !== null && Number.isFinite(Number(p.birthYear)) && Number(p.birthYear) > 1900) {
    patch.birthYear = Number(p.birthYear)
  }
  if (Array.isArray(p.conditions)) patch.conditions = p.conditions.map(String).filter(Boolean)
  if (Array.isArray(p.customConditions)) patch.customConditions = p.customConditions.map(String).filter(Boolean)
  if (Array.isArray(p.customMeds)) patch.customMeds = p.customMeds.map(String).filter(Boolean)
  if (Array.isArray(p.homeMetrics) && p.homeMetrics.length > 0) {
    patch.homeMetrics = p.homeMetrics.map(String).filter(Boolean).slice(0, 3)
  }
  if (typeof p.familyPhone === 'string') patch.familyPhone = p.familyPhone.trim().slice(0, 30)
  if (p.baseline && typeof p.baseline === 'object') patch.baseline = p.baseline
  if (typeof p.profileUpdatedAt === 'string' && p.profileUpdatedAt) patch.profileUpdatedAt = p.profileUpdatedAt
  return patch
}

async function handleProfile(body) {
  const subjectId = body.subjectId || process.env.DEFAULT_SUBJECT_ID
  if (!subjectId) return json(400, { ok: false, error: 'subjectId required' })
  const patch = sanitizeProfilePatch(body)
  patch.profileUpdatedAt = patch.profileUpdatedAt || new Date(Date.now()).toISOString()
  await dbx.upsertSubject(subjectId, patch)
  const subject = await dbx.getSubject(subjectId)
  return json(200, { ok: true, subject })
}

async function handleIngest(body) {
  const subjectId = body.subjectId
  if (!subjectId) return json(400, { ok: false, error: 'subjectId required' })
  if (!Array.isArray(body.samples)) return json(400, { ok: false, error: 'samples must be array' })

  const nowIso = new Date(Date.now()).toISOString()
  const result = await dbx.saveSamples(subjectId, body.samples)

  // 档案同步策略：云端尚无档案时用上报值建档；云端已有档案时，仅当客户端携带更新的 profileUpdatedAt 才合并，
  // 彻底防止未勾选疾病的采集端每 15 分钟把家属端设好的基础病覆盖成空数组
  if (body.profile) {
    const patch = sanitizeProfilePatch(body.profile)
    if (Object.keys(patch).length > 0) {
      const existing = await dbx.getSubject(subjectId)
      const incomingTs = patch.profileUpdatedAt || ''
      const existingTs = (existing && existing.profileUpdatedAt) || ''
      if (!existing || (incomingTs && incomingTs >= existingTs)) {
        await dbx.upsertSubject(subjectId, patch)
      }
    }
  }

  if (body.device || body.freshness || body.capabilities) {
    const dev = body.device || {}
    const statusPatch = {
      lastReportAt: nowIso
    }
    if (dev.brand) statusPatch.brand = String(dev.brand).slice(0, 40)
    if (dev.model) statusPatch.model = String(dev.model).slice(0, 60)
    if (typeof dev.androidInt === 'number') statusPatch.androidInt = dev.androidInt
    if (typeof dev.batteryPct === 'number') statusPatch.batteryPct = dev.batteryPct
    if (typeof dev.charging === 'boolean') statusPatch.charging = dev.charging
    if (dev.hcLatestTs) statusPatch.hcLatestTs = String(dev.hcLatestTs)
    if (dev.memory && typeof dev.memory === 'object') statusPatch.memory = dev.memory
    if (dev.appUsage && typeof dev.appUsage === 'object') statusPatch.appUsage = dev.appUsage
    if (body.freshness) statusPatch.freshness = body.freshness
    if (body.capabilities) statusPatch.capabilities = body.capabilities
    await dbx.saveDeviceStatus(subjectId, statusPatch)
  }

  const evalResult = await runEvaluate(subjectId, Date.now())

  return json(200, {
    ok: true,
    saved: result.saved,
    skipped: result.skipped,
    alerts: evalResult.alerts
  })
}

async function handleQuery(event, body) {
  const qs = event.queryStringParameters || {}
  const subjectId = body.subjectId || qs.subjectId
  if (!subjectId) return json(400, { ok: false, error: 'subjectId required' })

  const limit = Number(body.limit || qs.limit || 300)
  const samples = await dbx.queryLatest(subjectId, limit, 600)
  const alerts = await dbx.queryAlerts(subjectId, 50)
  const subject = await dbx.getSubject(subjectId)
  const device = await dbx.getDeviceStatus(subjectId)
  const aiReport = await dbx.queryLatestAiReport(subjectId)

  return json(200, { ok: true, subject, samples, alerts, device, aiReport })
}

async function handleSetup(body) {
  const created = await dbx.ensureCollections()
  if (body.subjectId) {
    const patch = sanitizeProfilePatch(body)
    patch.name = patch.name || '家人'
    patch.conditions = patch.conditions || []
    patch.baseline = patch.baseline || {}
    patch.profileUpdatedAt = new Date(Date.now()).toISOString()
    await dbx.upsertSubject(body.subjectId, patch)
  }
  return json(200, { ok: true, collections: created })
}

/** 灌演示数据：健康指标 + 手机分应用时长排行 + 存储/运行内存快照 */
async function handleDemo(body) {
  const subjectId = body.subjectId || 'demo-subject'
  const now = Date.now()
  const samples = []
  const push = (metric, value, minutesAgo, source) => {
    samples.push({
      metric,
      ts: new Date(now - minutesAgo * 60 * 1000).toISOString(),
      value,
      source: source || 'health_connect'
    })
  }

  // 一条 15 天前历史样本，使演示环境可即时体验 L2 血氧告警
  push('steps', 4800, 15 * 24 * 60)
  push('heart_rate', 72, 3)
  push('resting_heart_rate', 68, 600)
  push('spo2', 96, 5)
  push('spo2', 92, 400)
  push('spo2', 93, 700)
  push('spo2', 91, 1000)
  push('respiratory_rate', 16, 600)
  push('body_temperature', 36.5, 120)
  push('steps', 3240, 30)
  push('sleep_duration', 7.2, 400)
  push('weight', 58.4, 1440)
  push('phone_screen_minutes', 115, 2, 'usage_stats')
  push('phone_unlock_count', 26, 2, 'usage_stats')
  push('phone_idle_hours', 0.4, 2, 'usage_stats')
  push('storage_used_pct', 67.5, 2, 'system_stats')
  push('storage_free_gb', 41.6, 2, 'system_stats')
  push('ram_used_pct', 61.3, 2, 'system_stats')

  const existing = await dbx.getSubject(subjectId)
  if (!existing) {
    await dbx.upsertSubject(subjectId, {
      name: '奶奶',
      birthYear: 1957,
      conditions: body.conditions || []
    })
  }

  await dbx.saveDeviceStatus(subjectId, {
    brand: 'Xiaomi',
    model: 'Redmi Note 13',
    batteryPct: 78,
    charging: false,
    hcLatestTs: new Date(now - 3 * 60 * 1000).toISOString(),
    lastReportAt: new Date(now).toISOString(),
    memory: {
      storageTotalGb: 128.0,
      storageUsedGb: 86.4,
      storageFreeGb: 41.6,
      storageUsedPct: 67.5,
      ramTotalGb: 8.0,
      ramUsedGb: 4.9,
      ramAvailGb: 3.1,
      ramUsedPct: 61.3
    },
    appUsage: {
      date: localDateKey(now),
      screenMinutes: 115,
      unlockCount: 26,
      apps: [
        { pkg: 'com.tencent.mm', name: '微信', minutes: 64 },
        { pkg: 'com.ss.android.ugc.aweme', name: '抖音', minutes: 28 },
        { pkg: 'com.ss.android.article.news', name: '今日头条', minutes: 14 },
        { pkg: 'com.miui.gallery', name: '相册', minutes: 5 },
        { pkg: 'com.android.contacts', name: '电话', minutes: 4 }
      ]
    }
  })

  const saved = await dbx.saveSamples(subjectId, samples)
  const evalResult = await runEvaluate(subjectId, now)
  return json(200, { ok: true, saved, alerts: evalResult.alerts })
}

/**
 * AI 解释层：把规则层算好的事实交给 DeepSeek 翻译成人话。
 * 同一天（北京时间）同周期只生成一次（缓存），除非显式传 force=true 强制刷新。
 */
async function handleAnalyze(body) {
  const subjectId = body.subjectId || process.env.DEFAULT_SUBJECT_ID
  const period = body.period === 'week' ? 'week' : 'day'
  if (!subjectId) return json(400, { ok: false, error: 'subjectId required' })

  const dateKey = localDateKey(Date.now())
  const force = body.force === true
  const docId = `${subjectId}_${period}_${dateKey}`.replace(/[^a-zA-Z0-9_\-]/g, '-')

  if (!force) {
    const cached = await dbx.getAiReport(docId)
    if (cached) return json(200, { ok: true, cached: true, report: cached })
  }

  const samples = await dbx.queryLatest(subjectId, period === 'week' ? 500 : 300, 600)
  const profile = await dbx.getSubject(subjectId)
  const alerts = await dbx.queryAlerts(subjectId, 50)
  const device = await dbx.getDeviceStatus(subjectId)

  const input = ai.buildInput(profile, samples, alerts, period, device)

  let report
  try {
    report = await ai.callDeepSeek(input.text)
  } catch (e) {
    return json(500, { ok: false, error: e.message })
  }

  await dbx.saveAiReport(docId, { subjectId, period, dateKey, ...report })
  return json(200, { ok: true, cached: false, report })
}

async function handleAck(body) {
  if (!body.alertId) return json(400, { ok: false, error: 'alertId required' })
  const state = ['acked', 'ignored', 'open'].includes(body.state) ? body.state : 'acked'
  await dbx.ackAlert(body.alertId, state)
  return json(200, { ok: true })
}

exports.main = async (event) => {
  if (event.httpMethod === 'OPTIONS') {
    return { statusCode: 204, headers: CORS, body: '' }
  }

  // 定时触发器：遍历全部已建档老人 + 默认 subjectId
  if (event.Type === 'Timer' || event.triggerName) {
    const ids = new Set(await dbx.listSubjectIds())
    if (process.env.DEFAULT_SUBJECT_ID) ids.add(process.env.DEFAULT_SUBJECT_ID)
    if (ids.size === 0) return { ok: false, error: 'no subjects configured' }
    const results = {}
    const nowMs = Date.now()
    for (const id of ids) {
      results[id] = await runEvaluate(id, nowMs)
    }
    return { ok: true, subjects: [...ids], results }
  }

  const path = (event.path || event.pathParameters || '').toString()

  if (path.endsWith('/setup')) {
    if (!authorized(event)) return json(401, { ok: false, error: 'bad token' })
    return handleSetup(parseBody(event) || {})
  }

  if (path.endsWith('/profile')) {
    if (!authorized(event)) return json(401, { ok: false, error: 'bad token' })
    const body = parseBody(event)
    if (body === null) return json(400, { ok: false, error: 'invalid json' })
    return handleProfile(body)
  }

  if (path.endsWith('/demo')) {
    if (!authorized(event)) return json(401, { ok: false, error: 'bad token' })
    return handleDemo(parseBody(event) || {})
  }

  if (path.endsWith('/ingest')) {
    if (!authorized(event)) return json(401, { ok: false, error: 'bad token' })
    const body = parseBody(event)
    if (body === null) return json(400, { ok: false, error: 'invalid json' })
    return handleIngest(body)
  }

  if (path.endsWith('/query')) {
    if (!authorized(event)) return json(401, { ok: false, error: 'bad token' })
    return handleQuery(event, parseBody(event) || {})
  }

  if (path.endsWith('/alert/ack')) {
    if (!authorized(event)) return json(401, { ok: false, error: 'bad token' })
    return handleAck(parseBody(event) || {})
  }

  if (path.endsWith('/analyze')) {
    if (!authorized(event)) return json(401, { ok: false, error: 'bad token' })
    return handleAnalyze(parseBody(event) || {})
  }

  return json(404, { ok: false, error: 'unknown route', path })
}

// 供单测直接调用
exports._runEvaluate = runEvaluate

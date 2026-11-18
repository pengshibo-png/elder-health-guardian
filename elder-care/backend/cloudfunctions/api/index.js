/**
 * 云函数入口：一个函数承担全部 API（HTTP 访问服务 + 定时触发器）
 *
 * 路由：
 *   POST /ingest        采集端上报（需 x-token）
 *   GET  /query         家属端拉取（需 x-token）
 *   POST /setup         建集合 + 写入档案（需 x-token）
 *   POST /demo          灌一份演示数据（需 x-token）
 *   POST /alert/ack     确认/忽略告警（需 x-token）
 *   POST /analyze       AI 小结（需 x-token）
 *   定时触发             跑一轮规则判定 + 早8点释放夜间静默告警
 *
 * 环境变量：INGEST_TOKEN —— 不配则拒绝所有请求
 */

const dbx = require('./lib/db')
const ai = require('./lib/ai')
const { evaluate } = require('./lib/rules')

const TOKEN = process.env.INGEST_TOKEN || ''
const TZ_OFFSET_H = 8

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
  return key ? h[key] : ''
}

function authorized(event) {
  if (!TOKEN) return false
  return headerOf(event, 'x-token') === TOKEN
}

function localHour(ms) {
  return new Date(ms + TZ_OFFSET_H * 3600 * 1000).getUTCHours()
}

/**
 * 跑一轮判定：读历史样本 → 规则 → 冷却 → 落库。
 * 修复1：样本为空不再直接返回——只要设备曾上报过，就发"数据中断"（Q3 兜底）。
 * 修复2：读 2000 条历史（而非300），基线/连续天数趋势才算得出来。
 * 修复3：白天时段释放夜间 deferred 告警（4.2 次日08:00汇总）。
 */
async function runEvaluate(subjectId, nowMs = Date.now()) {
  const samples = await dbx.queryLatest(subjectId, 2000)
  const device = await dbx.getDeviceStatus(subjectId)

  if (samples.length === 0 && !(device && device.lastReportAt)) {
    return { evaluated: 0, saved: 0, alerts: [] }
  }

  const profile = await dbx.getSubject(subjectId)
  const all = evaluate(samples, profile || {}, { nowMs, device })

  // 冷却：同规则 4 小时内只落一次（4.3.2）
  const recent = await dbx.recentAlerts(subjectId, 4)
  const fired = new Set(recent.map((r) => r.ruleId))
  const fresh = all.filter((a) => !fired.has(a.ruleId))

  const saved = await dbx.saveAlerts(subjectId, fresh)

  // 早 8 点–22 点：把夜间静默的告警释放进当日汇总
  let released = 0
  const h = localHour(nowMs)
  if (h >= 8 && h < 22) {
    released = await dbx.releaseDeferred(subjectId)
  }

  return { evaluated: all.length, saved, released, alerts: fresh }
}

async function handleIngest(body) {
  const subjectId = body.subjectId
  if (!subjectId) return json(400, { ok: false, error: 'subjectId required' })
  if (!Array.isArray(body.samples)) return json(400, { ok: false, error: 'samples must be array' })

  const result = await dbx.saveSamples(subjectId, body.samples)

  // 档案随上报同步（db 层已改为合并更新，不会抹掉 baseline）
  if (body.profile) {
    const p = body.profile
    const patch = {}
    if (p.name) patch.name = String(p.name)
    if (p.birthYear) patch.birthYear = Number(p.birthYear)
    if (Array.isArray(p.conditions)) patch.conditions = p.conditions.map(String)
    if (Object.keys(patch).length > 0) {
      await dbx.upsertSubject(subjectId, patch)
    }
  }

  if (body.device || body.freshness) {
    await dbx.saveDeviceStatus(subjectId, {
      device: body.device || null,
      freshness: body.freshness || null,
      capabilities: body.capabilities || null,
      batteryPct: body.device && typeof body.device.batteryPct === 'number' ? body.device.batteryPct : null,
      charging: body.device ? !!body.device.charging : null,
      lastReportAt: new Date().toISOString()
    })
  }

  const evalResult = await runEvaluate(subjectId)

  return json(200, {
    ok: true,
    saved: result.saved,
    skipped: result.skipped,
    alerts: evalResult.alerts
  })
}

async function handleQuery(event, body) {
  const subjectId = body.subjectId || (event.queryStringParameters || {}).subjectId
  if (!subjectId) return json(400, { ok: false, error: 'subjectId required' })

  const limit = Number(body.limit || 200)
  const samples = await dbx.queryLatest(subjectId, limit)
  const alerts = await dbx.queryAlerts(subjectId, 50)
  const subject = await dbx.getSubject(subjectId)
  const device = await dbx.getDeviceStatus(subjectId)

  return json(200, { ok: true, subject, samples, alerts, device })
}

async function handleSetup(body) {
  const created = await dbx.ensureCollections()
  if (body.subjectId) {
    await dbx.upsertSubject(body.subjectId, {
      name: body.name || '家人',
      birthYear: body.birthYear || null,
      conditions: body.conditions || [],
      baseline: body.baseline || {}
    })
  }
  return json(200, { ok: true, collections: created })
}

/** 灌演示数据：让家属端立刻有东西可看（数值会真实触发一条 L2 血氧反复） */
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

  push('heart_rate', 72, 3)
  push('resting_heart_rate', 68, 600)
  // 24h 内 3 次 90–94 → 按 v2 规则真实触发 L2（旧版只看最新值，92 永远不会被判定）
  push('spo2', 96, 5)
  push('spo2', 92, 400)
  push('spo2', 93, 700)
  push('spo2', 91, 1000)
  push('respiratory_rate', 16, 600)
  push('body_temperature', 36.5, 120)
  push('steps', 1240, 30)
  push('sleep_duration', 7.2, 400)
  push('weight', 58.4, 1440)

  await dbx.upsertSubject(subjectId, {
    name: '奶奶',
    birthYear: 1957,
    conditions: body.conditions || []
  })

  const saved = await dbx.saveSamples(subjectId, samples)
  const evalResult = await runEvaluate(subjectId)
  return json(200, { ok: true, saved, alerts: evalResult.alerts })
}

/**
 * AI 解释层：把规则层算好的事实交给 DeepSeek 翻译成人话。
 * 同一天同周期同数据版本只生成一次（缓存），避免重复烧 token。
 */
async function handleAnalyze(body) {
  const subjectId = body.subjectId || process.env.DEFAULT_SUBJECT_ID
  const period = body.period === 'week' ? 'week' : 'day'
  if (!subjectId) return json(400, { ok: false, error: 'subjectId required' })

  const dateKey = new Date().toISOString().slice(0, 10)
  const force = body.force === true

  const samples = await dbx.queryLatest(subjectId, period === 'week' ? 500 : 200)
  const profile = await dbx.getSubject(subjectId)
  const alerts = await dbx.queryAlerts(subjectId, 50)

  const version = `${samples.length}_${(samples[0] && samples[0].ts) || 'empty'}`
    .replace(/[^a-zA-Z0-9_\-]/g, '-')
  const docId = `${subjectId}_${period}_${dateKey}_${version}${force ? '_' + Date.now() : ''}`
    .replace(/[^a-zA-Z0-9_\-]/g, '-')

  if (!force) {
    const cached = await dbx.getAiReport(docId)
    if (cached) return json(200, { ok: true, cached: true, report: cached })
  }

  const input = ai.buildInput(profile, samples, alerts, period)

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

  // 定时触发器
  if (event.Type === 'Timer' || event.triggerName) {
    const subjectId = process.env.DEFAULT_SUBJECT_ID
    if (!subjectId) return { ok: false, error: 'DEFAULT_SUBJECT_ID not set' }
    const r = await runEvaluate(subjectId)
    return { ok: true, ...r }
  }

  const path = (event.path || event.pathParameters || '').toString()

  if (path.endsWith('/setup')) {
    if (!authorized(event)) return json(401, { ok: false, error: 'bad token' })
    return handleSetup(parseBody(event) || {})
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

/**
 * 后端集成测试：严格模拟 @cloudbase/database 1.4.3 真实语义 + 真实 index.js 路由。
 * 包括：
 *   - SDK 不抛异常返回 { code, message }
 *   - doc.set/update 含 _id 返回 INVALID_PARAM
 *   - query.limit(n) 硬截断 1000 条
 *   - 1200 条高频心率不淹没 14 天步数/体重与学习期
 *   - /profile 双端同步且不被采集端空档案覆盖
 *   - 手机分应用时长与存储/RAM 快照落库与告警
 */
const { test, beforeEach } = require('node:test')
const assert = require('node:assert')

process.env.INGEST_TOKEN = 'test-token'
process.env.DEFAULT_SUBJECT_ID = 'grandma'

const dbx = require('../lib/db')
const api = require('../index')

const HOUR = 3600 * 1000
const DAY = 24 * HOUR
const NOW = Date.parse('2026-11-18T02:00:00Z')     // 北京 10:00
const NIGHT = Date.parse('2026-11-18T15:00:00Z')   // 北京 23:00
const MORNING = Date.parse('2026-11-19T00:00:00Z') // 北京次日 08:00

/** 严格贴合 @cloudbase/database@1.4.3 源码行为的内存假数据库 */
function makeFakeDb() {
  const cols = {}
  let seq = 0
  const ensure = (name) => (cols[name] = cols[name] || new Map())
  const match = (doc, where) => Object.entries(where || {}).every(([k, v]) => {
    if (v && typeof v === 'object' && v.__op === 'gte') return doc[k] >= v.v
    if (v && typeof v === 'object' && v.__op === 'nin') return !v.v.includes(doc[k])
    if (v && typeof v === 'object' && v.__op === 'neq') return doc[k] !== v.v
    return doc[k] === v
  })
  const queryChain = (store, w, orderField, orderDir, lim = 100) => ({
    orderBy: (f, dir) => queryChain(store, w, f, dir, lim),
    limit: (n) => queryChain(store, w, orderField, orderDir, Math.min(n, 1000)),
    get: async () => {
      const arr = [...store.values()].filter((d) => match(d, w))
      if (orderField) {
        arr.sort((a, b) => (orderDir === 'desc' ? (a[orderField] < b[orderField] ? 1 : -1) : (a[orderField] > b[orderField] ? 1 : -1)))
      }
      return { data: arr.slice(0, Math.min(lim, 1000)) }
    }
  })
  return {
    command: {
      gte: (v) => ({ __op: 'gte', v }),
      nin: (v) => ({ __op: 'nin', v }),
      neq: (v) => ({ __op: 'neq', v })
    },
    createCollection: async (name) => {
      if (cols[name]) return { code: 'DATABASE_COLLECTION_ALREADY_EXIST', message: 'exists' }
      ensure(name)
      return { requestId: 'test' }
    },
    collection: (name) => {
      const store = ensure(name)
      return {
        add: async (doc) => {
          const id = doc._id || `auto_${++seq}`
          if (store.has(id)) return { code: 'DOCUMENT_ALREADY_EXIST', message: 'dup' }
          store.set(id, { ...doc, _id: id })
          return { id }
        },
        doc: (id) => ({
          get: async () => ({ data: store.has(id) ? [store.get(id)] : [] }),
          set: async (data) => {
            if (Object.prototype.hasOwnProperty.call(data, '_id')) {
              return { code: 'INVALID_PARAM', message: '不能更新_id的值' }
            }
            store.set(id, { ...data, _id: id })
            return { updated: 1 }
          },
          update: async (data) => {
            if (Object.prototype.hasOwnProperty.call(data, '_id')) {
              return { code: 'INVALID_PARAM', message: '不能更新_id的值' }
            }
            if (!store.has(id)) return { updated: 0 }
            store.set(id, { ...store.get(id), ...data })
            return { updated: 1 }
          }
        }),
        where: (w) => queryChain(store, w, null, null, 100)
      }
    },
    _cols: cols
  }
}

const ev = (path, body, method = 'POST', qs = undefined) => ({
  httpMethod: method,
  path: `/api${path}`,
  queryStringParameters: qs,
  headers: { 'x-token': 'test-token', 'content-type': 'application/json' },
  body: body === undefined ? '' : JSON.stringify(body)
})
const parse = (res) => JSON.parse(res.body)
const iso = (ms) => new Date(ms).toISOString()
const sample = (metric, value, msAgo, now) => ({ metric, value, ts: iso(now - msAgo) })

let fake
beforeEach(() => {
  fake = makeFakeDb()
  dbx.__setDbForTests(fake)
})

test('档案合并更新：上报同步 conditions 不会抹掉 baseline', async () => {
  await dbx.upsertSubject('grandma', { name: '奶奶', baseline: { spo2: { value: 95 } }, conditions: [] })
  await dbx.upsertSubject('grandma', { conditions: ['copd'] })
  const p = await dbx.getSubject('grandma')
  assert.deepStrictEqual(p.baseline, { spo2: { value: 95 } })
  assert.deepStrictEqual(p.conditions, ['copd'])
  assert.strictEqual(p.name, '奶奶')
})

test('回归：家属端 /profile 保存基础病后，采集端旧时间戳 /ingest 不会将其清空', async (t) => {
  t.mock.method(Date, 'now', () => NOW)
  const pRes = parse(await api.main(ev('/profile', {
    subjectId: 'grandma',
    name: '外婆',
    conditions: ['hypertension', 'beta_blocker'],
    customMeds: ['阿司匹林'],
    familyPhone: '13800001111'
  })))
  assert.ok(pRes.ok)

  // 采集端未配置本地基础病（无 profileUpdatedAt），每15min上报样本
  await api.main(ev('/ingest', {
    subjectId: 'grandma',
    samples: [sample('heart_rate', 68, 60 * 1000, NOW)],
    profile: { name: '奶奶', conditions: [] }
  }))

  const after = await dbx.getSubject('grandma')
  assert.strictEqual(after.name, '外婆')
  assert.deepStrictEqual(after.conditions, ['hypertension', 'beta_blocker'])
  assert.deepStrictEqual(after.customMeds, ['阿司匹林'])
  assert.strictEqual(after.familyPhone, '13800001111')
})

test('回归：1200条高频心率不会挤掉14天步数/体重，也不会锁死学习期', async (t) => {
  t.mock.method(Date, 'now', () => NOW)
  const hist = []
  for (let d = 14; d >= 4; d--) hist.push(sample('steps', 5000, d * DAY, NOW))
  hist.push(sample('steps', 2200, 3 * DAY, NOW))
  hist.push(sample('steps', 2100, 2 * DAY, NOW))
  hist.push(sample('steps', 2000, DAY, NOW))
  hist.push(sample('weight', 57.8, 2 * DAY, NOW))
  await dbx.saveSamples('grandma', hist)

  // 写入 1200 条最近24h内的心率样本，超出单次 limit(1000) 上限
  const hr = []
  for (let i = 1; i <= 1200; i++) {
    hr.push(sample('heart_rate', 72, i * 60 * 1000, NOW))
  }
  await dbx.saveSamples('grandma', hr)

  const evalRes = await api._runEvaluate('grandma', NOW)
  assert.ok(evalRes.alerts.some(a => a.ruleId === 'steps_decline'), '分流查询应保留14天步数并触发steps_decline')

  const qRes = parse(await api.main(ev('/query', undefined, 'GET', { subjectId: 'grandma', limit: '200' })))
  assert.ok(qRes.samples.some(s => s.metric === 'weight'), '/query 也应保留低频体重指标不被心率淹没')
})

test('回归：saveDeviceStatus 在真实SDK严格禁止 _id 更新下正常持久化分应用时长与存储信息', async (t) => {
  t.mock.method(Date, 'now', () => NOW)
  await dbx.saveSamples('grandma', [sample('steps', 5000, 20 * DAY, NOW)])

  const r = parse(await api.main(ev('/ingest', {
    subjectId: 'grandma',
    samples: [sample('phone_screen_minutes', 95, 60 * 1000, NOW)],
    device: {
      brand: 'Huawei',
      model: 'Mate 60',
      batteryPct: 15,
      charging: false,
      memory: {
        storageTotalGb: 128,
        storageUsedGb: 118,
        storageFreeGb: 10,
        storageUsedPct: 92.2,
        ramTotalGb: 8,
        ramUsedGb: 5.2,
        ramAvailGb: 2.8,
        ramUsedPct: 65.0
      },
      appUsage: {
        date: '2026-11-18',
        screenMinutes: 95,
        unlockCount: 19,
        apps: [{ pkg: 'com.tencent.mm', name: '微信', minutes: 60 }]
      }
    }
  })))

  assert.ok(r.ok)
  assert.ok(r.alerts.some(a => a.ruleId === 'battery_low'), '低电量应成功落库并告警')
  assert.ok(r.alerts.some(a => a.ruleId === 'storage_low'), '存储占用>=90%应触发storage_low提醒')

  const q = parse(await api.main(ev('/query', undefined, 'GET', { subjectId: 'grandma' })))
  assert.strictEqual(q.device.appUsage.apps[0].name, '微信')
  assert.strictEqual(q.device.memory.storageTotalGb, 128)
})

test('样本幂等：同一条上报两次只存一次（SDK返回DOCUMENT_ALREADY_EXIST不抛错）', async () => {
  const s = sample('spo2', 96, 5 * 60 * 1000, NOW)
  const r1 = await dbx.saveSamples('grandma', [s])
  const r2 = await dbx.saveSamples('grandma', [s])
  assert.strictEqual(r1.saved, 1)
  assert.strictEqual(r2.saved, 0)
  assert.strictEqual(r2.skipped, 1)
})

test('/ingest 血氧24h内3次90–94 → L2；立即重报被冷却挡住；ack后12h内不重复刷屏', async (t) => {
  let now = NOW
  t.mock.method(Date, 'now', () => now)
  await api.main(ev('/setup', { subjectId: 'grandma', name: '奶奶', conditions: [] }))
  await dbx.saveSamples('grandma', [sample('steps', 5000, 20 * DAY, now)])
  const body = {
    subjectId: 'grandma',
    samples: [sample('spo2', 92, 8 * HOUR, now), sample('spo2', 93, 5 * HOUR, now), sample('spo2', 91, 2 * HOUR, now)]
  }
  const r1 = parse(await api.main(ev('/ingest', body)))
  assert.ok(r1.ok)
  assert.ok(r1.alerts.some((a) => a.ruleId === 'spo2_warn_low' && a.severity === 'L2'))
  const r2 = parse(await api.main(ev('/ingest', body)))
  assert.strictEqual(r2.alerts.filter((a) => a.ruleId === 'spo2_warn_low').length, 0, '4h冷却应挡住重复告警')

  // 家属确认告警后，5 小时后再次上报仍处于 12h 已确认抑制期内，不重复打扰
  const stored = await dbx.queryAlerts('grandma', 5)
  await api.main(ev('/alert/ack', { alertId: stored[0]._id, state: 'acked' }))
  now = NOW + 5 * HOUR
  const r3 = parse(await api.main(ev('/ingest', {
    subjectId: 'grandma',
    samples: [sample('spo2', 92, HOUR, now)]
  })))
  assert.strictEqual(r3.alerts.filter((a) => a.ruleId === 'spo2_warn_low').length, 0, '已确认的L2告警12h内不应重复刷屏')
})

test('样本为空但设备曾上报 → 数据中断告警', async (t) => {
  t.mock.method(Date, 'now', () => NOW)
  await dbx.saveDeviceStatus('grandma', { lastReportAt: iso(NOW - 8 * HOUR) })
  const r = parse(await api.main(ev('/ingest', { subjectId: 'grandma', samples: [] })))
  assert.ok(r.alerts.some((a) => a.ruleId === 'data_stale_warn'))
})

test('从未上报过的新用户 → 完全静默（不误报）', async (t) => {
  t.mock.method(Date, 'now', () => NOW)
  const r = parse(await api.main(ev('/ingest', { subjectId: 'newbie', samples: [] })))
  assert.deepStrictEqual(r.alerts, [])
})

test('夜间L2落库为deferred，早8点定时触发遍历全部档案释放为open', async (t) => {
  let current = NIGHT
  t.mock.method(Date, 'now', () => current)
  await dbx.upsertSubject('grandpa', { name: '爷爷' })
  await dbx.saveSamples('grandpa', [sample('steps', 5000, 20 * DAY, NIGHT)])
  const body = {
    subjectId: 'grandpa',
    samples: [sample('spo2', 92, 8 * HOUR, NIGHT), sample('spo2', 93, 5 * HOUR, NIGHT), sample('spo2', 91, 2 * HOUR, NIGHT)]
  }
  const r = parse(await api.main(ev('/ingest', body)))
  const a = r.alerts.find((x) => x.ruleId === 'spo2_warn_low')
  assert.ok(a && a.deferred === true)

  current = MORNING
  const timer = await api.main({ Type: 'Timer', triggerName: 'daily' })
  assert.ok(timer.ok)
  assert.ok(timer.subjects.includes('grandpa'), '定时器应覆盖非默认subjectId档案')
  const after = await dbx.queryAlerts('grandpa', 10)
  const released = after.find((x) => x.state === 'open' && x.ruleId === 'spo2_warn_low' && x.releasedAt)
  assert.ok(released, '早8点应释放 deferred 告警')
})

test('/alert/ack 更新状态；非法state回退为acked', async () => {
  await dbx.saveAlerts('grandma', [{ ruleId: 'x', severity: 'L2', metric: 'spo2', value: 92, unit: '%', label: '血氧', reason: 't', firedAt: iso(NOW) }])
  const alerts = await dbx.queryAlerts('grandma', 1)
  const id = alerts[0]._id
  const r = parse(await api.main(ev('/alert/ack', { alertId: id, state: 'ignored' })))
  assert.ok(r.ok)
  const after = await dbx.queryAlerts('grandma', 1)
  assert.strictEqual(after[0].state, 'ignored')
  await api.main(ev('/alert/ack', { alertId: id, state: 'hacked' }))
  const after2 = await dbx.queryAlerts('grandma', 1)
  assert.strictEqual(after2[0].state, 'acked')
})

test('/query 返回 subject+samples+alerts+device', async () => {
  await dbx.upsertSubject('grandma', { name: '奶奶' })
  await dbx.saveSamples('grandma', [sample('heart_rate', 72, 60 * 1000, NOW)])
  const r = parse(await api.main(ev('/query', undefined, 'GET', { subjectId: 'grandma' })))
  assert.ok(r.ok)
  assert.strictEqual(r.subject.name, '奶奶')
  assert.strictEqual(r.samples.length, 1)
  assert.ok(Array.isArray(r.alerts))
})

test('无token/错token → 401', async () => {
  const bad = { httpMethod: 'POST', path: '/api/ingest', headers: { 'x-token': 'wrong' }, body: '{}' }
  const res = await api.main(bad)
  assert.strictEqual(res.statusCode, 401)
  const noTok = { httpMethod: 'POST', path: '/api/ingest', headers: {}, body: '{}' }
  assert.strictEqual((await api.main(noTok)).statusCode, 401)
})

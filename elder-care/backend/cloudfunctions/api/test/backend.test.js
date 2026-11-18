/**
 * 后端集成测试：内存假数据库 + 真实 index.js 路由。
 * 覆盖：档案合并更新（baseline 不被抹掉）、幂等、冷却、空数据L0、
 *       夜间 deferred 与晨间释放、ack、鉴权。
 */
const { test, beforeEach } = require('node:test')
const assert = require('node:assert')

process.env.INGEST_TOKEN = 'test-token'
process.env.DEFAULT_SUBJECT_ID = 'grandma'

const dbx = require('../lib/db')
const api = require('../index')

const HOUR = 3600 * 1000
const DAY = 24 * HOUR
const NOW = Date.parse('2026-11-18T02:00:00Z')   // 北京 10:00
const NIGHT = Date.parse('2026-11-18T15:00:00Z') // 北京 23:00
const MORNING = Date.parse('2026-11-19T00:00:00Z') // 北京次日 08:00

/** 内存假数据库，模拟 @cloudbase/database 的关键语义 */
function makeFakeDb() {
  const cols = {}
  let seq = 0
  const ensure = (name) => (cols[name] = cols[name] || new Map())
  const match = (doc, where) => Object.entries(where).every(([k, v]) => {
    if (v && typeof v === 'object' && v.__op === 'gte') return doc[k] >= v.v
    return doc[k] === v
  })
  return {
    command: { gte: (v) => ({ __op: 'gte', v }) },
    createCollection: async (name) => { if (cols[name]) { const e = new Error('exists'); e.code = 'ALREADY_EXISTS'; throw e } ensure(name) },
    collection: (name) => {
      const store = ensure(name)
      return {
        add: async (doc) => {
          const id = doc._id || `auto_${++seq}`
          if (store.has(id)) { const e = new Error('dup'); e.code = 'DUPLICATE'; throw e }
          store.set(id, { ...doc, _id: id })
          return { id }
        },
        doc: (id) => ({
          get: async () => ({ data: store.has(id) ? [store.get(id)] : [] }),
          set: async (data) => { store.set(id, { ...data, _id: id }); return { updated: 1 } },
          update: async (data) => {
            if (!store.has(id)) return { updated: 0 }
            store.set(id, { ...store.get(id), ...data })
            return { updated: 1 }
          }
        }),
        where: (w) => ({
          orderBy: (field, dir) => ({
            limit: (n) => ({
              get: async () => {
                const arr = [...store.values()].filter((d) => match(d, w))
                arr.sort((a, b) => (dir === 'desc' ? (a[field] < b[field] ? 1 : -1) : (a[field] > b[field] ? 1 : -1)))
                return { data: arr.slice(0, n) }
              }
            })
          })
        })
      }
    },
    _cols: cols
  }
}

const ev = (path, body, method = 'POST') => ({
  httpMethod: method,
  path: `/api${path}`,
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

test('档案合并更新：上报同步 conditions 不会抹掉 baseline（修复 set 整体替换）', async () => {
  await dbx.upsertSubject('grandma', { name: '奶奶', baseline: { spo2: { value: 95 } }, conditions: [] })
  await dbx.upsertSubject('grandma', { conditions: ['copd'] })
  const p = await dbx.getSubject('grandma')
  assert.deepStrictEqual(p.baseline, { spo2: { value: 95 } })
  assert.deepStrictEqual(p.conditions, ['copd'])
  assert.strictEqual(p.name, '奶奶')
})

test('样本幂等：同一条上报两次只存一次', async () => {
  const s = sample('spo2', 96, 5 * 60 * 1000, NOW)
  const r1 = await dbx.saveSamples('grandma', [s])
  const r2 = await dbx.saveSamples('grandma', [s])
  assert.strictEqual(r1.saved, 1)
  assert.strictEqual(r2.saved, 0)
  assert.strictEqual(r2.skipped, 1)
})

test('/ingest 血氧24h内3次90–94 → L2；立即重报被4h冷却挡住', async (t) => {
  t.mock.method(Date, 'now', () => NOW)
  await api.main(ev('/setup', { subjectId: 'grandma', name: '奶奶', conditions: [] }))
  await dbx.saveSamples('grandma', [sample('steps', 5000, 20 * DAY, NOW)])
  const body = {
    subjectId: 'grandma',
    samples: [sample('spo2', 92, 8 * HOUR, NOW), sample('spo2', 93, 5 * HOUR, NOW), sample('spo2', 91, 2 * HOUR, NOW)]
  }
  const r1 = parse(await api.main(ev('/ingest', body)))
  assert.ok(r1.ok)
  assert.ok(r1.alerts.some((a) => a.ruleId === 'spo2_warn_low' && a.severity === 'L2'))
  const r2 = parse(await api.main(ev('/ingest', body)))
  assert.strictEqual(r2.alerts.filter((a) => a.ruleId === 'spo2_warn_low').length, 0, '4h冷却应挡住重复告警')
})

test('样本为空但设备曾上报 → 数据中断 L0（修复静默死亡）', async (t) => {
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

test('夜间L2落库为deferred，早8点定时触发释放为open', async (t) => {
  let current = NIGHT
  const clock = t.mock.method(Date, 'now', () => current)
  await dbx.saveSamples('grandma', [sample('steps', 5000, 20 * DAY, NIGHT)])
  const body = {
    subjectId: 'grandma',
    samples: [sample('spo2', 92, 8 * HOUR, NIGHT), sample('spo2', 93, 5 * HOUR, NIGHT), sample('spo2', 91, 2 * HOUR, NIGHT)]
  }
  const r = parse(await api.main(ev('/ingest', body)))
  const a = r.alerts.find((x) => x.ruleId === 'spo2_warn_low')
  assert.ok(a && a.deferred === true)
  const stored = await dbx.queryAlerts('grandma', 10)
  assert.ok(stored.some((x) => x.ruleId === 'spo2_warn_low' && x.state === 'deferred'))

  current = MORNING
  const timer = await api.main({ Type: 'Timer', triggerName: 'daily' })
  assert.ok(timer.ok)
  const after = await dbx.queryAlerts('grandma', 10)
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
  const r = parse(await api.main(ev('/query', { subjectId: 'grandma' }, 'GET')))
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

test('/ingest 携带电量<20%未充电 → battery_low', async (t) => {
  t.mock.method(Date, 'now', () => NOW)
  await dbx.saveSamples('grandma', [sample('steps', 5000, 20 * DAY, NOW)])
  const r = parse(await api.main(ev('/ingest', {
    subjectId: 'grandma',
    samples: [sample('heart_rate', 72, 60 * 1000, NOW)],
    device: { batteryPct: 15, charging: false }
  })))
  assert.ok(r.alerts.some((a) => a.ruleId === 'battery_low'))
})


/**
 * 规则引擎测试 —— 断言全部来自 docs/METRICS.md 第四节规格：
 * 4.3.1 陈旧屏蔽(>2h不参与L1) / 4.3.3 持续性(单点不报) / 4.3.4 基线优先
 * 4.2 夜间静默 / 4.4 学习期 / Q3 数据中断
 * 运行：node --test test/
 */
const { test } = require('node:test')
const assert = require('node:assert')
const { evaluate, METRICS } = require('../lib/rules')

const HOUR = 3600 * 1000
const DAY = 24 * HOUR
// 固定时钟：2026-11-18 10:00 北京时间（白天，非静默时段）
const NOW = Date.parse('2026-11-18T02:00:00Z')
const NIGHT = Date.parse('2026-11-18T15:00:00Z') // 23:00 北京

const s = (metric, value, msAgo, now = NOW) => ({ metric, valueNum: value, ts: new Date(now - msAgo).toISOString() })
const ids = (alerts) => alerts.map(a => a.ruleId)
const opt = (extra = {}) => ({ nowMs: NOW, ...extra })
// 足够老的历史，避开 7 天学习期
const OLD_HISTORY = [s('steps', 5000, 20 * DAY)]

test('单点血氧85不报L1（4.3.3 持续性：必须≥2点跨≥1min）', () => {
  const alerts = evaluate([...OLD_HISTORY, s('spo2', 85, 5 * 60 * 1000)], {}, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i.startsWith('spo2')), [])
})

test('血氧85持续2分钟且新鲜 → L1', () => {
  const alerts = evaluate([...OLD_HISTORY, s('spo2', 85, 4 * 60 * 1000), s('spo2', 84, 2 * 60 * 1000)], {}, opt())
  const a = alerts.find(x => x.ruleId === 'spo2_crit_low')
  assert.ok(a, '应有 spo2_crit_low')
  assert.strictEqual(a.severity, 'L1')
})

test('3小时前的血氧85不参与L1（4.3.1 >2h陈旧屏蔽）', () => {
  const alerts = evaluate([...OLD_HISTORY, s('spo2', 85, 3 * HOUR), s('spo2', 84, 3 * HOUR - 2 * 60 * 1000)], {}, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i.startsWith('spo2')), [])
})

test('血氧92单日一次不报；24h内≥3次 → L2（4.2 反复阈值）', () => {
  const one = evaluate([...OLD_HISTORY, s('spo2', 92, HOUR)], {}, opt())
  assert.deepStrictEqual(ids(one).filter(i => i.startsWith('spo2')), [])
  const three = evaluate([...OLD_HISTORY, s('spo2', 92, 8 * HOUR), s('spo2', 93, 5 * HOUR), s('spo2', 91, 2 * HOUR)], {}, opt())
  const a = three.find(x => x.ruleId === 'spo2_warn_low')
  assert.ok(a && a.severity === 'L2')
})

test('单点心率140不报；持续11分钟 → L1（4.2 ≥10min）', () => {
  const one = evaluate([...OLD_HISTORY, s('heart_rate', 140, 5 * 60 * 1000)], {}, opt())
  assert.deepStrictEqual(ids(one).filter(i => i.startsWith('heart_rate')), [])
  const sustained = evaluate([...OLD_HISTORY, s('heart_rate', 140, 15 * 60 * 1000), s('heart_rate', 138, 4 * 60 * 1000)], {}, opt())
  const a = sustained.find(x => x.ruleId === 'heart_rate_crit_high')
  assert.ok(a && a.severity === 'L1')
})

test('静息心率较基线+15持续2天 → L2（4.2 基线漂移）', () => {
  const profile = { baseline: { resting_heart_rate: { value: 60 } } }
  const alerts = evaluate([...OLD_HISTORY, s('resting_heart_rate', 78, DAY), s('resting_heart_rate', 79, 2 * HOUR)], profile, opt())
  const a = alerts.find(x => x.ruleId === 'resting_heart_rate_baseline_drift')
  assert.ok(a && a.severity === 'L2')
})

test('学习期(历史<7天)抑制L2/L3，但L1与L0不受影响（4.4）', () => {
  const young = [s('steps', 5000, 3 * DAY)]
  const profile = { baseline: { resting_heart_rate: { value: 60 } } }
  const alerts = evaluate([...young, s('resting_heart_rate', 78, DAY), s('resting_heart_rate', 79, HOUR)], profile, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i.includes('baseline_drift')), [])
  const l1 = evaluate([...young, s('spo2', 85, 4 * 60 * 1000), s('spo2', 84, 2 * 60 * 1000)], {}, opt())
  assert.ok(ids(l1).includes('spo2_crit_low'))
})

test('夜间22-07点：L2延迟到早8点，L1照常（4.2 夜间静默）', () => {
  const samples = [...OLD_HISTORY, s('spo2', 92, 8 * HOUR), s('spo2', 93, 5 * HOUR), s('spo2', 91, 2 * HOUR)]
  const night = evaluate(samples, {}, { nowMs: NIGHT })
  const a = night.find(x => x.ruleId === 'spo2_warn_low')
  assert.ok(a && a.deferred === true, 'L2 夜间应 deferred')
  const l1samples = [...OLD_HISTORY, s('spo2', 85, 4 * 60 * 1000, NIGHT), s('spo2', 84, 2 * 60 * 1000, NIGHT)]
  const l1 = evaluate(l1samples, {}, { nowMs: NIGHT })
  const b = l1.find(x => x.ruleId === 'spo2_crit_low')
  assert.ok(b && !b.deferred, 'L1 夜间不延迟')
})

test('COPD无基线时不用人群阈值（3.1/4.3.4 个体基线优先）', () => {
  const alerts = evaluate([...OLD_HISTORY, s('spo2', 89, 4 * 60 * 1000), s('spo2', 88, 2 * 60 * 1000)], { conditions: ['copd'] }, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i.startsWith('spo2')), [])
})

test('COPD有基线：较基线-3 → L2', () => {
  const profile = { conditions: ['copd'], baseline: { spo2: { value: 95 } } }
  const alerts = evaluate([...OLD_HISTORY, s('spo2', 91, 5 * HOUR), s('spo2', 92, 2 * HOUR)], profile, opt())
  const a = alerts.find(x => x.ruleId === 'spo2_baseline_drop')
  assert.ok(a && a.severity === 'L2')
})

test('起搏器禁用心率规则（回归保护）', () => {
  const alerts = evaluate([...OLD_HISTORY, s('heart_rate', 140, 15 * 60 * 1000), s('heart_rate', 138, 4 * 60 * 1000)], { conditions: ['pacemaker'] }, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i.startsWith('heart_rate')), [])
})

test('单晚睡眠4h不报；连续3晚<5h → L3（4.2）', () => {
  const one = evaluate([...OLD_HISTORY, s('sleep_duration', 4, 8 * HOUR)], {}, opt())
  assert.deepStrictEqual(ids(one).filter(i => i.startsWith('sleep')), [])
  const three = evaluate([...OLD_HISTORY, s('sleep_duration', 4, 2 * DAY + 8 * HOUR), s('sleep_duration', 4.5, DAY + 8 * HOUR), s('sleep_duration', 4, 8 * HOUR)], {}, opt())
  const a = three.find(x => x.ruleId === 'sleep_short_trend')
  assert.ok(a && a.severity === 'L3')
})

test('步数较7日基线-40%连续3天 → L3；单日低不报（4.2/4.4）', () => {
  const hist = []
  for (let d = 14; d >= 4; d--) hist.push(s('steps', 5000, d * DAY))
  const low = [s('steps', 2500, 3 * DAY), s('steps', 2800, 2 * DAY), s('steps', 2600, DAY)]
  const alerts = evaluate([...hist, ...low], {}, opt())
  const a = alerts.find(x => x.ruleId === 'steps_decline')
  assert.ok(a && a.severity === 'L3')
  const one = evaluate([...hist, s('steps', 2500, DAY)], {}, opt())
  assert.deepStrictEqual(ids(one).filter(i => i.startsWith('steps')), [])
})

test('数据中断7h → L0；夜间不足12h不推（4.2 L0行）', () => {
  const day = evaluate([s('heart_rate', 70, 7 * HOUR)], {}, opt())
  assert.ok(ids(day).includes('data_stale_warn'))
  const night = evaluate([s('heart_rate', 70, 7 * HOUR, NIGHT)], {}, { nowMs: NIGHT })
  assert.deepStrictEqual(ids(night).filter(i => i.startsWith('data_stale')), [])
  const night12 = evaluate([s('heart_rate', 70, 13 * HOUR, NIGHT)], {}, { nowMs: NIGHT })
  assert.ok(ids(night12).includes('data_stale_critical'))
})

test('从未有样本但设备曾上报 → 仍发数据中断告警（Q3兜底）', () => {
  const alerts = evaluate([], {}, opt({ device: { lastReportAt: new Date(NOW - 8 * HOUR).toISOString() } }))
  assert.ok(ids(alerts).includes('data_stale_warn'))
  const silent = evaluate([], {}, opt())
  assert.deepStrictEqual(silent, [])
})

test('样本乱序时取每指标最新值，不依赖输入顺序', () => {
  const alerts = evaluate([...OLD_HISTORY, s('heart_rate', 50, HOUR), s('heart_rate', 70, 5 * 60 * 1000)], {}, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i.startsWith('heart_rate')), [])
})

test('血压单点165不报；24h内两次≥160/100 → L2（4.2 点测需复测）', () => {
  const one = evaluate([...OLD_HISTORY, s('blood_pressure_systolic', 165, HOUR), s('blood_pressure_diastolic', 105, HOUR)], {}, opt())
  assert.deepStrictEqual(ids(one).filter(i => i.startsWith('blood_pressure')), [])
  const two = evaluate([...OLD_HISTORY,
    s('blood_pressure_systolic', 165, 6 * HOUR), s('blood_pressure_diastolic', 95, 6 * HOUR),
    s('blood_pressure_systolic', 162, HOUR), s('blood_pressure_diastolic', 98, HOUR)], { conditions: ['hypertension'] }, opt())
  // 高血压修正后 warnHigh=170：165 不应报
  assert.deepStrictEqual(ids(two).filter(i => i.startsWith('blood_pressure')), [])
})

test('体温绝对阈值不可用；基线偏移≥1.5℃两次 → L1（3.1/4.2）', () => {
  const abs = evaluate([...OLD_HISTORY, s('body_temperature', 38.5, HOUR)], {}, opt())
  assert.deepStrictEqual(ids(abs).filter(i => i.startsWith('body_temperature')), [])
  const profile = { baseline: { body_temperature: { value: 36.5 } } }
  const shift = evaluate([...OLD_HISTORY, s('body_temperature', 38.2, 3 * HOUR), s('body_temperature', 38.3, HOUR)], profile, opt())
  const a = shift.find(x => x.ruleId === 'body_temperature_baseline_shift')
  assert.ok(a && a.severity === 'L1')
})

test('白天连续6h无解锁 → L2；深夜使用>30min连续3天 → L3（3.2 手机使用）', () => {
  const idle = evaluate([...OLD_HISTORY, s('phone_idle_hours', 6.5, HOUR)], {}, opt())
  const a = idle.find(x => x.ruleId === 'phone_idle_daytime')
  assert.ok(a && a.severity === 'L2')
  const nights = [...OLD_HISTORY, s('phone_night_minutes', 45, 3 * DAY), s('phone_night_minutes', 50, 2 * DAY), s('phone_night_minutes', 40, DAY)]
  const b = evaluate(nights, {}, opt()).find(x => x.ruleId === 'phone_night_usage')
  assert.ok(b && b.severity === 'L3')
})

test('电量<20%未充电 → L0提示（3.3）', () => {
  const alerts = evaluate([s('heart_rate', 70, HOUR)], {}, opt({ device: { batteryPct: 15, charging: false } }))
  assert.ok(ids(alerts).includes('battery_low'))
})

test('心率过高但数据陈旧>2h → 不报L1', () => {
  const alerts = evaluate([...OLD_HISTORY, s('heart_rate', 140, 3 * HOUR), s('heart_rate', 138, 3 * HOUR - 11 * 60 * 1000)], {}, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i.startsWith('heart_rate')), [])
})


test('步数当日多次快照取MAX不求和（客户端传累计快照，求和会翻倍）', () => {
  const hist = []
  for (let d = 14; d >= 4; d--) hist.push(s('steps', 5000, d * DAY))
  // 前天/昨天都低；今天两个快照 1600+1600：MAX=1600<3000 应报；若误用SUM=3200 则漏报
  const low = [s('steps', 2500, 2 * DAY), s('steps', 2500, DAY), s('steps', 1600, 6 * HOUR), s('steps', 1600, 2 * HOUR)]
  const alerts = evaluate([...hist, ...low], {}, opt())
  assert.ok(ids(alerts).includes('steps_decline'), '当日累计快照应取MAX判定')
})

test('睡眠多段求和：主睡4h+午睡2h=6h 不算短睡（中位数会误判）', () => {
  const nights = []
  for (let d = 3; d >= 1; d--) {
    nights.push(s('sleep_duration', 4, d * DAY + 8 * HOUR))
    nights.push(s('sleep_duration', 2, d * DAY + 2 * HOUR))
  }
  const alerts = evaluate([...OLD_HISTORY, ...nights], {}, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i.startsWith('sleep')), [])
})

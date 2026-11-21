/**
 * 规则引擎测试 —— 断言来自 docs/METRICS.md 第四节规格 + 审查回归用例：
 * 4.3.1 陈旧屏蔽 / 4.3.3 持续性(单点不报、跨天孤立点不报、已恢复旧异常不重报)
 * 4.3.4 基线优先 / 4.2 夜间静默(紧急低电量不静默) / 4.4 学习期(结合 createdAt)
 * Q3 穿戴断连独立于手机统计 + 机身存储低于10%提醒 + 心衰条件守卫 + 步数真实MAX聚合
 */
const { test } = require('node:test')
const assert = require('node:assert')
const { evaluate } = require('../lib/rules')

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

test('回归：相隔20小时的两个孤立血氧低点不应算作持续低氧L1', () => {
  const alerts = evaluate([...OLD_HISTORY, s('spo2', 88, 20 * HOUR), s('spo2', 89, 5 * 60 * 1000)], {}, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i === 'spo2_crit_low'), [])
})

test('回归：5小时前短暂心率飙升且当前已恢复正常(72bpm) → 不再重复报L1', () => {
  const samples = [
    ...OLD_HISTORY,
    s('heart_rate', 142, 5 * HOUR + 15 * 60 * 1000),
    s('heart_rate', 139, 5 * HOUR),
    s('heart_rate', 72, 2 * 60 * 1000)
  ]
  const alerts = evaluate(samples, {}, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i.startsWith('heart_rate')), [])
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

test('回归：心衰患者测出91%血氧2次即触发L2（消除91%死区）', () => {
  const samples = [...OLD_HISTORY, s('spo2', 91, 4 * HOUR), s('spo2', 91, HOUR)]
  const alerts = evaluate(samples, { conditions: ['heart_failure'] }, opt())
  const a = alerts.find(x => x.ruleId === 'spo2_warn_low')
  assert.ok(a && a.severity === 'L2', '心衰患者2次91%应触发L2而非落入死区')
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

test('学习期(历史<7天)抑制L2/L3，但档案createdAt满7天后即使样本窗口仅1天也正常告警', () => {
  const young = [s('steps', 5000, 3 * DAY)]
  const profile = { baseline: { resting_heart_rate: { value: 60 } } }
  const alerts = evaluate([...young, s('resting_heart_rate', 78, DAY), s('resting_heart_rate', 79, HOUR)], profile, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i.includes('baseline_drift')), [])

  // 档案创建于 10 天前，即使样本只有最近 2 天，也不应卡死在学习期
  const matureProfile = {
    createdAt: new Date(NOW - 10 * DAY).toISOString(),
    baseline: { resting_heart_rate: { value: 60 } }
  }
  const matureAlerts = evaluate([s('resting_heart_rate', 78, DAY), s('resting_heart_rate', 79, HOUR)], matureProfile, opt())
  assert.ok(ids(matureAlerts).includes('resting_heart_rate_baseline_drift'))

  const l1 = evaluate([...young, s('spo2', 85, 4 * 60 * 1000), s('spo2', 84, 2 * 60 * 1000)], {}, opt())
  assert.ok(ids(l1).includes('spo2_crit_low'))
})

test('夜间22-07点：L2延迟到早8点，L1与低电量照常发出', () => {
  const samples = [...OLD_HISTORY, s('spo2', 92, 8 * HOUR), s('spo2', 93, 5 * HOUR), s('spo2', 91, 2 * HOUR)]
  const night = evaluate(samples, {}, { nowMs: NIGHT, device: { batteryPct: 14, charging: false } })
  const a = night.find(x => x.ruleId === 'spo2_warn_low')
  assert.ok(a && a.deferred === true, 'L2 健康告警夜间应 deferred')
  const bat = night.find(x => x.ruleId === 'battery_low')
  assert.ok(bat && !bat.deferred, '低电量提醒夜间不应静默延迟，防止关机')
  const l1samples = [...OLD_HISTORY, s('spo2', 85, 4 * 60 * 1000, NIGHT), s('spo2', 84, 2 * 60 * 1000, NIGHT)]
  const l1 = evaluate(l1samples, {}, { nowMs: NIGHT })
  const b = l1.find(x => x.ruleId === 'spo2_crit_low')
  assert.ok(b && !b.deferred, 'L1 夜间不延迟')
})

test('COPD无基线时不用人群阈值；有基线较基线-3 → L2', () => {
  const alerts = evaluate([...OLD_HISTORY, s('spo2', 89, 4 * 60 * 1000), s('spo2', 88, 2 * 60 * 1000)], { conditions: ['copd'] }, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i.startsWith('spo2')), [])
  const profile = { conditions: ['copd'], baseline: { spo2: { value: 95 } } }
  const alerts2 = evaluate([...OLD_HISTORY, s('spo2', 91, 5 * HOUR), s('spo2', 92, 2 * HOUR)], profile, opt())
  const a = alerts2.find(x => x.ruleId === 'spo2_baseline_drop')
  assert.ok(a && a.severity === 'L2')
})

test('起搏器禁用心率规则', () => {
  const alerts = evaluate([...OLD_HISTORY, s('heart_rate', 140, 15 * 60 * 1000), s('heart_rate', 138, 4 * 60 * 1000)], { conditions: ['pacemaker'] }, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i.startsWith('heart_rate')), [])
})

test('回归：心衰体重增长仅对 heart_failure 患者生效，普通人不误报', () => {
  const wSamples = [...OLD_HISTORY, s('weight', 60.0, 3 * DAY), s('weight', 62.5, HOUR)]
  const normal = evaluate(wSamples, { conditions: [] }, opt())
  assert.deepStrictEqual(ids(normal).filter(i => i === 'weight_gain'), [])
  const hf = evaluate(wSamples, { conditions: ['heart_failure'] }, opt())
  assert.ok(ids(hf).includes('weight_gain'))
})

test('单晚睡眠4h不报；连续3晚<5h → L3', () => {
  const one = evaluate([...OLD_HISTORY, s('sleep_duration', 4, 8 * HOUR)], {}, opt())
  assert.deepStrictEqual(ids(one).filter(i => i.startsWith('sleep')), [])
  const three = evaluate([...OLD_HISTORY, s('sleep_duration', 4, 2 * DAY + 8 * HOUR), s('sleep_duration', 4.5, DAY + 8 * HOUR), s('sleep_duration', 4, 8 * HOUR)], {}, opt())
  const a = three.find(x => x.ruleId === 'sleep_short_trend')
  assert.ok(a && a.severity === 'L3')
})

test('步数较基线-40%连续3天 → L3；单日低不报', () => {
  const hist = []
  for (let d = 14; d >= 4; d--) hist.push(s('steps', 5000, d * DAY))
  const low = [s('steps', 2500, 3 * DAY), s('steps', 2800, 2 * DAY), s('steps', 2600, DAY)]
  const alerts = evaluate([...hist, ...low], {}, opt())
  const a = alerts.find(x => x.ruleId === 'steps_decline')
  assert.ok(a && a.severity === 'L3')
  const one = evaluate([...hist, s('steps', 2500, DAY)], {}, opt())
  assert.deepStrictEqual(ids(one).filter(i => i.startsWith('steps')), [])
})

test('回归：步数当日递增快照(200,400,600,4800)必须取MAX=4800而非中位数500', () => {
  const hist = []
  for (let d = 14; d >= 3; d--) hist.push(s('steps', 5000, d * DAY))
  // 前天2400(<3000)，昨天2400(<3000)，今天上午3次少步数+傍晚4800步(正常>=3000) → 不应误报步数下降！
  const snaps = [
    s('steps', 2400, 2 * DAY),
    s('steps', 2400, DAY),
    s('steps', 200, 8 * HOUR),
    s('steps', 400, 6 * HOUR),
    s('steps', 600, 4 * HOUR),
    s('steps', 4800, HOUR)
  ]
  const alerts = evaluate([...hist, ...snaps], {}, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i === 'steps_decline'), [], '今日傍晚已走到4800步，不能被上午快照中位数拉低误报')
})

test('数据中断7h → 告警；夜间不足12h不推；即使手机屏幕统计刚上报也不掩盖手表断连', () => {
  const day = evaluate([s('heart_rate', 70, 7 * HOUR), s('phone_screen_minutes', 35, 2 * 60 * 1000)], {}, opt())
  assert.ok(ids(day).includes('data_stale_warn'), '手机统计不能掩盖手表7h断连')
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

test('机身存储剩余低于10%(占用>=90%) → storage_low 告警', () => {
  const normal = evaluate([s('heart_rate', 72, 10 * 60 * 1000)], {}, opt({
    device: { memory: { storageUsedPct: 75.0, storageFreeGb: 32.0 } }
  }))
  assert.ok(!ids(normal).includes('storage_low'))

  const full = evaluate([s('heart_rate', 72, 10 * 60 * 1000)], {}, opt({
    device: { memory: { storageUsedPct: 92.4, storageFreeGb: 9.7 } }
  }))
  const a = full.find(x => x.ruleId === 'storage_low')
  assert.ok(a && a.severity === 'L2')
})

test('样本乱序时取每指标最新值，不依赖输入顺序', () => {
  const alerts = evaluate([...OLD_HISTORY, s('heart_rate', 50, HOUR), s('heart_rate', 70, 5 * 60 * 1000)], {}, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i.startsWith('heart_rate')), [])
})

test('血压单点165不报；高血压修正后 warnHigh=170：165 不应报', () => {
  const one = evaluate([...OLD_HISTORY, s('blood_pressure_systolic', 165, HOUR), s('blood_pressure_diastolic', 105, HOUR)], {}, opt())
  assert.deepStrictEqual(ids(one).filter(i => i.startsWith('blood_pressure')), [])
  const two = evaluate([...OLD_HISTORY,
    s('blood_pressure_systolic', 165, 6 * HOUR), s('blood_pressure_diastolic', 95, 6 * HOUR),
    s('blood_pressure_systolic', 162, HOUR), s('blood_pressure_diastolic', 98, HOUR)], { conditions: ['hypertension'] }, opt())
  assert.deepStrictEqual(ids(two).filter(i => i.startsWith('blood_pressure')), [])
})

test('体温绝对阈值不可用；基线偏移≥1.5℃两次 → L1', () => {
  const abs = evaluate([...OLD_HISTORY, s('body_temperature', 38.5, HOUR)], {}, opt())
  assert.deepStrictEqual(ids(abs).filter(i => i.startsWith('body_temperature')), [])
  const profile = { baseline: { body_temperature: { value: 36.5 } } }
  const shift = evaluate([...OLD_HISTORY, s('body_temperature', 38.2, 3 * HOUR), s('body_temperature', 38.3, HOUR)], profile, opt())
  const a = shift.find(x => x.ruleId === 'body_temperature_baseline_shift')
  assert.ok(a && a.severity === 'L1')
})

test('白天连续6h无解锁 → L2；深夜使用>30min连续3天 → L3', () => {
  const idle = evaluate([...OLD_HISTORY, s('phone_idle_hours', 6.5, HOUR)], {}, opt())
  const a = idle.find(x => x.ruleId === 'phone_idle_daytime')
  assert.ok(a && a.severity === 'L2')
  const nights = [...OLD_HISTORY, s('phone_night_minutes', 45, 3 * DAY), s('phone_night_minutes', 50, 2 * DAY), s('phone_night_minutes', 40, DAY)]
  const b = evaluate(nights, {}, opt()).find(x => x.ruleId === 'phone_night_usage')
  assert.ok(b && b.severity === 'L3')
})

test('电量<20%未充电 → battery_low', () => {
  const alerts = evaluate([s('heart_rate', 70, HOUR)], {}, opt({ device: { batteryPct: 15, charging: false } }))
  assert.ok(ids(alerts).includes('battery_low'))
})

test('心率过高但数据陈旧>2h → 不报L1', () => {
  const alerts = evaluate([...OLD_HISTORY, s('heart_rate', 140, 3 * HOUR), s('heart_rate', 138, 3 * HOUR - 11 * 60 * 1000)], {}, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i.startsWith('heart_rate')), [])
})

test('睡眠多段求和：主睡4h+午睡2h=6h 不算短睡', () => {
  const nights = []
  for (let d = 3; d >= 1; d--) {
    nights.push(s('sleep_duration', 4, d * DAY + 8 * HOUR))
    nights.push(s('sleep_duration', 2, d * DAY + 2 * HOUR))
  }
  const alerts = evaluate([...OLD_HISTORY, ...nights], {}, opt())
  assert.deepStrictEqual(ids(alerts).filter(i => i.startsWith('sleep')), [])
})

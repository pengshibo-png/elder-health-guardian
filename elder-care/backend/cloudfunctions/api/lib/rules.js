/**
 * 预警规则引擎 v2.1（纯函数，不碰数据库，方便单测）
 *
 * 设计原则 —— 以 docs/METRICS.md 第四节为唯一规格来源：
 *   4.1 误报成本是平方级惩罚：第一约束是"不许乱报"，不是"不许漏报"。
 *   4.3.1 数据陈旧屏蔽：最新异常段距现在 >2h 不参与 L1（修复历史已恢复异常重复报警）。
 *   4.3.2 冷却：L1 冷却 4h，日级/点测 L2/L3 与已确认告警冷却更长（在 index.js 落库层实现）。
 *   4.3.3 持续性：单点异常不告警。连续指标要求持续时长且相邻点间隔合理；点测指标要求 24h 内复测确认；
 *         日级指标要求连续 N 天。
 *   4.3.4 个体基线优先：L2/L3 相对本人基线；无基线不报（学习期内只记录）。
 *   4.2  夜间 22:00–07:00（北京时间）：L2/L3 标记 deferred，早 8 点汇总；L1 与紧急低电量照常；
 *        数据中断夜间 >12h 才推。
 *   4.4  新用户前 7 天学习期（结合档案 createdAt 与最早样本时间，防止查询窗口截断导致永久卡学习期）：
 *        抑制 L2/L3 健康告警，L1（持续+新鲜）与系统告警不受影响。
 *
 * 与客户端 MetricCatalog.kt 的 id 必须一致（test/contract.test.js 做漂移守卫）。
 */

const HOUR = 3600 * 1000
const DAY = 24 * HOUR
const TZ_OFFSET_H = 8            // 北京时间，无夏令时
const FRESH_L1_H = 2             // 4.3.1
const LEARNING_DAYS = 7          // 4.4
const QUIET_START = 22           // 4.2
const QUIET_END = 7

/** 手机本机与系统派生指标集合 —— 与穿戴设备生理指标分离计算新鲜度，避免手机统计掩盖手表断连 */
const PHONE_METRICS = new Set([
  'phone_screen_minutes',
  'phone_unlock_count',
  'phone_idle_hours',
  'phone_night_minutes',
  'storage_used_pct',
  'storage_free_gb',
  'ram_used_pct',
  'battery_level',
  'data_freshness',
  'wear_status'
])

/**
 * 指标表。id 与 MetricCatalog.kt 一致。
 * l1: { spanMin, points, maxGapMin } 持续性要求；band: L2 参考带；trend: 日级趋势规则
 */
const METRICS = {
  heart_rate:               { label: '心率',           unit: '次/分',  critLow: 45,  critHigh: 130, warnLow: 50,  warnHigh: 110, reliability: 'medium', l1: { spanMin: 10, points: 2, maxGapMin: 60 }, l2: { spanMin: 30, points: 2, maxGapMin: 60 } },
  resting_heart_rate:       { label: '静息心率',       unit: '次/分',  critLow: 45,  critHigh: 120, reliability: 'high',   l1: { spanMin: 10, points: 2, maxGapMin: 180 }, drift: { delta: 15, days: 2 } },
  spo2:                     { label: '血氧',           unit: '%',      critLow: 89,  bandLow: 90, bandHigh: 94, reliability: 'medium', l1: { spanMin: 1, points: 2, maxGapMin: 30 }, recur: { count: 3, windowH: 24 } },
  respiratory_rate:         { label: '呼吸频率',       unit: '次/分',  critLow: 8,   critHigh: 26, warnLow: 10, warnHigh: 22, reliability: 'medium', l1: { spanMin: 10, points: 2, maxGapMin: 120 }, nightly: { nights: 2 } },
  body_temperature:         { label: '体温',           unit: '℃',     reliability: 'low',    baselineShift: { delta: 1.5, points: 2, windowH: 24 } },
  blood_pressure_systolic:  { label: '收缩压',         unit: 'mmHg',   critLow: 80,  critHigh: 180, warnLow: 90, warnHigh: 160, reliability: 'medium', recheck: { count: 2, windowH: 24 } },
  blood_pressure_diastolic: { label: '舒张压',         unit: 'mmHg',   critLow: 50,  critHigh: 110, warnLow: 60, warnHigh: 100, reliability: 'medium', recheck: { count: 2, windowH: 24 } },
  blood_glucose:            { label: '血糖',           unit: 'mmol/L', critLow: 3.0, critHigh: 16.7, warnLow: 3.9, warnHigh: 11.1, reliability: 'high', recheck: { count: 2, windowH: 24 } },
  hrv_rmssd:                { label: '心率变异性',     unit: 'ms',     reliability: 'low',    trend: { ratio: 0.7, days: 5 } },
  skin_temperature:         { label: '皮肤温度',       unit: '℃',     reliability: 'low' },
  steps:                    { label: '步数',           unit: '步',     reliability: 'high',   trend: { ratio: 0.6, days: 3 } },
  sleep_duration:           { label: '睡眠时长',       unit: '小时',   warnLow: 5, reliability: 'medium', trend: { below: 5, days: 3 } },
  weight:                   { label: '体重',           unit: 'kg',     reliability: 'medium' },
  distance:                 { label: '距离',           unit: 'km',     reliability: 'high' },
  phone_screen_minutes:     { label: '手机使用时长',   unit: '分钟',   reliability: 'high' },
  phone_unlock_count:       { label: '解锁次数',       unit: '次',     reliability: 'high' },
  phone_idle_hours:         { label: '白天无解锁时长', unit: '小时',   reliability: 'high',   idle: { hours: 6 } },
  phone_night_minutes:      { label: '深夜手机使用',   unit: '分钟',   reliability: 'high',   trend: { above: 30, days: 3 } },
  storage_used_pct:         { label: '存储空间占用',   unit: '%',      reliability: 'high',   warnHigh: 90 },
  storage_free_gb:          { label: '剩余存储空间',   unit: 'GB',     reliability: 'high' },
  ram_used_pct:             { label: '运行内存占用',   unit: '%',      reliability: 'high' }
}

/** 基础病/用药修正（与 ConditionCatalog.kt 对应） */
const CONDITION_ADJUST = {
  copd:              { spo2: { mode: 'baseline_delta', delta: -3 } },
  heart_failure:     { spo2: { bandLow: 90, bandHigh: 94, recurCount: 2 }, weight: { gainAlert: 2 } },
  beta_blocker:      { resting_heart_rate: { critHigh: 105, critLow: 40 }, heart_rate: { warnHigh: 100, critHigh: 115, warnLow: 45, critLow: 40 } },
  pacemaker:         { heart_rate: { disable: true }, resting_heart_rate: { disable: true }, hrv_rmssd: { disable: true } },
  hypertension:      { blood_pressure_systolic: { warnHigh: 170, critHigh: 190 } },
  antihypertensive:  { blood_pressure_diastolic: { warnLow: 60 }, blood_pressure_systolic: { warnLow: 95 } },
  diabetes:          { blood_glucose: { warnLow: 4.4 } },
  diabetes_t1:       { blood_glucose: { warnLow: 4.4 } },
  insulin:           { blood_glucose: { warnLow: 4.4 } },
  sleep_apnea:       { spo2: { recurCount: 4 } },
  hyperthyroid:      { resting_heart_rate: { critHigh: 125 }, heart_rate: { warnHigh: 115 } },
  anemia:            { resting_heart_rate: { critHigh: 125 }, heart_rate: { warnHigh: 115 } },
  hypothyroid:       { resting_heart_rate: { critLow: 42 }, heart_rate: { warnLow: 46, critLow: 42 } },
  alzheimer:         { phone_idle_hours: { idleHours: 4 } },
  dementia_vascular: { phone_idle_hours: { idleHours: 4 } },
  insomnia:          { sleep_duration: { trendBelow: 4 } }
}

function num(v) { return typeof v === 'number' && isFinite(v) ? v : null }
function localHour(ms) { return new Date(ms + TZ_OFFSET_H * HOUR).getUTCHours() }
function localDay(ms) { return Math.floor((ms + TZ_OFFSET_H * HOUR) / DAY) }
function isQuiet(ms) { const h = localHour(ms); return h >= QUIET_START || h < QUIET_END }
function median(arr) {
  if (!arr.length) return null
  const a = [...arr].sort((x, y) => x - y)
  const m = Math.floor(a.length / 2)
  return a.length % 2 ? a[m] : (a[m - 1] + a[m]) / 2
}
function trimmedMean(arr) {
  if (arr.length < 3) return null
  const a = [...arr].sort((x, y) => x - y)
  const cut = a.length >= 7 ? 2 : 0
  const core = cut ? a.slice(cut, a.length - cut) : a
  return core.reduce((s, v) => s + v, 0) / core.length
}

/** 按本地日聚合：steps 取 MAX（客户端传当日累计快照）；sleep 求和（主睡+午睡）；其余中位数 */
function dailySeries(points, mode) {
  const byDay = new Map()
  for (const p of points) {
    const d = localDay(p.t)
    if (!byDay.has(d)) byDay.set(d, [])
    byDay.get(d).push(p.v)
  }
  const out = []
  for (const [day, vals] of byDay) {
    const value = mode === 'sum'
      ? vals.reduce((s, v) => s + v, 0)
      : mode === 'max'
        ? Math.max(...vals)
        : median(vals)
    out.push({ day, value })
  }
  return out.sort((a, b) => a.day - b.day)
}

/** 4.4 基线：近14天。手动基线(profile.baseline)优先于自动计算。 */
function computeBaselines(byMetric, nowMs, manual = {}) {
  const since = nowMs - 14 * DAY
  const base = {}
  const pick = (metric, fn) => {
    if (manual[metric] && num(manual[metric].value) !== null) {
      base[metric] = { value: manual[metric].value, n: -1, source: 'manual' }
      return
    }
    const pts = (byMetric[metric] || []).filter(p => p.t >= since && p.t <= nowMs)
    const v = fn(pts)
    if (v !== null) base[metric] = { value: v, n: pts.length, source: 'auto' }
  }
  pick('resting_heart_rate', pts => pts.length >= 3 ? median(pts.map(p => p.v)) : null)
  pick('spo2', pts => {
    const day = pts.filter(p => { const h = localHour(p.t); return h >= 7 && h < 22 })
    const use = day.length >= 3 ? day : pts
    return use.length >= 3 ? median(use.map(p => p.v)) : null
  })
  pick('hrv_rmssd', pts => pts.length >= 3 ? median(pts.map(p => p.v)) : null)
  pick('body_temperature', pts => pts.length >= 3 ? median(pts.map(p => p.v)) : null)
  pick('steps', pts => {
    const daily = dailySeries(pts, 'max').filter(d => d.day < localDay(nowMs))
    return daily.length >= 4 ? trimmedMean(daily.map(d => d.value)) : null
  })
  return base
}

/**
 * 在升序点列中找满足谓词的连续段，返回最近一段满足门槛的段（优先最近活跃段，其次最长段）。
 * maxGapMs：相邻异常点的最大允许间隔，防止跨天孤立点被算成"持续 22 小时"。
 */
function sustainedRun(points, pred, worstFn, maxGapMs = Infinity) {
  const runs = []
  let cur = null
  for (const p of points) {
    if (pred(p.v)) {
      if (!cur || (p.t - cur.last) > maxGapMs) {
        if (cur) runs.push(cur)
        cur = { first: p.t, last: p.t, count: 1, worst: p.v }
      } else {
        cur.last = p.t
        cur.count++
        cur.worst = worstFn(cur.worst, p.v)
      }
    } else {
      if (cur) { runs.push(cur); cur = null }
    }
  }
  if (cur) runs.push(cur)
  return runs
}

function evaluate(samples, profile = {}, opt = {}) {
  const nowMs = num(opt.nowMs) !== null ? opt.nowMs : Date.now()
  const device = opt.device || null
  const conditions = Array.isArray(profile && profile.conditions) ? profile.conditions : []
  const alerts = []

  // 分组 + 排序（不依赖输入顺序）
  const byMetric = {}
  for (const s of samples || []) {
    if (!s || !METRICS[s.metric]) continue
    const v = num(s.valueNum)
    const t = Date.parse(s.ts)
    if (v === null || !isFinite(t)) continue
    ;(byMetric[s.metric] = byMetric[s.metric] || []).push({ t, v })
  }
  for (const k of Object.keys(byMetric)) byMetric[k].sort((a, b) => a.t - b.t)

  const allEntries = Object.entries(byMetric)
  const allPoints = allEntries.flatMap(([, pts]) => pts)
  const wearablePoints = allEntries
    .filter(([metric]) => !PHONE_METRICS.has(metric))
    .flatMap(([, pts]) => pts)

  const firstTs = allPoints.length ? Math.min(...allPoints.map(p => p.t)) : null
  const createdMs = profile && profile.createdAt ? Date.parse(profile.createdAt) : NaN
  const anchors = []
  if (firstTs !== null) anchors.push(firstTs)
  if (isFinite(createdMs)) anchors.push(createdMs)
  const anchorTs = anchors.length ? Math.min(...anchors) : null

  const learning = anchorTs !== null && (nowMs - anchorTs) < LEARNING_DAYS * DAY
  const baselines = computeBaselines(byMetric, nowMs, (profile && profile.baseline) || {})
  const quiet = isQuiet(nowMs)

  const eff = (metric) => {
    const def = METRICS[metric]
    const e = {
      ...def,
      trend: def.trend ? { ...def.trend } : undefined,
      idle: def.idle ? { ...def.idle } : undefined,
      disabled: false,
      mode: 'absolute',
      delta: null,
      recurCount: def.recur ? def.recur.count : null
    }
    for (const c of conditions) {
      const adj = CONDITION_ADJUST[c] && CONDITION_ADJUST[c][metric]
      if (!adj) continue
      for (const k of Object.keys(adj)) {
        if (k === 'disable') e.disabled = true
        else if (k === 'mode') e.mode = adj.mode
        else if (k === 'delta') e.delta = adj.delta
        else if (k === 'recurCount') e.recurCount = adj.recurCount
        else if (k === 'idleHours' && e.idle) e.idle.hours = adj.idleHours
        else if (k === 'trendBelow' && e.trend) e.trend.below = adj.trendBelow
        else e[k] = adj[k]
      }
    }
    return e
  }

  const push = (severity, ruleId, metric, value, reason, category, evidence) => {
    // 4.4 学习期：抑制 L2/L3 健康告警（L1 与系统告警除外）
    if (category === 'health' && learning && severity !== 'L1') return
    const def = METRICS[metric] || { label: metric, unit: '' }
    alerts.push({
      ruleId, severity, metric, value,
      unit: def.unit, label: def.label, reason,
      category: category || 'health',
      evidence: evidence || null,
      firedAt: new Date(nowMs).toISOString()
    })
  }

  /* ---------- Q1 急性安全（持续性 + 异常段本身必须新鲜） ---------- */

  const vitalL1 = (metric) => {
    const e = eff(metric)
    if (e.disabled || !e.l1) return
    const pts = (byMetric[metric] || []).filter(p => p.t >= nowMs - (e.lookbackH || 24) * HOUR)
    if (!pts.length) return
    const maxGapMs = (e.l1.maxGapMin || 60) * 60 * 1000
    const spanMs = e.l1.spanMin * 60 * 1000

    const check = (pred, worstFn, ruleId, tpl) => {
      const runs = sustainedRun(pts, pred, worstFn, maxGapMs)
        .filter(r => r.count >= e.l1.points && (r.last - r.first) >= spanMs && (nowMs - r.last) <= FRESH_L1_H * HOUR)
      if (runs.length > 0) {
        const run = runs[runs.length - 1]
        push('L1', ruleId, metric, run.worst, tpl(run.worst), 'health',
          { points: run.count, spanMin: Math.round((run.last - run.first) / 60000) })
      }
    }
    if (num(e.critLow) !== null) check(v => v <= e.critLow, Math.min, `${metric}_crit_low`, v => `${e.label}过低：${v}${e.unit}，持续${e.l1.spanMin}分钟以上`)
    if (num(e.critHigh) !== null) check(v => v >= e.critHigh, Math.max, `${metric}_crit_high`, v => `${e.label}过高：${v}${e.unit}，持续${e.l1.spanMin}分钟以上`)
  }

  // 心率：L1 持续10min；L2 持续30min（运动引起的短暂升高被持续性过滤）
  vitalL1('heart_rate')
  {
    const e = eff('heart_rate')
    if (!e.disabled && e.l2) {
      const pts = (byMetric.heart_rate || []).filter(p => nowMs - p.t <= FRESH_L1_H * HOUR)
      const maxGapMs = (e.l2.maxGapMin || 60) * 60 * 1000
      const spanMs = e.l2.spanMin * 60 * 1000
      const runsHigh = sustainedRun(pts, v => v >= e.warnHigh, Math.max, maxGapMs)
        .filter(r => r.count >= e.l2.points && (r.last - r.first) >= spanMs)
      if (runsHigh.length > 0) {
        const runHigh = runsHigh[runsHigh.length - 1]
        push('L2', 'heart_rate_warn_high', 'heart_rate', runHigh.worst, `心率偏高：${runHigh.worst}次/分，持续半小时以上`, 'health', { points: runHigh.count })
      }
      const runsLow = sustainedRun(pts, v => v <= e.warnLow, Math.min, maxGapMs)
        .filter(r => r.count >= e.l2.points && (r.last - r.first) >= spanMs)
      if (runsLow.length > 0) {
        const runLow = runsLow[runsLow.length - 1]
        push('L2', 'heart_rate_warn_low', 'heart_rate', runLow.worst, `心率偏低：${runLow.worst}次/分，持续半小时以上`, 'health', { points: runLow.count })
      }
    }
  }

  // 静息心率：L1 临界持续；L2 较基线 +15 连续2天
  vitalL1('resting_heart_rate')
  {
    const e = eff('resting_heart_rate')
    const b = baselines.resting_heart_rate
    if (!e.disabled && e.drift && b) {
      const daily = dailySeries(byMetric.resting_heart_rate || [], 'median')
      const last = daily.slice(-e.drift.days)
      if (last.length === e.drift.days &&
          last.every((d, i) => i === 0 || d.day === last[i - 1].day + 1) &&
          last.every(d => d.value >= b.value + e.drift.delta)) {
        push('L2', 'resting_heart_rate_baseline_drift', 'resting_heart_rate', last[last.length - 1].value,
          `静息心率较个人基线(${b.value.toFixed(0)})升高≥${e.drift.delta}，已持续${e.drift.days}天`, 'health', { baseline: b.value, days: e.drift.days })
      }
    }
  }

  // 血氧：L1 <90 持续≥1min；L2 90–94 当日反复≥3次（心衰≥2次）；COPD 用个人基线
  {
    const e = eff('spo2')
    if (!e.disabled) {
      if (e.mode === 'baseline_delta') {
        const b = baselines.spo2
        if (b) {
          const hits = (byMetric.spo2 || []).filter(p => nowMs - p.t <= 24 * HOUR && p.v <= b.value + e.delta)
          if (hits.length >= 2 && nowMs - hits[hits.length - 1].t <= FRESH_L1_H * HOUR) {
            push('L2', 'spo2_baseline_drop', 'spo2', Math.min(...hits.map(p => p.v)),
              `血氧较个人基线(${b.value.toFixed(0)}%)下降≥${Math.abs(e.delta)}%`, 'health', { baseline: b.value, points: hits.length })
          }
        }
      } else {
        vitalL1('spo2')
        const band = (byMetric.spo2 || []).filter(p => nowMs - p.t <= (e.recur ? e.recur.windowH : 24) * HOUR && p.v >= e.bandLow && p.v <= e.bandHigh)
        const need = e.recurCount || 3
        if (band.length >= need) {
          push('L2', 'spo2_warn_low', 'spo2', Math.min(...band.map(p => p.v)),
            `血氧${e.bandLow}–${e.bandHigh}%区间，24小时内已出现${band.length}次`, 'health', { count: band.length })
        }
      }
    }
  }

  // 呼吸频率：L1 临界持续；L2 >22 连续2晚（夜间估算指标，按日判定）
  vitalL1('respiratory_rate')
  {
    const e = eff('respiratory_rate')
    if (!e.disabled && e.nightly) {
      const daily = dailySeries(byMetric.respiratory_rate || [], 'median')
      const last = daily.slice(-e.nightly.nights)
      const consec = last.length === e.nightly.nights && last.every((d, i) => i === 0 || d.day === last[i - 1].day + 1)
      if (consec && last.every(d => d.value >= e.warnHigh)) {
        push('L2', 'respiratory_rate_high_trend', 'respiratory_rate', last[last.length - 1].value,
          `呼吸频率>${e.warnHigh}次/分，已连续${e.nightly.nights}晚`, 'health', { nights: e.nightly.nights })
      }
      if (consec && last.every(d => d.value <= e.warnLow)) {
        push('L2', 'respiratory_rate_low_trend', 'respiratory_rate', last[last.length - 1].value,
          `呼吸频率<${e.warnLow}次/分，已连续${e.nightly.nights}晚`, 'health', { nights: e.nightly.nights })
      }
    }
  }

  // 体温：绝对阈值不可用，只做基线偏移 ≥+1.5℃（最新点新鲜 + 24h内复测确认）
  {
    const e = eff('body_temperature')
    const b = baselines.body_temperature
    if (!e.disabled && e.baselineShift && b) {
      const hits = (byMetric.body_temperature || []).filter(p => nowMs - p.t <= e.baselineShift.windowH * HOUR && p.v >= b.value + e.baselineShift.delta)
      if (hits.length >= e.baselineShift.points && nowMs - hits[hits.length - 1].t <= FRESH_L1_H * HOUR) {
        push('L1', 'body_temperature_baseline_shift', 'body_temperature', Math.max(...hits.map(p => p.v)),
          `体温较个人基线(${b.value.toFixed(1)}℃)升高≥${e.baselineShift.delta}℃，复测确认`, 'health', { baseline: b.value, points: hits.length })
      }
    }
  }

  // 血压/血糖：点测指标，24h内复测确认才报（单点不报）
  const recheck = (metric) => {
    const e = eff(metric)
    if (e.disabled || !e.recheck) return
    const pts = (byMetric[metric] || []).filter(p => nowMs - p.t <= e.recheck.windowH * HOUR)
    const sides = [
      { pred: v => num(e.critHigh) !== null && v >= e.critHigh, rule: `${metric}_crit_high`, sev: 'L1', tpl: v => `${e.label}过高：${v}${e.unit}，复测确认` },
      { pred: v => num(e.critLow) !== null && v <= e.critLow, rule: `${metric}_crit_low`, sev: 'L1', tpl: v => `${e.label}过低：${v}${e.unit}，复测确认` },
      { pred: v => num(e.warnHigh) !== null && v >= e.warnHigh, rule: `${metric}_warn_high`, sev: 'L2', tpl: v => `${e.label}偏高：${v}${e.unit}，24小时内复测仍偏高` },
      { pred: v => num(e.warnLow) !== null && v <= e.warnLow, rule: `${metric}_warn_low`, sev: 'L2', tpl: v => `${e.label}偏低：${v}${e.unit}，24小时内复测仍偏低` }
    ]
    for (const side of sides) {
      const hits = pts.filter(p => side.pred(p.v))
      if (hits.length < e.recheck.count) continue
      if (side.sev === 'L1' && nowMs - hits[hits.length - 1].t > FRESH_L1_H * HOUR) continue
      push(side.sev, side.rule, metric, hits[hits.length - 1].v, side.tpl(hits[hits.length - 1].v), 'health', { count: hits.length })
      break // 同一指标只报最严重的一侧
    }
  }
  recheck('blood_pressure_systolic')
  recheck('blood_pressure_diastolic')
  recheck('blood_glucose')

  /* ---------- Q2 趋势恶化（日级，基线优先） ---------- */

  const trendBelow = (metric, ruleId, tpl) => {
    const e = eff(metric)
    if (e.disabled || !e.trend) return
    const daily = dailySeries(byMetric[metric] || [], metric === 'steps' ? 'max' : (metric === 'sleep_duration' ? 'sum' : 'median'))
    const last = daily.slice(-e.trend.days)
    if (last.length < e.trend.days) return
    if (!last.every((d, i) => i === 0 || d.day === last[i - 1].day + 1)) return
    const threshold = num(e.trend.below) !== null ? e.trend.below
      : (baselines[metric] ? baselines[metric].value * e.trend.ratio : null)
    if (threshold === null) return
    if (last.every(d => d.value < threshold)) {
      push('L3', ruleId, metric, last[last.length - 1].value, tpl(threshold, last.length), 'health', { days: last.length, threshold })
    }
  }
  trendBelow('steps', 'steps_decline', (th, n) => `日步数连续${n}天低于基线的60%（约${Math.round(th)}步）`)
  trendBelow('sleep_duration', 'sleep_short_trend', (th, n) => `睡眠时长连续${n}晚不足${th}小时`)
  trendBelow('hrv_rmssd', 'hrv_decline', (th, n) => `心率变异性连续${n}天低于个人基线的70%`)

  // 深夜手机使用 >30min 连续3天（按日取最大值，防止单日重复上报累加）
  {
    const e = eff('phone_night_minutes')
    if (e.trend) {
      const daily = dailySeries(byMetric.phone_night_minutes || [], 'max')
      const last = daily.slice(-e.trend.days)
      if (last.length === e.trend.days &&
          last.every((d, i) => i === 0 || d.day === last[i - 1].day + 1) &&
          last.every(d => d.value > e.trend.above)) {
        push('L3', 'phone_night_usage', 'phone_night_minutes', last[last.length - 1].value,
          `深夜0–5点使用手机超过${e.trend.above}分钟，已连续${e.trend.days}天`, 'health', { days: last.length })
      }
    }
  }

  // 白天连续无解锁（默认6h，认知障碍放宽为4h；只在白天时段判定）
  {
    const e = eff('phone_idle_hours')
    const pts = byMetric.phone_idle_hours || []
    const h = localHour(nowMs)
    if (e.idle && pts.length && h >= QUIET_END && h < QUIET_START) {
      const latest = pts[pts.length - 1]
      if (latest.v >= e.idle.hours && nowMs - latest.t <= 3 * HOUR) {
        push('L2', 'phone_idle_daytime', 'phone_idle_hours', latest.v,
          `白天已连续${latest.v.toFixed(1)}小时没有解锁手机`, 'health', { hours: latest.v })
      }
    }
  }

  // 心衰体重快速增长：仅当勾选了 heart_failure 时生效（修复无条件对所有人触发的 Bug）
  if (conditions.includes('heart_failure')) {
    const adj = CONDITION_ADJUST.heart_failure && CONDITION_ADJUST.heart_failure.weight
    const gain = adj && adj.gainAlert
    const pts = (byMetric.weight || []).filter(p => nowMs - p.t <= 7 * DAY)
    if (gain && pts.length >= 2) {
      const latest = pts[pts.length - 1]
      const min = Math.min(...pts.slice(0, -1).map(p => p.v))
      if (latest.v - min >= gain) {
        push('L2', 'weight_gain', 'weight', latest.v, `体重7天内增加≥${gain}kg（${min.toFixed(1)}→${latest.v.toFixed(1)}）`, 'health', { gain: +(latest.v - min).toFixed(1) })
      }
    }
  }

  /* ---------- Q3 系统可靠性（穿戴断连独立于手机统计 + 低电量 + 存储空间预警） ---------- */

  {
    let wearableNewest = wearablePoints.length ? Math.max(...wearablePoints.map(p => p.t)) : 0
    if (device && device.hcLatestTs) {
      const hcTs = Date.parse(device.hcLatestTs)
      if (isFinite(hcTs) && hcTs > wearableNewest) wearableNewest = hcTs
    }

    let anyNewest = allPoints.length ? Math.max(...allPoints.map(p => p.t)) : 0
    if (!anyNewest && device && device.lastReportAt) {
      const t = Date.parse(device.lastReportAt)
      if (isFinite(t)) anyNewest = t
    }

    // 若曾经接入过穿戴设备数据，则单独监控穿戴设备是否断采（不被手机屏幕统计掩盖）
    const targetNewest = wearableNewest > 0 ? wearableNewest : anyNewest
    const sourceLabel = wearableNewest > 0 ? '手环/手表数据' : '任何数据'
    if (targetNewest > 0) {
      const gapH = (nowMs - targetNewest) / HOUR
      if (gapH >= 12) {
        push('L1', 'data_stale_critical', 'data_freshness', +gapH.toFixed(1),
          `已${gapH.toFixed(1)}小时没有收到${sourceLabel}（未佩戴/没电/断连）`, 'system', { gapH: +gapH.toFixed(1) })
      } else if (gapH >= 6 && !quiet) {
        push('L2', 'data_stale_warn', 'data_freshness', +gapH.toFixed(1),
          `已${gapH.toFixed(1)}小时没有收到${sourceLabel}`, 'system', { gapH: +gapH.toFixed(1) })
      }
    }

    if (device && num(device.batteryPct) !== null && device.batteryPct < 20 && !device.charging) {
      push('L2', 'battery_low', 'battery_level', device.batteryPct,
        `采集手机电量${device.batteryPct}%，未在充电，请提醒充电`, 'system', {})
    }

    // 机身存储空间剩余不足 10%（即使用率 >= 90%）提醒家属帮老人清理
    const mem = device && device.memory ? device.memory : null
    const storagePts = byMetric.storage_used_pct || []
    const latestStorageSample = storagePts.length ? storagePts[storagePts.length - 1] : null
    const usedPct = mem && num(mem.storageUsedPct) !== null
      ? mem.storageUsedPct
      : (latestStorageSample && (nowMs - latestStorageSample.t <= 24 * HOUR) ? latestStorageSample.v : null)
    const freeGb = mem && num(mem.storageFreeGb) !== null ? mem.storageFreeGb : null

    if (usedPct !== null && usedPct >= 90) {
      const freeNote = freeGb !== null ? `，仅剩${freeGb.toFixed(1)}GB` : ''
      push('L2', 'storage_low', 'storage_used_pct', +usedPct.toFixed(1),
        `老人手机存储空间已占用${usedPct.toFixed(0)}%（剩余不足10%${freeNote}），建议帮老人清理缓存`,
        'system', { usedPct: +usedPct.toFixed(1), freeGb })
    }
  }

  // 4.2 夜间静默：L2/L3 延迟到早8点汇总；L1 与紧急低电量(battery_low)照常发出，防止手机夜间关机
  for (const a of alerts) {
    if (quiet && (a.severity === 'L2' || a.severity === 'L3') && a.ruleId !== 'battery_low') {
      a.deferred = true
    }
  }
  return alerts
}

module.exports = {
  evaluate,
  METRICS,
  PHONE_METRICS,
  CONDITION_ADJUST,
  computeBaselines,
  dailySeries,
  median,
  trimmedMean
}

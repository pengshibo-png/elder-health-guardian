/**
 * 健康数据解释层（DeepSeek）
 *
 * 关键设计：
 * 1. **API Key 只存在于云函数环境变量**，绝不下发到 App。
 * 2. 喂给模型的不是原始时间序列，而是规则层已算好的结构化摘要——
 *    数字由代码算，模型只负责翻译成人话，避免它编造数值。
 * 3. 硬禁止诊断，输出强制 JSON，便于前端排版。
 */

const ENDPOINT = process.env.DEEPSEEK_ENDPOINT || 'https://api.deepseek.com/chat/completions'
const MODEL = process.env.DEEPSEEK_MODEL || 'deepseek-chat'

const SYSTEM_PROMPT = `你是一名健康数据观察者，不是医生。

硬性规则：
1. 只能基于用户提供的数值做描述，禁止推断未给出的信息。
2. 禁止任何疾病诊断：不得出现"患有/可能是/提示XX病"这类表述。
3. 禁止给出药物剂量、停药、换药建议。
4. 每条结论必须能对应到给定数值；没有数据就明确说"本期没有这项数据"。
5. 语气克制、简短，像一个细心的家属在转述，不煽情、不吓人。
6. 只输出 JSON，不要任何解释文字或 markdown 代码块。

输出 JSON 结构：
{
  "headline": "一句不超过 20 字的总体判断",
  "paragraphs": ["2-4 段客观描述，每段不超过 60 字，必须含具体数值"],
  "concerns": ["需要留意的事，没有就空数组"],
  "suggestions": ["可执行的小建议，最多 3 条，没有就空数组"],
  "seeDoctor": false
}`

/** 把规则层结果整理成模型可读的摘要（这层不花 token，纯代码） */
function buildInput(profile, samples, alerts, period, device = null) {
  const name = (profile && profile.name) || '家人'
  const conditions = [
    ...((profile && profile.conditions) || []),
    ...((profile && profile.customConditions) || []),
    ...((profile && profile.customMeds) || [])
  ].filter(Boolean)

  const lines = []
  lines.push(`被看护者：${name}，${profile && profile.birthYear ? new Date().getFullYear() - profile.birthYear + ' 岁' : '年龄未知'}`)
  lines.push(`已登记的基础病与用药：${conditions.length ? conditions.join('、') : '无'}`)
  lines.push(`统计周期：${period === 'week' ? '最近 7 天' : '最近 24 小时'}`)
  lines.push('')

  // 指标最新值
  lines.push('【指标最新值】')
  const byMetric = {}
  for (const s of samples || []) {
    if (!byMetric[s.metric]) byMetric[s.metric] = s
  }
  const keys = Object.keys(byMetric)
  if (keys.length === 0) {
    lines.push('本期没有任何指标数据。')
  } else {
    for (const k of keys) {
      const s = byMetric[k]
      lines.push(`- ${k}: ${s.valueNum}（${s.ts}）`)
    }
  }
  lines.push('')

  // 手机使用与存储快照（如有）
  if (device && (device.appUsage || device.memory)) {
    lines.push('【手机使用与存储】')
    if (device.appUsage && Array.isArray(device.appUsage.apps) && device.appUsage.apps.length > 0) {
      const topApps = device.appUsage.apps.slice(0, 5).map(a => `${a.name || a.pkg} ${Math.round(a.minutes)}分钟`).join('、')
      lines.push(`- 今日常用软件：${topApps}`)
    }
    if (device.memory && typeof device.memory.storageUsedPct === 'number') {
      lines.push(`- 存储空间已用 ${device.memory.storageUsedPct.toFixed(0)}%（剩余 ${(device.memory.storageFreeGb || 0).toFixed(1)} GB）`)
    }
    lines.push('')
  }

  // 规则层已判定的事件
  lines.push('【规则引擎判定的事件】')
  if (!alerts || alerts.length === 0) {
    lines.push('本期无异常事件。')
  } else {
    for (const a of alerts.slice(0, 20)) {
      lines.push(`- [${a.severity}] ${a.label || a.metric}：${a.value}${a.unit || ''}，${a.reason}（${a.firedAt}）`)
    }
  }

  return { name, text: lines.join('\n') }
}

async function callDeepSeek(summaryText) {
  const key = process.env.DEEPSEEK_API_KEY
  if (!key) throw new Error('DEEPSEEK_API_KEY not configured')

  const resp = await fetch(ENDPOINT, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${key}`
    },
    body: JSON.stringify({
      model: MODEL,
      temperature: 0.3,
      max_tokens: 900,
      messages: [
        { role: 'system', content: SYSTEM_PROMPT },
        { role: 'user', content: summaryText }
      ]
    })
  })

  if (!resp.ok) {
    const t = await resp.text()
    throw new Error(`deepseek ${resp.status}: ${t.slice(0, 200)}`)
  }

  const data = await resp.json()
  const raw = data.choices && data.choices[0] && data.choices[0].message && data.choices[0].message.content
  if (!raw) throw new Error('empty completion')

  // 模型偶尔会包 ```json，剥掉
  const cleaned = raw.trim().replace(/^```(?:json)?/i, '').replace(/```$/, '').trim()
  const parsed = JSON.parse(cleaned)

  return {
    headline: String(parsed.headline || '').slice(0, 40),
    paragraphs: Array.isArray(parsed.paragraphs) ? parsed.paragraphs.slice(0, 4).map(String) : [],
    concerns: Array.isArray(parsed.concerns) ? parsed.concerns.slice(0, 5).map(String) : [],
    suggestions: Array.isArray(parsed.suggestions) ? parsed.suggestions.slice(0, 3).map(String) : [],
    seeDoctor: parsed.seeDoctor === true,
    model: MODEL,
    generatedAt: new Date(Date.now()).toISOString()
  }
}

module.exports = { buildInput, callDeepSeek, MODEL }

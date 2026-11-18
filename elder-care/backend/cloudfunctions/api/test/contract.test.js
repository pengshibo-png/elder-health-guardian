/**
 * 契约漂移守卫：rules.js 的每个指标 id 必须存在于客户端 MetricCatalog.kt。
 * 历史 bug：PLAN 12 项 / catalog 28 项 / rules 13 项 / reader 12 项各说各话。
 * 约定：catalog 是全集（展示用），rules 是子集（有判定规则的），reader 是 HC 可读子集。
 */
const { test } = require('node:test')
const assert = require('node:assert')
const fs = require('node:fs')
const path = require('node:path')
const { METRICS, CONDITION_ADJUST } = require('../lib/rules')

const catalogPath = path.join(__dirname, '..', '..', '..', '..', 'app', 'app', 'src', 'main', 'java', 'com', 'eldercare', 'app', 'catalog', 'MetricCatalog.kt')

test('rules.js 所有指标 id 都在 MetricCatalog.kt 中定义', () => {
  const src = fs.readFileSync(catalogPath, 'utf8')
  const ids = new Set([...src.matchAll(/id\s*=\s*"([a-z_0-9]+)"/g)].map(m => m[1]))
  assert.ok(ids.size >= 20, `catalog 解析异常，只找到 ${ids.size} 个 id`)
  const missing = Object.keys(METRICS).filter(k => !ids.has(k))
  assert.deepStrictEqual(missing, [], `rules 里有 catalog 未定义的指标: ${missing.join(', ')}`)
})

test('CONDITION_ADJUST 引用的指标也都已定义', () => {
  const src = fs.readFileSync(catalogPath, 'utf8')
  const ids = new Set([...src.matchAll(/id\s*=\s*"([a-z_0-9]+)"/g)].map(m => m[1]))
  const referenced = new Set()
  for (const c of Object.values(CONDITION_ADJUST)) for (const k of Object.keys(c)) referenced.add(k)
  const missing = [...referenced].filter(k => !ids.has(k))
  assert.deepStrictEqual(missing, [])
})

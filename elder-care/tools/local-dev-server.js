/**
 * 本地联调服务器：把云函数 index.js 原样跑在本机，配内存数据库。
 * 用途：不等 CloudBase 部署，用真机验证 客户端→规则引擎 全链路。
 * 配合 adb reverse tcp:8787 tcp:8787，手机访问 http://127.0.0.1:8787/api 即达本机。
 * 启动：node tools/local-dev-server.js
 */
process.env.INGEST_TOKEN = process.env.INGEST_TOKEN || 'ec_local_dev_token'
process.env.DEFAULT_SUBJECT_ID = process.env.DEFAULT_SUBJECT_ID || 'grandma'

const http = require('http')
const path = require('path')
const apiDir = path.join(__dirname, '..', 'backend', 'cloudfunctions', 'api')
const dbx = require(path.join(apiDir, 'lib', 'db'))
const api = require(path.join(apiDir, 'index.js'))

// 内存假数据库（与 @cloudbase/database 1.4.3 真实语义严格对齐）
function makeFakeDb() {
  const cols = {}
  let seq = 0
  const ensure = (n) => (cols[n] = cols[n] || new Map())
  const match = (doc, w) => Object.entries(w || {}).every(([k, v]) => {
    if (v && typeof v === 'object' && v.__op === 'gte') return doc[k] >= v.v
    if (v && typeof v === 'object' && v.__op === 'nin') return !v.v.includes(doc[k])
    if (v && typeof v === 'object' && v.__op === 'neq') return doc[k] !== v.v
    return doc[k] === v
  })
  const queryChain = (store, w, orderField, orderDir, lim = 100) => ({
    orderBy: (f, dir) => queryChain(store, w, f, dir, lim),
    limit: (l) => queryChain(store, w, orderField, orderDir, Math.min(l, 1000)),
    get: async () => {
      const arr = [...store.values()].filter((d) => match(d, w))
      if (orderField) {
        arr.sort((a, b) => orderDir === 'desc'
          ? (a[orderField] < b[orderField] ? 1 : -1)
          : (a[orderField] > b[orderField] ? 1 : -1))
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
    createCollection: async (n) => {
      if (cols[n]) return { code: 'DATABASE_COLLECTION_ALREADY_EXIST', message: 'exists' }
      ensure(n)
      return { requestId: 'local' }
    },
    collection: (n) => {
      const store = ensure(n)
      return {
        add: async (d) => {
          const id = d._id || `auto_${++seq}`
          if (store.has(id)) return { code: 'DOCUMENT_ALREADY_EXIST', message: 'dup' }
          store.set(id, { ...d, _id: id })
          return { id }
        },
        doc: (id) => ({
          get: async () => ({ data: store.has(id) ? [store.get(id)] : [] }),
          set: async (d) => {
            if (Object.prototype.hasOwnProperty.call(d, '_id')) {
              return { code: 'INVALID_PARAM', message: '不能更新_id的值' }
            }
            store.set(id, { ...d, _id: id })
            return { updated: 1 }
          },
          update: async (d) => {
            if (Object.prototype.hasOwnProperty.call(d, '_id')) {
              return { code: 'INVALID_PARAM', message: '不能更新_id的值' }
            }
            if (!store.has(id)) return { updated: 0 }
            store.set(id, { ...store.get(id), ...d })
            return { updated: 1 }
          }
        }),
        where: (w) => queryChain(store, w, null, null, 100)
      }
    }
  }
}

dbx.__setDbForTests(makeFakeDb())

const PORT = Number(process.env.PORT || 8787)
http.createServer((req, res) => {
  const chunks = []
  req.on('data', (c) => chunks.push(c))
  req.on('end', async () => {
    const u = new URL(req.url, `http://127.0.0.1:${PORT}`)
    const qs = Object.fromEntries(u.searchParams.entries())
    const out = await api.main({
      httpMethod: req.method,
      path: u.pathname,
      queryStringParameters: qs,
      headers: req.headers,
      body: Buffer.concat(chunks).toString('utf8')
    })
    res.writeHead(out.statusCode || 200, out.headers || { 'Content-Type': 'application/json' })
    res.end(out.body || JSON.stringify(out))
  })
}).listen(PORT, '127.0.0.1', () => {
  console.log(`local elder-care api listening on http://127.0.0.1:${PORT}/api  (token=${process.env.INGEST_TOKEN})`)
})

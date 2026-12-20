export const reports = { production: '生产报工', quality: '质检历史', inventory: '库存流水' }

export function waterfall(receipt) {
  if (!receipt?.timing) return []
  const spans = Object.fromEntries([...receipt.timing.matchAll(/(session|history);dur=([0-9.]+)/g)]
    .map(([, name, ms]) => [name, Number(ms)]))
  const { session, history } = spans
  if (![session, history].every(Number.isFinite)) return []
  const total = Math.max(receipt.ms, session + history, 0.001)
  return [['Redis 会话校验',0,session],['路由与历史查询',session,history],['其余往返耗时',session+history,total-session-history]]
    .map(([name,start,duration]) => ({ name, ms: Math.max(0,duration).toFixed(2), left: 100*start/total, width: 100*Math.max(0,duration)/total }))
}

// Capture the same response that supplied the business data; discard the individual records.
export async function traceHistory(client, kind, signal, primary = false) {
  if (!Object.hasOwn(reports, kind)) throw new Error('未知查询')
  const start = performance.now()
  const path = '/training/history/' + kind
  let receipt
  const data = await client.get(path, {
    silent: true, signal, timeout: 10000, headers: { 'Cache-Control': 'no-cache', ...(primary ? { 'X-MES-Primary': 'true' } : {}) },
    transformResponse: [...client.defaults.transformResponse, (body, headers, http) => {
      receipt = {
        traceId: headers['x-trace-id'], node: headers['x-mes-instance'],
        gateway: /^nginx\b/i.test(headers.server) ? 'Nginx' : null,
        db: headers['x-mes-db-server-id'], http, code: body?.code,
        timing: headers['server-timing'] || ''
      }
      return body
    }]
  })
  if (!Array.isArray(data?.rows) || !['primary', 'replica'].includes(data.route) ||
      !Number.isInteger(data.serverId) || data.serverId <= 0 || receipt?.code !== 200 ||
      (receipt.db && receipt.db !== String(data.serverId))) throw new Error('查询回执不完整')
  return {
    ...receipt, path, kind, count: data.rows.length, db: data.serverId,
    route: data.route === 'primary' ? '主库' : '从库', ms: Math.round(performance.now() - start)
  }
}

export function logFilter(value) {
  const id = value.trim().toLowerCase()
  if (/^[0-9a-f]{32}$/.test(id)) return { traceId: id }
  if (/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(id)) return { eventId: id }
  return null
}

export function matchTrace(trace, rows) {
  if (!trace?.traceId) return null
  return rows.find(row => row.action === 'http' && row.traceId === trace.traceId &&
    row.method === 'GET' && row.path === trace.path && row.node === trace.node &&
    row.http === trace.http && row.code === trace.code && row.dbServerId === trace.db)
}

export function outboxCount(outbox, status) {
  if (!Array.isArray(outbox)) return null
  const item = outbox.find(row => row.status === status)
  return item == null ? 0 : item.records
}

export function hitRate(cache) {
  const { hits, misses } = cache ?? {}
  if (![hits, misses].every(n => Number.isInteger(n) && n >= 0) || !hits && !misses) return '—'
  return (100 * hits / (hits + misses)).toFixed(1) + '%'
}

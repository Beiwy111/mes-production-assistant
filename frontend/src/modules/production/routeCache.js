// Receipts only. The route rows themselves always come from the authenticated API.
export const outcomes = {
  HIT: '命中 Memcached', MISS: '未命中 · MySQL 已回填',
  FALLBACK: '缓存异常 · 回退 MySQL', BYPASS: '直接读取 MySQL', PENDING: 'MySQL · 待提交'
}
function storageKey(user) {
  return 'mes.route-queries.v1.' + user.userId + '.' + user.roleKey
}

export function recentRouteQueries(user) {
  if (user?.userId == null) return []
  try {
    const data = JSON.parse(sessionStorage.getItem(storageKey(user)) || '[]')
    return Array.isArray(data) ? data.filter(r => r && Object.hasOwn(outcomes, r.outcome)).slice(0, 10) : []
  } catch { return [] }
}

export function recordRouteQuery(user, params, receipt) {
  if (user?.userId == null || !receipt) return
  const filter = [['编号',params.code],['名称',params.name],['产品',params.material]]
    .filter(([,value]) => value).map(([label,value]) => label + ' ' + value).join(' · ') || '全部路线'
  const { outcome, node, count, keyId, durationMs, at } = receipt
  const row = { filter, outcome, node, count, keyId, durationMs, at }
  try {
    sessionStorage.setItem(storageKey(user), JSON.stringify([row, ...recentRouteQueries(user)].slice(0, 10)))
  } catch { /* Storage restrictions must not block the business query. */ }
}

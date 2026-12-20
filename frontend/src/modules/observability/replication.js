const reports = [
  ['production', '生产报工', 'work_report'],
  ['quality', '质检历史', 'quality_inspection'],
  ['inventory', '库存流水', 'inventory_transaction']
]

// Match the full token and the source timestamp, even when the view shows a short code.
export function compareDemo({ primary, replica, caughtUp }, probe = '', deleted = false) {
  if (!primary || !replica) return 'unavailable'
  if (!Number.isInteger(primary.serverId) || !Number.isInteger(replica.serverId) ||
      primary.serverId === replica.serverId || primary.readOnly !== false || replica.readOnly !== true) return 'invalid'
  const key = probe || primary.rows[0]?.probeId
  if (!key) return 'empty'
  const original = primary.rows.find(r => r.probeId === key)
  const copy = replica.rows.find(r => r.probeId === key)
  if (deleted && probe) {
    if (original) return 'different'
    return !copy && caughtUp === true ? 'matched' : 'pending'
  }
  if (!original) return 'missing'
  if (!copy) return 'pending'
  if (original.id !== copy.id) return 'different'
  if (original.writtenAt !== copy.writtenAt || original.quantity !== copy.quantity)
    return caughtUp === false ? 'pending' : 'different'
  return 'matched'
}

export async function sampleRouting(client, signal) {
  const get = (path, config = {}) => client.get(path, { silent: true, signal, ...config })
  // Keep only diagnostic metadata. No business rows or credentials in the view.
  async function read(kind, primary) {
    let node, trace
    const data = await get('/training/history/' + kind, {
      headers: primary ? { 'X-MES-Primary': 'true' } : {},
      transformResponse: [...client.defaults.transformResponse, (body, headers) => {
        node = headers['x-mes-instance']
        trace = headers['x-trace-id']
        return body
      }]
    })
    if (!['primary', 'replica'].includes(data?.route) || !Number.isInteger(data.serverId) ||
        data.serverId <= 0 || !Array.isArray(data.rows)) throw new Error('缺少实际读库信息')
    return { route: data.route, id: data.serverId, count: data.rows.length, node, trace }
  }
  const ops = await get('/training/operations')
  if (!ops?.replica?.enabled) throw new Error('未启用主从数据源')
  const rows = []
  for (const [kind, label, table] of reports) {
    const normal = await read(kind, false)
    const fresh = await read(kind, true)
    rows.push({ kind, label, table, normal, fresh })
  }
  const primary = rows[0].fresh.id
  const consistent = rows.every(({ normal, fresh }) =>
    fresh.route === 'primary' && fresh.id === primary &&
    (normal.route === 'primary' ? normal.id === primary : normal.id !== primary))
  return {
    rows, primary, consistent: consistent && (ops.primaryServerId == null || primary === ops.primaryServerId),
    caughtUp: ops.replica.caughtUpToPrimaryGTID === true,
    state: ops.replica.state,
    time: ops.replica.checkedAt,
    replicas: [...new Set(rows.filter(r => r.normal.route === 'replica').map(r => r.normal.id))]
  }
}

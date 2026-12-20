import { computed, ref, shallowRef } from 'vue'

export const batchSize = 10

const colors = ['#315fe3', '#099584', '#8557c6', '#b66915']
export const nodeColor = index => colors[index % colors.length] || '#bd4a30'
const valid = n => Number.isFinite(n) && n >= 0
const available = row => row.available === 1 || row.available === true

// Node counters are cumulative since startup, independent of this browser's batch.
export function balanceSnapshot(data) {
  const expiry = Math.max(30000, (data.intervalSeconds || 0) * 3500)
  const rows = data.latest.filter(row => typeof row?.node === 'string' && row.node)
  const names = [...new Set(rows.map(row => row.node))].sort()
  const nodes = names.map(name => {
    const row = rows.find(item => item.node === name)
    const fresh = valid(row.at) && valid(data.asOf) && data.asOf - row.at <= expiry
    const ok = available(row) && fresh
    return {
      name, status: !fresh ? '采样过期' : ok ? '正常' : '不可用',
      requests: ok && valid(row.requests) ? row.requests : null,
      errors: ok && valid(row.errors) ? row.errors : null,
      p95: ok && valid(row.p95) ? row.p95 : null
    }
  })
  const points = (Array.isArray(data.points) ? data.points : [])
    .filter(p => p && names.includes(p.node) && valid(p.at))
    .map(p => ({
      name: p.node, at: p.at,
      p95: available(p) && valid(p.p95) ? p.p95 : null,
      heapMiB: available(p) && valid(p.heapMiB) ? p.heapMiB : null
    }))
  const total = nodes.length && nodes.every(n => n.requests !== null)
    ? nodes.reduce((sum, n) => sum + n.requests, 0) : null
  return { nodes, points, total, asOf: data.asOf }
}

// Read the final responder through the normal gateway. Never choose an upstream in the browser.
async function read(client, path, signal, params) {
  let instance, server, traceId
  const data = await client.get(path, {
    signal, params, silent: true, timeout: 6000,
    headers: { 'Cache-Control': 'no-cache' },
    transformResponse: [...client.defaults.transformResponse, (body, headers) => {
      instance = headers['x-mes-instance']
      server = headers.server
      traceId = headers['x-trace-id']
      return body
    }]
  })
  return { data, instance, server, traceId }
}

export function useLoadBalance(client) {
  const loading = ref(false)
  const error = ref('')
  const snapshot = shallowRef(null)
  const gateway = ref('统一入口')
  const records = ref([])
  const running = ref(false)
  const nodes = computed(() => {
    const counts = new Map(snapshot.value?.nodes.map(n => [n.name, 0]))
    let identified = 0
    for (const { node } of records.value) {
      if (!node) continue
      counts.set(node, (counts.get(node) || 0) + 1)
      identified++
    }
    return Array.from(counts, ([name, count]) => ({
      name, count, share: identified ? Math.round(100 * count / identified) : null
    }))
  })

  let controller, timer
  let authorized = false
  function stop() {
    clearTimeout(timer)
    controller?.abort()
    running.value = loading.value = false
  }

  async function loadNodes() {
    if (running.value || loading.value) return
    stop()
    authorized = false
    controller = new AbortController()
    const { signal } = controller
    loading.value = true
    error.value = ''
    try {
      const { data, server } = await read(client, '/training/operations/history', signal, { hours: 1 })
      if (signal.aborted) return
      if (!Array.isArray(data?.latest)) throw new Error()
      snapshot.value = balanceSnapshot(data)
      authorized = true
      gateway.value = /^nginx\b/i.test(server) ? 'Nginx' : '统一入口'
    } catch {
      if (!signal.aborted) error.value = '无法读取节点列表，请检查管理员权限和运行监控服务。'
    } finally {
      if (!signal.aborted) loading.value = false
    }
  }

  async function start(total, kind='health') {
    if (!['health','inventory','production','quality'].includes(kind)) return
    const path = kind==='health' ? '/training/health' : '/training/history/'+kind
    if (!authorized || running.value || ![1, batchSize].includes(total)) return
    if (total === batchSize || records.value.length >= batchSize) records.value = []
    controller = new AbortController()
    const { signal } = controller
    running.value = true
    async function send(remaining) {
      const started = performance.now()
      let node = '', issue = '', traceId = ''
      try {
        const { data, instance, server, traceId: id } = await read(client, path, signal, { _: Date.now() })
        if (signal.aborted) return
        gateway.value = /^nginx\b/i.test(server) ? 'Nginx' : '统一入口'
        traceId = id || ''
        if (kind==='health' ? data?.status !== 'ready' : !Array.isArray(data?.rows)) issue = '未就绪'
        else if (typeof instance !== 'string' || !instance.trim()) issue = '未标识'
        else node = instance.trim()
      } catch (e) {
        issue = e.code === 'ECONNABORTED' ? '超时' : '失败'
      }
      if (signal.aborted) return
      records.value.push({ node, issue, traceId, ms: Math.round(performance.now() - started) })
      if (remaining > 1) timer = setTimeout(() => send(remaining - 1), 850)
      else running.value = false
    }
    await send(total)
  }

  return { loading, error, loadNodes, snapshot, gateway, records, nodes, running, start, stop }
}

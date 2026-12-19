import { computed, ref } from 'vue'

export const batchSize = 10

// Read the final responder through the normal gateway. Never choose an upstream in the browser.
async function read(client, path, signal, params) {
  let instance, server
  const data = await client.get(path, {
    signal, params, silent: true, timeout: 6000,
    headers: { 'Cache-Control': 'no-cache' },
    transformResponse: [...client.defaults.transformResponse, (body, headers) => {
      instance = headers['x-mes-instance']
      server = headers.server
      return body
    }]
  })
  return { data, instance, server }
}

export function useLoadBalance(client) {
  const loading = ref(false)
  const error = ref('')
  const sampled = ref([])
  const gateway = ref('统一入口')
  const records = ref([])
  const running = ref(false)
  const nodes = computed(() => {
    const counts = new Map(sampled.value.map(name => [name, 0]))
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
    stop()
    authorized = false
    controller = new AbortController()
    const { signal } = controller
    loading.value = true
    error.value = ''
    try {
      // The history endpoint enforces administrator access. Keep only the monitored instance names.
      const { data, server } = await read(client, '/training/operations/history', signal, { hours: 1 })
      if (signal.aborted) return
      if (!Array.isArray(data?.latest)) throw new Error()
      sampled.value = [...new Set(data.latest.map(row => row.node).filter(Boolean))].sort()
      authorized = true
      gateway.value = /^nginx\b/i.test(server) ? 'Nginx' : '统一入口'
    } catch {
      if (!signal.aborted) error.value = '无法读取节点列表，请检查管理员权限和运行监控服务。'
    } finally {
      if (!signal.aborted) loading.value = false
    }
  }

  async function start(total) {
    if (!authorized || running.value || ![1, batchSize].includes(total)) return
    if (total === batchSize || records.value.length >= batchSize) records.value = []
    controller = new AbortController()
    const { signal } = controller
    running.value = true
    async function send(remaining) {
      const started = performance.now()
      let node = '', issue = ''
      try {
        const { data, instance, server } = await read(client, '/training/health', signal, { _: Date.now() })
        if (signal.aborted) return
        gateway.value = /^nginx\b/i.test(server) ? 'Nginx' : '统一入口'
        if (data?.status !== 'ready') issue = '未就绪'
        else if (typeof instance !== 'string' || !instance.trim()) issue = '未标识'
        else node = instance.trim()
      } catch (e) {
        issue = e.code === 'ECONNABORTED' ? '超时' : '失败'
      }
      if (signal.aborted) return
      records.value.push({ node, issue, ms: Math.round(performance.now() - started) })
      if (remaining > 1) timer = setTimeout(() => send(remaining - 1), 850)
      else running.value = false
    }
    await send(total)
  }

  return { loading, error, loadNodes, gateway, records, nodes, running, start, stop }
}

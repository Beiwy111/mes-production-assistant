import { ref, shallowRef, onMounted, onBeforeUnmount } from 'vue'
import request from '@/utils/request'

export function useCommandCenter() {
  const data = shallowRef(null), loading = ref(false), error = ref(''), lastUpdated = ref(''), now = ref(new Date())
  let poll, clock, controller, batch
  let disposed = false, pending = false

  async function refresh() {
    if (disposed || document.hidden) return
    if (loading.value) {
      pending = true
      return
    }
    loading.value = true
    try {
      do {
        pending = false
        controller = new AbortController()
        try {
          const result = await request.get('/mes/dashboard/command-center', { silent: true, signal: controller.signal })
          if (disposed) return
          data.value = result
          error.value = ''
          lastUpdated.value = new Date(result.refreshTime).toLocaleTimeString('zh-CN', { hour12: false, timeZone: 'Asia/Shanghai' })
        } catch {
          if (!disposed) error.value = data.value ? '同步中断，正在显示上次成功快照。' : '业务数据暂时无法加载，请检查后端服务并重试。'
        }
        // A commit may arrive after an in-flight snapshot has already been read.
      } while (pending && !disposed && !document.hidden)
    } finally {
      loading.value = false
      controller = undefined
    }
  }

  // Bound the wait from the first event. Later events cannot postpone it.
  function queueRefresh() {
    if (batch != null || document.hidden) return
    batch = setTimeout(() => {
      batch = null
      refresh()
    }, 80)
  }

  onMounted(() => {
    window.addEventListener('mes:command-center-refresh', queueRefresh)
    document.addEventListener('visibilitychange', refresh)
    refresh()
    poll = setInterval(refresh, 30_000)
    clock = setInterval(() => { now.value = new Date() }, 1000)
  })
  onBeforeUnmount(() => {
    disposed = true
    clearTimeout(batch)
    window.removeEventListener('mes:command-center-refresh', queueRefresh)
    document.removeEventListener('visibilitychange', refresh)
    clearInterval(poll)
    clearInterval(clock)
    controller?.abort()
  })
  return { data, loading, error, lastUpdated, now, refresh }
}

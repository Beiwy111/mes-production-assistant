import { onMounted, onUnmounted, watch } from 'vue'
import { useMesStore } from '@/stores/mes'
import { useUserStore } from '@/stores/user'
import { startProductionEvents } from '@/modules/realtime/productionEvents'

// One connection also covers full-screen production boards and assistant pages.
export function useProductionRealtime() {
  const enabled = import.meta.env.VITE_TRAINING_REALTIME ?? (import.meta.env.DEV ? 'true' : 'false')
  if (enabled !== 'true') return
  const user = useUserStore(), mes = useMesStore()
  let stop = () => {}, stopWatch = () => {}, timer
  function changed(event) {
    // The command center has its own small snapshot. Notify it before the
    // shared store's trailing debounce, even during a continuous event stream.
    window.dispatchEvent(new CustomEvent('mes:command-center-refresh', { detail: event }))
    window.clearTimeout(timer)
    timer = window.setTimeout(() => {
      window.dispatchEvent(new CustomEvent('mes:production-changed', { detail: event }))
      mes.hydrateFromApi({ force: true }).catch(() => {})
    }, 250)
  }
  onMounted(() => { stopWatch = watch(() => user.token, token => {
    window.clearTimeout(timer)
    stop()
    stop = startProductionEvents({ token, onChange: changed })
  }, { immediate: true }) })
  onUnmounted(() => { stopWatch(); stop(); window.clearTimeout(timer) })
}

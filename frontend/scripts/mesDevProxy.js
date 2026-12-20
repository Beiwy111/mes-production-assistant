const gateway = 'http://127.0.0.1:28090/api'
const sharedFeatures = ['REALTIME', 'REPLICATION', 'GRAPH', 'GRAPH_AUTO_SYNC', 'POI', 'INTEGRATION', 'OPERATIONS']

// The gateway already owns /api, including auth, the assistant and WebSocket upgrades.
// Never switch databases automatically when one of the services is unavailable.
export function mesDevProxy(mode, env) {
  const api = env.VITE_API_PROXY_TARGET || (mode === 'standalone' ? 'http://localhost:8088' : gateway)
  const shared = /^http:\/\/(127\.0\.0\.1|localhost):28090\/api\/?$/.test(api)
  const assistant = env.VITE_ASSISTANT_PROXY_TARGET || (shared ? api : 'http://127.0.0.1:18083')
  const rewrite = path => path.replace(/^\/api/, '')
  const define = {}
  if (shared) {
    for (const feature of sharedFeatures) {
      const key = 'VITE_TRAINING_' + feature
      define['import.meta.env.' + key] = JSON.stringify(env[key] ?? 'true')
    }
  }
  return {
    shared,
    define,
    proxy: {
      '/api/training/events': { target: api, ws: true, rewrite },
      '/api/assistant-workbench': { target: assistant, changeOrigin: true, rewrite },
      '/api': { target: api, changeOrigin: true, rewrite }
    }
  }
}

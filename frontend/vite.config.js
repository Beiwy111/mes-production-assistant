import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'
import { existsSync } from 'node:fs'
import { spawn } from 'node:child_process'
import { workflowCatalog } from './build/workflowCatalog.js'
import { mesDevProxy } from './scripts/mesDevProxy.js'

const localServices = {
  name: 'mes-local-services',
  configureServer(server) {
    if (process.platform !== 'win32' || process.env.CI || process.env.MES_SKIP_LOCAL_SERVICES === '1') return
    const deploy = new URL('../backend/assistant/deploy/', import.meta.url)
    const installed = existsSync(new URL('.env.workbench.local', deploy)) ||
      existsSync(new URL('../../deploy/compreface/mes-face.local.yaml', deploy))
    if (!installed) return

    server.httpServer?.once('listening', () => {
      const launcher = fileURLToPath(new URL('Start-AssistantLocal.ps1', deploy))
      const child = spawn('powershell.exe', ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-File', launcher], {
        windowsHide: true, stdio: ['ignore', 'inherit', 'inherit']
      })
      child.on('error', err => server.config.logger.warn(`本机服务启动失败：${err.message}`))
    })
  }
}

export default defineConfig(({ command, mode }) => {
  const dev = mesDevProxy(mode, loadEnv(mode, fileURLToPath(new URL('.', import.meta.url)), 'VITE_'))
  return {
    plugins: [vue(), workflowCatalog(), !dev.shared && localServices],
    define: command === 'serve' ? dev.define : {},
    // NVL's official hierarchical SharedWorker imports this CommonJS dependency.
    optimizeDeps: { include: ['bin-pack'] },
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url)),
        '@picture': fileURLToPath(new URL('./picture', import.meta.url))
      }
    },
    server: {
      port: 5173,
      proxy: dev.proxy
    }
  }
})

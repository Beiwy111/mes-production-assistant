import { test } from 'node:test'
import assert from 'node:assert/strict'
import { mesDevProxy } from '../scripts/mesDevProxy.js'

function target(config, path) {
  const prefix = Object.keys(config.proxy).find(key => path.startsWith(key))
  const route = config.proxy[prefix]
  return route.target + route.rewrite(path)
}

test('5173 routes login, writes, snapshots, the assistant and sockets to one gateway', () => {
  const config = mesDevProxy('development', {})
  for (const path of ['/api/auth/login', '/api/mes/action', '/api/mes/dashboard/command-center',
    '/api/assistant-workbench/chat', '/api/training/events']) {
    assert.equal(target(config, path), 'http://127.0.0.1:28090' + path)
  }
  assert.equal(config.proxy['/api/training/events'].ws, true)
  assert.equal(config.define['import.meta.env.VITE_TRAINING_REALTIME'], '"true"')
})

test('standalone and explicit development targets keep their own backend and assistant', () => {
  const local = mesDevProxy('standalone', {})
  assert.equal(target(local, '/api/mes/action'), 'http://localhost:8088/mes/action')
  assert.equal(target(local, '/api/training/events'), 'http://localhost:8088/training/events')
  assert.equal(target(local, '/api/assistant-workbench/chat'), 'http://127.0.0.1:18083/assistant-workbench/chat')
  assert.equal(local.shared, false)
  const alternate = mesDevProxy('development', {
    VITE_API_PROXY_TARGET: 'http://127.0.0.1:28086',
    VITE_ASSISTANT_PROXY_TARGET: 'http://127.0.0.1:38083'
  })
  assert.equal(target(alternate, '/api/training/events'), 'http://127.0.0.1:28086/training/events')
  assert.equal(target(alternate, '/api/assistant-workbench/chat'), 'http://127.0.0.1:38083/assistant-workbench/chat')
  assert.deepEqual(alternate.define, {})
})

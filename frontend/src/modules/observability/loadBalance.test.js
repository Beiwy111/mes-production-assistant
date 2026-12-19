import test from 'node:test'
import assert from 'node:assert/strict'
import { batchSize, useLoadBalance } from './loadBalance.js'

function setup(health) {
  const client = {
    defaults: { transformResponse: [] },
    async get(path, options) {
      const transform = options.transformResponse.at(-1)
      if (path === '/training/operations/history') {
        return transform({ latest: [{ node: 'alpha' }, { node: 'beta' }] }, { server: 'nginx/1' })
      }
      assert.equal(path, '/training/health')
      const node = await health()
      return transform({ status: 'ready' }, { 'x-mes-instance': node })
    }
  }
  return useLoadBalance(client)
}

test('distribution follows actual responders, including repeats and previously unseen nodes', async () => {
  const replies = ['beta', 'beta', 'new', '', 'beta']
  const view = setup(() => replies.shift())
  await view.loadNodes()
  assert.equal(view.gateway.value, 'Nginx')
  for (let i = 0; i < 5; i++) await view.start(1)
  assert.deepEqual(view.nodes.value, [
    { name: 'alpha', count: 0, share: 0 },
    { name: 'beta', count: 3, share: 75 },
    { name: 'new', count: 1, share: 25 }
  ])
  assert.equal(view.records.value[3].issue, '未标识')
})

test('failed requests cannot be credited to the last responder', async () => {
  const view = setup(() => { throw new Error('offline') })
  await view.loadNodes()
  await view.start(1)
  assert.equal(view.records.value[0].issue, '失败')
  assert.ok(view.nodes.value.every(n => n.count === 0 && n.share === null))
})

test('stop cancels the batch and ignores late replies after restarting', async () => {
  let resolve, calls = 0
  const view = setup(() => ++calls === 1 ? new Promise(done => { resolve = done }) : 'beta')
  await view.loadNodes()
  const pending = view.start(batchSize)
  await view.start(1)
  assert.equal(calls, 1)
  view.stop()
  await view.start(1)
  resolve('alpha')
  await pending
  assert.deepEqual(view.records.value.map(r => r.node), ['beta'])
})

test('an access error blocks a run', async () => {
  let calls = 0
  const view = useLoadBalance({
    defaults: { transformResponse: [] },
    async get() { calls++; throw new Error('denied') }
  })
  await view.loadNodes()
  assert.ok(view.error.value)
  await view.start(1)
  assert.equal(calls, 1)
})

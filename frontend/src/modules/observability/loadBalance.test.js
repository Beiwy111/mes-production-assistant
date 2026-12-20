import test from 'node:test'
import assert from 'node:assert/strict'
import { balanceSnapshot, batchSize, useLoadBalance } from './loadBalance.js'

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
      return transform({ status: 'ready' }, { 'x-mes-instance': node, 'x-trace-id': 'id-' + node })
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
  assert.equal(view.records.value[0].traceId, 'id-beta')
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

test('node metrics retain real zeroes and exclude unrelated or private data', () => {
  const data = balanceSnapshot({
    asOf: 50000, intervalSeconds: 10,
    latest: [
      { node: 'b', at: 49000, available: 1, requests: 25, errors: 0, p95: 1.2 },
      { node: 'a', at: 50000, available: true, requests: 0, traceId: 'private' }
    ],
    points: [
      { node: 'a', at: 49000, available: 1, heapMiB: 3.2, p95: 0, traceId: 'private' },
      { node: 'removed', at: 50000, available: 1 }
    ]
  })
  assert.deepEqual(data.nodes.map(n => n.name), ['a', 'b'])
  assert.equal(data.total, 25)
  assert.equal(data.nodes[1].errors, 0)
  assert.deepEqual(data.points, [{ name: 'a', at: 49000, heapMiB: 3.2, p95: 0 }])
  assert.ok(!JSON.stringify(data).includes('private'))
})

test('stale or unavailable samples do not give a misleading distribution', () => {
  const data = balanceSnapshot({
    asOf: 100000, intervalSeconds: 10,
    latest: [
      { node: 'a', at: 30000, available: 1, requests: 20 },
      { node: 'b', at: 99000, available: 0, requests: 1 }
    ],
    points: [{ node: 'a', at: 50000, available: 0, p95: 100 }]
  })
  assert.equal(data.total, null)
  assert.deepEqual(data.nodes.map(n => n.status), ['采样过期', '不可用'])
  assert.equal(data.points[0].p95, null)
})

test('manual refresh preserves this run and never interrupts a pending request', async () => {
  let finish
  const view = setup(() => new Promise(resolve => { finish = resolve }))
  await view.loadNodes()
  const pending = view.start(1)
  await view.loadNodes()
  assert.ok(view.running.value)
  finish('alpha')
  await pending
  await view.loadNodes()
  assert.equal(view.nodes.value[0].count, 1)
})

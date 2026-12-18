import test from 'node:test'
import assert from 'node:assert/strict'
import { sampleRouting } from './replication.js'

function fake({ lag = false, broken = false, invalid = false } = {}) {
  return {
    defaults: { transformResponse: [] },
    async get(path, config) {
      if (path === '/training/operations') return { replica: { enabled: true, caughtUpToPrimaryGTID: !lag } }
      const force = config.headers['X-MES-Primary'] === 'true'
      const primary = force || lag
      return config.transformResponse[0]({
        serverId: invalid ? null : primary && !broken ? 301 : 302,
        route: primary ? 'primary' : 'replica',
        rows: [{ privateField: 'not-for-display' }]
      }, { 'x-mes-instance': 'mes-a', 'x-trace-id': 'abc' })
    }
  }
}

test('shows the servers returned by the API and discards row contents', async () => {
  const data = await sampleRouting(fake())
  assert.equal(data.primary, 301)
  assert.deepEqual(data.replicas, [302])
  assert.equal(data.consistent, true)
  assert.equal(data.rows.length, 3)
  assert.equal(data.rows[1].normal.node, 'mes-a')
  assert.equal(JSON.stringify(data).includes('privateField'), false)
})

test('primary fallback does not pretend that a replica was reached', async () => {
  const sample = await sampleRouting(fake({ lag: true }))
  assert.deepEqual(sample.replicas, [])
  assert.equal(sample.caughtUp, false)
  assert.equal(sample.consistent, true)
})

test('conflicting or absent server identifiers cannot produce a normal comparison', async () => {
  assert.equal((await sampleRouting(fake({ broken: true }))).consistent, false)
  await assert.rejects(sampleRouting(fake({ invalid: true })), /实际读库/)
})

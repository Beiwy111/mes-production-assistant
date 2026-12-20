import test from 'node:test'
import assert from 'node:assert/strict'
import { compareDemo, sampleRouting } from './replication.js'

const row = { id: 7, probeId: 'abcd1234'.repeat(4), writtenAt: '2026-12-20T03:01:00.120000Z' }
const primary = { serverId: 101, readOnly: false, rows: [row] }
const replica = { serverId: 102, readOnly: true, rows: [row] }

test('sync checks the full token and content, not the displayed prefix or row counts', () => {
  assert.equal(compareDemo({ primary, replica }), 'matched')
  const partial = { ...row, probeId: row.probeId.slice(0, 8) + 'f'.repeat(24) }
  const read = rows => compareDemo({ primary, replica: { ...replica, rows } }, row.probeId)
  assert.equal(read([partial]), 'pending')
  assert.equal(read([{ ...row, writtenAt: 'changed' }]), 'different')
  assert.equal(read([partial, row]), 'matched')
})

test('a delayed update is not confirmed until the actual new quantity arrives', () => {
  const pair = { primary: { ...primary, rows: [{ ...row, quantity: 21 }] },
    replica: { ...replica, rows: [{ ...row, quantity: 20 }] } }
  assert.equal(compareDemo({ ...pair, caughtUp: false }), 'pending')
  assert.equal(compareDemo({ ...pair, caughtUp: true }), 'different')
  pair.replica.rows[0].quantity = 21
  assert.equal(compareDemo(pair), 'matched')
})

test('delete needs a confirmed target, two absences and a caught-up replica', () => {
  const pair = { primary: { ...primary, rows: [] }, replica: { ...replica, rows: [] } }
  assert.equal(compareDemo(pair, row.probeId, true), 'pending')
  assert.equal(compareDemo({ ...pair, replica, caughtUp: true }, row.probeId, true), 'pending')
  assert.equal(compareDemo({ ...pair, caughtUp: true }, row.probeId), 'missing')
  assert.equal(compareDemo({ ...pair, caughtUp: true }, row.probeId, true), 'matched')
})

test('no success when the replica is missing, writable, or points at the primary', () => {
  assert.equal(compareDemo({ primary, replica: null }), 'unavailable')
  assert.equal(compareDemo({ primary, replica: { ...replica, readOnly: false } }), 'invalid')
  assert.equal(compareDemo({ primary, replica: { ...replica, serverId: 101 } }), 'invalid')
  assert.equal(compareDemo({ primary: { ...primary, rows: [] }, replica }), 'empty')
  assert.equal(compareDemo({ primary, replica }, 'absent'), 'missing')
})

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

import test from 'node:test'
import assert from 'node:assert/strict'
import { hitRate, logFilter, matchTrace, outboxCount, traceHistory } from './diagnostics.js'

const id = '0123456789abcdef0123456789abcdef'
const eventId = '6d0b2a46-5d21-457f-94d3-5a16193519ec'
const history = (db = '107', code = 200) => ({
  defaults: { transformResponse: [] },
  async get(path, options) {
    assert.equal(path, '/training/history/quality')
    const data = { serverId: 107, route: 'replica', rows: [{ privateData: 'do not display' }] }
    options.transformResponse.at(-1)({ code, data }, {
      'x-trace-id': id, 'x-mes-instance': 'worker-b', 'x-mes-db-server-id': db, server: 'nginx'
    }, 200)
    return data
  }
})

test('trace keeps only actual response metadata and matches the corresponding log', async () => {
  const result = await traceHistory(history(), 'quality')
  assert.equal(result.count, 1)
  assert.equal(result.gateway, 'Nginx')
  assert.equal(result.node, 'worker-b')
  assert.equal(result.db, 107)
  assert.equal(result.traceId, id)
  assert.equal(JSON.stringify(result).includes('privateData'), false)
  const log = { traceId: id, node: 'worker-b', action: 'http', method: 'GET', path: result.path, dbServerId: 107, http: 200, code: 200 }
  for (const change of [{traceId: 'other'}, {code: 403}, {dbServerId: 1}, {node: 'worker-a'}, {path: '/other'}]) {
    assert.ok(!matchTrace(result, [{ ...log, ...change }]))
  }
  assert.equal(matchTrace(result, [log]), log)
})

test('inconsistent database IDs, unknown reports and business failures are rejected', async () => {
  await assert.rejects(traceHistory(history('1'), 'quality'))
  await assert.rejects(traceHistory(history(), 'unrecognized'))
  await assert.rejects(traceHistory(history('107', 403), 'quality'))
})

test('log searches require a complete trace or event ID', () => {
  assert.deepEqual(logFilter(' ' + id.toUpperCase()), {traceId:id})
  assert.deepEqual(logFilter(eventId), {eventId})
  assert.equal(logFilter(''), null)
  assert.equal(logFilter('xyz'), null)
})

test('cache and queue distinguish missing readings from zeros', () => {
  assert.equal(outboxCount(undefined,'PENDING'), null)
  assert.equal(outboxCount([],'PENDING'), 0)
  assert.equal(outboxCount([{status:'PUBLISHED',records:9}],'PUBLISHED'), 9)
  assert.equal(hitRate(null), '—')
  assert.equal(hitRate({ hits:0, misses:0 }), '—')
  assert.equal(hitRate({ hits:0, misses:4 }), '0.0%')
  assert.equal(hitRate({ hits:3, misses:1 }), '75.0%')
})

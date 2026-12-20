import test from 'node:test'
import assert from 'node:assert/strict'
import { hitRate, logFilter, matchTrace, outboxCount, traceHistory, waterfall } from './diagnostics.js'

test('only measured spans appear in the waterfall, including sub-ms receipts', () => {
  assert.deepEqual(waterfall({ms:30}), [])
  const rows=waterfall({ms:20,timing:'session;dur=2.500, history;dur=10.000'})
  assert.deepEqual(rows.map(r=>r.ms),['2.50','10.00','7.50'])
  assert.deepEqual(rows.map(r=>r.left),[0,12.5,62.5])
  const rounded=waterfall({ms:0,timing:'session;dur=0.2, history;dur=0.1'})
  assert.ok(rounded.every(r=>r.width>=0 && r.left+r.width<=100.001))
})

test('explicit primary probe sends the routing header without guessing the database',async()=>{
  const base=history()
  const client={...base,get(path,options){
    assert.equal(options.headers['X-MES-Primary'],'true')
    return base.get(path,options)
  }}
  const row=await traceHistory(client,'quality',undefined,true)
  assert.equal(row.route,'从库')
})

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

import test from 'node:test'
import assert from 'node:assert/strict'
import { recordRouteQuery, recentRouteQueries } from './routeCache.js'

test('receipts retain only ten entries in user and role scope, never route rows', () => {
  const store = new Map()
  globalThis.sessionStorage = { getItem: k => store.get(k), setItem: (k, v) => store.set(k, v) }
  const user = { userId: 7, roleKey: 'planner' }
  try {
    for (let at = 0; at < 12; at++) recordRouteQuery(user, { code: 'R' }, {
      at, outcome: 'HIT', node: 'mes-a', count: 3, routes: [{ name: 'private' }]
    })
    const records = recentRouteQueries(user)
    assert.equal(records.length, 10)
    assert.equal(records[0].at, 11)
    assert.equal(records[0].filter, '编号 R')
    assert.ok(!JSON.stringify(records).includes('private'))
    assert.deepEqual(recentRouteQueries({ ...user, userId: 8 }), [])
    assert.deepEqual(recentRouteQueries({ ...user, roleKey: 'admin' }), [])
  } finally {
    delete globalThis.sessionStorage
  }
})

test('business reads still work when browser storage is unavailable', () => {
  const user = { userId: 1, roleKey: 'admin' }
  recordRouteQuery(user, {}, { outcome: 'MISS' })
  assert.deepEqual(recentRouteQueries(user), [])
})

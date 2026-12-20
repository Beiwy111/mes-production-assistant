import test from 'node:test'
import assert from 'node:assert/strict'
import {layout,links,logical,eventLinks,queryLinks,status,businessRows} from './topology.js'

test('all 17 compose services and 3 logical endpoints have unique selectable nodes and metrics',()=>{
  const ids=new Set(layout.map(n=>n.id))
  assert.equal(ids.size,20)
  assert.equal(layout.filter(n=>!logical.includes(n.id)).length,17)
  const context={sample:{},latest:[],records:[],metrics:{}}
  for(const {id} of layout){
    assert.ok(businessRows(id,context).length)
    assert.ok(links.some(l=>l.from===id||l.to===id))
  }
  for(const {from,to} of links)assert.ok(ids.has(from)&&ids.has(to))
  assert.equal(new Set(links.map(l=>l.key)).size,links.length)
})

test('query routes respect the actual answering node, database and service boundary',()=>{
  for(const node of ['mes-a','mes-b']){
    for(const route of ['主库','从库']){
      const selected=queryLinks({node,route})
      assert.equal(selected.length,4)
      assert.equal(selected[3],node+(route==='主库'?'>mysql-primary':'>mysql-replica'))
    }
    for(const target of ['memcached','integration-service','operations-monitor','neo4j','rabbitmq']){
      for(const key of queryLinks({node,targets:[target]}))assert.ok(links.some(l=>l.key===key),key)
    }
  }
  assert.deepEqual(queryLinks({node:'assistant-gateway',kind:'assistant'}),['web>nginx','nginx>assistant-gateway'])
  assert.deepEqual(queryLinks(null),[])
})

test('publication alone cannot light up a notification receipt',()=>{
  assert.deepEqual(eventLinks(undefined,{}),[])
  const record={eventId:'one',status:'PENDING'}
  assert.deepEqual(eventLinks(record,{}),['mysql-primary>outbox'])
  record.status='PUBLISHED'
  assert.deepEqual(eventLinks(record,{other:15}),['mysql-primary>outbox','outbox>rabbitmq'])
  assert.equal(eventLinks(record,{one:16}).at(-1),'rabbitmq>notification-service')
})

test('missing or stale samples never appear healthy',()=>{
  assert.equal(status(undefined,false),'未采集')
  assert.equal(status({state:'running',status:'Up (healthy)'},true),'采样过期')
  assert.equal(status({state:'running',status:'Up (unhealthy)'},false),'不健康')
  assert.equal(status({state:'exited'},false),'已停止')
})

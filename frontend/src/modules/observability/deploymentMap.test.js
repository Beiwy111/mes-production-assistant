import test from 'node:test'
import assert from 'node:assert/strict'
import {layout} from './topology.js'
import {agentEdges,deploymentMap,viewGroups,connector} from './deploymentMap.js'

test('compose dependencies stay within the project, including identical service names and replicas',()=>{
  const make=(project,service,index=1)=>({project,service,name:project+'-'+service+'-'+index,state:'exited'})
  const core=layout.map(n=>({...n,container:make('main',n.id)}))
  const sample={containers:[...core.map(n=>n.container),make('main','mes-a',2)],
    related:['one','two'].flatMap(p=>[make(p,'redis'),{...make(p,'api'),depends:['redis']}])}
  const {groups,edges}=deploymentMap(core,sample,false)
  const containers=groups.flatMap(g=>g.nodes.filter(n=>n.container).map(n=>n.container.name))
  assert.equal(containers.length,new Set(containers).size)
  assert.equal(containers.length,core.length+5)
  assert.deepEqual(edges.filter(e=>e.key.includes('-api-')).map(e=>e.key),['one-api-1>one-redis-1','two-api-1>two-redis-1'])
})

test('no agent animation without evidence, no cross-run or cross-wave inference',()=>{
  const agents={counts:{local:{ORDER:4,QUALITY:1,assist:1,review:1},training:{SUPPLY:7}}}
  const single={calls:[{wave:1,role:'QUALITY',ms:502},{wave:4,role:'EQUIPMENT',ms:802},{wave:5,role:'QUALITY',ms:110}]}
  const lit=(...args)=>agentEdges(...args).filter(e=>e.active).map(e=>e.key)
  assert.deepEqual(lit(null),[])
  assert.deepEqual(lit(agents),['SUP>ORDER','SUP>SUPPLY','SUP>QUALITY','agent-runtime>EQUIPMENT','agent-runtime>QUALITY'])
  assert.deepEqual(lit(agents,single,1),['SUP>QUALITY'])
  assert.deepEqual(lit(agents,single,4),['agent-runtime>EQUIPMENT'])
  assert.deepEqual(lit(agents,single,5),['agent-runtime>QUALITY'])
  assert.deepEqual(lit(agents,{calls:[{wave:1,role:'ORDER'},{wave:1,role:'SUPPLY'}]},1),['SUP>ORDER','SUP>SUPPLY'])
})

test('each deployment belongs to one view and the main diagrams stay separate',()=>{
  const groups=['core','agents','dify','knowledge','face','vision','cloud','standalone','another'].map(id=>({id}))
  const ids=view=>viewGroups(groups,view).map(g=>g.id)
  assert.deepEqual(ids('core'),['core','face','vision','cloud','standalone','another'])
  assert.deepEqual(ids('agents'),['agents','dify','knowledge'])
  assert.deepEqual(ids('unknown'),ids('core'))
})

test('curved connectors terminate on the destination card',()=>{
  assert.match(connector({x:14,y:50},{x:400,y:100}),/^M192 85 .*400 135$/)
})

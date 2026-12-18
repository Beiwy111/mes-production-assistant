import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { parse, compileScript } from '@vue/compiler-sfc'
import * as vue from 'vue'
import { renderToString } from '@vue/server-renderer'
import { ElInputNumber } from 'element-plus'
import { createWorkReportRetry } from '../utils/workReportRetry.js'

const entries = new Map()
const storage = { getItem: k => entries.get(k), setItem: (k,v) => entries.set(k,v), removeItem: k => entries.delete(k) }
Object.defineProperty(globalThis, 'sessionStorage', { value: storage, configurable: true })
const fields = qty => ({dispatchId:'D1', reportQty:qty,startTime:'2026-12-18 09:00:00',endTime:'2026-12-18 10:00:00',remark:'original',operatorName:'Li'})
const identity = {loginUsername:vue.ref('li'),operatorUsername:vue.ref('li'),binding:vue.ref(null),operatorDisplayName:vue.ref('Li')}
let state, calls, captured, response
const source = readFileSync(new URL('./OperatorProcessWorkbench.vue', import.meta.url), 'utf8')
const {descriptor} = parse(source)
let code = compileScript(descriptor, { id:'report-test', inlineTemplate:true }).content
code = code.replace(/^import\s*\{([^}]+)\}\s*from\s*['"]([^'"]+)['"];?\s*$/gm,(_,b,f)=>`const {${b.replace(/\bas\b/g,':')}}=dependencies[${JSON.stringify(f)}];`)
  .replace(/^import\s+(\w+)\s+from\s*['"]([^'"]+)['"];?\s*$/gm,(_,b,f)=>`const ${b}=dependencies[${JSON.stringify(f)}];`)
  .replace('export default','return').replace('return (_ctx, _cache) => {', 'dependencies.capture({form,submit,selected,canReport,resetFormDefaults,beginCorrection,restoreOriginalReport}); return (_ctx, _cache) => {')
const dependencies = {vue,'vue-router':{useRoute:()=>({query:{}})},'./ProductionTimePanel.vue':{render:()=>null},
  'element-plus':{ElMessage:new Proxy({}, {get:()=>()=>{}})},'@/stores/mes':{useMesStore:()=>state},
  '@/composables/useOperatorIdentity':{useOperatorIdentity:()=>identity},
  '@/mock/constants':{DISPATCH_ACTIVE:['已分配','已接收','生产中','待质检'],DISPATCH_REPORTABLE:['已接收','生产中']},
  '@/utils/operatorWorkshop':{pickCurrentDispatch:list=>list[0],stageProgressLabel:()=>''},
  '@/config/operatorProcessStations':{dispatchMatchesStage:()=>true},'@/modules/production/utils/workReportRetry':{createWorkReportRetry},
  '@/components/mes/StatusBadge.vue':{render:()=>null}, capture:v=>{captured=v}}
const component = new Function('dependencies',code)(dependencies)
function reset(qty,status='生产中') {
  calls=[]; response=async()=>{throw new Error('response lost')}; identity.loginUsername.value='li';identity.operatorUsername.value='li'
  state=vue.reactive({dispatches:[{id:'D1',planQty:10,completedQty:qty,status}],myDispatches(){return this.dispatches},submitReport:async payload=>{calls.push(payload);return response(payload)}})
}
const pass = {setup:(_,{slots})=>()=>vue.h('div',slots.default?.())}
async function render() {
  const app=vue.createSSRApp(component,{station:{id:'S',title:'Station'}})
  for(const n of ['el-tag','el-alert','el-table','el-form','el-row','el-col','el-form-item','el-button','el-date-picker','el-input']) app.component(n,pass)
  app.component('el-table-column',{render:()=>null}); app.component('el-input-number',ElInputNumber)
  return renderToString(app)
}
for(const qty of [6,9,10]) test(`real input reload preserves ${qty}/10 pending payload and retry identity`,async()=>{
  entries.clear(); reset(qty,qty===10?'已完成':'生产中')
  const original=createWorkReportRetry('li',storage).prepare(fields(qty))
  const html=await render()
  assert.equal(captured.form.reportQty,qty,'ElementPlus must not clamp the pending report')
  assert.equal(Boolean(captured.canReport.value),true,'completed dispatch still offers receipt recovery')
  assert.match(html,/重试确认报工/)
  await captured.submit()
  assert.deepEqual(calls[0],original)
  assert.deepEqual(createWorkReportRetry('li',storage).prepare({...fields(qty),reportQty:1,remark:'edited'}),original)
})
test('acknowledged receipt allows a genuinely new report',async()=>{
  entries.clear();reset(6)
  const original=createWorkReportRetry('li',storage).prepare(fields(6))
  await render();response=async()=>({id:'R1'})
  await captured.submit()
  assert.equal(createWorkReportRetry('li',storage).restore('D1'),null)
  captured.form.startTime=fields(6).startTime;captured.form.reportQty=2
  await captured.submit()
  assert.notEqual(calls[1].requestId,original.requestId)
  assert.equal(calls[1].reportQty,2)
})
test('first empty response remains uncertain and preserves the original request',async()=>{
  entries.clear(); reset(0);await render()
  captured.form.startTime=fields(6).startTime;response=async()=>null
  await captured.submit()
  assert.ok(createWorkReportRetry('li',storage).restore('D1'))
})
test('another account does not restore pending fields or identity',async()=>{
  entries.clear();reset(0)
  const original=createWorkReportRetry('li',storage).prepare(fields(9))
  identity.loginUsername.value='wu'; identity.operatorUsername.value='wu'
  await render()
  assert.notEqual(captured.form.reportQty,9)
  captured.form.startTime=fields(6).startTime;await captured.submit()
  assert.notEqual(calls[0].requestId,original.requestId)
  assert.deepEqual(createWorkReportRetry('li',storage).prepare(fields(9)),original)
})

for (const result of ['null','forbidden','conflict','timeout']) test(`retry ${result} never releases an earlier uncertain request`, async()=>{
  entries.clear();reset(6)
  const original=createWorkReportRetry('li',storage).prepare(fields(6))
  await render()
  response=async()=>{
    if(result==='null') return null
    const error=new Error(result);error.response={status:result==='forbidden'?401:result==='conflict'?409:504};throw error
  }
  await captured.submit()
  assert.deepEqual(createWorkReportRetry('li',storage).prepare({...fields(6),reportQty:4}),original)
})

function mount() {
  const node=(type,text='')=>({type,text,children:[],parent:null,props:{}})
  const renderer=vue.createRenderer({
    createElement:node,createText:text=>node('text',text),createComment:()=>node('comment'),
    setText:(n,t)=>{n.text=t},setElementText:(n,t)=>{n.text=t},patchProp:(n,k,_,v)=>{n.props[k]=v},
    insert:(n,p,a)=>{n.parent=p;const i=p.children.indexOf(a);if(i<0)p.children.push(n);else p.children.splice(i,0,n)},
    remove:n=>{if(n.parent){const children=n.parent.children;children.splice(children.indexOf(n),1)}},
    parentNode:n=>n.parent,nextSibling:n=>n.parent?.children[n.parent.children.indexOf(n)+1]
  })
  const app=renderer.createApp(component,{station:{id:'S',title:'Station'}})
  for(const name of ['el-tag','el-alert','el-table','el-form','el-row','el-col','el-form-item','el-button','el-date-picker','el-input','el-input-number'])app.component(name,pass)
  app.component('el-table-column',{render:()=>null})
  app.mount(node('root'));return app
}
test('mounted account switch restores only its own pending form and ignores late response',async()=>{
  entries.clear();reset(6)
  const first=createWorkReportRetry('li',storage).prepare(fields(6))
  const second=createWorkReportRetry('wu',storage).prepare(fields(9))
  const app=mount()
  try {
    assert.equal(captured.form.reportQty,6)
    let resolve
    response=()=>new Promise(r=>{resolve=r})
    const inFlight=captured.submit()
    identity.loginUsername.value='wu';identity.operatorUsername.value='wu'
    await vue.nextTick()
    assert.equal(captured.form.reportQty,9)
    createWorkReportRetry('li',storage).prepare({...fields(2),dispatchId:'D2'})
    resolve({id:'late-success'})
    await inFlight;await vue.nextTick()
    assert.equal(captured.form.reportQty,9)
    assert.deepEqual(createWorkReportRetry('wu',storage).prepare(fields(9)),second)
    assert.deepEqual(createWorkReportRetry('li',storage).prepare(fields(6)),first)
    assert.ok(createWorkReportRetry('li',storage).restore('D2'),'stale response cannot overwrite newly persisted reports')
    response=async()=>{throw new Error('still uncertain')}
    await captured.submit()
    assert.deepEqual(calls[1],second)
    assert.notEqual(calls[1].requestId,first.requestId)
    identity.loginUsername.value='li';identity.operatorUsername.value='li'
    await vue.nextTick()
    assert.equal(captured.form.reportQty,6,'returning account retains its uncertain request for confirmation')
  } finally {app.unmount()}
})
test('mounted refresh while response is lost preserves input and original request',async()=>{
  entries.clear();reset(0)
  const app=mount()
  try {
    captured.form.reportQty=6;captured.form.startTime=fields(6).startTime
    await captured.submit()
    state.dispatches=[{id:'D1',planQty:10,completedQty:6,status:'生产中'}]
    await vue.nextTick()
    assert.equal(captured.form.reportQty,6)
    await captured.submit()
    assert.deepEqual(calls[1],calls[0])
  } finally {app.unmount()}
})

for (const committed of [false,true]) test(`explicit same-request correction recovers ${committed ? 'lost success via original replay' : 'validation rejection'}`,async()=>{
  entries.clear();reset(0)
  await render()
  captured.form.startTime=committed ? fields(6).startTime : '2099-12-18 09:00:00';captured.form.reportQty=6
  response=async()=>{throw new Error(committed ? 'response lost' : '开始时间不能晚于当前时间')}
  await captured.submit()
  const original=calls[0]
  captured.beginCorrection()
  captured.form.reportQty=4
  captured.form.startTime=fields(6).startTime
  response=async payload=>{
    assert.equal(payload.requestId,original.requestId)
    if(committed && payload.reportQty!==6) throw new Error('payload mismatch')
    return {id:'R1'}
  }
  await captured.submit()
  assert.equal(calls[1].reportQty,4)
  assert.equal(calls[1].requestId,original.requestId)
  if(committed) {
    assert.ok(createWorkReportRetry('li',storage).restore('D1'))
    await captured.restoreOriginalReport()
    assert.deepEqual(calls[2],original)
  }
  assert.equal(createWorkReportRetry('li',storage).restore('D1'),null)
})

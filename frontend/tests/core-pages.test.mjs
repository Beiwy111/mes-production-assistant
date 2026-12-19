import test from 'node:test'
import assert from 'node:assert/strict'
import { computed, ref, nextTick } from 'vue'
import { usePagedRows } from '../src/composables/useRuoyiTable.js'
import { nationalRings } from '../src/modules/dashboard/scene/commandCenterModel.mjs'

test('page after filtering, reset on search, clamp when deleting the last row',async()=>{
  const source=ref(Array.from({length:41},(_,id)=>id))
  const term=ref('')
  const matches=computed(()=>source.value.filter(id=>String(id).includes(term.value)))
  const {pageNum,pageData}=usePagedRows(matches,[term])
  pageNum.value=3
  assert.deepEqual(pageData.value,[40])
  source.value.pop()
  await nextTick()
  assert.equal(pageNum.value,2)
  term.value='3'
  await nextTick()
  assert.equal(pageNum.value,1)
  assert.deepEqual(pageData.value,[3,13,23,30,31,32,33,34,35,36,37,38,39])
  assert.equal(source.value.length,40)
})

test('gold outline excludes the internal edge between adjacent provinces',()=>{
  const rings=nationalRings([[[[0,0],[1,0],[1,1],[1,2],[0,2],[0,1],[0,0]]],
    [[[1,0],[2,0],[2,1],[2,2],[1,2],[1,1],[1,0]]]])
  assert.equal(rings.length,1)
  assert.ok(rings[0].closed)
  assert.equal(rings[0].points.length,9)
  assert.ok(!rings[0].points.some(([x,y])=>x===1 && y===1))
})

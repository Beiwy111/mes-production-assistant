<script setup>
import {ref} from 'vue'
import {getLab, measured, useLab} from './lab'
import {Monitor,Server,Workflow,Database} from 'lucide-vue-next'
const mode=ref('rmi'), choices=ref(null), code=ref(''), order=ref(''), result=ref(null)
const {busy,error,refresh}=useLab(async signal=>{
  result.value=null
  if(!choices.value){
    const data=await getLab('choices',{signal})
    choices.value=data
    code.value=data.materials[0]?.code
    order.value=data.orders[0]
  }
  const rmi=mode.value==='rmi'
  if(!(rmi?code.value:order.value))throw new Error('没有可查询的样本')
  result.value=await measured('/training/'+(rmi?'inventory-reference':'work-order-trace'),
    rmi?{materialCode:code.value}:{workOrderNo:order.value},signal)
})
function change(next){
  if(busy.value)return
  result.value=null
  mode.value=next
  refresh()
}
</script>
<template>
<div class="lab">
  <section>
    <header>
      <div class="actions">
        <el-button v-for="[id,name] in [['rmi','RMI 库存查询'],['soap','SOAP 工单追溯']]" :key="id" :disabled="busy"
          :type="mode===id?'primary':'default'" :aria-pressed="mode===id" @click="change(id)">{{name}}</el-button>
      </div>
      <div class="actions">
        <select v-if="mode==='rmi'" v-model="code" :disabled="busy" aria-label="物料" @change="refresh"><option v-for="m in choices?.materials" :key="m.code" :value="m.code">{{m.code}} · {{m.name}}</option></select>
        <select v-else v-model="order" :disabled="busy" aria-label="工单" @change="refresh"><option v-for="o in choices?.orders" :key="o">{{o}}</option></select>
        <el-button type="primary" :loading="busy" @click="refresh">发起调用</el-button>
      </div>
    </header>
    <div v-if="error" role="alert">{{error}}</div>
    <div class="tiles route">
      <article><Monitor/><small>业务入口</small><strong>{{mode==='rmi'?'计划编排':'生产工单'}}</strong></article>
      <article><Server/><small>MES 节点</small><strong>{{result?.node||'—'}}</strong></article>
      <article><Workflow/><small>integration-service</small><strong>{{mode==='rmi'?'Java RMI':'SOAP / XML'}}</strong></article>
      <article><Database/><small>浏览器往返</small><strong>{{result?.ms??'—'}} ms</strong></article>
    </div>
    <footer><code>{{mode==='rmi'?'InventoryQuery.query':'GetWorkOrderTrace'}}</code>请求编号 {{result?.traceId||'—'}}</footer>
  </section>
  <section v-if="result && mode==='rmi'">
    <header><h3>库存参考 · {{result.data.rows.length}} 笔</h3><b>{{result.data.serviceInstance}}</b></header>
    <div class="scroll"><table><thead><tr><th>物料</th><th>仓库 / 库位</th><th>批次</th><th>现存</th><th>预留</th><th>可用</th></tr></thead>
    <tbody><tr v-for="r in result.data.rows" :key="r.inventoryId"><td>{{r.materialName}}</td><td>{{r.warehouseCode}} / {{r.locationCode}}</td><td>{{r.batchNo}}</td><td>{{r.onHand}}</td><td>{{r.reserved}}</td><td><b>{{r.available}} {{r.unit}}</b></td></tr></tbody></table></div>
  </section>
  <section v-else-if="result">
    <header><h3>{{order}}</h3><b>完工 {{+result.data.workOrder.completedQuantity}} / {{+result.data.workOrder.plannedQuantity}}</b></header>
    <div class="tiles route"><article v-for="[k,label,no] in [['reports','报工','reportNo'],['inspections','质检','inspectionNo'],['receipts','成品入库','transactionNo']]" :key="k">
      <small>{{label}}</small><strong>{{result.data[k].length}} 笔</strong>
      <code v-for="r in result.data[k]" :key="r[no]">{{r[no]}}</code>
    </article></div>
  </section>
</div>
</template>

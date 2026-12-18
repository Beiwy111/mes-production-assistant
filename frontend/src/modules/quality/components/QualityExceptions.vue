<template>
  <el-dialog model-value :title="sheet ? '质检履历 · '+sheet.header.inspectionNo : '质检异常联查'"
    width="min(1120px,96vw)" top="4vh" append-to-body @close="emit('close')">
    <div v-loading="busy" class="qe">
      <el-alert v-if="error" type="warning" show-icon :closable="false" :title="error" />
      <template v-if="!sheet">
        <form class="qe-filter" @submit.prevent="lookup">
          <label>检验履历<el-input v-model="lookupNo" clearable placeholder="输入完整检验单号" /></label>
          <el-button native-type="submit" :disabled="!lookupNo.trim()">按单号查履历</el-button>
          <span v-if="hits && !hits.length">没有找到该单或历史快照。</span>
          <el-button v-for="h in hits || []" :key="h.id" link type="primary" @click="openSheet(h.id)">{{h.inspectionNo}} · {{h.live?'当前':'历史'}} #{{h.id}}</el-button>
        </form>
        <form class="qe-filter" @submit.prevent="search(1)">
          <label v-if="category!=='FINISHED_PRODUCT'">检验类别<select v-model="f.category"><option value="RAW_MATERIAL">来料</option><option value="SEMI_FINISHED">半成品</option></select></label>
          <label>物料<el-select v-model="f.materialId" aria-label="筛选物料" filterable clearable :teleported="false" placeholder="全部物料">
            <el-option v-for="m in options.materials" :key="m.id" :value="m.id" :label="m.code+' · '+m.name" /></el-select></label>
          <label>来源报工设备<el-select v-model="f.equipmentId" aria-label="筛选设备" filterable clearable :teleported="false" placeholder="全部设备">
            <el-option :value="0" label="未关联设备" /><el-option v-for="e in options.equipment" :key="e.id" :value="e.id" :label="e.code+' · '+e.name" /></el-select></label>
          <label>批次号<el-input v-model="f.batchNo" clearable placeholder="输入完整批次号" /></label>
          <label>登记起日<input v-model="f.from" aria-label="登记起日" type="date" /></label>
          <label>登记止日<input v-model="f.to" aria-label="登记止日" type="date" /></label>
          <el-button type="primary" native-type="submit">查询趋势</el-button>
        </form>
        <template v-if="board">
          <p><strong>{{ board.total }} 条缺陷登记</strong> · {{ board.from }} 至 {{ board.to }}。默认显示最近一次匹配登记及之前 29 天，每条不合格品登记计一次。</p>
          <figure v-if="board.total" class="qe-chart" aria-label="逐日缺陷登记条数">
            <div class="qe-bars"><div v-for="p in points" :key="p[0]" :title="p[0]+' · '+p[1]+' 条'" :style="{height:Math.max(2,100*p[1]/peak)+'%'}" :class="{empty:!p[1]}" /></div>
            <figcaption><span>{{ board.from }}</span><span>单日最高 {{ peak }} 条</span><span>{{ board.to }}</span></figcaption>
          </figure>
          <details v-if="board.types.length"><summary>按日期和缺陷类型查看条数</summary>
            <el-table :data="board.types" size="small" max-height="240"><el-table-column prop="day" label="登记日期"/><el-table-column prop="defectType" label="缺陷类型"/><el-table-column prop="total" label="登记条数"/></el-table>
          </details>
          <el-table :data="board.rows" size="small" border stripe empty-text="所选条件下没有缺陷登记">
            <el-table-column label="不合格品 / 检验单" min-width="156"><template #default="{row}">{{row.defectNo}}<small>{{row.inspectionNo}}</small></template></el-table-column>
            <el-table-column label="物料 / 批次" min-width="154"><template #default="{row}">{{row.materialCode || '未关联'}} {{row.materialName}}<small>{{row.batchNo || '未登记'}}</small></template></el-table-column>
            <el-table-column label="来源设备 / 报工" min-width="145"><template #default="{row}">{{row.equipmentCode || '未关联设备'}}<small>{{row.reportNo}}</small></template></el-table-column>
            <el-table-column prop="defectType" label="缺陷类型"/><el-table-column label="登记数量" width="90"><template #default="{row}">{{row.quantity}} {{row.unit}}</template></el-table-column>
            <el-table-column width="85"><template #default="{row}"><el-button link type="primary" @click="openSheet(row.inspectionId)">查看履历</el-button></template></el-table-column>
          </el-table>
          <el-pagination v-if="board.total>board.pageSize" :current-page="board.page" :page-size="board.pageSize" :total="board.total" layout="prev,pager,next" @current-change="changePage"/>
        </template>
      </template>
      <template v-else>
        <div><el-button size="small" @click="back">返回趋势</el-button></div>
        <el-alert v-if="sheet.header.archived" type="info" :closable="false" title="原检验单已删除，以下为留存的检验轮次和批量回执。" />
        <el-descriptions border :column="3" size="small">
          <el-descriptions-item label="物料">{{sheet.header.materialCode || '未记录'}} {{sheet.header.materialName}}</el-descriptions-item>
          <el-descriptions-item label="批次">{{sheet.header.batchNo || '未登记'}}</el-descriptions-item>
          <el-descriptions-item label="送检批量">{{qty(sheet.header.lotQuantity)}}</el-descriptions-item>
          <el-descriptions-item label="登记抽检数">{{sheet.header.status==='PENDING' && sheet.header.sampleQuantity===0?'待抽检':qty(sheet.header.sampleQuantity)}}</el-descriptions-item>
          <el-descriptions-item label="样本不合格">{{qty(sheet.header.unqualified)}}</el-descriptions-item>
          <el-descriptions-item label="当前判定">{{result(sheet.header.result)}} · {{status(sheet.header.status)}}</el-descriptions-item>
          <el-descriptions-item label="工单">{{sheet.header.workOrderNo || '未关联'}}</el-descriptions-item>
          <el-descriptions-item label="来源报工">{{sheet.header.reportNo || '未关联'}}</el-descriptions-item>
          <el-descriptions-item label="报工设备">{{sheet.header.equipmentCode || '未关联设备'}}</el-descriptions-item>
        </el-descriptions>
        <p><strong>成品放行</strong> · {{sheet.header.archived?'历史记录不能发起入库':!sheet.header.finishedInspection?'本单不属于成品入库检验':sheet.header.status!=='PASSED'?'当前未放行':sheet.header.releaseQuantity>0?'核准 '+qty(sheet.header.releaseQuantity):'批量或抽检依据待核对'}}
          <small v-for="r in sheet.receipts" :key="r.receiptNo">已关联入库流水 {{r.receiptNo}} · {{qty(r.quantity)}}</small></p>
        <h4>返修前后对照</h4>
        <p v-if="!sheet.repairs.length">{{ sheet.traceInstalled?'此单暂无可核对的返修与复检关联。':'请在当前数据库应用质检异常联查迁移。' }}</p>
        <article v-for="(r,index) in sheet.repairs" :key="index" class="qe-repair">
          <strong>{{r.defectNo}}</strong> · {{r.dispatchNo || '质检处置'}} · {{format(r.recordedAt)}} · {{r.actor || '操作人未记录'}}
          <p v-if="r.note">{{r.note}}</p>
          <p>返修前 · <el-button link type="primary" @click="openSheet(r.sourceId)">{{r.sourceNo}}</el-button> · {{comparison(r.beforeId,r.beforeResult,r.beforeSample,r.beforeBad)}}</p>
          <p>返修后 · <el-button v-if="r.targetId" link type="primary" @click="openSheet(r.targetId)">{{r.targetNo}}</el-button> · {{r.afterId?comparison(r.afterId,r.afterResult,r.afterSample,r.afterBad):'暂无已关联的复检结论'}}</p>
        </article>
        <details v-if="sheet.defects.length"><summary>本单不合格品及处置</summary><p v-for="n in sheet.defects" :key="n.defectNo">{{n.defectNo}} · {{n.defectType}} · {{qty(n.quantity)}} · {{methods[n.method] || n.method}} · {{states[n.status] || n.status}}</p></details>
        <h4>历次检验记录</h4>
        <p v-if="!sheet.rounds.length">该历史单没有保存轮次快照，上方显示当前表头。</p>
        <el-table v-else :data="sheet.rounds" size="small" border>
          <el-table-column type="expand"><template #default="{row}"><div class="qe-items">
            <p>{{row.remark || '本轮未登记说明'}}</p><p v-if="!row.items.length">本轮没有检验项目快照。</p>
            <p v-for="(i,n) in row.items" :key="n">{{i.name}} · 标准 {{i.standardValue || '未记录'}} · 实测 {{i.measuredValue || '未记录'}} · {{itemStates[i.result] || i.result}}</p>
          </div></template></el-table-column>
          <el-table-column label="时间 / 轮次号" min-width="155"><template #default="{row}">{{format(row.recordedAt)}}<small>#{{row.id}}</small></template></el-table-column>
          <el-table-column label="记录类型" min-width="116"><template #default="{row}">{{events[row.event] || row.event}}</template></el-table-column>
          <el-table-column label="判定 / 状态" min-width="130"><template #default="{row}">{{result(row.result)}} · {{status(row.status)}}</template></el-table-column>
          <el-table-column label="抽检 / 合格 / 不合格" min-width="120"><template #default="{row}">{{row.event==='OPENED' && sheet.header.category!=='RAW_MATERIAL'?'建单，尚未判定':[row.sampleQuantity,row.qualified,row.unqualified].map(n=>n??'—').join(' / ')}}</template></el-table-column>
          <el-table-column label="操作账号" min-width="92"><template #default="{row}">{{row.actor || '未记录'}}</template></el-table-column>
        </el-table>
      </template>
    </div>
  </el-dialog>
</template>
<script setup>
import {computed,onMounted,onBeforeUnmount,reactive,ref} from 'vue'
import request from '@/utils/request'
const props=defineProps({category:String,initialId:Number}),emit=defineEmits(['close'])
const options=ref({materials:[],equipment:[]}), board=ref(null),sheet=ref(null),error=ref(''),busy=ref(false)
const lookupNo=ref(''),hits=ref(null)
const f=reactive({category:props.category || 'FINISHED_PRODUCT',materialId:null,equipmentId:null,batchNo:'',from:'',to:''})
const events={OPENED:'建单',PRIOR_STATE:'历史表头留存',INITIAL_ITEMS:'初次项目记录',ITEMS_SAVED:'项目更新',ITEMS_RESET:'项目重置',INITIAL_DECISION:'初检判定',DECISION_SAVED:'检验判定',RECHECK_REQUESTED:'申请复检',RECHECK_PASSED:'复检通过',RECHECK_FAILED:'复检不通过',SAMPLING_UPDATED:'抽样登记',HEADER_UPDATED:'表头更新',CLOSED:'关闭',AUTO_CLOSED:'历史自动关闭',DELETED:'删除前留存'}
const methods={PENDING:'待处置',REWORK:'返修',SCRAP:'报废',RECHECK:'复检',ISOLATE:'隔离',CONCESSION:'让步接收',RETURN:'退货'}
const states={PENDING:'待处理',PROCESSING:'处理中',COMPLETED:'已完成'}
const itemStates={PASSED:'通过',FAILED:'不通过',PENDING:'待检',WARNING:'警告'}
const result=v=>({PENDING:'待判定',QUALIFIED:'合格',UNQUALIFIED:'不合格',CONCESSION:'让步接收'}[v] || v || '未记录')
const status=v=>({PENDING:'待检',PASSED:'已通过',FAILED:'未通过',RECHECK_REQUIRED:'待复检',CLOSED:'已关闭'}[v] || v || '未记录')
const format=v=>v?String(v).replace('T',' ').slice(0,19):'未记录'
const qty=v=>v==null?'未记录':v+' '+(sheet.value?.header.unit || '')
const comparison=(id,r,s,b)=>id?'轮次 #'+id+' · '+result(r)+'，抽检 '+(s??'—')+'、不合格 '+(b??'—'):'缺少原判定快照'
const points=computed(()=>Object.entries(board.value?.daily || {}))
const peak=computed(()=>Math.max(1,...points.value.map(p=>p[1])))
let seq=0,applied=null
const post=(path,body={})=>request.post('/mes/quality/exceptions/'+path,body,{silent:true})
async function read(fetch,accept){
  const id=++seq;busy.value=true;error.value=''
  try{const value=await fetch();if(id===seq)accept(value)}catch(e){if(id===seq)error.value=e.message}
  finally{if(id===seq)busy.value=false}
}
function search(page){applied={...f,from:f.from||null,to:f.to||null,materialId:f.materialId||null,equipmentId:f.equipmentId===''?null:f.equipmentId};return changePage(page)}
function changePage(page){return read(()=>post('trend',{...applied,page}),v=>{board.value=v;sheet.value=null})}
function openSheet(id){return read(()=>post(id+'/detail'),v=>{sheet.value=v})}
async function lookup(){
  const no=lookupNo.value.trim()
  if(!no)return
  await read(()=>post('find',{inspectionNo:no}),v=>{hits.value=v})
  if(!error.value && hits.value?.length===1)await openSheet(hits.value[0].id)
}
function back(){sheet.value=null;if(!board.value)search(1)}
onMounted(async()=>{
  try {options.value=await post('options')}catch(e){error.value=e.message;return}
  if(props.initialId)openSheet(props.initialId);else search(1)
})
onBeforeUnmount(()=>seq++)
</script>
<style scoped>
.qe{display:grid;gap:12px}.qe h4,.qe p,.qe figure{margin:0}.qe-filter{display:flex;flex-wrap:wrap;align-items:flex-end;gap:10px}.qe-filter label{display:grid;gap:4px;font-size:13px}.qe-filter .el-select,.qe-filter .el-input{width:172px}.qe-filter select,.qe-filter input[type=date]{height:32px;color:inherit;border:1px solid var(--el-border-color);border-radius:4px;padding:0 6px}.qe small{display:block;color:var(--el-text-color-secondary)}.qe summary{cursor:pointer;color:var(--el-color-primary)}.qe-bars{display:flex;align-items:flex-end;gap:2px;height:66px;border-bottom:1px solid var(--el-border-color)}.qe-bars div{min-width:1px;flex:1;background:var(--el-color-primary)}.qe-bars .empty{background:var(--el-border-color)}.qe-chart figcaption{display:flex;justify-content:space-between;color:var(--el-text-color-secondary);font-size:12px}.qe-repair,.qe-items{border-left:3px solid var(--el-color-primary-light-5);padding:7px 12px}.qe-repair p,.qe-items p{margin-top:4px}
</style>

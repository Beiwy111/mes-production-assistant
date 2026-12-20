<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import { ArrowRight, CheckCircle2, Database, Play, Plus, RefreshCw, Search, Pencil, Trash2 } from 'lucide-vue-next'
import request from '@/utils/request'
import { compareDemo } from './replication.js'

const path = '/training/operations/replication-demo'
const samples = ref({ primary: null, replica: null })
const probe = ref('')
const editKey = ref('')
const quantity = ref(10)
const phase = ref('loading')
const elapsed = ref(null)
const step = ref(0)
const receipt = ref(null)
const change = ref(null)
const readBusy = ref(false)
const readError = ref(false)
const busy = computed(() => readBusy.value || ['loading', 'writing', 'checking'].includes(phase.value))
const sides = [{ key: 'primary', name: '主库' }, { key: 'replica', name: '从库' }]
const labels = {
  loading: '正在读取两库记录', writing: '正在提交主库操作', checking: '主库已提交，正在核对从库',
  pending: '从库尚未确认，可稍后重新核对', empty: '暂无记录',
  unavailable: '从库暂时不可用，未确认同步', invalid: '请检查两库编号与只读配置',
  missing: '主库未找到本条记录', different: '两库记录不一致',
  uncertain: '主库操作未确认，请先重新核对，避免重复提交', failed: '读取失败，请检查验证表和服务状态'
}
const current = computed(() => probe.value || samples.value.primary?.rows[0]?.probeId)
const source = computed(() => samples.value.primary?.rows.find(row => row.probeId === current.value))
const removed = computed(() => change.value?.kind === 'delete')
const editable = computed(() => !!editKey.value && !!source.value && phase.value === 'matched')
const canWrite = computed(() => !busy.value && ['matched', 'empty'].includes(phase.value))
const valid = computed(() => Number.isInteger(quantity.value) && quantity.value > 0 && quantity.value <= 9999)
const status = computed(() => {
  if (phase.value !== 'matched') return labels[phase.value]
  const id = removed.value ? change.value.id : source.value?.id
  const verb = { insert: '新增', update: '修改', delete: '删除' }[change.value?.kind] || '写入'
  if (step.value === 1) return '过程回放 1/3 · 主库' + verb + ' #' + id
  if (step.value === 2) return '过程回放 2/3 · MySQL 通过 Binlog 复制变更'
  if (step.value === 3) return '过程回放 3/3 · 从库已确认' + verb + ' #' + id
  if (removed.value) return '删除已同步 · #' + id + ' GTID 已追平'
  return '已同步 · #' + id
})
const clock = new Intl.DateTimeFormat('zh-CN', {
  hour: '2-digit', minute: '2-digit', second: '2-digit', fractionalSecondDigits: 3, hourCycle: 'h23'
})
const controller = new AbortController()
const { signal } = controller
let timer
let playback

// Only animate verified changes. Replay never sends another SQL statement.
function stopPlayback() {
  clearTimeout(playback)
  step.value = 0
}
function replay() {
  if (phase.value !== 'matched' || step.value || !change.value) return
  function advance() {
    step.value = (step.value + 1) % 4
    if (step.value) playback = setTimeout(advance, 1400)
  }
  advance()
}

async function check(started, attempt = 0) {
  try {
    const pair = await request.get(path, {
      params: { probe: probe.value || undefined, _: Date.now() }, signal, silent: true, timeout: 7000
    })
    if (signal.aborted) return
    samples.value = pair
    const state = compareDemo(pair, probe.value, removed.value)
    if (state === 'pending' && started != null && attempt < 9 && performance.now() - started < 8000) {
      timer = setTimeout(() => check(started, attempt + 1), Math.min(150 * 2 ** attempt, 1000))
      return
    }
    phase.value = state
    if (state === 'matched' && started != null) {
      elapsed.value = Math.round(performance.now() - started)
      replay()
    }
  } catch {
    if (!signal.aborted) phase.value = 'failed'
  }
}

function reload() {
  if (busy.value) return
  stopPlayback()
  phase.value = 'loading'
  elapsed.value = null
  return check()
}

async function read() {
  if (busy.value || !current.value) return
  stopPlayback()
  readBusy.value = true
  readError.value = false
  receipt.value = null
  try {
    receipt.value = await request.get(path + '/read', {
      params: { probe: current.value, _: Date.now() }, signal, silent: true, timeout: 7000
    })
  } catch {
    if (!signal.aborted) readError.value = true
  } finally {
    readBusy.value = false
  }
}

async function write(kind) {
  if (!canWrite.value || (kind !== 'insert' && !editable.value)) return
  if (kind !== 'delete' && !valid.value) return
  const previous = source.value
  if (kind === 'delete') {
    try {
      await ElMessageBox.confirm('只删除本轮同步验证记录 #' + previous.id + '（数量 ' + previous.quantity + '），不会改动业务数据。',
        '确认删除同步验证记录', { confirmButtonText: '确认删除', cancelButtonText: '取消', type: 'warning' })
    } catch { return }
    if (signal.aborted || !editable.value || previous !== source.value) return
  }
  stopPlayback()
  phase.value = 'writing'
  receipt.value = null
  readError.value = false
  elapsed.value = null
  const started = performance.now()
  try {
    const options = { signal, silent: true, timeout: 9000 }
    const result = kind === 'insert'
      ? await request.post(path, null, { ...options, params: { quantity: quantity.value } })
      : await request.post(path + '/' + kind, {
          probeId: probe.value, editKey: editKey.value, expected: previous.quantity,
          quantity: kind === 'update' ? quantity.value : null
        }, options)
    if (signal.aborted) return
    probe.value = result.probeId
    editKey.value = kind === 'delete' ? '' : result.editKey
    samples.value = { ...samples.value, primary: result.primary }
    receipt.value = result.execution
    const id = kind === 'delete' ? previous.id : source.value.id
    const detail = kind === 'update' ? previous.quantity + ' → ' + source.value.quantity :
      kind === 'insert' ? '新增数量 ' + source.value.quantity : '已删除，原数量 ' + previous.quantity
    change.value = { kind, id, detail }
    phase.value = 'checking'
    await check(started)
  } catch {
    if (!signal.aborted) phase.value = 'uncertain'
  }
}

const isRead = computed(() => receipt.value?.sql.startsWith('SELECT'))
const outcome = computed(() => {
  const r = receipt.value
  if (!r) return ''
  if (isRead.value) return r.rowCount ? '查到 #' + r.id + ' · 数量 ' + (r.quantity ?? '未设置') : '返回 0 行'
  return '#' + change.value.id + ' · ' + change.value.detail + ' · 影响 ' + r.rowCount + ' 行'
})
onMounted(() => check())
onUnmounted(() => { clearTimeout(timer); stopPlayback(); controller.abort() })
</script>

<template>
  <section class="sync-demo" :data-phase="phase">
    <div class="sync-toolbar">
      <header>
        <h3>主从同步</h3>
        <div class="tools">
          <el-button v-if="phase === 'matched' && change" :disabled="!!step || busy" @click="replay"><Play />回放过程</el-button>
          <el-button :disabled="busy" @click="reload"><RefreshCw />{{ probe ? '重新核对' : '刷新记录' }}</el-button>
        </div>
      </header>
      <div class="actions">
        <label>数量 <el-input-number v-model="quantity" aria-label="验证数量" :precision="0" :min="1" :max="9999" /></label>
        <div class="tools">
          <el-button type="primary" :disabled="!canWrite || !valid" @click="write('insert')"><Plus />新增</el-button>
          <el-button type="primary" plain :disabled="!editable || busy || !valid || quantity === source?.quantity" @click="write('update')"><Pencil />修改</el-button>
          <el-button type="success" plain :loading="readBusy" :disabled="busy || !current" @click="read"><Search />查询</el-button>
          <el-button type="danger" plain :disabled="!editable || busy" @click="write('delete')"><Trash2 />删除</el-button>
        </div>
      </div>
    </div>
    <div class="pipeline" :data-step="step">
      <template v-for="side in sides" :key="side.key">
        <div v-if="side.key === 'replica'" class="transfer">
          <b>{{ isRead && !step ? 'SELECT' : 'Binlog' }}</b>
          <div v-if="!isRead || step" class="track"><i></i><ArrowRight :size="17" /></div>
        </div>
        <article :class="side.key">
          <div class="caption">
            <Database :size="17" />
            <b>{{ side.name }} {{ samples[side.key]?.serverId }}</b>
            <span v-if="samples[side.key]">{{ samples[side.key].readOnly ? '只读' : '可写' }}</span>
          </div>
          <table>
            <thead><tr><th>编号</th><th>数量</th><th>校验码</th><th>更新时间</th></tr></thead>
            <tbody>
              <tr v-for="row in samples[side.key]?.rows" :key="row.probeId" :class="{ current: row.probeId === current }">
                <td>#{{ row.id }}</td><td>{{ row.quantity ?? '—' }}</td>
                <td :title="row.probeId">{{ row.probeId.slice(0, 8).toUpperCase() }}</td>
                <td :title="row.writtenAt">{{ clock.format(new Date(row.writtenAt)) }}</td>
              </tr>
              <tr v-if="!samples[side.key]?.rows.length"><td colspan="4" class="blank">
                {{ samples[side.key] ? '暂无同步验证记录' : busy ? '读取中…' : '未获取到记录' }}
              </td></tr>
            </tbody>
          </table>
        </article>
      </template>
    </div>
    <div v-if="receipt" class="statement" aria-live="polite">
      <div class="meta">
        <b :class="{ success: isRead }">{{ isRead ? '读 · 从库' : '写 · 主库' }} {{ receipt.serverId }}</b>
        <span>{{ clock.format(new Date(receipt.executedAt)) }}</span>
        <span>SQL 执行 {{ receipt.durationMs.toFixed(3) }} ms</span>
        <strong>{{ outcome }}</strong>
      </div>
      <code>{{ receipt.sql }}</code>
      <div class="bindings"><span>参数</span><code>{{ receipt.parameters.join('  ·  ') }}</code></div>
    </div>
    <p v-else-if="readError" class="placeholder problem" role="alert">从库查询失败，未切换到主库</p>
    <p v-else-if="readBusy" class="placeholder" role="status">查询中…</p>
    <footer role="status" aria-live="polite">
      <b :class="{ success: phase === 'matched', problem: !busy && !['matched','empty'].includes(phase) }">
        <CheckCircle2 v-if="phase === 'matched'" :size="16" />{{ status }}
      </b>
      <span v-if="elapsed != null">写入至核对 {{ elapsed }} ms（含网络）</span>
    </footer>
  </section>
</template>

<style scoped>
.sync-demo { container-type:inline-size; margin-bottom:16px; }
header, footer, .caption, .tools, footer b { display:flex; align-items:center; gap:8px; flex-wrap:wrap; }
header, footer { padding:12px 20px; justify-content:space-between; }
h3, p { margin:0; }
p, footer span, .transfer { font-size:13px; color:var(--muted); }
.tools :deep(svg) { width:15px; height:15px; margin-right:5px; }
.tools .el-button + .el-button { margin-left:0; }
.pipeline { display:grid; grid-template-columns:minmax(0,1fr) 14% minmax(0,1fr); align-items:center;
  padding:0 20px; }
article { align-self:stretch; background:white; border:1px solid var(--line); border-radius:6px; overflow:hidden; }
.primary { --accent:var(--blue); --fill:#f0f4ff; }
.replica { --accent:var(--green); --fill:#edf9f6; }
.caption { padding:10px 14px; color:var(--ink); border-bottom:1px solid var(--line); }
.caption svg, .caption span { color:var(--accent); }
.caption span { margin-left:auto; border-radius:5px; background:var(--fill); padding:1px 8px; font-size:12px; }
table { width:100%; border-collapse:collapse; text-align:left; font-variant-numeric:tabular-nums; font-size:13px; }
th, td { padding:7px 12px; }
tbody tr + tr { border-top:1px solid #eff2f7; }
th { color:var(--muted); background:var(--surface); }
.blank { color:var(--muted); text-align:center; height:50px; }
.current { background:var(--fill); color:var(--accent); font-weight:500; }
.transfer { text-align:center; padding:0 10%; }
.track { background:#93b4d6; height:1px; position:relative; margin:8px 0; }
.track svg { position:absolute; right:-3px; top:-7.5px; color:#719ac0; }
footer { font-size:13px; color:var(--muted); }
.success { color:var(--green); }
.problem { color:#a1500d; }
[data-step="1"] .primary, [data-step="3"] .replica { border-color:var(--accent); }
[data-step="1"] .primary .current, [data-step="3"] .replica .current { box-shadow: inset 3px 0 var(--accent); }
[data-step="2"] .transfer { color:var(--blue); font-weight:500; }
@media (prefers-reduced-motion: no-preference) {
  [data-step="2"] .track i, [data-phase="checking"] .track i { position:absolute; width:9px; height:9px; background:var(--blue);
    box-shadow:0 0 0 5px #2563ce20; border-radius:50%; top:-4px; animation:travel 1.35s ease-in-out both; }
  [data-phase="checking"] .track i { animation-iteration-count:infinite; }
  @keyframes travel { 0% { left:0; opacity:0; } 20%,80% { opacity:1; } 100% { left:95%; opacity:0; } }
}
@media (max-width:1050px) { td, th { padding-inline:6px; } .pipeline { padding:10px; } }
@container (max-width:660px) {
  .pipeline { grid-template-columns:minmax(0,1fr); }
  .transfer { display:flex; align-items:center; justify-content:center; gap:12px; padding:10px 0; }
  .track { width:26px; transform:rotate(90deg); margin:8px; }
  header, footer { padding:12px; }
}
@container (max-width:310px) {
  .tools, .tools .el-button { width:100%; min-width:0; }
  .tools .el-button { padding:4px; font-size:12px; }
  .tools :deep(svg) { display:none; }
  .caption, .transfer { padding:6px; gap:4px; flex-wrap:wrap; }
  .caption span { padding:1px 3px; }
  thead { display:none; }
  tr { display:grid; grid-template-columns:auto 1fr; align-items:center; border-top:1px solid var(--line); }
  td { padding:3px 4px; font-size:12px; }
  td:nth-child(n+3) { grid-column:1 / -1; }
  td:nth-child(2) { text-align:right; }
  .transfer { display:grid; justify-items:center; }
}
.actions, .actions label, .meta { display:flex; align-items:center; flex-wrap:wrap; gap:10px; }
.actions { padding:0 20px 16px; }
.actions :deep(.el-input-number) { width:124px; }
.actions :deep(.el-input-number__increase), .actions :deep(.el-input-number__decrease) { background:var(--surface); color:var(--muted); }
.actions label, .bindings, .meta { color:var(--muted); font-size:13px; }
.statement, .placeholder { padding:14px 20px; margin-top:16px; border-block:1px solid var(--line); background:var(--surface); }
.meta { gap:8px 18px; font-variant-numeric:tabular-nums; }
.meta b { color:var(--blue); }
.meta b.success { color:var(--green); }
.meta strong { color:var(--ink); margin-left:auto; }
.statement code { font:13px/1.6 Consolas,monospace; overflow-wrap:anywhere; }
.statement > code { display:block; margin:9px 0 5px; color:#233c71; white-space:pre-wrap; }
.bindings span { margin-right:12px; }
@container (min-width:930px) {
  .sync-toolbar { display:flex; align-items:center; padding:16px 20px; gap:24px; }
  .sync-toolbar header { display:contents; }
  .sync-toolbar header .tools { order:1; margin-left:auto; }
  .actions { padding:0; }
}
@container (max-width:810px) {
  td, th { padding-inline:5px; }
  .actions, .statement, .placeholder { padding-inline:10px; }
}
@container (max-width:360px) {
  .tools { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); width:100%; }
  header .tools { grid-template-columns:minmax(0,1fr); }
  .tools .el-button { padding:4px; min-width:0; width:100%; }
  .actions :deep(.el-input-number) { max-width:100%; }
}
</style>

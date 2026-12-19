<template>
  <div class="command-scene">
    <div ref="host" class="command-scene__canvas" :aria-label="mode === 'factory' ? '可旋转的显示器工厂流水线' : '可旋转的中国业务分布地球'" />
    <div v-if="error" class="command-scene__error" role="status"><span>{{ error }}</span><button @click="emit('fallback')">切换中国地图</button></div>
  </div>
</template>

<script setup>
import { ref, watch, onMounted, onBeforeUnmount } from 'vue'
import { createCanvasGlobe } from '../scene/canvasGlobe'
import { loadChina, sceneKey } from '../scene/commandCenterModel.mjs'
const props=defineProps({mode:String,paused:Boolean,lightweight:Boolean,cities:{type:Array,default:()=>[]},workshops:{type:Array,default:()=>[]},selectedCode:String,origin:Object})
const emit=defineEmits(['select','fallback','degrade'])
const host=ref(null),error=ref('')
let runtime=null,generation=0
async function render() {
  if (props.lightweight && props.mode==='globe' && runtime?.update) {
    runtime.update(props)
    return
  }
  const token=++generation
  runtime?.dispose();runtime=null;error.value=''
  const { mode, lightweight } = props
  function failed(message) {
    if (token!==generation) return
    if (!lightweight) emit('degrade')
    else error.value=message
  }
  try {
    let builder=createCanvasGlobe, china
    if (mode==='factory') {
      builder=(await import('../scene/factoryScene')).createFactoryScene
    } else if (!lightweight) {
      const [module,geo]=await Promise.all([import('../scene/globeScene'),loadChina()])
      builder=module.createGlobeScene
      china=geo
    } else {
      china=await loadChina().catch(() => null)
    }
    if(token!==generation || !host.value)return
    runtime=builder(host.value,{china,lightweight,cities:props.cities,workshops:props.workshops,selectedCode:props.selectedCode,origin:props.origin},selection=>emit('select',selection),failed)
    runtime.setPaused?.(props.paused)
  } catch(e) {
    if(token!==generation)return
    console.warn('大屏场景加载失败',mode,e)
    host.value?.replaceChildren()
    failed('场景加载失败，仍可查看中国业务地图。')
  }
}
onMounted(render)
watch([() => sceneKey(props), () => props.lightweight], render)
watch(()=>props.paused,value=>runtime?.setPaused?.(value))
defineExpose({reset:()=>runtime?.reset()})
onBeforeUnmount(()=>{generation++;runtime?.dispose()})
</script>

<style scoped>
.command-scene,.command-scene__canvas{position:absolute;inset:0}.command-scene__canvas{cursor:grab}.command-scene__canvas:active{cursor:grabbing}.command-scene__canvas :deep(canvas){display:block;width:100%;height:100%}.command-scene__tools{position:absolute;bottom:12px;left:18px;right:18px;display:flex;align-items:center;justify-content:space-between;color:#5d8d9e;font-size:11px;pointer-events:none}.command-scene button{border:1px solid #2a4d60;background:#102636;color:#a6d1df;border-radius:3px;padding:5px 10px;cursor:pointer;pointer-events:auto}.command-scene__error{position:absolute;inset:0;display:flex;flex-direction:column;justify-content:center;align-items:center;gap:16px;color:#c2d9e3;font-size:13px}
</style>

// A fresh HTTP snapshot has new object identities even when no map marker moved.
// Only fields used by the active scene should invalidate its WebGL resources.
export function sceneKey({ mode, cities, selectedCode, origin, workshops }) {
  if (mode === 'factory') return JSON.stringify([mode, workshops])
  const point = city => city && [city.code, city.longitude, city.latitude]
  return JSON.stringify([mode, selectedCode, point(origin),
    cities.map(city => [point(city), city.name, city.orderCount])])
}

export function buildConnections(cities = [], selectedCode = '', origin = null) {
  const located = cities.filter(c => Number.isFinite(+c.longitude) && Number.isFinite(+c.latitude))
  const source = origin || located.find(c => c.code === selectedCode) || [...located].sort((a,b)=>(b.orderCount||0)-(a.orderCount||0))[0]
  if (!source) return []
  return located.filter(c => c.code !== source.code && (c.longitude !== source.longitude || c.latitude !== source.latitude))
    .map(to => ({ from: source, to, kind: origin ? 'distribution' : 'coverage' }))
}

export function selectedOrders(cities = [], code = '', all = []) {
  return cities.find(c => c.code === code)?.recentOrders || all
}

export function summarizeStages(workshops = []) {
  const stages = new Map()
  for (const ws of workshops) {
    if (!ws.parentStepKey) continue
    if (!stages.has(ws.parentStepKey)) stages.set(ws.parentStepKey, {
      key: ws.parentStepKey, name: ws.parentStepName, plannedQty: 0, completedQty: 0, running: 0, fault: 0, total: 0, workshops: [],
    })
    const stage = stages.get(ws.parentStepKey)
    for (const key of ['plannedQty', 'completedQty', 'running', 'fault', 'total']) stage[key] += Number(ws[key]) || 0
    stage.workshops.push(ws)
  }
  return [...stages.values()].map(s => ({ ...s, progress: s.plannedQty ? Math.min(100, Math.round(s.completedQty / s.plannedQty * 100)) : 0 }))
}

export function workshopSelectionDetails(workshops = [], selection = null) {
  if (!selection) return null
  if (selection.type === 'workshop') return workshops.find(w => w.key === selection.key) || null
  const stage=summarizeStages(workshops).find(s => s.key === selection.key)
  return stage ? { ...stage, isRunning: stage.workshops.some(w=>w.isRunning), status:stage.fault?'abnormal':'normal' } : null
}

let geography
export async function loadChina() {
  if (!geography) geography = fetch('/command-center/china.json').then(r => {
    if (!r.ok) throw new Error('地图资源加载失败')
    return r.json()
  }).catch(e => { geography = null; throw e })
  return geography
}

// Shared DataV province edges cancel, leaving the national outline in exactly
// the same coordinate system as the province mesh (including Taiwan and Hainan).
export function nationalRings(polygons) {
  const edges = new Map(), adjacency = new Map()
  const key = point => `${point[0].toFixed(5)},${point[1].toFixed(5)}`
  for (const polygon of polygons) {
    const ring = polygon[0]
    for (let i = 1; i < ring.length; i++) {
      const a = ring[i - 1], b = ring[i], ka = key(a), kb = key(b)
      if (ka === kb) continue
      const id = ka < kb ? `${ka}|${kb}` : `${kb}|${ka}`
      if (edges.has(id)) edges.get(id).count++
      else edges.set(id, { a, b, ka, kb, count: 1, used: false })
    }
  }
  for (const edge of edges.values()) {
    if (edge.count !== 1) continue
    for (const vertex of [edge.ka, edge.kb]) {
      if (!adjacency.has(vertex)) adjacency.set(vertex, [])
      adjacency.get(vertex).push(edge)
    }
  }
  const rings = []
  for (const first of edges.values()) {
    if (first.count !== 1 || first.used) continue
    first.used = true
    const points = [first.a, first.b]
    let current = first.kb
    while (current !== first.ka) {
      const edge = adjacency.get(current)?.find(item => !item.used)
      if (!edge) break
      edge.used = true
      const forwards = edge.ka === current
      points.push(forwards ? edge.b : edge.a)
      current = forwards ? edge.kb : edge.ka
    }
    if (points.length >= 8) rings.push({ points, closed: current === first.ka })
  }
  return rings
}

// Keep both globe renderers aligned on the project's local boundary data.
const outlines = new WeakMap()
export function chinaOutline(china) {
  if (!china) return []
  if (!outlines.has(china)) {
    const polygons = china.features.filter(f => f.geometry && f.properties?.name)
      .flatMap(({geometry:g}) => g.type === 'MultiPolygon' ? g.coordinates : [g.coordinates])
    outlines.set(china, nationalRings(polygons))
  }
  return outlines.get(china)
}

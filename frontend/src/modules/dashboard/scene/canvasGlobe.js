import { buildConnections, chinaOutline } from './commandCenterModel.mjs'

const DEG = Math.PI / 180
const clamp = (x, min, max) => Math.max(min, Math.min(x, max))

// Inverse orthographic projection. Repaint only on input, never on a timer.
function terrain(image) {
  const surface = document.createElement('canvas')
  surface.width = 1440
  surface.height = 720
  const ctx = surface.getContext('2d', { willReadFrequently: true })
  ctx.drawImage(image, 0, 0, 1440, 720)
  const pixels = new Uint32Array(ctx.getImageData(0, 0, 1440, 720).data.buffer)
  let previous
  return (lon, lat, size) => {
    if (previous?.lon === lon && previous.lat === lat && previous.size === size) return surface
    previous = { lon, lat, size }
    surface.width = surface.height = size
    const frame = ctx.createImageData(size, size)
    const out = new Uint32Array(frame.data.buffer)
    const sin = Math.sin(lat), cos = Math.cos(lat)
    for (let row = 0; row < size; row++) {
      const y = 1 - (2 * row + 1) / size
      for (let col = 0; col < size; col++) {
        const x = (2 * col + 1) / size - 1
        const z2 = 1 - x * x - y * y
        if (z2 <= 0) continue
        const z = Math.sqrt(z2)
        const u = (lon + Math.atan2(x, z * cos - y * sin)) / DEG
        const v = Math.asin(y * cos + z * sin) / DEG
        const index = clamp(Math.floor((90 - v) * 4), 0, 719) * 1440 + Math.floor(((u + 540) % 360) * 4)
        out[row * size + col] = pixels[index]
      }
    }
    ctx.putImageData(frame, 0, 0)
    return surface
  }
}

export function createCanvasGlobe(host, data, select, onError) {
  const canvas = document.createElement('canvas')
  canvas.width = 1120
  canvas.height = 1080
  canvas.style.cssText = 'position:absolute;right:0;bottom:0;width:1120px;height:1080px;touch-action:none'
  canvas.setAttribute('aria-label', '业务分布地球，拖动旋转，点击城市查看订单')
  host.appendChild(canvas)
  const ctx = canvas.getContext('2d')
  const outline = chinaOutline(data.china)
  let cities, arcs, selected, hover, lon, lat, zoom, drag, frame, paintTerrain, markers = []
  function update({cities: next, selectedCode, origin}) {
    cities = next.filter(c => c.latitude != null && c.longitude != null && Number.isFinite(+c.latitude) && Number.isFinite(+c.longitude))
    selected = selectedCode
    arcs = buildConnections(cities, selectedCode, origin)
    invalidate()
  }
  const image = new Image()
  image.onload = () => { paintTerrain = terrain(image); invalidate() }
  image.onerror = () => onError('地球底图加载失败，请检查本地资源。')
  image.src = '/command-center/earth-day.jpg'

  function draw() {
    frame = 0
    const r = zoom * 494
    const sin = Math.sin(lat), cos = Math.cos(lat)
    function project(city) {
      const a = city.longitude * DEG - lon, b = city.latitude * DEG
      const z = Math.cos(b) * Math.cos(a)
      if (sin * Math.sin(b) + cos * z <= 0) return null
      return { x: 560 + r * Math.cos(b) * Math.sin(a), y: 520 - r * (cos * Math.sin(b) - sin * z) }
    }
    ctx.clearRect(0, 0, canvas.width, canvas.height)
    if (!paintTerrain) return
    const globe = paintTerrain(lon, lat, drag ? 320 : 800)
    ctx.save()
    ctx.beginPath()
    ctx.arc(560, 520, r, 0, Math.PI * 2)
    ctx.strokeStyle = '#88ddff'
    ctx.lineWidth = 3
    ctx.shadowBlur = 36
    ctx.shadowColor = '#49bfff'
    ctx.stroke()
    ctx.restore()
    ctx.drawImage(globe, 560-r, 520-r, r*2, r*2)
    const shade = ctx.createRadialGradient(560,520,0,560,520,r)
    shade.addColorStop(0, '#06254040')
    shade.addColorStop(.9, '#0216279a')
    shade.addColorStop(1, '#45b9eb80')
    ctx.fillStyle = shade
    ctx.fill()
    // Break the path at the horizon to avoid drawing across the far hemisphere.
    ctx.save()
    ctx.beginPath()
    for (const {points} of outline) {
      let visible = false
      for (const [longitude,latitude] of points) {
        const point = project({longitude,latitude})
        if (point) {
          if (visible) ctx.lineTo(point.x, point.y)
          else ctx.moveTo(point.x, point.y)
        }
        visible = Boolean(point)
      }
    }
    ctx.lineJoin = 'round'
    ctx.lineWidth = 6
    ctx.strokeStyle = '#482f00bb'
    ctx.stroke()
    ctx.lineWidth = 3.5
    ctx.strokeStyle = '#ffcd38'
    ctx.stroke()
    ctx.restore()
    ctx.lineWidth = 2
    ctx.strokeStyle = '#ffe5ac'
    for (const {from,to} of arcs) {
      const a = project(from), b = project(to)
      if (!a || !b) continue
      ctx.beginPath()
      ctx.moveTo(a.x, a.y)
      ctx.quadraticCurveTo((a.x+b.x)/2, Math.min(a.y,b.y)-45, b.x, b.y)
      ctx.stroke()
    }
    markers = []
    ctx.font = 'bold 21px "Microsoft YaHei", sans-serif'
    for (const city of cities) {
      const point = project(city)
      if (!point) continue
      const {x,y} = point
      markers.push({ x, y, code: city.code, name: city.name, count: city.orderCount })
      const active = city.code === selected || city.code === hover
      ctx.fillStyle = active ? '#ffbd57' : '#7af7ff'
      ctx.beginPath()
      ctx.arc(x, y, active ? 10 : 6, 0, Math.PI * 2)
      ctx.fill()
    }
    const labels = []
    for (const {x,y,name,code,count} of markers.sort((a,b) => Number(b.code=== (hover||selected)) - Number(a.code=== (hover||selected)) || b.count-a.count)) {
      const active = code === (hover||selected)
      const text = active ? `${name} · ${count || 0} 单` : name
      const width = ctx.measureText(text).width
      const left = x+15+width > canvas.width ? x-15-width : x+15
      if (!active && (labels.length >= 7 || labels.some(l => Math.abs(l.y-y)<32 && left<l.right && left+width>l.left)
        || markers.some(m => m.x>left-9 && m.x<left+width+9 && Math.abs(m.y-y+7)<19))) continue
      labels.push({left:left-10,right:left+width+10,y})
      ctx.fillStyle = active ? '#ffdb91' : '#afeaff'
      ctx.strokeStyle = '#041b2e'
      ctx.lineWidth = 5
      ctx.strokeText(text, left, y)
      ctx.fillText(text, left, y)
    }
  }
  function nearest(p) {
    let closest, distance = 18
    for (const m of markers) {
      const d = Math.hypot(p.x-m.x,p.y-m.y)
      if (d < distance) { closest=m; distance=d }
    }
    return closest?.code
  }
  function invalidate() { if (!frame) frame = requestAnimationFrame(draw) }
  function reset() { lon = 110 * DEG; lat = 19 * DEG; zoom = 1; invalidate() }
  function position(e) {
    const box = canvas.getBoundingClientRect()
    return { x:(e.clientX-box.left)*canvas.width/box.width, y:(e.clientY-box.top)*canvas.height/box.height }
  }
  canvas.onpointerdown = e => {
    canvas.setPointerCapture(e.pointerId)
    drag = { ...position(e), lon, lat }
  }
  canvas.onpointermove = e => {
    const p = position(e)
    if (!drag) {
      const code = nearest(p)
      if (hover !== code) { hover=code; canvas.style.cursor=code?'pointer':''; invalidate() }
      return
    }
    lon = (drag.lon - (p.x - drag.x)/(494*zoom)) % (2*Math.PI)
    lat = clamp(drag.lat + (p.y - drag.y)/(494*zoom), -Math.PI/2, Math.PI/2)
    invalidate()
  }
  canvas.onpointerup = e => {
    const p = position(e)
    if (drag && Math.hypot(p.x-drag.x,p.y-drag.y) < 8) {
      const code = nearest(p)
      if (code) select({type:'city',code})
    }
  }
  canvas.onlostpointercapture = () => { drag = null; invalidate() }
  canvas.onpointerleave = () => { hover = null; canvas.style.cursor=''; invalidate() }
  canvas.onwheel = e => {
    e.preventDefault()
    zoom = clamp(zoom * Math.exp(-e.deltaY * .001), .65, 3)
    invalidate()
  }
  update(data)
  reset()
  return { update, reset, dispose() {
    image.onload = image.onerror = null
    cancelAnimationFrame(frame)
    canvas.remove()
  } }
}

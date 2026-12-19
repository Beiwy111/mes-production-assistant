import { Matrix4, Vector3 } from 'three'

// The plant consists of axis-aligned unit boxes and billboard labels.
// Project the same meshes and camera used for picking, without a WebGL context.
const corners = Array.from({length: 8}, (_, i) =>
  new Vector3((i & 1) - .5, ((i >> 1) & 1) - .5, (i >> 2) - .5))
const faces = [
  [0,4,6,2], [1,3,7,5], [0,1,5,4], [2,6,7,3], [0,2,3,1], [4,5,7,6],
]
const light = [.65, .85, .55, 1.45, .75, 1]

export function createCanvasFactory() {
  const domElement = document.createElement('canvas')
  const ctx = domElement.getContext('2d')
  const view = new Matrix4(), transform = new Matrix4()
  const vertices = corners.map(() => new Vector3())
  const palette = new Map()
  function render(scene, camera) {
    const w = domElement.width, h = domElement.height
    ctx.clearRect(0,0,w,h)
    scene.updateMatrixWorld()
    camera.updateMatrixWorld()
    view.multiplyMatrices(camera.projectionMatrix, camera.matrixWorldInverse)
    const boxes = [], labels = []
    scene.traverseVisible(obj => {
      if (!obj.isSprite && (!obj.isMesh || obj.material.opacity === 0)) return
      const center = new Vector3().setFromMatrixPosition(obj.matrixWorld)
      const floor = center.y < .1
      center.applyMatrix4(view)
      if (center.z < -1 || center.z > 1) return
      if (obj.isSprite) labels.push({obj, center, depth: -new Vector3().setFromMatrixPosition(obj.matrixWorld).applyMatrix4(camera.matrixWorldInverse).z})
      else boxes.push({obj, depth: center.z + (floor ? 1 + obj.scale.x/100 : 0)})
    })
    boxes.sort((a,b) => b.depth-a.depth)
    for (const {obj} of boxes) {
      transform.multiplyMatrices(view, obj.matrixWorld)
      vertices.forEach((v,i) => {
        v.copy(corners[i]).applyMatrix4(transform)
        v.x = (1+v.x)*w/2
        v.y = (1-v.y)*h/2
      })
      const color = obj.material.color
      if (!palette.has(color)) palette.set(color, light.map(l => color.clone().multiplyScalar(l).getStyle()))
      const colors = palette.get(color)
      faces.forEach(([a,b,c,d], i) => {
        const p = vertices[a], q = vertices[b], r = vertices[c], s = vertices[d]
        if ((q.x-p.x)*(r.y-p.y) >= (q.y-p.y)*(r.x-p.x)) return
        ctx.fillStyle = colors[i]
        ctx.beginPath()
        ctx.moveTo(p.x,p.y)
        ctx.lineTo(q.x,q.y)
        ctx.lineTo(r.x,r.y)
        ctx.lineTo(s.x,s.y)
        ctx.fill()
      })
    }
    for (const {obj,center,depth} of labels) {
      const scale = h * camera.projectionMatrix.elements[5] * .5 / depth
      const width = obj.scale.x*scale, height = obj.scale.y*scale
      ctx.drawImage(obj.material.map.image, ((1+center.x)*w-width)/2, ((1-center.y)*h-height)/2, width, height)
    }
  }
  return { domElement, render, setSize(width,height) { domElement.width=width; domElement.height=height } }
}

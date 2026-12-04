<script setup lang="ts">
/**
 * 零外部依赖的 OpenStreetMap 可视化地理围栏选点器（兼容离线/内网网格降级）。
 *
 * 解决痛点：教室有线台式机无 GPS 时只能被迫关闭位置校验，或纯数字经纬度无法判断圆心偏离。
 * 能力：
 * 1. 基于 Web Mercator 投影加载 OSM 256×256 街景瓦片（断网/内网自动静默隐藏瓦片，保留比例尺坐标网格）；
 * 2. 按真实地面米数绘制圆心与 radiusM 覆盖圈；
 * 3. 支持鼠标点击地图选点、按住拖拽平移视野、滚轮/按钮缩放，以及手动微调经纬度。
 */
import { computed, reactive, ref } from 'vue'

const props = defineProps<{
  lat: number | null
  lng: number | null
  radiusM: number
}>()

const emit = defineEmits<{
  (e: 'pick', point: { lat: number; lng: number }): void
}>()

const VIEW_W = 500
const VIEW_H = 240
const TILE = 256
// 默认视野中心：已有锚点优先，否则落在高校常见中心（北京海淀学院路一带），点一下即可落锚
const DEFAULT_CENTER = { lat: 39.9928, lng: 116.3376 }

const zoom = ref(16)
const panCenter = reactive({
  lat: props.lat ?? DEFAULT_CENTER.lat,
  lng: props.lng ?? DEFAULT_CENTER.lng
})

const viewCenter = computed(() => {
  if (dragging.active) return { lat: panCenter.lat, lng: panCenter.lng }
  if (props.lat != null && props.lng != null && !hasPanned.value) {
    return { lat: props.lat, lng: props.lng }
  }
  return { lat: panCenter.lat, lng: panCenter.lng }
})

const hasPanned = ref(false)
const failedTiles = reactive(new Set<string>())

function project(lat: number, lng: number, z: number) {
  const scale = TILE * 2 ** z
  const x = ((lng + 180) / 360) * scale
  const sin = Math.sin((Math.max(-85.05, Math.min(85.05, lat)) * Math.PI) / 180)
  const y = (0.5 - Math.log((1 + sin) / (1 - sin)) / (4 * Math.PI)) * scale
  return { x, y }
}

function unproject(x: number, y: number, z: number) {
  const scale = TILE * 2 ** z
  const lng = (x / scale) * 360 - 180
  const n = Math.PI - (2 * Math.PI * y) / scale
  const lat = (180 / Math.PI) * Math.atan(0.5 * (Math.exp(n) - Math.exp(-n)))
  return {
    lat: Math.max(-85, Math.min(85, Number(lat.toFixed(6)))),
    lng: Math.max(-180, Math.min(180, Number(lng.toFixed(6))))
  }
}

const centerPx = computed(() => project(viewCenter.value.lat, viewCenter.value.lng, zoom.value))

const tiles = computed(() => {
  const z = zoom.value
  const maxTile = 2 ** z
  const topLeftX = centerPx.value.x - VIEW_W / 2
  const topLeftY = centerPx.value.y - VIEW_H / 2
  const tx0 = Math.floor(topLeftX / TILE)
  const ty0 = Math.floor(topLeftY / TILE)
  const tx1 = Math.floor((topLeftX + VIEW_W) / TILE)
  const ty1 = Math.floor((topLeftY + VIEW_H) / TILE)
  const list: { key: string; url: string; left: number; top: number }[] = []
  for (let tx = tx0; tx <= tx1; tx++) {
    for (let ty = ty0; ty <= ty1; ty++) {
      if (ty < 0 || ty >= maxTile) continue
      const wrappedX = ((tx % maxTile) + maxTile) % maxTile
      const key = `${z}/${wrappedX}/${ty}`
      if (failedTiles.has(key)) continue
      list.push({
        key,
        url: `https://tile.openstreetmap.org/${key}.png`,
        left: tx * TILE - topLeftX,
        top: ty * TILE - topLeftY
      })
    }
  }
  return list
})

const markerPos = computed(() => {
  if (props.lat == null || props.lng == null) return null
  const p = project(props.lat, props.lng, zoom.value)
  return {
    x: p.x - (centerPx.value.x - VIEW_W / 2),
    y: p.y - (centerPx.value.y - VIEW_H / 2)
  }
})

/** 真实地面米 → 当前缩放级别像素半径 */
const radiusPx = computed(() => {
  const lat = props.lat ?? viewCenter.value.lat
  const metersPerPx = (156543.03392 * Math.cos((lat * Math.PI) / 180)) / 2 ** zoom.value
  return Math.max(6, props.radiusM / Math.max(0.05, metersPerPx))
})

/* ---------------- 拖拽平移 & 点击落点 ---------------- */

const mapRef = ref<HTMLElement | null>(null)
const dragging = reactive({
  active: false,
  moved: false,
  startX: 0,
  startY: 0,
  basePxX: 0,
  basePxY: 0
})

function onPointerDown(e: PointerEvent) {
  if (e.button !== 0) return
  const cur = centerPx.value
  dragging.active = true
  dragging.moved = false
  dragging.startX = e.clientX
  dragging.startY = e.clientY
  dragging.basePxX = cur.x
  dragging.basePxY = cur.y
  panCenter.lat = viewCenter.value.lat
  panCenter.lng = viewCenter.value.lng
  ;(e.currentTarget as HTMLElement)?.setPointerCapture?.(e.pointerId)
}

function onPointerMove(e: PointerEvent) {
  if (!dragging.active) return
  const dx = e.clientX - dragging.startX
  const dy = e.clientY - dragging.startY
  if (Math.abs(dx) > 4 || Math.abs(dy) > 4) dragging.moved = true
  if (!dragging.moved) return
  hasPanned.value = true
  const rect = mapRef.value?.getBoundingClientRect()
  const scaleX = rect ? VIEW_W / rect.width : 1
  const scaleY = rect ? VIEW_H / rect.height : 1
  const next = unproject(dragging.basePxX - dx * scaleX, dragging.basePxY - dy * scaleY, zoom.value)
  panCenter.lat = next.lat
  panCenter.lng = next.lng
}

function onPointerUp(e: PointerEvent) {
  if (!dragging.active) return
  const wasClick = !dragging.moved
  dragging.active = false
  if (!wasClick || !mapRef.value) return
  const rect = mapRef.value.getBoundingClientRect()
  const relX = ((e.clientX - rect.left) / rect.width) * VIEW_W
  const relY = ((e.clientY - rect.top) / rect.height) * VIEW_H
  const picked = unproject(
    centerPx.value.x - VIEW_W / 2 + relX,
    centerPx.value.y - VIEW_H / 2 + relY,
    zoom.value
  )
  panCenter.lat = picked.lat
  panCenter.lng = picked.lng
  hasPanned.value = true
  emit('pick', picked)
}

function stepZoom(delta: number) {
  const cur = viewCenter.value
  panCenter.lat = cur.lat
  panCenter.lng = cur.lng
  hasPanned.value = true
  zoom.value = Math.min(18, Math.max(12, zoom.value + delta))
}

function recenter() {
  if (props.lat == null || props.lng == null) return
  panCenter.lat = props.lat
  panCenter.lng = props.lng
  hasPanned.value = false
}

function setManualLat(v: number | undefined) {
  if (v == null || !Number.isFinite(v)) return
  const lng = props.lng ?? viewCenter.value.lng
  panCenter.lat = v
  panCenter.lng = lng
  hasPanned.value = false
  emit('pick', { lat: Number(v.toFixed(6)), lng: Number(lng.toFixed(6)) })
}

function setManualLng(v: number | undefined) {
  if (v == null || !Number.isFinite(v)) return
  const lat = props.lat ?? viewCenter.value.lat
  panCenter.lat = lat
  panCenter.lng = v
  hasPanned.value = false
  emit('pick', { lat: Number(lat.toFixed(6)), lng: Number(v.toFixed(6)) })
}
</script>

<template>
  <div class="geo-picker">
    <div
      ref="mapRef"
      class="viewport"
      @pointerdown="onPointerDown"
      @pointermove="onPointerMove"
      @pointerup="onPointerUp"
      @wheel.prevent="stepZoom($event.deltaY < 0 ? 1 : -1)"
    >
      <img
        v-for="t in tiles"
        :key="t.key"
        :src="t.url"
        alt=""
        draggable="false"
        class="tile"
        :style="{ left: `${(t.left / VIEW_W) * 100}%`, top: `${(t.top / VIEW_H) * 100}%` }"
        @error="failedTiles.add(t.key)"
      />

      <svg :viewBox="`0 0 ${VIEW_W} ${VIEW_H}`" class="overlay">
        <g v-if="markerPos">
          <circle
            :cx="markerPos.x"
            :cy="markerPos.y"
            :r="radiusPx"
            fill="rgba(47, 111, 235, 0.16)"
            stroke="#2f6feb"
            stroke-width="2"
            stroke-dasharray="5 3"
          />
          <circle :cx="markerPos.x" :cy="markerPos.y" r="7" fill="#2f6feb" stroke="#ffffff" stroke-width="2.5" />
        </g>
        <text v-else :x="VIEW_W / 2" :y="VIEW_H / 2" text-anchor="middle" class="empty-hint">
          点击地图任意位置设置课堂围栏圆心
        </text>
      </svg>

      <div class="zoom-ctrl" @pointerdown.stop>
        <button type="button" title="放大" @click="stepZoom(1)">+</button>
        <button type="button" title="缩小" @click="stepZoom(-1)">−</button>
        <button v-if="lat != null" type="button" title="回到圆心" @click="recenter">◎</button>
      </div>
      <div class="attrib">© OpenStreetMap · 点击选点 / 拖拽平移</div>
    </div>

    <div class="manual-row">
      <span class="lbl">纬度</span>
      <el-input-number
        :model-value="lat ?? undefined"
        :precision="6"
        :step="0.0005"
        :min="-85"
        :max="85"
        size="small"
        controls-position="right"
        placeholder="纬度"
        style="width: 145px"
        @update:model-value="setManualLat"
      />
      <span class="lbl">经度</span>
      <el-input-number
        :model-value="lng ?? undefined"
        :precision="6"
        :step="0.0005"
        :min="-180"
        :max="180"
        size="small"
        controls-position="right"
        placeholder="经度"
        style="width: 150px"
        @update:model-value="setManualLng"
      />
      <span class="lbl">覆盖圈 {{ radiusM }}m（蓝色虚线圆）</span>
    </div>
  </div>
</template>

<style scoped>
.geo-picker {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-width: 520px;
}
.viewport {
  position: relative;
  width: 100%;
  aspect-ratio: 500 / 240;
  border-radius: 8px;
  border: 1px solid #dcdfe6;
  overflow: hidden;
  cursor: crosshair;
  user-select: none;
  touch-action: none;
  background-color: #eef2f7;
  background-image: linear-gradient(#dfe6ef 1px, transparent 1px),
    linear-gradient(90deg, #dfe6ef 1px, transparent 1px);
  background-size: 32px 32px;
}
.tile {
  position: absolute;
  width: calc(256 / 500 * 100%);
  height: calc(256 / 240 * 100%);
  pointer-events: none;
}
.overlay {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  pointer-events: none;
}
.empty-hint {
  font-size: 13px;
  fill: #606266;
  font-weight: 500;
}
.zoom-ctrl {
  position: absolute;
  top: 8px;
  right: 8px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.zoom-ctrl button {
  width: 28px;
  height: 28px;
  border: 1px solid #dcdfe6;
  border-radius: 4px;
  background: rgba(255, 255, 255, 0.92);
  cursor: pointer;
  font-size: 15px;
  font-weight: 600;
  line-height: 1;
  color: #303133;
}
.zoom-ctrl button:hover {
  background: #ffffff;
  border-color: #409eff;
  color: #409eff;
}
.attrib {
  position: absolute;
  right: 6px;
  bottom: 4px;
  font-size: 10px;
  color: #606266;
  background: rgba(255, 255, 255, 0.78);
  padding: 1px 5px;
  border-radius: 3px;
  pointer-events: none;
}
.manual-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.lbl {
  font-size: 12px;
  color: #909399;
}
</style>

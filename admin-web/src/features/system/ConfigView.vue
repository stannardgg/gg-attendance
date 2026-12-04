<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, messageOf } from '@/shared/api/client'
import type { ConfigRow } from '@/shared/api/types'

const loading = ref(false)
const saving = ref(false)
const rows = ref<ConfigRow[]>([])
const drafts = ref<Record<string, string>>({})
const category = ref('')

const categoryLabel: Record<string, string> = {
  FACE: '人脸与门禁',
  CHECKIN: '签到',
  AGENT: '智能助手',
  SYSTEM: '系统'
}
const categoryHint: Record<string, string> = {
  FACE: '阈值由 scripts/calibrate.py 标定后写入；editable=0 的项管理端只能看不能改。',
  CHECKIN: '二维码轮换与迟到判定口径。',
  AGENT: '能力级别开关：关掉某一级，模型连该级工具都看不到。',
  SYSTEM: '其它运行参数。'
}

const grouped = computed(() => {
  const map = new Map<string, ConfigRow[]>()
  rows.value.forEach((r) => {
    if (category.value && r.category !== category.value) return
    const list = map.get(r.category) ?? []
    list.push(r)
    map.set(r.category, list)
  })
  return [...map.entries()].sort((a, b) => a[0].localeCompare(b[0]))
})

function isRowDirty(row: ConfigRow): boolean {
  return drafts.value[row.configKey] !== undefined && drafts.value[row.configKey] !== row.configValue
}

const dirty = computed(() => rows.value.filter(isRowDirty))

function rowClass({ row }: { row: ConfigRow }) {
  return isRowDirty(row) ? 'row-dirty' : ''
}

async function load() {
  loading.value = true
  try {
    const list = await api.get<ConfigRow[]>('/api/v1/admin/config', { category: category.value })
    rows.value = list ?? []
    drafts.value = {}
  } catch (err) {
    ElMessage.error(messageOf(err))
  } finally {
    loading.value = false
  }
}

function onChange(row: ConfigRow, value: string) {
  if (value === row.configValue) {
    revertRow(row)
    return
  }
  drafts.value = { ...drafts.value, [row.configKey]: value }
}

function revertRow(row: ConfigRow) {
  const next = { ...drafts.value }
  delete next[row.configKey]
  drafts.value = next
}

async function save() {
  if (!dirty.value.length) {
    ElMessage.info('没有改动')
    return
  }
  try {
    await ElMessageBox.confirm(
      `将修改 ${dirty.value.length} 项配置：${dirty.value.map((r) => r.configKey).join('、')}。` +
        '阈值类改动会立即影响所有新的签到判定。确定保存吗？',
      '保存配置',
      { type: 'warning' }
    )
  } catch {
    return
  }
  saving.value = true
  try {
    const list = await api.put<ConfigRow[]>('/api/v1/admin/config', {
      items: dirty.value.map((r) => ({ configKey: r.configKey, configValue: drafts.value[r.configKey] }))
    })
    rows.value = list ?? rows.value
    drafts.value = {}
    ElMessage.success('已保存')
  } catch (err) {
    ElMessage.error(messageOf(err))
  } finally {
    saving.value = false
  }
}

function reset() {
  drafts.value = {}
}

/* ---------------- 按 valueType 渲染对应控件 ---------------- */

function isBool(row: ConfigRow) {
  return row.valueType === 'BOOL' || row.valueType === 'BOOLEAN'
}
function isInt(row: ConfigRow) {
  return row.valueType === 'INT' || row.valueType === 'INTEGER' || row.valueType === 'LONG'
}
function isDecimal(row: ConfigRow) {
  return row.valueType === 'DECIMAL' || row.valueType === 'FLOAT' || row.valueType === 'DOUBLE' || row.valueType === 'NUMBER'
}

function boolValue(row: ConfigRow) {
  return (drafts.value[row.configKey] ?? row.configValue) === 'true'
}
function setBool(row: ConfigRow, v: boolean) {
  onChange(row, v ? 'true' : 'false')
}

function numValue(row: ConfigRow): number | undefined {
  const raw = drafts.value[row.configKey] ?? row.configValue
  const parsed = Number(raw)
  return Number.isFinite(parsed) ? parsed : undefined
}
function setNum(row: ConfigRow, v: number | undefined | null) {
  if (v === undefined || v === null || !Number.isFinite(v)) return
  onChange(row, isInt(row) ? String(Math.round(v)) : String(v))
}

/** 根据配置键语义推断合理的数值范围，避免把相似度填成 >1 或负数 */
function numMeta(row: ConfigRow) {
  const k = row.configKey.toUpperCase()
  if (isDecimal(row)) {
    if (k.includes('THRESHOLD') || k.includes('RATIO') || k.includes('SCORE') || k.includes('SIM')) {
      return { min: 0, max: 1, step: 0.01, precision: 3 }
    }
    return { min: 0, max: 100000, step: 0.1, precision: 2 }
  }
  if (k.includes('SEC') || k.includes('TTL')) return { min: 0, max: 86400, step: 10 }
  if (k.includes('MIN') && k.includes('DURATION')) return { min: 1, max: 1440, step: 5 }
  if (k.includes('RADIUS')) return { min: 10, max: 5000, step: 10 }
  return { min: 0, max: 1000000, step: 1 }
}

onMounted(load)
</script>

<template>
  <div class="page">
    <div class="page-head">
      <h2>系统配置</h2>
      <div>
        <el-button :disabled="!dirty.length" @click="reset">放弃全部改动</el-button>
        <el-button type="primary" :disabled="!dirty.length" :loading="saving" @click="save">
          保存{{ dirty.length ? `（${dirty.length}）` : '' }}
        </el-button>
      </div>
    </div>

    <el-card shadow="never" v-loading="loading">
      <div class="filters">
        <el-radio-group v-model="category" @change="load">
          <el-radio-button value="">全部</el-radio-button>
          <el-radio-button value="FACE">人脸与门禁</el-radio-button>
          <el-radio-button value="CHECKIN">签到</el-radio-button>
          <el-radio-button value="AGENT">智能助手</el-radio-button>
          <el-radio-button value="SYSTEM">系统</el-radio-button>
        </el-radio-group>
        <span v-if="dirty.length" class="dirty-tip">有 {{ dirty.length }} 项未保存修改（浅黄底色行）</span>
      </div>

      <el-empty v-if="!grouped.length" description="没有配置项" />

      <div v-for="[cat, list] in grouped" :key="cat" class="group">
        <div class="group-head">
          <b>{{ categoryLabel[cat] || cat }}</b>
          <span class="hint">{{ categoryHint[cat] || '' }}</span>
        </div>
        <el-table :data="list" size="small" border :row-class-name="rowClass">
          <el-table-column prop="configKey" label="键" width="230">
            <template #default="{ row }">
              <span class="mono">{{ row.configKey }}</span>
              <el-tag v-if="!row.editable" size="small" type="info" style="margin-left: 6px">只读</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="description" label="说明" min-width="220">
            <template #default="{ row }">{{ row.description || '—' }}</template>
          </el-table-column>
          <el-table-column prop="valueType" label="类型" width="90" />
          <el-table-column label="值" width="280">
            <template #default="{ row }">
              <div class="val-cell">
                <el-switch
                  v-if="isBool(row)"
                  :model-value="boolValue(row)"
                  :disabled="!row.editable"
                  @update:model-value="(v: any) => setBool(row, !!v)"
                />
                <el-input-number
                  v-else-if="isInt(row)"
                  :model-value="numValue(row)"
                  :disabled="!row.editable"
                  :min="numMeta(row).min"
                  :max="numMeta(row).max"
                  :step="numMeta(row).step"
                  :precision="0"
                  size="small"
                  controls-position="right"
                  style="width: 170px"
                  @update:model-value="(v: number | undefined) => setNum(row, v)"
                />
                <el-input-number
                  v-else-if="isDecimal(row)"
                  :model-value="numValue(row)"
                  :disabled="!row.editable"
                  :min="numMeta(row).min"
                  :max="numMeta(row).max"
                  :step="numMeta(row).step"
                  :precision="numMeta(row).precision"
                  size="small"
                  controls-position="right"
                  style="width: 170px"
                  @update:model-value="(v: number | undefined) => setNum(row, v)"
                />
                <el-input
                  v-else
                  :model-value="drafts[row.configKey] ?? row.configValue"
                  :disabled="!row.editable"
                  size="small"
                  style="flex: 1"
                  @update:model-value="(v: string) => onChange(row, v)"
                />
                <el-button v-if="isRowDirty(row)" link type="warning" size="small" @click="revertRow(row)">
                  还原
                </el-button>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="更新时间" width="170">
            <template #default="{ row }">
              {{ (row.updatedAt || '').replace('T', ' ').slice(0, 19) || '—' }}
            </template>
          </el-table-column>
        </el-table>
      </div>

      <el-alert type="info" :closable="false" show-icon style="margin-top: 14px">
        人脸阈值（PASS_THRESHOLD 等）已由标定脚本写入并锁定为只读 —— 手工改动会直接影响误拒率，
        需要重标定时请走 <code>scripts/calibrate.py</code> 而不是这一页。
      </el-alert>
    </el-card>
  </div>
</template>

<style scoped>
.filters {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}
.dirty-tip {
  font-size: 12px;
  color: #b45309;
  background: #fef3c7;
  padding: 2px 10px;
  border-radius: 999px;
}
.group {
  margin-bottom: 18px;
}
.group-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-bottom: 8px;
  flex-wrap: wrap;
}
.val-cell {
  display: flex;
  align-items: center;
  gap: 8px;
}
:deep(.el-table .row-dirty) {
  --el-table-tr-bg-color: #fffbeb;
}
.hint {
  font-size: 12px;
  color: #909399;
}
.mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12px;
}
</style>

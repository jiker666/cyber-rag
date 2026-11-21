<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h1 class="page-title">知识图谱探索 <span class="ai-mark">EVIDENCE-BOUND</span></h1>
        <p class="page-subtitle">
          实体与关系存储于 MySQL 关系表; 每条关系必须绑定文档证据, 遍历受深度/节点数/时间预算约束
        </p>
      </div>
      <div class="header-actions">
        <el-select
          :model-value="kbStore.currentId"
          placeholder="选择知识库"
          class="kb-select"
          @change="onKbChange"
        >
          <el-option v-for="kb in kbStore.kbs" :key="kb.id" :value="kb.id" :label="kb.name" />
        </el-select>
        <el-input
          v-model="focus"
          placeholder="聚焦实体, 留空取核心"
          clearable
          class="focus-input"
          @change="loadGraph"
        />
        <el-select v-model="depth" class="depth" @change="loadGraph">
          <el-option label="1 跳" :value="1" />
          <el-option label="2 跳" :value="2" />
        </el-select>
        <span class="stats-note mono" v-if="stats">
          {{ stats.entityCount }} 实体 · {{ stats.relationCount }} 关系
        </span>
        <span v-if="truncated" class="sample-mark">已截断(超遍历预算)</span>
        <el-button :icon="Refresh" @click="loadAll">刷新</el-button>
        <el-button plain type="info" :icon="MagicStick" @click="importSample">导入示例图</el-button>
        <el-button v-if="userStore.isAdmin && stats && stats.entityCount > 0" plain type="danger" :icon="Delete" @click="clearAll">
          清空图谱
        </el-button>
      </div>
    </div>

    <div class="graph-layout">
      <!-- 图谱画布 -->
      <section class="panel-card pad graph-main">
        <div class="chart-fill">
          <ChartView v-if="chartNodes.length" :option="graphOption" height="calc(100vh - 248px)" />
          <el-empty v-else description="该知识库图谱为空: 上传文档编译后自动抽取, 或导入示例数据" :image-size="90" />
        </div>
      </section>

      <!-- 实体表 -->
      <aside class="panel-card pad side">
        <div class="section-title">实体检索</div>
        <el-input v-model="entityKw" placeholder="名称过滤" clearable size="small" @change="loadEntities" />
        <el-table
          :data="entities"
          size="small"
          class="entity-table"
          v-loading="loadingEntities"
          @row-click="openEntity"
          highlight-current-row
        >
          <el-table-column prop="name" label="名称" min-width="130" show-overflow-tooltip>
            <template #default="{ row }">
              <span class="mono">{{ row.name }}</span>
            </template>
          </el-table-column>
          <el-table-column label="类型" width="96">
            <template #default="{ row }">
              <span class="entity-type mono" :class="row.entityType.toLowerCase()">{{ row.entityType }}</span>
            </template>
          </el-table-column>
          <el-table-column label="提及" width="60" align="center">
            <template #default="{ row }"><span class="mono">{{ row.mentionCount }}</span></template>
          </el-table-column>
          <el-table-column label="置信" width="64" align="center">
            <template #default="{ row }">
              <span class="mono" :class="row.avgConfidence >= 0.55 ? '' : 'low-conf'">
                {{ Number(row.avgConfidence).toFixed(2) }}
              </span>
            </template>
          </el-table-column>
        </el-table>
        <el-pagination
          v-model:current-page="entityPage.page"
          :page-size="entityPage.size"
          :total="entityTotal"
          layout="prev, pager, next"
          small
          class="pager"
          @current-change="loadEntities"
        />
      </aside>
    </div>

    <!-- 实体详情抽屉: 关系 + 证据 -->
    <el-drawer v-model="entityVisible" :title="entityDetail?.entity.name || '实体'" size="480px">
      <template v-if="entityDetail">
        <div class="detail-meta">
          <span class="entity-type mono" :class="entityDetail.entity.entityType.toLowerCase()">
            {{ entityDetail.entity.entityType }}
          </span>
          <span v-if="entityDetail.entity.reviewStatus !== 'PENDING'" class="mono dim">
            {{ entityDetail.entity.reviewStatus }}
          </span>
        </div>
        <p class="detail-desc">{{ entityDetail.entity.description || '暂无描述' }}</p>

        <div class="section-title">关系 ({{ entityDetail.relations.length }})</div>
        <div v-if="entityDetail.relations.length" class="rel-list">
          <div v-for="r in entityDetail.relations" :key="r.id" class="rel" :class="{ low: r.confidence < 0.55 }">
            <div class="rel-head">
              <span class="rel-path">
                {{ r.sourceName }} <em class="rel-type mono">{{ r.type }}</em> {{ r.targetName }}
              </span>
              <span class="mono conf">{{ Number(r.confidence).toFixed(2) }}</span>
            </div>
            <blockquote class="rel-evidence">{{ r.evidenceText }}</blockquote>
            <div class="rel-src mono">
              <template v-if="r.evidenceText?.startsWith('[示例数据]')">
                <span class="sample-mark">示例数据</span>
              </template>
              证据文档 #{{ r.evidenceDocumentId }}
            </div>
          </div>
        </div>
        <el-empty v-else description="暂无关系" :image-size="60" />
      </template>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Refresh, MagicStick, Delete } from '@element-plus/icons-vue'
import type { EChartsOption } from 'echarts'
import ChartView from '@/components/ChartView.vue'
import { useUserStore } from '@/stores/user'
import { useKbStore } from '@/stores/kb'
import {
  fetchGraphOverview,
  fetchGraphEntities,
  fetchGraphEntity,
  fetchGraphStats,
  importGraphSample,
  clearGraph,
  type GraphEntity,
  type GraphEntityDetail,
  type GraphNode,
  type GraphEdge,
} from '@/api/graph'

const userStore = useUserStore()
const kbStore = useKbStore()

const focus = ref('')
const depth = ref(2)
const truncated = ref(false)
const stats = ref<Record<string, any> | null>(null)
const chartNodes = ref<GraphNode[]>([])
const chartEdges = ref<GraphEdge[]>([])

const entities = ref<GraphEntity[]>([])
const entityTotal = ref(0)
const loadingEntities = ref(false)
const entityKw = ref('')
const entityPage = reactive({ page: 1, size: 12 })

const entityVisible = ref(false)
const entityDetail = ref<GraphEntityDetail | null>(null)

const TYPE_COLOR: Record<string, string> = {
  CVE: '#bf4b32',
  CWE: '#b98a1f',
  PRODUCT: '#6e87a0',
  ATTACK_TECH: '#c4743f',
  DEFENSE: '#6d8a50',
  DOCUMENT: '#8a857a',
  WIKI_PAGE: '#7c6fa0',
}

function onKbChange(id: number) {
  kbStore.setCurrent(id)
  loadAll()
}

async function loadGraph() {
  if (!kbStore.currentId) return
  const res = await fetchGraphOverview({
    kbId: kbStore.currentId,
    focus: focus.value || undefined,
    depth: depth.value,
    maxNodes: 120,
  })
  // 后端兼容 entities/relations 与 nodes/edges 两种键名
  chartNodes.value = (res.entities || res.nodes || []) as GraphNode[]
  chartEdges.value = (res.relations || res.edges || []) as GraphEdge[]
  truncated.value = Boolean(res.truncated)
}

async function loadStats() {
  if (!kbStore.currentId) return
  stats.value = await fetchGraphStats(kbStore.currentId).catch(() => null)
}

async function loadEntities() {
  if (!kbStore.currentId) return
  loadingEntities.value = true
  try {
    const res = await fetchGraphEntities({
      page: entityPage.page,
      size: entityPage.size,
      kbId: kbStore.currentId,
      keyword: entityKw.value || undefined,
    })
    entities.value = res.records
    entityTotal.value = res.total
  } finally {
    loadingEntities.value = false
  }
}

function loadAll() {
  loadGraph()
  loadStats()
  loadEntities()
}

async function openEntity(row: GraphEntity) {
  if (!kbStore.currentId) return
  entityDetail.value = await fetchGraphEntity(kbStore.currentId, row.id).catch(() => null)
  if (entityDetail.value) entityVisible.value = true
}

async function importSample() {
  if (!kbStore.currentId) {
    ElMessage.warning('请先选择知识库')
    return
  }
  await ElMessageBox.confirm(
    '导入明确标注为「示例数据」的公开漏洞常识图谱(Log4Shell/SQL注入, 含一条低置信度关系用于演示过滤)。仅空图谱可用。',
    '导入示例图谱',
    { type: 'info' },
  )
  await importGraphSample(kbStore.currentId)
  ElMessage.success('示例图谱已导入')
  loadAll()
}

async function clearAll() {
  if (!kbStore.currentId) return
  await ElMessageBox.confirm(
    '确认清空该知识库的图谱(实体+关系, 逻辑删除)? Wiki 页面与文档不受影响。',
    '清空确认',
    { type: 'warning' },
  )
  await clearGraph(kbStore.currentId)
  ElMessage.success('图谱已清空')
  loadAll()
}

const graphOption = computed<EChartsOption>(() => ({
  tooltip: {
    backgroundColor: '#ffffff',
    borderColor: '#e5e2d6',
    textStyle: { color: '#23221c' },
    formatter: (p: any) => {
      if (p?.dataType === 'node') {
        return `${p.data.name}<br/><span style="color:#8a8578">${p.data.type || ''}</span>`
      }
      return ''
    },
  },
  legend: {
    data: Object.keys(TYPE_COLOR),
    textStyle: { color: '#6f6c5e', fontSize: 11 },
    top: 0,
    icon: 'circle',
    itemWidth: 8,
    itemHeight: 8,
  },
  series: [
    {
      type: 'graph',
      layout: 'force',
      roam: true,
      draggable: true,
      categories: Object.keys(TYPE_COLOR).map((k) => ({ name: k })),
      force: { repulsion: 220, edgeLength: [60, 140], gravity: 0.08, layoutAnimation: true },
      label: { show: true, color: '#4a473f', fontSize: 11, position: 'right' },
      edgeLabel: {
        show: false,
        fontSize: 9,
        color: '#8a8578',
        formatter: (p: any) => p.data?.type || '',
      },
      emphasis: { focus: 'adjacency', edgeLabel: { show: true } },
      data: chartNodes.value.map((n) => ({
        id: String(n.id),
        name: n.name,
        type: n.type,
        category: Object.keys(TYPE_COLOR).indexOf(n.type) >= 0 ? n.type : 'DOCUMENT',
        symbolSize: 18 + Math.min(20, Math.sqrt(n.mentionCount) * 9),
        itemStyle: { color: TYPE_COLOR[n.type] || '#8a857a' },
      })),
      edges: chartEdges.value.map((e) => ({
        source: String(e.sourceId),
        target: String(e.targetId),
        type: e.type,
        value: e.confidence,
        lineStyle: {
          width: 1 + Number(e.confidence) * 2,
          color: Number(e.confidence) < 0.55 ? 'rgba(192,138,30,0.55)' : 'rgba(126,147,168,0.5)',
          curveness: 0.12,
        },
      })),
    },
  ],
}))

onMounted(async () => {
  await kbStore.load()
  loadAll()
})
</script>

<style scoped>
.header-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 10px;
}
.kb-select {
  width: 180px;
}
.graph-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 380px;
  gap: 16px;
  align-items: stretch;
  flex: 1 1 auto;
  min-height: 0;
}
.graph-main {
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.chart-fill {
  flex: 1 1 auto;
  min-height: 340px;
  display: flex;
  flex-direction: column;
}
.side {
  display: flex;
  flex-direction: column;
  min-height: 0;
}
@media (max-width: 1100px) {
  .graph-layout {
    grid-template-columns: 1fr;
  }
}
.pad {
  padding: 16px 18px;
}
.focus-input {
  width: 220px;
}
.depth {
  width: 84px;
}
.stats-note {
  font-size: 12px;
  color: var(--text-secondary);
  white-space: nowrap;
}
.entity-table {
  margin-top: 10px;
  cursor: pointer;
}
.entity-table :deep(.el-table__row:hover) {
  cursor: pointer;
}
.pager {
  margin-top: 10px;
  justify-content: center;
}
.entity-type {
  font-size: 10.5px;
  padding: 1px 6px;
  border-radius: 4px;
}
.entity-type.cve { color: #bf4b32; background: rgba(191,75,50,0.1); }
.entity-type.cwe { color: #9a6f16; background: rgba(185,138,31,0.12); }
.entity-type.product { color: #5b7186; background: rgba(110,135,160,0.12); }
.entity-type.attack_tech { color: #a65a2c; background: rgba(196,116,63,0.12); }
.entity-type.defense { color: #55703c; background: rgba(109,138,80,0.12); }
.entity-type.wiki_page { color: var(--ai-strong); background: var(--ai-soft); }
.low-conf,
.rel.low {
  color: var(--warning);
}
.dim {
  color: var(--text-secondary);
}
.detail-meta {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-bottom: 8px;
}
.detail-desc {
  font-size: 13px;
  color: var(--text-secondary);
  margin: 0 0 16px;
}
.rel-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.rel-head {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  font-size: 13px;
}
.rel-path {
  color: var(--text-primary);
}
.rel-type {
  font-style: normal;
  font-size: 11px;
  color: var(--accent-strong);
  padding: 0 4px;
}
.conf {
  color: var(--text-secondary);
  font-size: 12px;
  flex-shrink: 0;
}
.rel.low .conf {
  color: var(--warning);
}
.rel-evidence {
  margin: 6px 0 4px;
  padding: 6px 10px;
  border-left: 3px solid var(--ai);
  background: var(--ai-soft);
  border-radius: 4px;
  color: var(--text-secondary);
  font-size: 12px;
}
.rel-src {
  font-size: 11px;
  color: var(--text-faint);
}
</style>

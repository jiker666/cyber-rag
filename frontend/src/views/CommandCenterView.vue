<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h1 class="page-title">指挥中心</h1>
        <p class="page-subtitle">平台知识资产 · Agent 研究活动 · 服务健康一览</p>
      </div>
      <el-button :icon="Refresh" @click="loadAll">刷新</el-button>
    </div>

    <!-- 核心指标条(横向流式, 非三列卡片) -->
    <div class="metric-strip panel-card">
      <div class="metric">
        <div class="stat-value">{{ overview?.kbCount ?? '—' }}</div>
        <div class="stat-label">知识库</div>
      </div>
      <div class="metric">
        <div class="stat-value">{{ overview?.documentCount ?? '—' }}</div>
        <div class="stat-label">文档</div>
      </div>
      <div class="metric">
        <div class="stat-value">{{ overview?.qaCount ?? '—' }}</div>
        <div class="stat-label">问答</div>
      </div>
      <div class="metric accent">
        <div class="stat-value">{{ x?.wikiPageCount ?? '—' }}</div>
        <div class="stat-label">Wiki 页面 <span v-if="x && x.wikiNeedsReviewCount" class="warn-note">{{ x.wikiNeedsReviewCount }} 待审</span></div>
      </div>
      <div class="metric accent">
        <div class="stat-value">{{ x ? `${x.graphEntityCount}/${x.graphRelationCount}` : '—' }}</div>
        <div class="stat-label">图谱 实体/关系</div>
      </div>
      <div class="metric ai">
        <div class="stat-value">{{ x?.agentTaskCount ?? '—' }}</div>
        <div class="stat-label">Agent 研究 <span v-if="x && x.agentRunningCount" class="run-note">{{ x.agentRunningCount }} 运行中</span></div>
      </div>
      <div class="metric">
        <div class="stat-value">{{ x?.evalTaskCount ?? '—' }}</div>
        <div class="stat-label">评测任务</div>
      </div>
    </div>

    <div class="grid">
      <div class="panel-card pad chart-block">
        <div class="section-title">近 14 天问答趋势</div>
        <ChartView v-if="trend.length" :option="trendOption" height="240px" />
        <el-empty v-else description="暂无问答数据" :image-size="60" />
        <div v-if="trend.length" class="chart-foot mono">
          峰值 {{ trendMax }} 次 · 日均 {{ trendAvg }} 次 · 累计 {{ trendSum }} 次
        </div>
      </div>
      <div class="panel-card pad">
        <div class="section-title">平台活动流</div>
        <div v-if="activity.length" class="activity">
          <div v-for="(item, i) in activity" :key="i" class="activity-item">
            <span class="activity-type mono" :class="item.type">
              {{ item.type === 'wiki_compile' ? 'COMPILE' : 'AGENT' }}
            </span>
            <span class="activity-summary">{{ item.summary }}</span>
            <span class="activity-time mono">{{ formatTime(item.createdAt) }}</span>
          </div>
        </div>
        <el-empty v-else description="暂无活动" :image-size="60" />
      </div>
    </div>

    <div class="grid">
      <div class="panel-card pad">
        <div class="section-head">
          <div class="section-title">最近问答</div>
          <router-link class="more-link" to="/chat">进入问答</router-link>
        </div>
        <div v-if="recentQa.length" class="qa-feed">
          <router-link v-for="row in recentQa" :key="String(row.id)" class="qa-item" to="/chat">
            <span class="qa-dot"></span>
            <span class="qa-q">{{ row.question }}</span>
            <span class="qa-meta mono">{{ formatTime(String(row.createdAt ?? '')) }}</span>
          </router-link>
        </div>
        <el-empty v-else description="暂无问答记录" :image-size="60" />
      </div>
      <div class="panel-card pad">
        <div class="section-title">知识库使用分布</div>
        <ChartView v-if="kbUsage.length" :option="usageOption" height="230px" />
        <el-empty v-else description="暂无数据" :image-size="60" />
        <div v-if="kbUsage.length" class="chart-foot mono">
          {{ kbUsage.length }} 个知识库 · 累计引用 {{ usageSum }} 次 · 最高 {{ kbUsage[0]?.name }}
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Refresh } from '@element-plus/icons-vue'
import type { EChartsOption } from 'echarts'
import ChartView from '@/components/ChartView.vue'
import {
  fetchOverview,
  fetchQaTrend,
  fetchKbUsage,
  fetchRecentQa,
  fetchXOverview,
  fetchActivity,
  type Overview,
  type TrendPoint,
  type KbUsage,
  type ActivityItem,
  type XOverview,
} from '@/api/stats'

const overview = ref<Overview | null>(null)
const x = ref<XOverview | null>(null)
const trend = ref<TrendPoint[]>([])
const kbUsage = ref<KbUsage[]>([])
const recentQa = ref<Array<Record<string, unknown>>>([])
const activity = ref<ActivityItem[]>([])

const trendSum = computed(() => trend.value.reduce((s, p) => s + p.count, 0))
const trendMax = computed(() => Math.max(...trend.value.map((p) => p.count), 0))
const trendAvg = computed(() => (trend.value.length ? (trendSum.value / trend.value.length).toFixed(1) : '0'))
const usageSum = computed(() => kbUsage.value.reduce((s, k) => s + k.value, 0))

const trendOption = computed<EChartsOption>(() => ({
  grid: { left: 36, right: 12, top: 16, bottom: 24 },
  xAxis: { type: 'category', data: trend.value.map((p) => p.date), axisLine: { lineStyle: { color: '#d6d2c4' } } },
  yAxis: { type: 'value', splitLine: { lineStyle: { color: '#edebe0' } }, minInterval: 1 },
  series: [
    {
      type: 'bar',
      data: trend.value.map((p) => p.count),
      itemStyle: { color: '#c96442', borderRadius: [4, 4, 0, 0] },
      barMaxWidth: 14,
      showBackground: true,
      backgroundStyle: { color: '#e9e6da', borderRadius: 4 },
    },
  ],
  tooltip: {
    trigger: 'axis',
    backgroundColor: '#ffffff',
    borderColor: '#e5e2d6',
    textStyle: { color: '#23221c' },
  },
}))

const usageOption = computed<EChartsOption>(() => ({
  grid: { left: 90, right: 24, top: 8, bottom: 24 },
  xAxis: { type: 'value', splitLine: { lineStyle: { color: '#edebe0' } }, minInterval: 1 },
  yAxis: {
    type: 'category',
    data: kbUsage.value.map((k) => k.name).reverse(),
    axisLine: { lineStyle: { color: '#d6d2c4' } },
  },
  series: [
    {
      type: 'bar',
      data: kbUsage.value.map((k) => k.value).reverse(),
      itemStyle: { color: '#d4a27f', borderRadius: [0, 5, 5, 0] },
      barMaxWidth: 16,
      showBackground: true,
      backgroundStyle: { color: '#e9e6da', borderRadius: 5 },
    },
  ],
  tooltip: {
    trigger: 'axis',
    backgroundColor: '#ffffff',
    borderColor: '#e5e2d6',
    textStyle: { color: '#23221c' },
  },
}))

function formatTime(value: string | null) {
  if (!value) return ''
  return value.length >= 16 ? value.slice(5, 16) : value
}

async function loadAll() {
  const [a, b, c, d, e, f] = await Promise.allSettled([
    fetchOverview(),
    fetchXOverview(),
    fetchQaTrend(14),
    fetchKbUsage(6),
    fetchRecentQa(8),
    fetchActivity(12),
  ])
  if (a.status === 'fulfilled') overview.value = a.value
  if (b.status === 'fulfilled') x.value = b.value
  if (c.status === 'fulfilled') trend.value = c.value
  if (d.status === 'fulfilled') kbUsage.value = d.value
  if (e.status === 'fulfilled') recentQa.value = e.value
  if (f.status === 'fulfilled') activity.value = f.value
}

onMounted(loadAll)
</script>

<style scoped>
.metric-strip {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(136px, 1fr));
  padding: 16px 8px;
  margin-bottom: 16px;
  flex: 0 0 auto;
}
.metric {
  min-width: 0;
  padding: 2px 10px;
  border-right: 1px solid var(--border-color-lighter);
  text-align: center;
}
.metric:last-child {
  border-right: none;
}
.metric .stat-label {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.metric.accent .stat-value {
  color: var(--accent-strong);
}
.metric.ai .stat-value {
  color: var(--ai-strong);
}
.warn-note,
.run-note {
  display: inline-block;
  margin-left: 6px;
  padding: 0 7px;
  border-radius: 99px;
  font-size: 10.5px;
  line-height: 17px;
  vertical-align: 1px;
}
.warn-note {
  color: var(--warning);
  background: rgba(192, 138, 30, 0.12);
}
.run-note {
  color: var(--success);
  background: rgba(120, 140, 93, 0.14);
}
.grid {
  display: grid;
  grid-template-columns: 3fr 2fr;
  gap: 16px;
  margin-bottom: 16px;
  flex: 1 1 auto;
  min-height: 0;
}
.grid:last-child {
  margin-bottom: 0;
}
@media (max-width: 1000px) {
  .grid {
    grid-template-columns: 1fr;
    flex: 0 0 auto;
    grid-auto-rows: minmax(260px, auto);
  }
}
.grid > .panel-card {
  min-height: 0;
  display: flex;
  flex-direction: column;
}

@media (min-width: 1001px) {
  .grid > .panel-card {
    min-height: 250px;
  }
}
.grid > .panel-card > .section-title,
.grid > .panel-card > .section-head {
  flex: 0 0 auto;
}
.pad {
  padding: 16px 18px;
}
.chart-foot {
  margin-top: auto;
  padding-top: 10px;
  border-top: 1px dashed var(--border-color-lighter);
  color: var(--text-secondary);
  font-size: 11.5px;
  letter-spacing: 0.3px;
}
.activity {
  display: flex;
  flex-direction: column;
  gap: 4px;
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
}
.activity-item {
  display: flex;
  align-items: baseline;
  gap: 10px;
  font-size: 12.5px;
  padding: 5px 6px;
  border-radius: 6px;
}
.activity-item:hover {
  background: var(--bg-hover);
}
.activity-type {
  font-size: 10px;
  padding: 1px 6px;
  border-radius: 4px;
  flex-shrink: 0;
}
.activity-type.wiki_compile {
  color: var(--ai-strong);
  background: var(--ai-soft);
}
.activity-type.agent_run {
  color: var(--accent-strong);
  background: var(--accent-soft);
}
.activity-summary {
  flex: 1;
  color: var(--text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.activity-time {
  color: var(--text-faint);
  font-size: 11px;
  flex-shrink: 0;
}
.section-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}
.more-link {
  font-size: 12px;
  color: var(--accent-strong);
  text-decoration: none;
}
.more-link:hover {
  color: var(--accent-deep);
  text-decoration: underline;
}
.qa-feed {
  display: flex;
  flex-direction: column;
  gap: 2px;
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
}
.qa-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 7px 8px;
  border-radius: 8px;
  text-decoration: none;
}
.qa-item:hover {
  background: var(--bg-hover);
}
.qa-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--accent);
  opacity: 0.75;
  flex-shrink: 0;
}
.qa-q {
  flex: 1;
  min-width: 0;
  font-size: 13px;
  color: var(--text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.qa-meta {
  color: var(--text-faint);
  font-size: 11px;
  flex-shrink: 0;
}

@media (max-width: 600px) {
  .metric-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    padding: 10px 4px;
  }
  .metric {
    padding: 8px 6px;
    border-right: 0;
    border-bottom: 1px solid var(--border-color-lighter);
  }
  .metric:nth-last-child(-n + 2) {
    border-bottom: 0;
  }
  .metric .stat-value {
    font-size: 25px;
  }
  .grid {
    grid-auto-rows: auto;
  }
  .grid > .panel-card {
    min-height: 250px;
  }
}
</style>

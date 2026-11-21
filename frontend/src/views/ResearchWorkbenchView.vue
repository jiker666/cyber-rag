<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h1 class="page-title">Agent 研究工作台 <span class="ai-mark">MULTI-NODE</span></h1>
        <p class="page-subtitle">
          多节点 Agentic RAG: 规划 → 混合检索 → 图谱扩展 → Wiki 证据 → 引用核验 → 生成, 全程轨迹可观察
        </p>
      </div>
    </div>

    <div class="workbench">
      <!-- 左: 研究输入 + 答案 -->
      <section class="panel-card pad main-col">
        <div class="query-bar">
          <el-input
            v-model="question"
            type="textarea"
            :rows="3"
            resize="none"
            placeholder="输入安全研究问题, 例如: Log4Shell(CVE-2021-44228)的利用链是什么? 现有知识库中有哪些缓解措施?"
            :disabled="running"
            @keydown.enter.exact.prevent="submit"
          />
          <div class="query-controls">
            <el-select
              v-model="kbIds"
              multiple
              collapse-tags
              placeholder="知识库(可多选)"
              size="default"
              class="kb-multi"
              :disabled="running"
            >
              <el-option v-for="kb in kbStore.kbs" :key="kb.id" :value="kb.id" :label="kb.name" />
            </el-select>
            <el-switch v-model="wikiEnabled" active-text="Wiki" inactive-text="Wiki" :disabled="running" />
            <el-switch v-model="graphEnabled" active-text="图谱" inactive-text="图谱" :disabled="running" />
            <div class="spacer" />
            <el-button v-if="running" type="danger" plain :icon="CircleClose" @click="cancelRun">取消</el-button>
            <el-button v-else type="primary" :icon="Promotion" @click="submit">开始研究</el-button>
          </div>
        </div>

        <!-- 执行轨迹(运行中) / 结果(完成后) -->
        <div v-if="nodes.length || streamingText" class="result-block">
          <div class="section-title">
            执行轨迹
            <span class="mono trace-meta">
              {{ route || '路由待定' }}
              <template v-if="elapsed">· {{ (elapsed / 1000).toFixed(1) }}s</template>
              <template v-if="tokenCount">· {{ tokenCount }} tok</template>
            </span>
          </div>
          <div class="work-split">
            <div class="trace-line">
              <div
                v-for="(node, i) in nodes"
                :key="i"
                class="trace-node"
                :class="`is-${node.status || 'running'}`"
              >
                <span class="trace-dot" />
                <div>
                  <span class="node-name">{{ node.node || '(task)' }}</span>
                  <span v-if="node.duration != null" class="node-duration"> {{ node.duration }}ms</span>
                  <el-tag v-if="node.eventType === 'citation_warning'" size="small" type="warning" effect="plain" class="warn-tag">
                    引用告警
                  </el-tag>
                  <div class="node-summary">{{ node.summary }}</div>
                  <div v-if="node.error" class="node-error mono">{{ node.error }}</div>
                </div>
              </div>
            </div>
            <!-- 答案流 -->
            <div v-if="answer || streamingText" class="answer">
              <div class="section-title">研究结论 <span v-if="done && route" class="cyan-mark">{{ route }}</span></div>
              <MarkdownView :source="answer" />
              <SourceList v-if="sources.length" :sources="sources" />
              <div v-if="citationReport" class="cite-report mono">
                引用核验: {{ citationReport }}
              </div>
            </div>
          </div>
        </div>
        <el-empty
          v-else
          description="输入问题并选择知识库, Agent 将自动规划检索路径"
          :image-size="80"
        />
      </section>

      <!-- 右: 任务历史 -->
      <aside class="panel-card pad side-col">
        <div class="section-title">任务历史</div>
        <div v-if="tasks.length" class="task-list">
          <div
            v-for="t in tasks"
            :key="t.id"
            class="task-item"
            @click="replay(t)"
          >
            <div class="task-q">{{ t.question }}</div>
            <div class="task-meta">
              <span class="mono status" :class="t.status.toLowerCase()">{{ t.status }}</span>
              <span class="mono dim">{{ t.totalMs ? `${(t.totalMs / 1000).toFixed(1)}s` : '—' }}</span>
              <span class="mono dim">{{ t.createdAt?.slice(5, 16) }}</span>
            </div>
          </div>
        </div>
        <el-empty v-else description="暂无任务" :image-size="60" />
      </aside>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Promotion, CircleClose } from '@element-plus/icons-vue'
import MarkdownView from '@/components/MarkdownView.vue'
import SourceList from '@/components/SourceList.vue'
import { useKbStore } from '@/stores/kb'
import {
  streamAgentResearch,
  fetchAgentTasks,
  fetchAgentTask,
  cancelAgentTask,
  type AgentEvent,
  type AgentTask,
} from '@/api/agent'
import type { SourceItem } from '@/api/chat'

interface TraceNode {
  eventType: string
  node: string
  status: string | null
  summary: string
  error: string | null
  duration: number | null
}

const kbStore = useKbStore()
const question = ref('')
const kbIds = ref<number[]>([])
const wikiEnabled = ref(true)
const graphEnabled = ref(true)

const running = ref(false)
const nodes = ref<TraceNode[]>([])
const streamingText = ref('')
const answer = ref('')
const sources = ref<SourceItem[]>([])
const route = ref('')
const citationReport = ref('')
const tokenCount = ref(0)
const elapsed = ref(0)
const done = ref(false)
const tasks = ref<AgentTask[]>([])

let closeStream: (() => void) | null = null
/** 流内 task_start/task_meta 携带的 uuid, 取消时用于定位服务端任务 */
let activeUuid = ''
let startTs = 0
let timer: number | null = null

function reset() {
  nodes.value = []
  streamingText.value = ''
  answer.value = ''
  sources.value = []
  route.value = ''
  citationReport.value = ''
  tokenCount.value = 0
  elapsed.value = 0
  done.value = false
}

function submit() {
  if (!question.value.trim()) {
    ElMessage.warning('请输入研究问题')
    return
  }
  if (!kbIds.value.length) {
    ElMessage.warning('请至少选择一个知识库')
    return
  }
  reset()
  running.value = true
  activeUuid = ''
  startTs = performance.now()
  timer = window.setInterval(() => {
    elapsed.value = performance.now() - startTs
  }, 200)

  const taskId = `ui-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 8)}`
  closeStream = streamAgentResearch(
    {
      taskId,
      question: question.value.trim(),
      knowledgeBaseIds: kbIds.value,
      wiki: wikiEnabled.value,
      graph: graphEnabled.value,
    },
    onEvent,
    (err) => {
      finish()
      ElMessage.error((err as Error).message || 'Agent 流式连接失败')
    },
  )
}

function onEvent(event: AgentEvent) {
  // delta: 流式补全文本
  if (event.event_type === 'delta') {
    const text = (event.data as { text?: string } | undefined)?.text
    if (text) streamingText.value += text
    return
  }
  // 其余事件进入轨迹线
  nodes.value.push({
    eventType: event.event_type,
    node: event.node_name,
    status: event.status || null,
    summary: event.summary || '',
    error: event.error || null,
    duration: event.duration_ms ?? null,
  })
  switch (event.event_type) {
    case 'task_start':
    case 'task_meta':
      if (event.task_id) activeUuid = event.task_id
      break
    case 'node_done': {
      const data = event.data as { route?: string } | undefined
      if (data?.route) route.value = data.route
      break
    }
    case 'task_done': {
      const result = (event.data as { result?: Record<string, unknown> } | undefined)?.result
      answer.value = String(result?.answer ?? streamingText.value)
      route.value = String(result?.route ?? route.value)
      tokenCount.value = Number(result?.totalTokens ?? 0)
      const report = result?.citationReport as { matched?: number; total?: number } | undefined
      if (report) citationReport.value = `${report.matched ?? 0}/${report.total ?? 0} 引用匹配`
      sources.value = (result?.sources as SourceItem[] | undefined) ?? []
      finish('COMPLETED')
      break
    }
    case 'task_failed':
      finish('FAILED')
      ElMessage.error(event.error || '任务失败')
      break
    case 'task_cancelled':
      finish('CANCELLED')
      break
    default:
      break
  }
}

function finish(_status = '') {
  if (answer.value === '' && streamingText.value) answer.value = streamingText.value
  running.value = false
  done.value = true
  if (timer) {
    clearInterval(timer)
    timer = null
  }
  loadTasks()
}

async function cancelRun() {
  // 1. 置服务端取消标记(事件边界生效, 后续事件不再落库/下发)
  const uuid = activeUuid
  closeStream?.()
  closeStream = null
  if (uuid) {
    try {
      const res = await fetchAgentTasks({ page: 1, size: 50 })
      const target = res.records.find((t) => t.taskUuid === uuid)
      if (target && target.status === 'RUNNING') await cancelAgentTask(target.id)
    } catch {
      /* 取消失败不阻塞本地停止 */
    }
  }
  // 2. 本地停止计时与渲染
  running.value = false
  done.value = true
  if (timer) {
    clearInterval(timer)
    timer = null
  }
  await loadTasks()
}

async function loadTasks() {
  try {
    const res = await fetchAgentTasks({ page: 1, size: 20 })
    tasks.value = res.records
  } catch {
    /* 拦截器已提示 */
  }
}

/** 历史回放: 从持久化轨迹重建(不含 delta 文本) */
async function replay(task: AgentTask) {
  reset()
  try {
    const detail = await fetchAgentTask(task.id)
    nodes.value = detail.events.map((e) => ({
      eventType: e.eventType,
      node: e.nodeName || '',
      status: e.status,
      summary: e.summary || '',
      error: null,
      duration: e.durationMs,
    }))
    if (task.result) {
      try {
        const r = JSON.parse(task.result)
        answer.value = r.answer ?? ''
        route.value = r.route ?? ''
        sources.value = r.sources ?? []
        tokenCount.value = r.totalTokens ?? 0
      } catch {
        /* 结果格式异常忽略 */
      }
    }
    done.value = true
    elapsed.value = task.totalMs
  } catch {
    /* 拦截器已提示 */
  }
}

onMounted(async () => {
  await kbStore.load()
  if (kbStore.currentId) kbIds.value = [kbStore.currentId]
  loadTasks()
})

onBeforeUnmount(() => {
  closeStream?.()
  if (timer) clearInterval(timer)
})
</script>

<style scoped>
.workbench {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 300px;
  gap: 16px;
  align-items: stretch;
  flex: 1 1 auto;
  min-height: 0;
}
.main-col {
  display: flex;
  flex-direction: column;
  min-height: 0;
}
@media (max-width: 1100px) {
  .workbench {
    grid-template-columns: 1fr;
  }
}
.pad {
  padding: 18px 20px;
}
.query-controls {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-top: 10px;
  flex-wrap: wrap;
}
.kb-multi {
  min-width: 260px;
}
.spacer {
  flex: 1;
}
.result-block {
  margin-top: 18px;
  border-top: 1px solid var(--border-color-lighter);
  padding-top: 16px;
}
.trace-meta {
  font-size: 11.5px;
  color: var(--text-faint);
  margin-left: 8px;
}
.warn-tag {
  margin-left: 6px;
}
.work-split {
  flex: 1 1 auto;
  min-height: 0;
  display: grid;
  grid-template-columns: 300px minmax(0, 1fr);
  gap: 20px;
}
@media (max-width: 1400px) {
  .work-split {
    grid-template-columns: 1fr;
  }
}
.answer {
  min-width: 0;
}
.node-error {
  color: var(--danger);
  font-size: 11.5px;
  margin-top: 2px;
}
.cite-report {
  margin-top: 10px;
  font-size: 12px;
  color: var(--accent-strong);
  border-top: 1px dashed var(--border-color);
  padding-top: 8px;
}
.side-col {
  position: sticky;
  top: 12px;
  max-height: calc(100vh - 82px);
  overflow-y: auto;
}
.task-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.task-item {
  padding: 8px 10px;
  border: 1px solid var(--border-color-lighter);
  border-radius: 8px;
  cursor: pointer;
  transition: border-color 0.15s;
}
.task-item:hover {
  border-color: var(--accent-deep);
}
.task-q {
  font-size: 12.5px;
  color: var(--text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.task-meta {
  display: flex;
  gap: 10px;
  margin-top: 4px;
  font-size: 11px;
  color: var(--text-faint);
}
.task-meta .status.completed { color: var(--success); }
.task-meta .status.failed { color: var(--danger); }
.task-meta .status.cancelled { color: var(--warning); }
.task-meta .status.running { color: var(--accent-strong); }
.dim {
  color: var(--text-secondary);
}

@media (max-width: 760px) {
  .pad {
    padding: 14px;
  }
  .query-controls {
    align-items: stretch;
    gap: 10px;
  }
  .kb-multi {
    min-width: 0;
    width: 100%;
  }
  .query-controls .spacer {
    display: none;
  }
  .query-controls .el-button {
    flex: 1;
  }
  .side-col {
    position: static;
    max-height: 260px;
  }
}
</style>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2 class="page-title">评测实验室</h2>
        <p class="page-subtitle">
          变体对比: Baseline / Adaptive / Wiki+RAG / Wiki+Graph / Full Agentic · Top-K 与消融实验 · 人工评分与 CSV 导出
        </p>
      </div>
    </div>

    <!-- 发起实验 -->
    <el-card shadow="never" class="run-card">
      <template #header><span class="card-title">发起评测任务</span></template>
      <el-form :model="runForm" label-width="110px" inline>
        <el-form-item label="任务名称">
          <el-input v-model="runForm.name" placeholder="如: 变体D-Full Agentic" style="width: 220px" />
        </el-form-item>
        <el-form-item label="实验模式">
          <el-radio-group v-model="runForm.mode">
            <el-radio-button value="LLM_ONLY">LLM Only(对照)</el-radio-button>
            <el-radio-button value="RAG_LLM">RAG + LLM</el-radio-button>
            <el-radio-button value="AGENTIC">Full Agentic</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="runForm.mode !== 'LLM_ONLY'" label="知识库">
          <el-select v-model="runForm.knowledgeBaseId" placeholder="选择知识库" style="width: 200px">
            <el-option v-for="kb in kbList" :key="kb.id" :label="kb.name" :value="kb.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="数据集">
          <el-select v-model="runForm.datasetId" placeholder="选择数据集" style="width: 200px">
            <el-option v-for="d in datasets" :key="d.id" :label="`${d.name} (${d.itemCount}题)`" :value="d.id" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="runForm.mode === 'RAG_LLM'" label="检索策略">
          <el-select v-model="runForm.retrievalStrategy" style="width: 160px">
            <el-option label="向量" value="vector" />
            <el-option label="混合(向量+BM25)" value="hybrid" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="runForm.mode === 'RAG_LLM'" label="Reranker">
          <el-switch v-model="runForm.enableReranker" />
        </el-form-item>
        <el-form-item v-if="runForm.mode === 'RAG_LLM'" label="Top-K">
          <el-select v-model="runForm.topK" style="width: 110px">
            <el-option v-for="k in [1, 3, 5, 10]" :key="k" :label="`K=${k}`" :value="k" />
          </el-select>
        </el-form-item>
        <el-form-item label="Temperature">
          <el-input-number v-model="runForm.temperature" :min="0" :max="2" :step="0.1" style="width: 110px" />
        </el-form-item>
        <el-form-item v-if="runForm.mode === 'RAG_LLM'" label="Adaptive">
          <el-switch v-model="runForm.adaptive" />
          <span class="form-hint">Security-Aware 自适应检索(路由+门控+动态上下文)</span>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="running" @click="onRun">
            <el-icon><VideoPlay /></el-icon>&nbsp;运行实验
          </el-button>
        </el-form-item>
      </el-form>
      <!-- CYBERRAG X 变体开关: 变体 B(Wiki+RAG) / C(Wiki+Graph) / D(Full Agentic);
           AGENTIC 模式下 Agent 编排器内部自行路由, 检索参数不再生效 -->
      <el-form
        v-if="runForm.mode !== 'LLM_ONLY'"
        :model="runForm"
        label-width="110px"
        inline
        class="ablation-form"
      >
        <el-form-item label="变体增强">
          <el-checkbox v-model="runForm.wiki">Wiki 检索(B)</el-checkbox>
          <el-checkbox v-model="runForm.graph">图谱扩展(C)</el-checkbox>
          <el-checkbox v-if="runForm.mode === 'RAG_LLM'" v-model="runForm.useAgent">Agent 工作流(D)</el-checkbox>
          <span class="form-hint">显式传参固定变量: 基线(A)全不勾, B=+Wiki, C=+Wiki+图谱, D=Agent 工作流或切 AGENTIC 模式</span>
        </el-form-item>
      </el-form>
      <!-- Adaptive 消融开关(仅 RAG + Adaptive 模式有意义; 不勾选 = 跟随全局配置) -->
      <el-form
        v-if="runForm.mode === 'RAG_LLM' && runForm.adaptive"
        :model="runForm"
        label-width="110px"
        inline
        class="ablation-form"
      >
        <el-form-item label="消融开关">
          <el-checkbox v-model="runForm.entityBoost">实体加权</el-checkbox>
          <el-checkbox v-model="runForm.rerankGating">门控重排</el-checkbox>
          <el-checkbox v-model="runForm.dynamicContext">动态上下文</el-checkbox>
          <el-checkbox v-model="runForm.useCaches">缓存</el-checkbox>
        </el-form-item>
      </el-form>
      <el-alert type="info" :closable="false">
        <template #title>
          提示: 变体对比 = 同一数据集依次运行 A(RAG 全不勾)→ B(+Wiki)→ C(+Wiki+图谱)→ D(AGENTIC 模式);
          固定其他参数依次设置 K=1/3/5/10 即完成 Top-K 实验; Adaptive 消融取消勾选对应开关(不勾选即该模块关闭),
          对比实验请保持"缓存"关闭以测真实延迟。所有指标均来自真实运行结果。
        </template>
      </el-alert>
    </el-card>

    <!-- 任务列表 -->
    <el-card shadow="never">
      <template #header>
        <div class="table-head">
          <span class="card-title">评测任务</span>
          <el-button
            size="small"
            :disabled="selectedTasks.length < 2"
            @click="onCompare"
          >
            对比选中任务 ({{ selectedTasks.length }})
          </el-button>
        </div>
      </template>
      <el-table :data="tasks" @selection-change="(rows: any[]) => (selectedTasks = rows)" v-loading="loadingTasks">
        <el-table-column type="selection" width="44" />
        <el-table-column prop="id" label="ID" width="60" />
        <el-table-column prop="name" label="任务名称" min-width="150" show-overflow-tooltip />
        <el-table-column label="模式" width="110" align="center">
          <template #default="{ row }">
            <el-tag v-if="row.mode === 'AGENTIC'" type="warning" size="small" effect="dark">Agentic</el-tag>
            <el-tag v-else :type="row.mode === 'RAG_LLM' ? 'success' : 'info'" size="small">
              {{ row.mode === 'RAG_LLM' ? 'RAG + LLM' : 'LLM Only' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="变体/参数" width="230" align="center">
          <template #default="{ row }">
            <span class="mono">K={{ row.topK }}{{ row.chunkSize ? ` · CS=${row.chunkSize}` : '' }}{{ row.retrievalStrategy === 'hybrid' ? ' · 混合' : '' }}{{ row.enableReranker === 1 ? ' · 重排' : '' }}</span>
            <el-tag v-if="row.adaptiveEnabled === 1" type="primary" size="small" effect="plain" style="margin-left: 4px">自适应</el-tag>
            <el-tag v-if="row.wikiEnabled === 1" class="x-tag wiki" size="small" effect="plain">Wiki</el-tag>
            <el-tag v-if="row.graphEnabled === 1" class="x-tag" size="small" effect="plain">Graph</el-tag>
            <el-tag v-if="row.useAgent === 1" class="x-tag agent" size="small" effect="plain">Agent</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="进度" width="110" align="center">
          <template #default="{ row }">{{ row.completed }}/{{ row.total }} <span v-if="row.failed" class="fail">({{ row.failed }}失败)</span></template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-tag :type="taskStatusType(row.status)" size="small">{{ taskStatusText(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="160">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="230" fixed="right">
          <template #default="{ row }">
            <el-button size="small" text type="primary" @click="openDetail(row)">结果</el-button>
            <el-button v-if="userStore.isAdmin" size="small" text @click="exportCsv(row.id)">CSV</el-button>
            <el-popconfirm title="删除任务及其全部结果?" @confirm="onDeleteTask(row.id)">
              <template #reference>
                <el-button size="small" text type="danger">删除</el-button>
              </template>
            </el-popconfirm>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 任务详情抽屉 -->
    <el-drawer v-model="detailVisible" size="70%" :title="detailTitle">
      <template v-if="summary">
        <div class="metrics-grid">
          <div class="metric-box">
            <div class="m-title">自动指标</div>
            <el-descriptions :column="2" border size="small">
              <el-descriptions-item label="检索命中率">{{ pct(summary.metrics?.retrievalHitRate) }}</el-descriptions-item>
              <el-descriptions-item label="MRR">{{ pct(summary.metrics?.mrr) }}</el-descriptions-item>
              <el-descriptions-item label="Precision@K">
                <el-tooltip content="标准 P@K = Top-K 截断内期望来源片段数 / K(阈值过滤致返回数<K时缺失位按不相关计)" placement="top">
                  <span>{{ pct(summary.metrics?.precisionAtK) }}</span>
                </el-tooltip>
              </el-descriptions-item>
              <el-descriptions-item label="Recall@K">{{ pct(summary.metrics?.recallAtK) }}</el-descriptions-item>
              <el-descriptions-item label="nDCG@K">
                <el-tooltip content="折扣累计增益(二值相关性标准实现: 期望来源出现在第 r 位计 1/log2(r+1), 按 IDCG 归一)" placement="top">
                  <span>{{ pct(summary.metrics?.ndcgAtK) }}</span>
                </el-tooltip>
              </el-descriptions-item>
              <el-descriptions-item label="答案关键词准确率">{{ pct(summary.metrics?.answerKeywordAccuracy) }}</el-descriptions-item>
              <el-descriptions-item label="引用编号有效率">
                <el-tooltip
                  content="回答中 [n] 引用编号指向真实检索来源的比例; 仅校验编号有效性, 不验证引用文本是否语义支持该结论"
                  placement="top"
                >
                  <span>{{ pct(citationOf(summary.metrics)) }}</span>
                </el-tooltip>
              </el-descriptions-item>
              <el-descriptions-item label="平均总耗时">{{ ms(summary.metrics?.avgTotalTimeMs) }}</el-descriptions-item>
              <el-descriptions-item label="平均检索耗时">{{ ms(summary.metrics?.avgRetrievalTimeMs) }}</el-descriptions-item>
              <el-descriptions-item label="平均生成耗时">{{ ms(summary.metrics?.avgGenerationTimeMs) }}</el-descriptions-item>
            </el-descriptions>
          </div>
          <!-- Performance Detail: 仅自适应任务逐题记录(非自适应任务无值) -->
          <div class="metric-box" v-if="summary.metrics?.rerankActivationRate != null || summary.metrics?.avgContextTokens != null">
            <div class="m-title">Performance Detail (自适应)</div>
            <el-descriptions :column="2" border size="small">
              <el-descriptions-item label="重排激活率">
                <el-tooltip content="触发交叉编码器重排的题目占比(门控目标: 低调用率下保持检索质量)" placement="top">
                  <span>{{ pct(summary.metrics?.rerankActivationRate) }}</span>
                </el-tooltip>
              </el-descriptions-item>
              <el-descriptions-item label="平均上下文 Token">
                <el-tooltip content="送入 LLM 的上下文规模(启发式估算口径), 反映动态上下文预算的裁剪效果" placement="top">
                  <span>{{ summary.metrics?.avgContextTokens?.toFixed(0) ?? '-' }}</span>
                </el-tooltip>
              </el-descriptions-item>
              <el-descriptions-item label="路由分布" :span="2">
                <span class="mono">{{ routeDistribution(detailResults) || '-' }}</span>
              </el-descriptions-item>
            </el-descriptions>
          </div>
          <div class="metric-box" v-if="summary.manualMetrics">
            <div class="m-title">人工评分 ({{ summary.manualMetrics.scoredCount }} 题已评)</div>
            <el-descriptions :column="2" border size="small">
              <el-descriptions-item label="正确性">{{ summary.manualMetrics.avgCorrectness.toFixed(2) }} / 5</el-descriptions-item>
              <el-descriptions-item label="相关性">{{ summary.manualMetrics.avgRelevance.toFixed(2) }} / 5</el-descriptions-item>
              <el-descriptions-item label="完整性">{{ summary.manualMetrics.avgCompleteness.toFixed(2) }} / 5</el-descriptions-item>
              <el-descriptions-item label="幻觉率">
                <span :class="summary.manualMetrics.hallucinationRate > 0.3 ? 'fail' : 'ok'">
                  {{ (summary.manualMetrics.hallucinationRate * 100).toFixed(1) }}%
                </span>
              </el-descriptions-item>
            </el-descriptions>
          </div>
        </div>

        <el-table :data="detailResults" size="small" class="result-table" max-height="520">
          <el-table-column prop="itemId" label="题号" width="60" />
          <el-table-column prop="question" label="问题" min-width="170" show-overflow-tooltip />
          <el-table-column label="回答" min-width="220">
            <template #default="{ row }">
              <el-popover placement="left" width="420" trigger="click">
                <template #reference>
                  <span class="answer-preview">{{ (row.answer || '').slice(0, 60) || '(空)' }}</span>
                </template>
                <div class="answer-full">{{ row.answer }}</div>
              </el-popover>
            </template>
          </el-table-column>
          <el-table-column label="检索命中" width="80" align="center">
            <template #default="{ row }">
              <span v-if="row.retrievalHit === 1" class="ok">✓</span>
              <span v-else-if="row.retrievalHit === 0" class="fail">✗</span>
              <span v-else>-</span>
            </template>
          </el-table-column>
          <el-table-column label="P@K" width="70" align="center">
            <template #default="{ row }">{{ row.precisionAtK != null ? row.precisionAtK.toFixed(2) : '-' }}</template>
          </el-table-column>
          <el-table-column label="nDCG@K" width="80" align="center">
            <template #default="{ row }">{{ row.ndcgAtK != null ? row.ndcgAtK.toFixed(2) : '-' }}</template>
          </el-table-column>
          <el-table-column label="关键词" width="80" align="center">
            <template #default="{ row }">{{ row.keywordHitRate != null ? (row.keywordHitRate * 100).toFixed(0) + '%' : '-' }}</template>
          </el-table-column>
          <!-- Performance Detail: 自适应路由 / 门控重排 / 动态上下文规模 -->
          <el-table-column label="路由" width="92" align="center">
            <template #default="{ row }">
              <el-tag v-if="row.route" :type="routeTagType(row.route)" size="small" effect="plain">{{ row.route }}</el-tag>
              <span v-else>-</span>
            </template>
          </el-table-column>
          <el-table-column label="重排" width="62" align="center">
            <template #default="{ row }">
              <span v-if="row.rerankUsed === 1" class="ok">✓</span>
              <span v-else-if="row.rerankUsed === 0" class="skip-mark">跳过</span>
              <span v-else>-</span>
            </template>
          </el-table-column>
          <el-table-column label="上下文Token" width="92" align="center">
            <template #default="{ row }">{{ row.contextTokens != null ? row.contextTokens : '-' }}</template>
          </el-table-column>
          <el-table-column label="引用" width="70" align="center">
            <template #default="{ row }">
              <el-tooltip content="该题引用编号有效率 > 50% 记为有效(仅校验编号存在)" placement="top">
                <span v-if="row.citationMatched === 1" class="ok">✓</span>
                <span v-else-if="row.citationMatched === 0" class="fail">✗</span>
                <span v-else>-</span>
              </el-tooltip>
            </template>
          </el-table-column>
          <el-table-column label="耗时(ms)" width="90" align="center">
            <template #default="{ row }">{{ row.totalTime }}</template>
          </el-table-column>
          <el-table-column label="人工评分" width="95" align="center">
            <template #default="{ row }">
              <span v-if="row.manualScored" class="mono">{{ row.manualCorrectness }}/{{ row.manualRelevance }}/{{ row.manualCompleteness }}{{ row.manualHallucination ? '⚠' : '' }}</span>
              <span v-else class="un-scored">未评</span>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="80" fixed="right" v-if="userStore.isAdmin">
            <template #default="{ row }">
              <el-button size="small" text type="primary" @click="openScore(row)">评分</el-button>
            </template>
          </el-table-column>
        </el-table>
      </template>
    </el-drawer>

    <!-- 人工评分对话框 -->
    <el-dialog v-model="scoreVisible" title="人工评分" width="440px">
      <div class="score-question">问题: {{ scoreTarget?.question }}</div>
      <el-form label-width="110px">
        <el-form-item label="正确性 (1-5)">
          <el-rate v-model="scoreForm.correctness" :max="5" />
        </el-form-item>
        <el-form-item label="相关性 (1-5)">
          <el-rate v-model="scoreForm.relevance" :max="5" />
        </el-form-item>
        <el-form-item label="完整性 (1-5)">
          <el-rate v-model="scoreForm.completeness" :max="5" />
        </el-form-item>
        <el-form-item label="是否存在幻觉">
          <el-switch v-model="scoreForm.hallucination" active-text="存在" inactive-text="不存在" />
        </el-form-item>
        <el-form-item label="评语">
          <el-input v-model="scoreForm.comment" type="textarea" :rows="2" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="scoreVisible = false">取消</el-button>
        <el-button type="primary" @click="onSubmitScore">提交评分</el-button>
      </template>
    </el-dialog>

    <!-- 对比结果对话框 -->
    <el-dialog v-model="compareVisible" title="多任务指标对比" width="900px">
      <el-table :data="compareRows" size="small" border>
        <el-table-column prop="name" label="任务" min-width="140" fixed="left" />
        <el-table-column prop="mode" label="模式" width="100" align="center" />
        <el-table-column prop="topK" label="K" width="50" align="center" />
        <el-table-column label="策略" width="120" align="center">
          <template #default="{ row }">
            <span>{{ variantLabel(row) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="检索命中率" width="100" align="center">
          <template #default="{ row }">{{ pct(row.metrics?.retrievalHitRate) }}</template>
        </el-table-column>
        <el-table-column label="P@K" width="80" align="center">
          <template #default="{ row }">{{ pct(row.metrics?.precisionAtK) }}</template>
        </el-table-column>
        <el-table-column label="nDCG@K" width="82" align="center">
          <template #default="{ row }">{{ pct(row.metrics?.ndcgAtK) }}</template>
        </el-table-column>
        <el-table-column label="MRR" width="72" align="center">
          <template #default="{ row }">{{ pct(row.metrics?.mrr) }}</template>
        </el-table-column>
        <el-table-column label="关键词准确率" width="110" align="center">
          <template #default="{ row }">{{ pct(row.metrics?.answerKeywordAccuracy) }}</template>
        </el-table-column>
        <el-table-column label="引用编号有效率" width="110" align="center">
          <template #default="{ row }">{{ pct(citationOf(row.metrics)) }}</template>
        </el-table-column>
        <el-table-column label="重排激活率" width="92" align="center">
          <template #default="{ row }">{{ pct(row.metrics?.rerankActivationRate) }}</template>
        </el-table-column>
        <el-table-column label="平均耗时" width="95" align="center">
          <template #default="{ row }">{{ ms(row.metrics?.avgTotalTimeMs) }}</template>
        </el-table-column>
        <el-table-column label="平均Token" width="95" align="center">
          <template #default="{ row }">{{ row.metrics?.avgTotalTokens?.toFixed(0) ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="上下文Token" width="95" align="center">
          <template #default="{ row }">{{ row.metrics?.avgContextTokens?.toFixed(0) ?? '-' }}</template>
        </el-table-column>
      </el-table>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import axios from 'axios'
import {
  listDatasets, listTasks, runTask, taskSummary, taskResults, deleteTask,
  submitManualScore, compareTasks, type EvalDataset, type EvalTask, type EvalResult, type TaskSummary,
} from '@/api/evaluation'
import { listEnabledKb, type KnowledgeBase } from '@/api/kb'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()
const datasets = ref<EvalDataset[]>([])
const kbList = ref<KnowledgeBase[]>([])
const tasks = ref<EvalTask[]>([])
const selectedTasks = ref<EvalTask[]>([])
const loadingTasks = ref(false)
const running = ref(false)

const runForm = reactive<{
  name: string
  mode: 'LLM_ONLY' | 'RAG_LLM' | 'AGENTIC'
  datasetId: number | null
  knowledgeBaseId: number | null
  topK: number
  temperature: number
  retrievalStrategy: string
  enableReranker: boolean
  adaptive: boolean
  entityBoost: boolean
  rerankGating: boolean
  dynamicContext: boolean
  useCaches: boolean
  wiki: boolean
  graph: boolean
  useAgent: boolean
}>({ name: '', mode: 'RAG_LLM', datasetId: null, knowledgeBaseId: null, topK: 5, temperature: 0.3,
  retrievalStrategy: 'vector', enableReranker: false,
  // 消融默认: 三模块全开, 缓存关闭(E5 对比实验统一 use_caches=false 测真实延迟)
  adaptive: false, entityBoost: true, rerankGating: true, dynamicContext: true, useCaches: false,
  // CYBERRAG X 变体默认: 全关(变体 A 基线), 变体实验显式勾选固定变量
  wiki: false, graph: false, useAgent: false })

const detailVisible = ref(false)
const detailTitle = ref('')
const summary = ref<TaskSummary | null>(null)
const detailResults = ref<EvalResult[]>([])

const scoreVisible = ref(false)
const scoreTarget = ref<EvalResult | null>(null)
const scoreForm = reactive({ correctness: 3, relevance: 3, completeness: 3, hallucination: false, comment: '' })

const compareVisible = ref(false)
const compareRows = ref<Array<any>>([])

function formatTime(t: string) {
  return t ? t.replace('T', ' ').slice(0, 19) : '-'
}
function pct(v?: number | null) {
  return v == null ? '-' : (v * 100).toFixed(1) + '%'
}
/** 引用编号有效率: 新任务 JSON 为 citationValidity, 修复前落库的历史任务为 citationAccuracy */
function citationOf(metrics?: { citationValidity?: number | null; citationAccuracy?: number | null } | null) {
  return metrics?.citationValidity ?? metrics?.citationAccuracy
}
function ms(v?: number | null) {
  return v == null ? '-' : v.toFixed(0) + 'ms'
}
function taskStatusType(s: string) {
  return { COMPLETED: 'success', FAILED: 'danger', RUNNING: 'warning', PENDING: 'info' }[s] || 'info'
}
function taskStatusText(s: string) {
  return { COMPLETED: '已完成', FAILED: '失败', RUNNING: '运行中', PENDING: '等待' }[s] || s
}

/** 自适应路由标签配色 */
function routeTagType(route: string) {
  return ({ EXACT: 'success', FAST: 'primary', HYBRID: 'warning', DECOMPOSE: 'danger' } as Record<string, any>)[route] || 'info'
}

/** 详情结果的四路径路由分布, 如 "FAST×6 HYBRID×7 EXACT×2" */
function routeDistribution(results: EvalResult[]): string {
  const counts = new Map<string, number>()
  for (const r of results) {
    if (r.route) counts.set(r.route, (counts.get(r.route) || 0) + 1)
  }
  return [...counts.entries()].map(([k, v]) => `${k}×${v}`).join('  ')
}

/** 对比表策略列: 还原变体组合标签(LLM_ONLY / 向量+重排+自适应 / +Wiki+Graph / Agent) */
function variantLabel(row: any): string {
  if (row.mode === 'AGENTIC') return 'Full Agentic'
  if (row.mode === 'LLM_ONLY') return '纯 LLM'
  if (row.useAgent === 1) return 'RAG+Agent'
  let label = row.retrievalStrategy === 'hybrid' ? '混合' : '向量'
  if (row.enableReranker === 1) label += '+重排'
  if (row.adaptiveEnabled === 1) label += '+自适应'
  if (row.wikiEnabled === 1) label += '+Wiki'
  if (row.graphEnabled === 1) label += '+图谱'
  return label
}

async function loadTasks() {
  loadingTasks.value = true
  try {
    tasks.value = await listTasks()
    const anyRunning = tasks.value.some((t) => t.status === 'RUNNING' || t.status === 'PENDING')
    if (anyRunning) setTimeout(loadTasks, 4000)
  } finally {
    loadingTasks.value = false
  }
}

async function onRun() {
  if (!runForm.name.trim()) {
    ElMessage.warning('请输入任务名称')
    return
  }
  if (!runForm.datasetId) {
    ElMessage.warning('请选择数据集')
    return
  }
  if (runForm.mode !== 'LLM_ONLY' && !runForm.knowledgeBaseId) {
    ElMessage.warning('RAG/Agentic 模式请选择知识库')
    return
  }
  running.value = true
  try {
    await runTask({
      name: runForm.name,
      mode: runForm.mode,
      datasetId: runForm.datasetId,
      knowledgeBaseId: runForm.knowledgeBaseId ?? undefined,
      topK: runForm.topK,
      temperature: runForm.temperature,
      retrievalStrategy: runForm.mode === 'RAG_LLM' ? runForm.retrievalStrategy : undefined,
      enableReranker: runForm.mode === 'RAG_LLM' ? runForm.enableReranker : undefined,
      adaptive: runForm.mode === 'RAG_LLM' ? runForm.adaptive : undefined,
      entityBoost: runForm.mode === 'RAG_LLM' && runForm.adaptive ? runForm.entityBoost : undefined,
      rerankGating: runForm.mode === 'RAG_LLM' && runForm.adaptive ? runForm.rerankGating : undefined,
      dynamicContext: runForm.mode === 'RAG_LLM' && runForm.adaptive ? runForm.dynamicContext : undefined,
      useCaches: runForm.mode === 'RAG_LLM' && runForm.adaptive ? runForm.useCaches : undefined,
      // CYBERRAG X 变体: RAG/AGENTIC 模式显式传参固定变量(不跟随全局配置)
      wiki: runForm.mode !== 'LLM_ONLY' ? runForm.wiki : undefined,
      graph: runForm.mode !== 'LLM_ONLY' ? runForm.graph : undefined,
      useAgent: runForm.mode === 'RAG_LLM' ? runForm.useAgent : undefined,
    })
    ElMessage.success('任务已创建, 正在后台运行')
    loadTasks()
  } finally {
    running.value = false
  }
}

async function openDetail(task: EvalTask) {
  detailTitle.value = `任务 #${task.id} · ${task.name}`
  const [s, r] = await Promise.all([taskSummary(task.id), taskResults(task.id)])
  summary.value = s
  detailResults.value = r
  detailVisible.value = true
}

async function onDeleteTask(id: number) {
  await deleteTask(id)
  ElMessage.success('已删除')
  loadTasks()
}

function exportCsv(taskId: number) {
  const token = localStorage.getItem('cyberrag_token')
  axios
    .get(`/api/evaluation/tasks/${taskId}/export`, {
      responseType: 'blob',
      headers: { Authorization: `Bearer ${token}` },
    })
    .then((resp) => {
      const url = URL.createObjectURL(resp.data)
      const a = document.createElement('a')
      a.href = url
      a.download = `eval_task_${taskId}.csv`
      a.click()
      URL.revokeObjectURL(url)
    })
}

function openScore(row: EvalResult) {
  scoreTarget.value = row
  scoreForm.correctness = row.manualCorrectness || 3
  scoreForm.relevance = row.manualRelevance || 3
  scoreForm.completeness = row.manualCompleteness || 3
  scoreForm.hallucination = row.manualHallucination === 1
  scoreForm.comment = row.manualComment || ''
  scoreVisible.value = true
}

async function onSubmitScore() {
  if (!scoreTarget.value) return
  await submitManualScore(scoreTarget.value.id, { ...scoreForm })
  ElMessage.success('评分已提交')
  scoreVisible.value = false
  // 刷新详情
  if (summary.value?.task) openDetail(summary.value.task)
}

async function onCompare() {
  const ids = selectedTasks.value.map((t) => t.id)
  compareRows.value = await compareTasks(ids)
  compareVisible.value = true
}

const detailTask = computed(() => summary.value?.task)

onMounted(async () => {
  datasets.value = await listDatasets()
  if (datasets.value.length) runForm.datasetId = datasets.value[0].id
  kbList.value = await listEnabledKb()
  if (kbList.value.length) runForm.knowledgeBaseId = kbList.value[0].id
  loadTasks()
})
</script>

<style scoped>
.card-title {
  font-weight: 600;
  font-size: 14px;
}
.run-card {
  margin-bottom: 16px;
}
.table-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.mono {
  font-family: 'JetBrains Mono', Menlo, monospace;
  font-size: 12px;
}
.fail {
  color: var(--danger);
}
.ok {
  color: var(--success);
}
.un-scored {
  color: var(--text-secondary);
  font-size: 12px;
}
.metrics-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 14px;
  margin-bottom: 16px;
}
.metric-box .m-title {
  font-weight: 600;
  margin-bottom: 8px;
  font-size: 13.5px;
}
.answer-preview {
  cursor: pointer;
  color: var(--accent-strong);
}
.answer-full {
  max-height: 360px;
  overflow-y: auto;
  white-space: pre-wrap;
  line-height: 1.7;
  font-size: 13px;
}
.score-question {
  font-size: 13px;
  color: var(--text-secondary);
  margin-bottom: 14px;
}
.result-table {
  width: 100%;
}
.form-hint {
  margin-left: 10px;
  color: var(--text-secondary);
  font-size: 12px;
}
.ablation-form {
  margin-top: -12px;
}
.skip-mark {
  color: var(--text-secondary);
  font-size: 11.5px;
}
/* CYBERRAG X 变体标签配色: Wiki=紫(AI 编译产物), Graph=青, Agent=紫底强调 */
.x-tag {
  margin-left: 4px;
  color: var(--accent-strong);
  background: var(--accent-soft);
  border-color: transparent;
}
.x-tag.wiki {
  color: var(--ai-strong);
  background: var(--ai-soft);
}
.x-tag.agent {
  color: #faf9f5;
  background: var(--ai);
  border-color: transparent;
}
</style>

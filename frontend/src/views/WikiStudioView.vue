<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h1 class="page-title">Wiki 知识工作台 <span class="ai-mark">COMPILED</span></h1>
        <p class="page-subtitle">
          文档 → 证据抽取 → 结构化知识页面: 每条结论可回溯原文, 人工审核后进入检索增强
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
        <el-button :icon="Refresh" @click="loadAll">刷新</el-button>
      </div>
    </div>

    <el-tabs v-model="tab" class="tabs fill">
      <!-- ================= 页面库 ================= -->
      <el-tab-pane label="知识页面" name="pages">
        <div class="toolbar">
          <el-input
            v-model="pageQuery.keyword"
            placeholder="标题搜索"
            clearable
            class="kw"
            @change="loadPages"
          />
          <el-select v-model="pageQuery.status" placeholder="状态" clearable class="st" @change="loadPages">
            <el-option label="待审核" value="NEEDS_REVIEW" />
            <el-option label="已发布" value="PUBLISHED" />
            <el-option label="草稿" value="DRAFT" />
            <el-option label="证据冲突" value="CONFLICT" />
          </el-select>
          <el-select v-model="pageQuery.pageType" placeholder="类型" clearable class="st" @change="loadPages">
            <el-option label="漏洞" value="vulnerability" />
            <el-option label="防御" value="mitigation" />
            <el-option label="攻击技术" value="technique" />
            <el-option label="概念" value="concept" />
            <el-option label="综述" value="overview" />
          </el-select>
          <div class="spacer" />
          <span class="stats-note mono" v-if="stats">
            {{ stats.pageCount }} 页 · {{ stats.publishedCount }} 已发布 · {{ stats.needsReviewCount }} 待审
          </span>
          <el-button plain type="info" :icon="MagicStick" @click="importSample">导入示例</el-button>
        </div>

        <el-table :data="pages" v-loading="loadingPages" height="100%" class="panel-card table-card">
          <el-table-column prop="title" label="标题" min-width="180">
            <template #default="{ row }">
              <el-link type="primary" @click="openDetail(row.id)">{{ row.title }}</el-link>
            </template>
          </el-table-column>
          <el-table-column label="类型" width="100">
            <template #default="{ row }">
              <span class="mono dim">{{ row.pageType }}</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag size="small" :type="statusType(row.status)" effect="plain">{{ statusText(row.status) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="证据" width="70" align="center">
            <template #default="{ row }">
              <span class="mono">{{ row.sourceCount }}</span>
            </template>
          </el-table-column>
          <el-table-column label="版本" width="70" align="center">
            <template #default="{ row }">
              <span class="mono">v{{ row.version }}</span>
            </template>
          </el-table-column>
          <el-table-column label="来源" width="90" align="center">
            <template #default="{ row }">
              <span v-if="row.generatedBy === 'sample_import'" class="sample-mark">示例</span>
              <span v-else-if="row.generatedBy === 'llm'" class="ai-mark">LLM</span>
              <span v-else-if="row.generatedBy === 'rule'" class="cyan-mark">规则</span>
              <span v-else class="mono dim">{{ row.generatedBy }}</span>
            </template>
          </el-table-column>
          <el-table-column prop="updatedAt" label="更新时间" width="150">
            <template #default="{ row }">
              <span class="mono dim">{{ row.updatedAt?.slice(0, 16) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="230" fixed="right">
            <template #default="{ row }">
              <el-button link type="success" size="small" @click="review(row, true)">通过</el-button>
              <el-button link type="warning" size="small" @click="review(row, false)">驳回</el-button>
              <el-button link size="small" @click="openDetail(row.id)">详情</el-button>
              <el-button v-if="userStore.isAdmin" link type="danger" size="small" @click="removePage(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>
        <el-pagination
          v-model:current-page="pageQuery.page"
          :page-size="pageQuery.size"
          :total="pageTotal"
          layout="total, prev, pager, next"
          class="pager"
          @current-change="loadPages"
        />
      </el-tab-pane>

      <!-- ================= 编译任务 ================= -->
      <el-tab-pane label="编译任务" name="tasks">
        <div class="toolbar">
          <span class="hint">上传文档入库完成后将自动触发编译(可在 RAG 配置关闭); 也可在此跟踪与排查</span>
          <div class="spacer" />
          <el-button :icon="Refresh" @click="loadTasks">刷新</el-button>
        </div>
        <el-table :data="tasks" v-loading="loadingTasks" height="100%" class="panel-card table-card">
          <el-table-column prop="id" label="#" width="60">
            <template #default="{ row }"><span class="mono">#{{ row.id }}</span></template>
          </el-table-column>
          <el-table-column label="文档" width="120">
            <template #default="{ row }"><span class="mono">doc-{{ row.documentId }}</span></template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag size="small" :type="taskStatusType(row.status)" effect="plain">{{ row.status }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="页面" width="130">
            <template #default="{ row }">
              <span class="mono">+{{ row.pagesCreated }} / ~{{ row.pagesUpdated }}</span>
            </template>
          </el-table-column>
          <el-table-column label="图谱产物" width="120">
            <template #default="{ row }">
              <span class="mono">{{ row.entitiesCreated }} 实体 / {{ row.relationsCreated }} 关系</span>
            </template>
          </el-table-column>
          <el-table-column label="冲突/错误" min-width="200" show-overflow-tooltip>
            <template #default="{ row }">
              <span v-if="row.errorMsg" class="err-text">{{ row.errorMsg }}</span>
              <span v-else-if="row.conflicts" class="warn-text">存在来源冲突, 详见页面</span>
              <span v-else class="dim">—</span>
            </template>
          </el-table-column>
          <el-table-column prop="createdAt" label="时间" width="150">
            <template #default="{ row }">
              <span class="mono dim">{{ row.createdAt?.slice(0, 16) }}</span>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <!-- ================= 页面详情抽屉 ================= -->
    <el-drawer v-model="detailVisible" size="56%" :title="detail?.page.title || 'Wiki 页面'">
      <template v-if="detail">
        <div class="detail-meta">
          <el-tag size="small" :type="statusType(detail.page.status)" effect="plain">
            {{ statusText(detail.page.status) }}
          </el-tag>
          <span class="mono dim">v{{ detail.page.version }}</span>
          <span class="mono dim">{{ detail.page.pageType }}</span>
          <span v-if="detail.page.generatedBy === 'sample_import'" class="sample-mark">示例数据 · 非文档抽取</span>
          <span v-else class="ai-mark">{{ detail.page.generatedBy === 'llm' ? 'LLM 编译' : detail.page.generatedBy }}</span>
        </div>
        <p class="detail-summary">{{ detail.page.summary }}</p>

        <div class="section-title">证据引用 ({{ detail.sources.length }})</div>
        <div class="evidence-list">
          <div v-for="(s, i) in detail.sources" :key="s.id" class="evidence">
            <div class="evidence-head mono">
              [{{ i + 1 }}] 文档 #{{ s.documentId }} · 块 {{ s.chunkIndex }}
              <span v-if="s.pageNo">· 第 {{ s.pageNo }} 页</span>
            </div>
            <blockquote class="evidence-text">{{ s.evidenceText }}</blockquote>
          </div>
          <el-empty v-if="!detail.sources.length" description="无证据引用" :image-size="60" />
        </div>

        <div class="section-title">正文 (Markdown)</div>
        <MarkdownView :source="detail.page.contentMd || ''" />

        <div v-if="detail.linkedPages.length" class="section-title">关联页面</div>
        <div v-if="detail.linkedPages.length" class="linked">
          <el-link v-for="p in detail.linkedPages" :key="p.id" type="primary" @click="openDetail(p.id)">
            {{ p.title }}
          </el-link>
        </div>

        <div class="section-title">版本历史</div>
        <el-table :data="versions" size="small">
          <el-table-column label="版本" width="70">
            <template #default="{ row }"><span class="mono">v{{ row.version }}</span></template>
          </el-table-column>
          <el-table-column prop="changeSummary" label="变更" min-width="160" show-overflow-tooltip />
          <el-table-column prop="createdAt" label="时间" width="150">
            <template #default="{ row }"><span class="mono dim">{{ row.createdAt?.slice(0, 16) }}</span></template>
          </el-table-column>
          <el-table-column label="操作" width="80">
            <template #default="{ row }">
              <el-button link size="small" type="primary" @click="restore(row)">回滚</el-button>
            </template>
          </el-table-column>
        </el-table>

        <div class="drawer-actions">
          <el-button type="primary" plain :icon="Edit" @click="editVisible = true">人工修订</el-button>
          <el-button type="success" plain :icon="Select" @click="review(detail.page, true)">审核通过</el-button>
          <el-button type="warning" plain @click="review(detail.page, false)">驳回</el-button>
        </div>
      </template>
    </el-drawer>

    <!-- 人工修订对话框 -->
    <el-dialog v-model="editVisible" title="人工修订 Wiki 页面" width="640px">
      <el-form label-width="70px">
        <el-form-item label="摘要">
          <el-input v-model="editForm.summary" type="textarea" :rows="2" />
        </el-form-item>
        <el-form-item label="正文">
          <el-input v-model="editForm.contentMd" type="textarea" :rows="12" class="mono-edit" />
        </el-form-item>
        <el-form-item label="变更说明">
          <el-input v-model="editForm.changeSummary" placeholder="将生成新版本快照" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveEdit">保存为新版本</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Refresh, MagicStick, Edit, Select } from '@element-plus/icons-vue'
import MarkdownView from '@/components/MarkdownView.vue'
import { useUserStore } from '@/stores/user'
import { useKbStore } from '@/stores/kb'
import {
  fetchWikiPages,
  fetchWikiPage,
  fetchWikiVersions,
  fetchWikiStats,
  fetchCompileTasks,
  updateWikiPage,
  reviewWikiPage,
  restoreWikiVersion,
  deleteWikiPage,
  importWikiSample,
  type WikiPage,
  type WikiPageDetail,
  type WikiPageVersion,
  type WikiCompileTask,
} from '@/api/wiki'

const userStore = useUserStore()
const kbStore = useKbStore()
const tab = ref('pages')

const pages = ref<WikiPage[]>([])
const pageTotal = ref(0)
const loadingPages = ref(false)
const pageQuery = reactive({ page: 1, size: 15, keyword: '', status: '', pageType: '' })
const stats = ref<Record<string, unknown> | null>(null)

const tasks = ref<WikiCompileTask[]>([])
const loadingTasks = ref(false)

const detailVisible = ref(false)
const detail = ref<WikiPageDetail | null>(null)
const versions = ref<WikiPageVersion[]>([])

const editVisible = ref(false)
const saving = ref(false)
const editForm = reactive({ summary: '', contentMd: '', changeSummary: '' })

function requireKb(): number {
  if (!kbStore.currentId) {
    ElMessage.warning('请先在侧边栏选择知识库')
    throw new Error('no-kb')
  }
  return kbStore.currentId
}

function onKbChange(id: number) {
  kbStore.setCurrent(id)
  loadAll()
}

async function loadPages() {
  if (!kbStore.currentId) return
  loadingPages.value = true
  try {
    const res = await fetchWikiPages({
      page: pageQuery.page,
      size: pageQuery.size,
      kbId: kbStore.currentId,
      keyword: pageQuery.keyword || undefined,
      status: pageQuery.status || undefined,
      pageType: pageQuery.pageType || undefined,
    })
    pages.value = res.records
    pageTotal.value = res.total
  } finally {
    loadingPages.value = false
  }
}

async function loadTasks() {
  if (!kbStore.currentId) return
  loadingTasks.value = true
  try {
    const res = await fetchCompileTasks({ page: 1, size: 20, kbId: kbStore.currentId })
    tasks.value = res.records
  } finally {
    loadingTasks.value = false
  }
}

async function loadStats() {
  if (!kbStore.currentId) return
  stats.value = await fetchWikiStats(kbStore.currentId).catch(() => null)
}

function loadAll() {
  loadPages()
  loadTasks()
  loadStats()
}

async function openDetail(id: number) {
  detail.value = await fetchWikiPage(id)
  versions.value = await fetchWikiVersions(id).catch(() => [])
  editForm.summary = detail.value.page.summary || ''
  editForm.contentMd = detail.value.page.contentMd || ''
  editForm.changeSummary = ''
  detailVisible.value = true
}

async function review(page: WikiPage, approve: boolean) {
  await reviewWikiPage(page.id, approve)
  ElMessage.success(approve ? '已发布' : '已驳回为草稿')
  loadPages()
  loadStats()
  if (detail.value?.page.id === page.id && detailVisible.value) {
    detail.value = await fetchWikiPage(page.id)
  }
}

async function restore(version: WikiPageVersion) {
  if (!detail.value) return
  await restoreWikiVersion(detail.value.page.id, version.id)
  ElMessage.success(`已回滚到 v${version.version}(生成新版本)`)
  openDetail(detail.value.page.id)
  loadPages()
}

async function removePage(page: WikiPage) {
  await ElMessageBox.confirm(
    `确认删除页面「${page.title}」? 逻辑删除, 历史版本保留。`,
    '删除确认',
    { type: 'warning' },
  )
  await deleteWikiPage(page.id)
  ElMessage.success('已删除')
  loadPages()
  loadStats()
}

async function saveEdit() {
  if (!detail.value) return
  saving.value = true
  try {
    await updateWikiPage(detail.value.page.id, { ...editForm })
    ElMessage.success('已保存为新版本')
    editVisible.value = false
    await openDetail(detail.value.page.id)
    loadPages()
  } finally {
    saving.value = false
  }
}

async function importSample() {
  const kbId = requireKb()
  await ElMessageBox.confirm(
    '将导入明确标注为「示例数据」的 Wiki 页面(公开安全常识), 仅空库可用。示例数据会与真实编译数据隔离标识。',
    '导入示例',
    { type: 'info' },
  )
  await importWikiSample(kbId)
  ElMessage.success('示例页面已导入(标注为示例数据)')
  loadAll()
}

function statusType(status: string): 'success' | 'warning' | 'danger' | 'info' {
  if (status === 'PUBLISHED') return 'success'
  if (status === 'NEEDS_REVIEW') return 'warning'
  if (status === 'CONFLICT') return 'danger'
  return 'info'
}
function statusText(status: string) {
  return { PUBLISHED: '已发布', NEEDS_REVIEW: '待审核', DRAFT: '草稿', CONFLICT: '证据冲突' }[status] || status
}
function taskStatusType(status: string): 'success' | 'warning' | 'danger' | 'info' {
  if (status === 'COMPLETED') return 'success'
  if (status === 'RUNNING' || status === 'PENDING') return 'warning'
  if (status === 'FAILED') return 'danger'
  return 'info'
}

onMounted(async () => {
  await kbStore.load()
  loadAll()
})
</script>

<style scoped>
.header-actions {
  display: flex;
  gap: 10px;
}
.kb-select {
  width: 200px;
}
.tabs :deep(.el-tabs__header) {
  margin-bottom: 12px;
}
.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
  flex-wrap: wrap;
  flex: 0 0 auto;
}
.tabs {
  min-height: 0;
}
.tabs :deep(.el-tabs__content) {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.tabs :deep(.el-tab-pane) {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.kw {
  width: 200px;
}
.st {
  width: 120px;
}
.spacer {
  flex: 1;
}
.hint {
  font-size: 12.5px;
  color: var(--text-secondary);
}
.stats-note {
  font-size: 12px;
  color: var(--text-secondary);
  margin-right: 8px;
}
.table-card {
  overflow: hidden;
  flex: 1 1 auto;
  min-height: 0;
}
.pager {
  margin-top: 12px;
  justify-content: flex-end;
  flex: 0 0 auto;
}
.dim {
  color: var(--text-secondary);
  font-size: 12.5px;
}
.err-text {
  color: var(--danger);
  font-size: 12.5px;
}
.warn-text {
  color: var(--warning);
  font-size: 12.5px;
}
.detail-meta {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}
.detail-summary {
  color: var(--text-secondary);
  font-size: 13.5px;
  margin: 0 0 14px;
}
.evidence-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 16px;
}
.evidence-head {
  font-size: 11.5px;
  color: var(--text-faint);
}
.evidence-text {
  margin: 4px 0 0;
  padding: 6px 12px;
  border-left: 3px solid var(--ai);
  background: var(--ai-soft);
  border-radius: 4px;
  color: var(--text-secondary);
  font-size: 12.5px;
}
.linked {
  display: flex;
  gap: 14px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}
.drawer-actions {
  margin-top: 18px;
  padding-top: 14px;
  border-top: 1px solid var(--border-color);
}
.mono-edit :deep(textarea) {
  font-family: var(--font-mono);
  font-size: 12.5px;
}
</style>

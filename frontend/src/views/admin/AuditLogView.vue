<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h1 class="page-title">审计日志</h1>
        <p class="page-subtitle">关键操作结构化记录: 登录 / 编译 / 审核 / 评测 / 用户管理(不含任何敏感凭据)</p>
      </div>
      <el-button :icon="Refresh" @click="load">刷新</el-button>
    </div>

    <div class="toolbar">
      <el-select v-model="query.action" placeholder="动作过滤" clearable class="act" @change="load">
        <el-option v-for="a in actions" :key="a" :label="a" :value="a" />
      </el-select>
      <el-input
        v-model="userKw"
        placeholder="用户 ID 过滤"
        clearable
        class="uid"
        @change="onUserFilter"
      />
      <div class="spacer" />
      <span class="mono dim">{{ total }} 条记录</span>
    </div>

    <div class="fill table-wrap">
    <el-table :data="records" v-loading="loading" height="100%" class="panel-card table-card">
      <el-table-column prop="id" label="#" width="70">
        <template #default="{ row }"><span class="mono">{{ row.id }}</span></template>
      </el-table-column>
      <el-table-column label="时间" width="160">
        <template #default="{ row }"><span class="mono dim">{{ row.createdAt?.slice(0, 19) }}</span></template>
      </el-table-column>
      <el-table-column label="用户" width="120">
        <template #default="{ row }">
          <span v-if="row.username">{{ row.username }}</span>
          <span v-else class="mono dim">uid:{{ row.userId ?? '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="动作" width="140">
        <template #default="{ row }">
          <span class="act-tag mono" :class="actClass(row.action)">{{ row.action }}</span>
        </template>
      </el-table-column>
      <el-table-column label="目标" min-width="140">
        <template #default="{ row }">
          <span class="mono dim">{{ row.targetType || '—' }}:{{ row.targetId || '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="详情" min-width="260" show-overflow-tooltip>
        <template #default="{ row }">
          <span class="mono dim detail-json">{{ prettyDetail(row.detail) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="IP" width="120">
        <template #default="{ row }"><span class="mono dim">{{ row.ip || '—' }}</span></template>
      </el-table-column>
    </el-table>
    <el-pagination
      v-model:current-page="query.page"
      :page-size="query.size"
      :total="total"
      layout="total, prev, pager, next"
      class="pager"
      @current-change="load"
    />
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { Refresh } from '@element-plus/icons-vue'
import { fetchAuditLogs, type AuditLogItem } from '@/api/stats'

const records = ref<AuditLogItem[]>([])
const total = ref(0)
const loading = ref(false)
const userKw = ref('')
const query = reactive({ page: 1, size: 20, action: '' })

const actions = [
  'login', 'login_failed', 'wiki_compile', 'wiki_update', 'wiki_review', 'wiki_delete',
  'graph_import', 'graph_delete', 'agent_run', 'agent_cancel', 'eval_run',
  'kb_create', 'kb_delete', 'config_change', 'user_manage',
]

async function load() {
  loading.value = true
  try {
    const uid = /^\d+$/.test(userKw.value.trim()) ? Number(userKw.value.trim()) : undefined
    const res = await fetchAuditLogs({
      page: query.page,
      size: query.size,
      action: query.action || undefined,
      userId: uid,
    })
    records.value = res.records
    total.value = res.total
  } finally {
    loading.value = false
  }
}

function onUserFilter() {
  query.page = 1
  load()
}

function prettyDetail(detail: string | null): string {
  if (!detail) return '—'
  try {
    return JSON.stringify(JSON.parse(detail))
  } catch {
    return detail
  }
}

function actClass(action: string) {
  if (action.includes('failed') || action.includes('delete')) return 'bad'
  if (action.startsWith('wiki') || action.startsWith('graph')) return 'ai'
  if (action.startsWith('agent')) return 'cy'
  return ''
}

onMounted(load)
</script>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
}
.act {
  width: 200px;
}
.uid {
  width: 160px;
}
.spacer {
  flex: 1;
}
.dim {
  color: var(--text-secondary);
  font-size: 12.5px;
}
.detail-json {
  font-size: 11.5px;
}
.act-tag {
  font-size: 11px;
  padding: 1px 7px;
  border-radius: 4px;
  background: var(--bg-hover);
  color: var(--text-secondary);
}
.act-tag.bad {
  color: #bf4b32;
  background: rgba(194, 69, 45, 0.1);
}
.act-tag.ai {
  color: var(--ai-strong);
  background: var(--ai-soft);
}
.act-tag.cy {
  color: var(--accent-strong);
  background: var(--accent-soft);
}
.pager {
  margin-top: 12px;
  justify-content: flex-end;
  flex: 0 0 auto;
}
.table-card {
  flex: 1 1 auto;
  min-height: 0;
}
.toolbar {
  flex: 0 0 auto;
}
</style>

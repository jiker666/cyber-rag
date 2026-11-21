<template>
  <el-container class="shell">
    <!-- ============ 侧边栏 ============ -->
    <el-aside
      :width="collapsed ? '64px' : '232px'"
      class="rail"
      :class="{ 'is-mobile-open': mobileOpen }"
    >
      <div class="brand" @click="router.push('/command')">
        <div class="brand-mark">
          <el-icon :size="17"><Lock /></el-icon>
        </div>
        <div v-if="!collapsed" class="brand-text">
          <span class="brand-name">Cyber<em>RAG</em></span>
          <span class="brand-sub">Security Intelligence Workbench</span>
        </div>
      </div>

      <el-scrollbar class="rail-scroll">
        <nav class="rail-nav">
          <div v-for="group in menu" :key="group.label" class="rail-group">
            <div v-if="!collapsed" class="rail-group-label">{{ group.label }}</div>
            <router-link
              v-for="item in group.items"
              :key="item.path"
              :to="item.path"
              class="rail-item"
              :class="{ active: isActive(item.path) }"
              :title="item.title"
              @click="mobileOpen = false"
            >
              <el-icon :size="16"><component :is="item.icon" /></el-icon>
              <span v-if="!collapsed" class="rail-item-text">{{ item.title }}</span>
              <span v-if="item.ai && !collapsed" class="ai-mark">AI</span>
            </router-link>
          </div>
        </nav>
      </el-scrollbar>

      <div class="rail-foot">
        <div v-if="!collapsed" class="kb-picker">
          <el-select
            :model-value="kbStore.currentId"
            size="small"
            placeholder="选择知识库"
            class="kb-select"
            @change="kbStore.setCurrent($event as number)"
          >
            <el-option v-for="kb in kbStore.kbs" :key="kb.id" :value="kb.id" :label="kb.name" />
          </el-select>
        </div>
        <el-icon class="collapse-btn" @click="collapsed = !collapsed">
          <Expand v-if="collapsed" />
          <Fold v-else />
        </el-icon>
      </div>
    </el-aside>

    <!-- ============ 主体 ============ -->
    <div v-if="mobileOpen" class="mobile-scrim" @click="mobileOpen = false" />
    <el-container class="body" direction="vertical">
      <div class="topline">
        <el-button class="mobile-menu" text circle :icon="Menu" aria-label="打开导航" @click="mobileOpen = true" />
        <div class="crumbs">
          <span class="crumb-group">{{ activeGroup }}</span>
          <span class="crumb-sep">/</span>
          <span class="crumb-page">{{ activeTitle }}</span>
        </div>
        <span class="health" :class="aiOnline === null ? 'idle' : aiOnline ? 'ok' : 'err'">
          <span class="status-dot" :class="aiOnline === null ? 'idle' : aiOnline ? 'ok' : 'err'" />
          {{ aiOnline === null ? '检测中' : aiOnline ? 'RAG 服务在线' : 'RAG 服务离线' }}
        </span>
        <el-dropdown @command="onCommand">
          <span class="user-entry">
            <el-avatar :size="22" class="avatar">{{ userStore.nickname.slice(0, 1) }}</el-avatar>
            <span class="username">{{ userStore.nickname }}</span>
            <el-icon :size="12"><ArrowDown /></el-icon>
          </span>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="profile">
                <el-icon><User /></el-icon>个人中心
              </el-dropdown-item>
              <el-dropdown-item divided command="logout">
                <el-icon><SwitchButton /></el-icon>退出登录
              </el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>
      <el-main class="main">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Menu } from '@element-plus/icons-vue'
import { useUserStore } from '@/stores/user'
import { useKbStore } from '@/stores/kb'
import request from '@/api/request'

interface MenuItem {
  path: string
  title: string
  icon: string
  ai?: boolean
  adminOnly?: boolean
}
interface MenuGroup {
  label: string
  items: MenuItem[]
}

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const kbStore = useKbStore()
const collapsed = ref(false)
const mobileOpen = ref(false)
const aiOnline = ref<boolean | null>(null)

const menu = computed<MenuGroup[]>(() => {
  const groups: MenuGroup[] = [
    {
      label: '总览',
      items: [{ path: '/command', title: '指挥中心', icon: 'Monitor' }],
    },
    {
      label: '研究工作台',
      items: [
        { path: '/research', title: 'Agent 研究', icon: 'Promotion', ai: true },
        { path: '/chat', title: '智能问答', icon: 'ChatDotRound' },
        { path: '/conversations', title: '历史会话', icon: 'Clock' },
      ],
    },
    {
      label: '知识资产',
      items: [
        { path: '/knowledge', title: '知识库', icon: 'Collection' },
        { path: '/wiki', title: 'Wiki 工作台', icon: 'Notebook', ai: true },
        { path: '/graph', title: '图谱探索', icon: 'Share', ai: true },
        { path: '/documents', title: '文档管理', icon: 'FolderOpened', adminOnly: true },
      ],
    },
    {
      label: '实验室',
      items: [{ path: '/evaluation', title: '评测实验室', icon: 'DataAnalysis' }],
    },
    {
      label: '平台管理',
      items: [
        { path: '/settings/rag', title: 'RAG 配置', icon: 'Setting', adminOnly: true },
        { path: '/admin/audit', title: '审计日志', icon: 'DocumentChecked', adminOnly: true },
        { path: '/admin/users', title: '用户管理', icon: 'UserFilled', adminOnly: true },
      ],
    },
  ]
  return groups
    .map((g) => ({ ...g, items: g.items.filter((i) => !i.adminOnly || userStore.isAdmin) }))
    .filter((g) => g.items.length > 0)
})

const activeMenuPath = computed(() => {
  if (route.path.startsWith('/knowledge')) return '/knowledge'
  return route.path
})

const activeItem = computed(() => {
  for (const g of menu.value) {
    const hit = g.items.find((i) => i.path === activeMenuPath.value)
    if (hit) return { group: g.label, title: hit.title }
  }
  return { group: 'CYBERRAG X', title: (route.meta.title as string) || '' }
})
const activeGroup = computed(() => activeItem.value.group)
const activeTitle = computed(() => (route.meta.title as string) || activeItem.value.title)

function isActive(path: string) {
  return activeMenuPath.value === path
}

onMounted(async () => {
  userStore.refreshProfile()
  kbStore.load().catch(() => undefined)
  try {
    await request.get('/rag-config/runtime')
    aiOnline.value = true
  } catch {
    aiOnline.value = false
  }
})

function onCommand(cmd: string) {
  if (cmd === 'logout') {
    userStore.logout()
    router.push('/login')
  } else if (cmd === 'profile') {
    router.push('/profile')
  }
}
</script>

<style scoped>
.shell {
  height: 100%;
  width: 100%;
  min-width: 0;
  position: relative;
}
.rail {
  background: var(--bg-panel);
  border-right: 1px solid var(--border-color);
  display: flex;
  flex-direction: column;
  transition: width 0.2s ease;
  overflow: hidden;
  flex-shrink: 0;
  z-index: 20;
}
.body {
  flex-direction: column;
  height: 100%;
  flex: 1 1 auto;
  min-width: 0;
  min-height: 0;
}
.brand {
  display: flex;
  align-items: center;
  gap: 11px;
  padding: 18px 16px 16px;
  cursor: pointer;
  white-space: nowrap;
  border-bottom: 1px solid var(--border-color-lighter);
}
.brand-mark {
  width: 32px;
  height: 32px;
  border-radius: 9px;
  display: grid;
  place-items: center;
  color: #faf9f5;
  background: linear-gradient(135deg, #d97757, #c0563b);
  box-shadow: 0 2px 8px rgba(217, 119, 87, 0.35);
  flex-shrink: 0;
}
.brand-text {
  display: flex;
  flex-direction: column;
  line-height: 1.25;
  overflow: hidden;
}
.brand-name {
  font-family: var(--font-serif);
  font-size: 18px;
  font-weight: 600;
  letter-spacing: 0.3px;
  color: var(--text-primary);
}
.brand-name em {
  font-style: italic;
  color: var(--accent-strong);
}
.brand-sub {
  font-size: 8.5px;
  color: var(--text-faint);
  letter-spacing: 0.9px;
  text-transform: uppercase;
}
.rail-scroll {
  flex: 1;
}
.rail-nav {
  padding: 12px 10px 14px;
}
.rail-group {
  margin-bottom: 16px;
}
.rail-group-label {
  font-size: 10px;
  color: var(--text-faint);
  letter-spacing: 1.4px;
  padding: 0 10px 7px;
  text-transform: uppercase;
  font-weight: 600;
}
.rail-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8.5px 11px;
  margin: 1px 0;
  border-radius: 9px;
  color: var(--text-secondary);
  text-decoration: none;
  font-size: 13.5px;
  transition: background 0.15s, color 0.15s, box-shadow 0.15s;
}
.rail-item:hover {
  background: rgba(58, 52, 36, 0.06);
  color: var(--text-primary);
}
.rail-item.active {
  background: var(--bg-card);
  color: var(--accent-strong);
  box-shadow: 0 1px 2px rgba(58, 52, 36, 0.06), 0 2px 8px rgba(58, 52, 36, 0.06);
  font-weight: 600;
}
.rail-item.active .el-icon {
  color: var(--accent-strong);
}
.rail-item-text {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.rail-foot {
  padding: 10px 12px;
  border-top: 1px solid var(--border-color-lighter);
  display: flex;
  align-items: center;
  gap: 8px;
}
.kb-picker {
  flex: 1;
  min-width: 0;
}
.kb-select {
  width: 100%;
}
.collapse-btn {
  cursor: pointer;
  color: var(--text-secondary);
  font-size: 17px;
  flex-shrink: 0;
}
.collapse-btn:hover {
  color: var(--accent-strong);
}
.topline {
  height: 36px;
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 14px;
  padding: 0 34px 0 24px;
}
.crumbs {
  font-size: 12px;
  color: var(--text-faint);
  display: flex;
  gap: 7px;
  align-items: center;
  padding-right: 14px;
  border-right: 1px solid var(--border-color-lighter);
}
.crumb-group {
  letter-spacing: 0.5px;
}
.crumb-sep {
  color: var(--text-faint);
}
.crumb-page {
  color: var(--text-secondary);
  font-weight: 600;
  letter-spacing: 0.3px;
}
.health {
  display: inline-flex;
  align-items: center;
  font-size: 11.5px;
  color: var(--text-secondary);
  font-family: var(--font-mono);
}
.user-entry {
  display: flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
  color: var(--text-primary);
}
.avatar {
  background: linear-gradient(135deg, #d97757, #c0563b);
  color: #faf9f5;
  font-weight: 600;
  font-size: 12px;
}
.username {
  font-size: 12.5px;
  color: var(--text-secondary);
}
.main {
  background: var(--bg-base);
  padding: 0;
  height: 100%;
  flex: 1 1 auto;
  overflow: auto;
  min-width: 0;
  min-height: 0;
}
.mobile-menu,
.mobile-scrim {
  display: none;
}

@media (max-width: 760px) {
  .rail {
    position: fixed;
    inset: 0 auto 0 0;
    width: 232px !important;
    transform: translateX(-100%);
    transition: transform 0.22s ease;
    box-shadow: none;
  }
  .rail.is-mobile-open {
    transform: translateX(0);
    box-shadow: 16px 0 40px rgba(58, 52, 36, 0.16);
  }
  .mobile-scrim {
    display: block;
    position: fixed;
    inset: 0;
    z-index: 15;
    background: rgba(35, 34, 28, 0.28);
  }
  .mobile-menu {
    display: inline-flex;
    flex: 0 0 auto;
    color: var(--text-secondary);
    margin-right: auto;
  }
  .topline {
    height: 48px;
    padding: 0 14px;
    gap: 8px;
    border-bottom: 1px solid var(--border-color-lighter);
  }
  .crumbs {
    padding-right: 0;
    border-right: 0;
    min-width: 0;
  }
  .crumb-group,
  .crumb-sep {
    display: none;
  }
  .crumb-page {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .health,
  .username {
    display: none;
  }
}
</style>

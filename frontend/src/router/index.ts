import { createRouter, createWebHistory } from 'vue-router'
import { useUserStore } from '@/stores/user'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/login', name: 'login', component: () => import('@/views/LoginView.vue'), meta: { public: true } },
    { path: '/register', name: 'register', component: () => import('@/views/RegisterView.vue'), meta: { public: true } },
    {
      path: '/',
      component: () => import('@/layouts/AppShell.vue'),
      redirect: '/command',
      children: [
        // ---- 总览 ----
        { path: 'command', name: 'command-center', component: () => import('@/views/CommandCenterView.vue'), meta: { title: '指挥中心' } },
        { path: 'dashboard', redirect: '/command' },
        // ---- 研究工作台 ----
        { path: 'research', name: 'research', component: () => import('@/views/ResearchWorkbenchView.vue'), meta: { title: 'Agent 研究' } },
        { path: 'chat', name: 'chat', component: () => import('@/views/ChatView.vue'), meta: { title: '智能问答' } },
        { path: 'conversations', name: 'conversations', component: () => import('@/views/ConversationsView.vue'), meta: { title: '历史会话' } },
        // ---- 知识资产 ----
        { path: 'knowledge', name: 'knowledge', component: () => import('@/views/KnowledgeListView.vue'), meta: { title: '知识库' } },
        { path: 'knowledge/:id', name: 'knowledge-detail', component: () => import('@/views/KnowledgeDetailView.vue'), meta: { title: '知识库详情' } },
        { path: 'wiki', name: 'wiki-studio', component: () => import('@/views/WikiStudioView.vue'), meta: { title: 'Wiki 工作台' } },
        { path: 'graph', name: 'graph-explorer', component: () => import('@/views/GraphExplorerView.vue'), meta: { title: '图谱探索' } },
        { path: 'documents', name: 'documents', component: () => import('@/views/DocumentsView.vue'), meta: { title: '文档管理' } },
        // ---- 实验室 ----
        { path: 'evaluation', name: 'evaluation', component: () => import('@/views/EvaluationView.vue'), meta: { title: '评测实验室' } },
        // ---- 平台管理 ----
        { path: 'settings/rag', name: 'rag-settings', component: () => import('@/views/SettingsRagView.vue'), meta: { title: 'RAG 配置', admin: true } },
        { path: 'admin/audit', name: 'admin-audit', component: () => import('@/views/admin/AuditLogView.vue'), meta: { title: '审计日志', admin: true } },
        { path: 'admin/users', name: 'admin-users', component: () => import('@/views/admin/UserManageView.vue'), meta: { title: '用户管理', admin: true } },
        { path: 'profile', name: 'profile', component: () => import('@/views/ProfileView.vue'), meta: { title: '个人中心' } },
      ],
    },
    { path: '/:pathMatch(.*)*', redirect: '/command' },
  ],
})

router.beforeEach((to) => {
  const userStore = useUserStore()
  if (!to.meta.public && !userStore.token) {
    return { name: 'login', query: { redirect: to.fullPath } }
  }
  if (to.meta.admin && !userStore.isAdmin) {
    return { name: 'command-center' }
  }
  return true
})

export default router

import request from './request'

export interface Overview {
  kbCount: number
  documentCount: number
  chunkCount: number
  qaCount: number
  userCount: number
  conversationCount: number
  todayQaCount: number
  todayUserCount: number
}

export interface TrendPoint {
  date: string
  count: number
}

export interface CategoryStat {
  category: string
  count: number
}

export interface KbUsage {
  name: string
  value: number
}

export function fetchOverview(): Promise<Overview> {
  return request.get('/stats/overview')
}

export function fetchQaTrend(days = 7): Promise<TrendPoint[]> {
  return request.get('/stats/qa-trend', { params: { days } })
}

export function fetchHotCategories(limit = 6): Promise<CategoryStat[]> {
  return request.get('/stats/hot-categories', { params: { limit } })
}

export function fetchKbUsage(limit = 6): Promise<KbUsage[]> {
  return request.get('/stats/kb-usage', { params: { limit } })
}

export function fetchRecentQa(limit = 10): Promise<Array<Record<string, unknown>>> {
  return request.get('/stats/recent-qa', { params: { limit } })
}

// ===================== CYBERRAG X 扩展 =====================

export interface XOverview {
  wikiPageCount: number
  wikiNeedsReviewCount: number
  wikiConflictCount: number
  graphEntityCount: number
  graphRelationCount: number
  agentTaskCount: number
  agentRunningCount: number
  evalTaskCount: number
  compileTaskCount: number
  aiServiceUp: boolean
}

export interface ActivityItem {
  type: 'wiki_compile' | 'agent_run'
  id: number
  kbId: number
  status: string
  summary: string
  createdAt: string | null
}

export function fetchXOverview(): Promise<XOverview> {
  return request.get('/stats/x-overview')
}

export function fetchActivity(limit = 10): Promise<ActivityItem[]> {
  return request.get('/stats/activity', { params: { limit } })
}

export interface AuditLogItem {
  id: number
  userId: number | null
  username: string | null
  action: string
  targetType: string | null
  targetId: string | null
  detail: string | null
  requestId: string | null
  ip: string | null
  createdAt: string
}

export function fetchAuditLogs(params: {
  page: number
  size: number
  userId?: number
  action?: string
}): Promise<{ records: AuditLogItem[]; total: number }> {
  return request.get('/admin/audit', { params })
}

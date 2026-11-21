import request from './request'

/** Wiki 页面(知识层产物) */
export interface WikiPage {
  id: number
  knowledgeBaseId: number
  title: string
  pageType: string
  summary: string | null
  contentMd: string | null
  status: 'DRAFT' | 'PUBLISHED' | 'NEEDS_REVIEW' | 'CONFLICT'
  tags: string | null
  entityRefs: string | null
  linkedPageIds: string | null
  version: number
  compileTaskId: number | null
  generatedBy: string
  sourceCount: number
  createdBy: number | null
  reviewedBy: number | null
  reviewedAt: string | null
  createdAt: string
  updatedAt: string
}

export interface WikiPageVersion {
  id: number
  pageId: number
  version: number
  title: string
  summary: string | null
  contentMd: string | null
  changeSummary: string | null
  sourcesSnapshot: string | null
  createdBy: number | null
  createdAt: string
}

export interface WikiSourceRef {
  id: number
  pageId: number
  versionId: number | null
  documentId: number
  chunkIndex: number
  pageNo: number | null
  evidenceText: string | null
}

export interface WikiCompileTask {
  id: number
  knowledgeBaseId: number
  documentId: number
  status: 'PENDING' | 'RUNNING' | 'COMPLETED' | 'FAILED'
  pagesCreated: number
  pagesUpdated: number
  entitiesCreated: number
  relationsCreated: number
  conflicts: string | null
  result: string | null
  errorMsg: string | null
  startedAt: string | null
  finishedAt: string | null
  createdBy: number | null
  createdAt: string
}

export interface PageResult<T> {
  records: T[]
  total: number
}

export function triggerCompile(documentId: number, kbId: number): Promise<WikiCompileTask> {
  return request.post(`/wiki/compile/${documentId}`, null, { params: { kbId } })
}

export function fetchCompileTasks(params: { page: number; size: number; kbId?: number }): Promise<PageResult<WikiCompileTask>> {
  return request.get('/wiki/tasks', { params })
}

export function fetchWikiPages(params: {
  page: number
  size: number
  kbId?: number
  keyword?: string
  status?: string
  pageType?: string
}): Promise<PageResult<WikiPage>> {
  return request.get('/wiki/pages', { params })
}

export interface WikiPageDetail {
  page: WikiPage
  sources: WikiSourceRef[]
  entityRefs: string[]
  linkedPages: WikiPage[]
}

export function fetchWikiPage(id: number): Promise<WikiPageDetail> {
  return request.get(`/wiki/pages/${id}`)
}

export function fetchWikiVersions(pageId: number): Promise<WikiPageVersion[]> {
  return request.get(`/wiki/pages/${pageId}/versions`)
}

export function updateWikiPage(pageId: number, payload: {
  title?: string
  summary?: string
  contentMd?: string
  changeSummary?: string
}): Promise<WikiPage> {
  return request.put(`/wiki/pages/${pageId}`, payload)
}

export function reviewWikiPage(pageId: number, approve: boolean): Promise<WikiPage> {
  return request.post(`/wiki/pages/${pageId}/review`, null, { params: { approve } })
}

export function restoreWikiVersion(pageId: number, versionId: number): Promise<WikiPage> {
  return request.post(`/wiki/pages/${pageId}/restore/${versionId}`)
}

export function deleteWikiPage(pageId: number): Promise<void> {
  return request.delete(`/wiki/pages/${pageId}`)
}

export function searchWiki(params: { kbIds: number[]; query: string; topK?: number }): Promise<Array<Record<string, unknown>>> {
  return request.post('/wiki/search', params)
}

export function fetchWikiStats(kbId: number): Promise<Record<string, unknown>> {
  return request.get('/wiki/stats', { params: { kbId } })
}

export function importWikiSample(kbId: number): Promise<Record<string, unknown>> {
  return request.post('/wiki/sample-import', null, { params: { kbId } })
}

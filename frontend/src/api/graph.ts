import request from './request'
import type { PageResult } from './wiki'

export interface GraphNode {
  id: number
  name: string
  type: string
  mentionCount: number
}

export interface GraphEdge {
  sourceId: number
  targetId: number
  type: string
  confidence: number
  evidence_text: string
  evidence_document_id: number
}

export interface GraphOverview {
  nodes: GraphNode[]
  edges: GraphEdge[]
  entities: GraphNode[]
  relations: GraphEdge[]
  truncated: boolean
  focus: string | null
  stats: {
    entityCount: number
    relationCount: number
    byType: Record<string, number>
  }
}

export interface GraphEntity {
  id: number
  knowledgeBaseId: number
  entityType: string
  name: string
  normalizedName: string
  description: string | null
  aliases: string | null
  mentionCount: number
  avgConfidence: number
  reviewStatus: string
  createdAt: string
  updatedAt: string
}

export function fetchGraphOverview(params: {
  kbId: number
  focus?: string
  depth?: number
  maxNodes?: number
}): Promise<GraphOverview> {
  return request.get('/graph/overview', { params })
}

export function fetchGraphEntities(params: {
  page: number
  size: number
  kbId?: number
  keyword?: string
  entityType?: string
}): Promise<PageResult<GraphEntity>> {
  return request.get('/graph/entities', { params })
}

export interface GraphEntityDetail {
  entity: GraphEntity
  relations: Array<{
    id: number
    sourceId: number
    sourceName: string
    targetId: number
    targetName: string
    type: string
    confidence: number
    evidenceText: string
    evidenceDocumentId: number
  }>
}

export function fetchGraphEntity(kbId: number, entityId: number): Promise<GraphEntityDetail> {
  return request.get(`/graph/entities/${entityId}`, { params: { kbId } })
}

export function fetchGraphStats(kbId: number): Promise<Record<string, unknown>> {
  return request.get('/graph/stats', { params: { kbId } })
}

export function importGraphSample(kbId: number): Promise<Record<string, unknown>> {
  return request.post('/graph/sample-import', null, { params: { kbId } })
}

export function clearGraph(kbId: number): Promise<void> {
  return request.delete(`/graph/${kbId}`)
}

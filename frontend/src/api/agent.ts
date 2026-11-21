import request from './request'
import type { PageResult } from './wiki'

/** Agent 统一事件契约(与后端/rag-service 一致) */
export interface AgentEvent {
  task_id: string
  event_type:
    | 'task_start'
    | 'task_meta'
    | 'node_start'
    | 'node_done'
    | 'node_error'
    | 'delta'
    | 'citation_warning'
    | 'task_done'
    | 'task_failed'
    | 'task_cancelled'
  node_name: string
  status: 'running' | 'done' | 'error' | 'skipped' | 'cancelled' | ''
  timestamp: string
  duration_ms: number | null
  summary: string
  error: string | null
  data?: Record<string, unknown>
}

export interface AgentTask {
  id: number
  taskUuid: string
  userId: number
  knowledgeBaseId: number | null
  question: string
  mode: string
  plan: string | null
  status: 'RUNNING' | 'COMPLETED' | 'FAILED' | 'CANCELLED'
  nodesExecuted: string | null
  result: string | null
  errorMsg: string | null
  totalMs: number
  createdAt: string
}

export function fetchAgentTasks(params: { page: number; size: number; status?: string }): Promise<PageResult<AgentTask>> {
  return request.get('/agent/tasks', { params })
}

export interface AgentTaskDetail {
  task: AgentTask
  events: Array<{
    id: number
    taskUuid: string
    seq: number
    nodeName: string | null
    eventType: string
    status: string | null
    summary: string | null
    durationMs: number | null
    createdAt: string
  }>
}

export function fetchAgentTask(id: number): Promise<AgentTaskDetail> {
  return request.get(`/agent/tasks/${id}`)
}

export function cancelAgentTask(id: number): Promise<boolean> {
  return request.post(`/agent/tasks/${id}/cancel`)
}

/**
 * 发起 Agent 研究(SSE 流式)。
 * 返回关闭函数; 事件经 onEvent 回调抛出(含统一字段契约)。
 */
export function streamAgentResearch(
  payload: {
    taskId: string
    question: string
    knowledgeBaseIds: number[]
    mode?: string
    wiki?: boolean
    graph?: boolean
    history?: Array<{ role: string; content: string }>
  },
  onEvent: (event: AgentEvent) => void,
  onError?: (err: unknown) => void,
): () => void {
  const token = localStorage.getItem('cyberrag_token') || ''
  // fetch + ReadableStream 解析 SSE(可中断, 比 EventSource 支持POST/头)
  const controller = new AbortController()
  fetch('/api/agent/research', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
      Authorization: `Bearer ${token}`,
    },
    body: JSON.stringify(payload),
    signal: controller.signal,
  })
    .then(async (resp) => {
      if (!resp.ok || !resp.body) {
        throw new Error(`Agent 服务不可用 (${resp.status})`)
      }
      const reader = resp.body.getReader()
      const decoder = new TextDecoder('utf-8')
      let buffer = ''
      for (;;) {
        const { done, value } = await reader.read()
        if (done) break
        buffer += decoder.decode(value, { stream: true })
        // SSE 事件以空行分隔
        let sep = buffer.indexOf('\n\n')
        while (sep !== -1) {
          const block = buffer.slice(0, sep)
          buffer = buffer.slice(sep + 2)
          sep = buffer.indexOf('\n\n')
          const dataLine = block
            .split('\n')
            .filter((l) => l.startsWith('data:'))
            .map((l) => l.slice(5).trim())
            .join('')
          if (!dataLine) continue
          try {
            onEvent(JSON.parse(dataLine) as AgentEvent)
          } catch {
            /* 跳过不完整 JSON */
          }
        }
      }
    })
    .catch((err) => {
      if ((err as Error).name !== 'AbortError') onError?.(err)
    })
  return () => controller.abort()
}

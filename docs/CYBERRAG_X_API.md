# CYBERRAG X · API 文档

> 认证: 除 `/api/auth/**` 外均需 `Authorization: Bearer <JWT>`。
> 响应包: `Result<T> = { code, message, data }`(下文仅列 data 部分)。
> 内部接口 `/api/internal/**` 仅接受 `X-Internal-Token`(rag-service→backend), 不对前端开放。

## 1. Wiki 知识编译(`/api/wiki`)

| 方法 | 路径 | 说明 | 权限 |
|---|---|---|---|
| POST | `/compile/{documentId}?kbId=` | 触发一次编译(同步等待完成) | 登录 |
| GET | `/tasks?page&size&kbId` | 编译任务分页 | 登录 |
| GET | `/pages?page&size&kbId&keyword&status&pageType` | 页面分页(状态 DRAFT/PUBLISHED/NEEDS_REVIEW/CONFLICT) | 登录 |
| GET | `/pages/{pageId}` | 详情: `{ page, sources[], entityRefs[], linkedPages[] }` | 登录 |
| GET | `/pages/{pageId}/versions` | 版本历史 | 登录 |
| PUT | `/pages/{pageId}` | 人工修订 `{ title?, summary?, contentMd?, changeSummary? }` → 生成新版本 | 登录 |
| POST | `/pages/{pageId}/review?approve=true|false` | 审核(通过→PUBLISHED / 驳回→DRAFT) | 登录 |
| POST | `/pages/{pageId}/restore/{versionId}` | 回滚到历史版本(生成新版本, 不破坏历史) | 登录 |
| DELETE | `/pages/{pageId}` | 逻辑删除(历史版本保留) | 管理员 |
| POST | `/search` `{ kbIds[], query, topK? }` | Wiki 语义检索(rag-service) | 登录 |
| GET | `/stats?kbId` | `{ pageCount, publishedCount, needsReviewCount, ... }` | 登录 |
| POST | `/sample-import?kbId` | 导入示例页面(仅空库, `generated_by='sample_import'`) | 登录 |

页面字段要点: `sourceCount`(证据数)、`version`、`generatedBy`(llm/rule/sample_import)、
`status`。sources 每条含 `documentId/chunkIndex/pageNo/evidenceText`(原文摘录)。

## 2. 知识图谱(`/api/graph`)

| 方法 | 路径 | 说明 | 权限 |
|---|---|---|---|
| GET | `/overview?kbId&focus?&depth≤2&maxNodes≤200` | 可视化子图 `{ nodes[], relations[], truncated }`; 超预算截断并标记 | 登录 |
| GET | `/entities?page&size&kbId&keyword?&entityType?` | 实体分页(name/normalizedName/mentionCount/avgConfidence/reviewStatus) | 登录 |
| GET | `/entities/{entityId}?kbId` | 实体详情 + 邻接关系(每条含证据文本与来源文档) | 登录 |
| GET | `/stats?kbId` | 实体/关系计数与类型分布 | 登录 |
| POST | `/sample-import?kbId&force` | 示例图谱导入; **非空图谱一律拒绝(force 同样拒绝)** | 登录 |
| DELETE | `/{kbId}` | 清空该库图谱(逻辑删除; Wiki 与文档不受影响) | 管理员 |

关系字段: `type/sourceId/targetId/confidence/evidenceText/evidenceDocumentId`,
`method='sample_import'` 标注示例数据。

## 3. Agent 研究(`/api/agent`)

| 方法 | 路径 | 说明 | 权限 |
|---|---|---|---|
| POST | `/research` (SSE) | 发起研究任务, 流式返回统一事件 | 登录 |
| GET | `/tasks?page&size&status?` | 任务分页(仅本人; 管理员见全部) | 登录 |
| GET | `/tasks/{id}` | 任务详情 + 持久化事件序列(回放用) | 归属/管理员 |
| POST | `/tasks/{id}/cancel` | 置取消标记(事件边界生效) | 归属/管理员 |

**研究请求体**:

```json
{
  "taskId": "ui-xxxx",            // 幂等键(前端生成)
  "question": "Log4shell 的利用链与缓解措施?",
  "knowledgeBaseIds": [1, 2],     // 多库联合
  "mode": "auto",                 // 可选; auto=条件路由 fast/full
  "wiki": true, "graph": true,    // 检索增强开关(缺省用 rag_config)
  "history": []                   // 可选多轮上下文
}
```

**统一事件契约**(所有事件一致; `delta` 仅透传不落库):

```json
{
  "task_id": "ui-xxxx",
  "event_type": "node_done",   // task_start/task_meta/node_start/node_done/node_error/
                               // delta/citation_warning/task_done/task_failed/task_cancelled
  "node_name": "graph_expand",
  "status": "done",            // running/done/error/skipped/cancelled
  "timestamp": "2026-10-29T10:00:00",
  "duration_ms": 120,
  "summary": "扩展 3 实体 5 关系",
  "error": null,
  "data": { }                  // 事件负载(如 delta 的 {text}; task_done 的 {result})
}
```

`task_done.data.result`: `{ answer, sources[](origin: chunk|wiki|graph), route, plan,
nodesExecuted[], citationReport{matched,total}, totalTokens }`。
敏感数据与完整内部推理不进入事件流。

## 4. 评测(`/api/evaluation`)

`POST /tasks` 请求体在原有基础上新增(与 mode 扩展):

```json
{
  "name": "变体D-Full Agentic",
  "mode": "AGENTIC",            // LLM_ONLY / RAG_LLM / AGENTIC
  "datasetId": 1, "knowledgeBaseId": 1,
  "wiki": true, "graph": true, "useAgent": false   // 三态: true/false/缺省(跟随全局)
}
```

- `AGENTIC` 模式等效 `useAgent=true`(任务表 `use_agent=1`), 每题走 Agent 编排器。
- 任务实体新增列 `wiki_enabled/graph_enabled/use_agent`(1/0/null), CSV 导出含变体列。
- 其余端点(datasets/tasks/summary/results/manual-score/export/compare)不变。

## 5. 统计与审计

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/stats/x-overview` | `{ wikiPageCount, wikiNeedsReviewCount, wikiConflictCount, graphEntityCount, graphRelationCount, agentTaskCount, agentRunningCount, evalTaskCount, compileTaskCount, aiServiceUp }` |
| GET | `/api/stats/activity?limit≤50` | Wiki 编译 + Agent 运行合并活动流 `{ type, id, kbId, status, summary, createdAt }` |
| GET | `/api/admin/audit?page&size&userId?&action?` | 审计日志分页(管理员); 记录见架构文档 §7 |

## 6. 问答增强(`/api/chat`)

`POST /ask` 与 `/ask/stream` 请求体新增可选字段:

```json
{ "wiki": true, "graph": true }   // 缺省时使用 rag_config 全局开关
```

响应 `sources[]` 新增 `origin: 'chunk' | 'wiki' | 'graph'`(命中通道标注)。

## 7. 配置(`/api/rag-config`)

`GET/PUT` 实体新增: `wikiEnabled`(0/1)、`graphEnabled`(0/1)——全局 Wiki/图谱增强默认值。
白名单更新, 未列字段不落库。

## 8. 内部接口(`/api/internal`, X-Internal-Token)

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/graph/lookup` | rag-service 图谱邻域查询(检索增强用) |
| POST | `/wiki/pages` | 编译产物回写(页面/证据/实体/关系, 幂等合并) |

> 统计接口 `/api/internal/stats/{kbId}` 等原有内部端点不变。

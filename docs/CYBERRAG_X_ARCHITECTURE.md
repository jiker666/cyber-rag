# CYBERRAG X · 架构文档

> 版本: 2026Q4 升级(在原三服务架构上增量演进, 未替换任何技术栈)
> 配套: [升级计划](CYBERRAG_X_UPGRADE_PLAN.md) · [API 文档](CYBERRAG_X_API.md) · [测试报告](CYBERRAG_X_TEST_REPORT.md) · [演示指南](CYBERRAG_X_DEMO_GUIDE.md)

## 1. 总体架构

```
                       ┌────────────────────────────────────────────────┐
                       │  frontend (Vue 3.5 + TS + Element Plus 深色)    │
                       │  App Shell: 指挥中心/研究/知识资产/实验室/管理    │
                       └───────┬───────────────────────────┬────────────┘
                         /api (JWT)                  /api (JWT + SSE)
                       ┌───────▼───────────────────────────▼────────────┐
                       │  backend (Spring Boot 3.5, Java 21)            │
                       │  Auth/KB/Doc/Chat/Eval/Stats 原有模块           │
                       │  + Wiki 编排 + 图谱服务 + Agent 任务/事件 + 审计 │
                       │  MySQL(MyBatis-Plus, 22 表)                    │
                       └───────┬───────────────────────────┬────────────┘
              X-Internal-Token │ (RAG/编译/评测)            │ SSE 事件流回传
                       ┌───────▼───────────────────────────▼────────────┐
                       │  rag-service (FastAPI)                          │
                       │  检索管线(向量/BM25/RRF/门控重排) + Agent 编排器  │
                       │  Wiki 编译(LLM/规则) + 图谱抽取 + 评测执行器      │
                       │  BGE Embedding · Chroma · LLM(OpenAI 兼容)      │
                       └────────────────────────────────────────────────┘
```

- **调用方向不变**: 前端只与 backend 通信; rag-service 不直接暴露给前端。
- **内部令牌**: Java→Python 带 `X-Internal-Token`(两端口令一致, 环境变量注入)。
- **回传通道**: rag-service 通过 `JAVA_INTERNAL_URL` 回调 Java 内部接口(`/api/internal/**`,
  同样校验内部令牌), 写入 Wiki 页面与图谱关系——避免公网暴露, 也避免 Python 直连 MySQL。

## 2. 数据模型(新增 9 表, 全部增量迁移)

| 表 | 职责 | 关键约束 |
|---|---|---|
| `wiki_page` | LLM/规则编译的知识页面 | `uk_wiki_kb_title` 库内标题唯一(幂等合并的基础); `generated_by` 区分 llm/rule/sample_import |
| `wiki_page_version` | 版本快照 | 每次修订/回滚生成新版本, 不覆盖历史 |
| `wiki_source_ref` | 证据引用 | 页面↔文档块绑定, `evidence_text` 为原文摘录 |
| `wiki_compile_task` | 编译任务 | 状态机 + 冲突/错误记录 + 实体关系产物计数 |
| `graph_entity` | 图谱实体 | `normalized_name` 归一化唯一键, 提及数/平均置信度 |
| `graph_relation` | 图谱关系 | **证据强制**: `evidence_text` + `evidence_document_id`; 置信度加权合并 |
| `agent_task` | Agent 研究任务 | 状态机 RUNNING/COMPLETED/FAILED/CANCELLED, `plan`/`result` JSON |
| `agent_task_event` | 统一事件流 | 事件类型/节点/状态/耗时/摘要/错误, `delta` 增量不入库 |
| `audit_log` | 结构化审计 | 15 类动作; detail 为 JSON, 不含密码/密钥/凭据 |

迁移策略: 新库直接用 `sql/init.sql`(22 表); 存量库执行 `sql/migrate_2026q4_cyberragx.sql`
(9 张新表 + `rag_config`/`evaluation_task` 增列), **不清空、不重写既有数据**。

## 3. Wiki 知识编译管线(防污染设计)

```
文档 COMPLETED
   ├─(WIKI_AUTO_COMPILE=true, 默认开)→ 自动触发
   └─ 手动触发: POST /api/wiki/compile/{documentId}
        │
        ▼
  编译执行(rag-service)
  1. 取文档已入库的分块(chunk 表)与元数据
  2. LLM 通道(WIKI_COMPILE_USE_LLM): 结构化抽取, 输出必须满足 JSON Schema
     (title/pageType/summary/contentMd/entityRefs[]/ops[].entityRefs)
     - Schema 校验失败 → 记录冲突并重试(有限次); 仍失败则降级规则通道
  3. 规则通道: 正则/词典抽取 CVE/CWE/产品/攻防技术, 仅产出有原文支撑的字段
  4. 证据绑定: 每个页面必须携带 sourceRefs(文档块级); 无证据的内容拒绝写入
  5. 实体归一化: 大小写/别名/常见变体合并到同一实体
        │
        ▼
  落库(backend 经 /api/internal/wiki/pages)
  - 新标题 → 新建页面(status=NEEDS_REVIEW, v1)
  - 已有标题 → 幂等合并(v+1, 证据并集, 冲突写入 compile_task.conflicts)
  - 同步抽取实体/关系 → 图谱(每条关系带证据)
        │
        ▼
  人工审核(Wiki 工作台): 通过 → PUBLISHED(参与检索增强) / 驳回 → DRAFT
  人工修订: 生成新版本快照, 可回滚到任意历史版本
```

防污染要点(对应任务书第 2 条): Schema 校验 / 证据绑定 / 无证据拒写 / 实体归一化 /
冲突记录 / 有限重试 / 人工审核 / 幂等合并。示例数据导入(`generated_by='sample_import'`)
全链路显式标注, 且仅空库可用。

## 4. 知识图谱子系统

- **存储**: MySQL 关系表(非向量近似), 支持事务、唯一键与统计聚合。
- **写入**: 仅两条路径——Wiki 编译抽取(证据绑定)与显式示例导入(标注+空图限制);
  `force=true` 同样拒绝在非空图谱导入示例(防止与真实数据混淆)。
- **合并策略**: 同一 `(kb, source, target, type)` 关系按置信度加权融合, 新证据提高置信度;
  实体按 `normalized_name` 合并提及数。
- **读取(受限遍历)**: `overview(kbId, focus, depth≤2, maxNodes≤120)`, 超预算时截断并标记
  `truncated=true`(前端展示"已截断")——防止全图扫描拖垮数据库。
- **检索增强**: 命中实体的 1 跳关系事实作为补充证据注入上下文, 来源标注 `origin='graph'`。

## 5. Agentic RAG 编排

```
POST /api/agent/research (SSE)
   │
   ▼
 backend: 建任务(agent_task=RUNNING) → 转发 rag-service(流式)
   │
   ▼
 rag-service Agent 编排器(10 个真实节点, 无空壳):
   query_analysis → planning ─┬─ fast 路由(简单问题): 少量节点直达生成
                              └─ full 路由(复杂问题): 多源检索/图谱扩展/Wiki 证据/子问题分解…
   … → citation_check(引用核验) → generation(流式) → task_done(完整结果)
   │
   ▼
 统一事件契约(所有事件一致, delta 除外):
   { task_id, event_type, node_name, status, timestamp, duration_ms, summary, error }
   event_type ∈ task_start/task_meta/node_start/node_done/node_error/delta/
               citation_warning/task_done/task_failed/task_cancelled
   │
   ▼
 backend: 事件持久化(agent_task_event, delta 不入库)→ SSE 透传前端
   熔断: 最大步数 / 超时 / 取消(取消标记在事件边界生效, 后续事件丢弃)
   task_done 携带结果(answer/sources/route/plan/nodesExecuted/citationReport/totalTokens)
```

安全边界: 敏感数据与完整内部推理不上抛前端(事件仅含节点名/状态/摘要/错误码级信息);
任务与事件仅创建者与管理员可读(服务端鉴权)。

## 6. 评测变体链

| 变体 | mode | wiki | graph | useAgent | 说明 |
|---|---|---|---|---|---|
| 基线 A | RAG_LLM | ✗ | ✗ | ✗ | 与原 RAG 管线一致 |
| B | RAG_LLM | ✓ | ✗ | ✗ | Wiki 检索增强 |
| C | RAG_LLM | ✓ | ✓ | ✗ | +图谱扩展 |
| D | AGENTIC | — | — | (隐含) | Full Agentic 工作流 |
| 对照 | LLM_ONLY | — | — | — | 纯 LLM 直答 |

`evaluation_task` 增列 `wiki_enabled/graph_enabled/use_agent`, CSV 导出包含变体列;
参数逐项显式落库, 保证论文实验可复现(不依赖运行时全局配置)。

## 7. 权限与审计

- 服务端鉴权: 所有 X 接口经 JWT 过滤器; 任务/页面归属校验在 Service 层
  (非本人且非管理员 → 403); 管理接口 `@RequireAdmin`。
- 审计动作: login/login_failed/wiki_compile/wiki_update/wiki_review/wiki_delete/
  graph_import/graph_delete/agent_run/agent_cancel/eval_run/kb_create/kb_delete/
  config_change/user_manage。detail 为结构化 JSON(名称/ID/模式等), **不含密码、密钥、令牌**。

## 8. 配置与密钥

- 密钥仅环境变量: `LLM_API_KEY`/`JWT_SECRET`/`RAG_INTERNAL_TOKEN` 不落库、不入日志、不回传前端。
- `.env.example` 与 docker-compose 同步维护新增变量:
  `JAVA_INTERNAL_URL` / `WIKI_AUTO_COMPILE` / `WIKI_COMPILE_USE_LLM`。
- docker-compose 修正: backend 的 rag 地址使用 Spring 宽松绑定键 `RAG_SERVICE_URL`
  (原 `APP_RAG_BASE_URL` 不绑定 `app.rag.service-url`, 属真实配置缺陷)。

## 9. 前端信息架构(App Shell)

```
侧边栏(可折叠, 分组导航)
 ├ 总览        /command  指挥中心
 ├ 研究工作台   /research Agent 研究(AI) /chat 智能问答 /conversations 历史会话
 ├ 知识资产    /knowledge 知识库 /wiki Wiki 工作台(AI) /graph 图谱探索(AI) /documents 文档(admin)
 ├ 实验室      /evaluation 评测实验室
 └ 平台管理    /settings/rag RAG 配置 /admin/audit 审计日志 /admin/users 用户管理(admin)
```

设计系统: 深海军蓝基底(#0a0f1e 系) + 电光青主色(#22d3ee 系) + 紫色仅限 AI 产物标记;
等宽字体呈现数字与标识符(tabular-nums); 指标条(横向流式)替代三列卡片模板。
全局知识库上下文由 Pinia `kb` store 共享(Wiki/图谱/Agent 同一选择, localStorage 持久化)。

# CYBERRAG X — 现状审计与升级计划

> 版本: v1.0 | 审计日期: 2026-10-29
> 产品定位: **CYBERRAG X — Security Intelligence Workbench**
> 融合 LLM Wiki、知识图谱、Agentic RAG、自适应检索、证据溯源与自动评测的网络安全智能研究工作台。

---

## 一、现状审计结论

### 1.1 项目基础(保留, 不推翻)

| 层 | 现状 | 结论 |
|---|---|---|
| 前端 | Vue 3.5 + TS + Element Plus 2.9 + Pinia + ECharts 5.6 + markdown-it + highlight.js, 13 个视图 | 架构健康, 视觉为"暖纸色 Claude 风", 与目标"深色安全工作台"方向完全不同; 需重建设计系统而非换框架 |
| 后端 | Spring Boot 3.5.4 (Java 21) + MyBatis-Plus + MySQL, 13 张表, JWT + @RequireAdmin 双角色 | 分层清晰(Controller/Service/Mapper/Integration), SSE 转发链路(前端↔Java↔Python)真实可用 |
| RAG 服务 | FastAPI + Chroma + BGE + OpenAI/Anthropic 兼容 LLM, 156 项离线 pytest | 检索内核完整: 规则查询分析→自适应路由(EXACT/FAST/HYBRID/DECOMPOSE)→混合检索(BM25+RRF)→门控重排→动态上下文→SSE 流式生成 |
| 数据 | sql/init.sql(13 表+演示账号+15 题) + migrate_2026q4_adaptive.sql | 迁移模式已建立(增量 ALTER, 不清库) |
| 实验 | docs/experiments 27 个真实 CSV + 4 轮实验记录 | 评测口径成熟(Hit@K/P@K/R@K/nDCG/MRR/关键词/引用率), 必须保留并与新变体对比 |

### 1.2 发现的具体缺陷(P0)

| # | 缺陷 | 位置 | 影响 |
|---|---|---|---|
| D1 | **init.sql 自相矛盾**: `rag_config` 的 INSERT 引用 `adaptive_enabled` 列, 但 CREATE TABLE 未定义该列(仅迁移文件里有) | `sql/init.sql:322` | 全新环境 docker compose 初始化直接失败 |
| D2 | `evaluation_task` 实体含消融开关字段(adaptive_enabled/entity_boost/rerank_gating/dynamic_context/use_caches), 但 CREATE TABLE 未加列(仅在迁移中) | `sql/init.sql:234` | 同上, 新库评测任务创建报错 |
| D3 | 前端无全局设计 Token 化暗色体系; 每页各自为战, 状态(加载/空/错误)覆盖不全 | `frontend/src/styles/index.css` | 视觉不达"企业级 AI 安全平台"标准 |
| D4 | 问答页是单栏聊天框, 检索过程/证据/轨迹折叠展示, 无研究工作台形态 | `views/ChatView.vue` | 核心演示页表现力不足 |
| D5 | LLM Wiki、知识图谱、Agentic 工作流、审计日志完全缺失 | — | 本次升级核心增量 |
| D6 | 评测页只有表格, 无变体对照视图与图表联动 | `views/EvaluationView.vue` | 论文实验展示弱 |

### 1.3 保留清单(不破坏)

- 登录/注册/JWT/用户管理/个人中心/反馈
- 知识库 CRUD、文档上传解析流水线(PENDING→PARSING→EMBEDDING→COMPLETED/FAILED)、重新入库
- SSE 流式问答 + 引用溯源 + RAG 决策面板 + 会话历史
- 评测系统全部指标口径与历史数据(27 个 CSV 原样保留)
- 自适应 RAG 内核(analyzer/adaptive/retriever/context_optimizer/caches/small_to_large)
- Docker Compose 拓扑与 .env.example 约定

---

## 二、升级架构

```
┌────────────────────────────────────────────────────────────────────────────┐
│  CYBERRAG X Frontend (Vue3 + 设计Token 暗色体系)                            │
│  Command Center │ Research Workbench │ Wiki Studio │ Graph Explorer        │
│  Evaluation Lab │ Administration(用户/审计/配置)                            │
└───────┬────────────────────────────────────────────────────────────────────┘
        │ /api (JWT)
┌───────▼────────────────────────────────────────────────────────────────────┐
│  Spring Boot (业务中枢)                                                     │
│  既有: Auth/KB/Document/Chat(SSE代理)/Evaluation/Stats/RagConfig            │
│  新增: WikiService(页面/版本/证据/审核) GraphService(实体/关系/子图/路径)     │
│        AgentTaskService(研究任务/事件持久化) AuditService(审计日志)          │
│        InternalController(X-Internal-Token 反向供 rag-service 查图/查Wiki)  │
│  MySQL: 既有 13 表 + 增量 9 表(wiki_page/wiki_version/wiki_source_ref/      │
│         graph_entity/graph_relation/agent_task/agent_task_event/           │
│         wiki_compile_task/audit_log)                                       │
└───────┬────────────────────────────────────────────────┬───────────────────┘
        │ X-Internal-Token                                 │ (反向) X-Internal-Token
┌───────▼────────────────────────────────────────────────▼───────────────────┐
│  FastAPI rag-service (智能内核)                                             │
│  既有: 解析/清洗/分块/向量化/Chroma + 自适应检索管线 + 评测                   │
│  新增: wiki/(compiler 编译管线 + searcher Wiki向量检索)                       │
│        graph/(extractor 实体关系抽取[规则+LLM Schema校验] + retrieval 图扩展)│
│        agent/(orchestrator 状态机: Planner→Analyzer→Wiki→Hybrid→Graph→      │
│               Fusion→Rerank→Generate→CiteVerify→WikiUpdate, 条件路由/       │
│               步数/超时/取消/重试/事件流) citation/(引用核验)                 │
└─────────────────────────────────────────────────────────────────────────────┘
```

### 关键决策

| 决策点 | 选择 | 理由 |
|---|---|---|
| 图存储 | MySQL 关系表(graph_entity/graph_relation) + 应用层有限深度遍历 | 增量、可迁移、无新基础设施硬依赖; 拒绝让 Neo4j 成为启动前提 |
| Agent 编排 | 自研轻量状态机(节点+条件边+事件总线), 不引入 LangGraph | 现依赖树零破坏; 状态机可测试、可解释, 同样满足"条件路由/失败恢复/步数限制"要求 |
| Wiki 持久化 | MySQL(Java 持久化) + Chroma wiki 集合(语义检索索引, rag-service 维护) | 页面为知识层(可版本/可审核), 向量仅为检索索引, 页面删除同步删索引 |
| 图谱数据来源 | 摄取后异步编译: 规则抽取(analyzer 词典/正则, 零成本) + LLM 结构化抽取(JSON Schema 校验, 证据绑定, 置信度), 无证据关系拒绝入库 | 防知识污染; 原始文档=证据层, Wiki/图谱=知识层 |
| Python↔Java 通信 | 复用共享 X-Internal-Token, Java 新增 /api/internal/** 只读接口供 rag-service 查询图谱子图 | 检索期图扩展实体邻域需图数据, Python 无 MySQL 直连, 走内部 API 最小且受控 |
| Wiki 编译触发 | 文档 COMPLETED 后由 Java 调 rag-service /api/wiki/compile(异步任务表跟踪) | 与现有摄取流水线一致的任务化模式 |
| 前端图谱可视化 | Cytoscape.js 3.x(新增依赖, MIT) | Vue3 兼容成熟、性能好、布局算法内置; ECharts graph 布局能力不足 |
| UI 主题 | 深海军蓝底 + 电光青强调 + 紫色 AI 辅助 + 等宽数字, Element Plus 暗色变量全覆盖 | 符合任务书视觉规范, 全站统一 Token |

---

## 三、数据库增量迁移(sql/migrate_2026q4_cyberragx.sql, 不清库)

新增 9 表(全部 InnoDB/utf8mb4/逻辑删除, 带 kb 维度隔离与索引), 修正 init.sql 两处缺列(D1/D2):
1. `wiki_page` — id, knowledge_base_id, title, page_type(concept/vulnerability/mitigation/technique/overview), summary, content_md, status(DRAFT/PUBLISHED/NEEDS_REVIEW/CONFLICT), tags JSON, entity_refs JSON, linked_page_ids JSON, version, compile_task_id, generated_by(rule/llm/human), created_by, reviewed_by, timestamps
2. `wiki_page_version` — page_id, version, title, summary, content_md, change_summary, sources_snapshot JSON, created_by, created_at(版本不可变, diff 基于相邻版本计算)
3. `wiki_source_ref` — page_id, version_id, document_id, chunk_index, page_no, evidence_text, created_at(结论→原文证据块追溯)
4. `graph_entity` — id, knowledge_base_id, entity_type(CVE/CWE/PRODUCT/ATTACK_TECH/DEFENSE/DOCUMENT/WIKI_PAGE), name, normalized_name(唯一约束 kb+type+normalized), description, aliases JSON, mention_count, avg_confidence, review_status(PENDING/APPROVED/REJECTED), timestamps
5. `graph_relation` — id, knowledge_base_id, source_id, target_id, relation_type(BELONGS_TO_CWE/AFFECTS_PRODUCT/DESCRIBED_BY/RELATED_ATTACK/MITIGATED_BY/EXTRACTED_FROM), evidence_document_id, evidence_chunk_index, evidence_text, extraction_method(rule/llm), confidence DECIMAL(4,3), reviewed TINYINT, timestamps, 唯一约束(src+tgt+type+doc)防重
6. `wiki_compile_task` — id, knowledge_base_id, document_id, status(PENDING/RUNNING/COMPLETED/FAILED), pages_created, pages_updated, entities_created, relations_created, conflicts JSON, error_msg, started_at, finished_at, created_by
7. `agent_task` — id, task_uuid, user_id, conversation_id, knowledge_base_id, question, mode(fast/agentic), plan JSON, status(PENDING/RUNNING/COMPLETED/FAILED/CANCELLED), nodes_executed JSON, result JSON(答案/引用/指标), error_msg, total_ms, cancel_requested, timestamps
8. `agent_task_event` — id, task_uuid, seq, node_name, event_type(node_start/node_done/node_error/task_done/...), status, summary, data JSON, duration_ms, created_at(执行轨迹持久化, 前端时间线回放)
9. `audit_log` — id, user_id, username, action(upload/delete/wiki_update/review/graph_build/agent_run/eval_run/config_change/login_failed/auth_denied), target_type, target_id, detail JSON, request_id, ip, created_at(结构化审计)

修正: `init.sql` 的 `rag_config`/`evaluation_task` CREATE TABLE 补齐 adaptive 相关列, 使新库初始化可一次成功(存量库仍走迁移文件)。

---

## 四、模块改造明细

### Phase 1 — 前端视觉与信息架构
- `styles/tokens.css`: 全套 CSS 变量(色板/字体/圆角/阴影/间距/层级) + Element Plus 暗色变量映射 + 等宽数字字体 + reduced-motion
- `layouts/AppShell.vue`(替换 BasicLayout, 路由兼容): 分组侧边栏(总览/研究/知识/实验/管理)、顶栏(面包屑、KB 选择器、服务健康、用户菜单)
- 通用组件: `PageContainer`(标题/操作/加载/错误/空态)、`StatTile`、`SectionPanel`、`StateView`(loading/error/empty 三态)、`TrendChart`
- 页面骨架+状态: CommandCenter(既有 stats API)、Research Workbench(既有 chat SSE)、Wiki Studio、Graph Explorer、Evaluation Lab(既有 evaluation API)、Administration(用户+审计+配置聚合)
- 路由整合: /chat→/research(重定向保留), 其余路由不变

### Phase 2 — Wiki 数据层与知识编译(rag-service app/wiki + Java Wiki*)
- 编译管线: chunks→规则实体标注(analyzer 词典)→LLM 结构化抽取(实体+关系+事实, JSON Schema 校验, 失败重试)→证据绑定(每条事实锚定 chunk_index+原文)→LLM 页面生成(Markdown, 页面类型分类)→去重/关联(实体重叠+向量相似度)→冲突检测(同实体矛盾事实标记 CONFLICT)→版本快照→wiki 向量索引(chroma wiki_{kb})
- 更新流: 新文档→匹配已有页面(实体+相似度)→新增/更新判定→变更摘要→新版本
- Java: WikiController CRUD/树/搜索/版本/diff/审核/编译触发/来源证据; 权限: 读=登录, 写/审核/编译=admin
- 防污染: 无证据事实丢弃、低置信(≤阈值)标 NEEDS_REVIEW、结构化校验失败重试≤2、编译任务幂等(document 重编译先清旧页面关联)

### Phase 3 — 知识图谱(rag-service app/graph + Java Graph*)
- 抽取: Wiki 编译同源产出的实体/关系(复用一次 LLM 抽取结果, 不重复调用)+规则抽取兜底; 全部带 evidence(文档/块/原文)/method/confidence
- Java GraphController: 子图查询(分页+类型/置信度/审核过滤)、节点展开(1-2 跳, 访问上限 max_nodes=200 与超时)、两节点路径(BFS 上限)、关系证据详情、示例数据导入(明确标注 sample, 来自 dataset/ 真实文档预标注, 非伪造关系)
- rag-service graph/retrieval: 查询实体(分析器精确 ID+词典)→normalize→Java internal lookup 邻域→关系事实文本化(fact sentences)→与向量候选融合(独立 context 分区, 去重, 上限 N 条)→Trace 记录 graph_used/graph_facts/graph_ms
- 回退: 图查询失败/无实体命中→跳过图扩展, 不影响主管线(try/except + 日志)

### Phase 4 — Agentic RAG(rag-service app/agent)
- 状态机: 节点=planner/analyzer/wiki_retriever/hybrid_retriever/graph_explorer/evidence_fusion/reranker/answer_generator/citation_verifier/wiki_updater; 条件边: 简单题(complexity<阈值且无多跳)走 fast 路径(仅 analyzer→hybrid→generate→cite_verify)
- 约束: max_steps=24、节点级超时(LLM 120s)、可取消(cancel flag 轮询)、失败节点重试≤1、状态持久化(事件实时写回 Java 由 AgentController 落库)
- 事件: {task_id, event_type, node_name, status, timestamp, duration_ms, summary, error}; 不含 API Key/完整内部推理
- 引用核验: 答案中 [n] ↔ 最终 sources 列表映射校验; 无证据引用→剔除并标注 warning(不静默)
- SSE: /api/agent/research/stream; Java AgentController 代理并持久化 task+events, 支持历史任务/轨迹回放/取消

### Phase 5 — 评测、权限与工程完善
- 评测变体: Baseline(纯向量)/Adaptive(现有)/Wiki+RAG/Wiki+Graph/Full Agentic, 复用同一数据集与口径; rag-service EvalBatchRequest 增加 use_wiki/use_graph/use_agent 开关; 指标分组: 检索类/答案质量类/性能类
- 权限: Wiki 写/审核/删除、图谱导入/删除、编译触发、评测运行、配置修改全部 @RequireAdmin; agent_task 读取校验属主或 admin; internal API 仅令牌
- 审计: AuditService.record(...) 埋点(上传/删除/Wiki 三操作/审核/图谱导入/编译/Agent 运行/评测/配置/登录失败/权限拒绝)
- 异常: LLM 超时/限流/JSON 异常/解析失败/图写入失败/Wiki 编译失败/SSE 中断/取消, 统一错误码+用户可读信息+重试指引
- 配置: .env.example 新增 JAVA_INTERNAL_URL/WIKI_*/GRAPH_*/AGENT_* 变量; docker-compose 与 run-local 同步

### Phase 6 — 验收
- 后端 mvn test(JDK21, H2)+ 新增 Wiki/Graph/Agent/Audit/Internal 测试
- rag-service pytest(离线 FakeLLM/FakeEmbedding)+ 新增 compiler/extractor/agent/citation/wiki searcher 测试
- 前端 npm run build(vue-tsc)
- Docker 环境端到端: 登录→建库→上传→编译 Wiki→建图→Agent 研究→引用核验→对照评测
- 交付文档: ARCHITECTURE / API / TEST_REPORT / DEMO_GUIDE

## 五、验收标准(与任务书 §十二 对齐)

A 视觉: 全站暗色 Token 统一; 五大新页面均达工作台密度; 三态(加载/空/错误)全覆盖; 无默认模板感
B 功能: 最小闭环可演示——上传→编译 Wiki→建图→Agent 检索→带真实引用回答→执行轨迹→对照评测; 既有功能回归通过
C 工程: 迁移可重放; 无硬编码密钥; 新接口全鉴权; 三端构建/测试通过或说明原因; 文档齐备
D 论文: 架构图/数据流/五变体对照实验/失败案例与局限说明

## 六、风险与边界

- LLM 未配置时: Wiki 编译/Agent/LLM 抽取返回明确"LLM 未配置"状态; 规则抽取与全部离线测试不依赖真实模型
- 本机 JDK 为 17: 构建时显式使用 E:\Program Files\Java\jdk-21(JAVA_HOME 覆盖)
- 图遍历关联爆炸: max_nodes/max_depth/超时三重上限, 超限截断并在响应标注 truncated
- Windows 路径/编码: 新代码统一 UTF-8, SQL 文件 CRLF 兼容

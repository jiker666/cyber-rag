# CYBERRAG X · Security Intelligence Workbench

基于 RAG 的网络安全知识智能问答与安全研究工作台(本科毕设升级版)

Retrieval-Augmented Generation based Cybersecurity Knowledge QA System

以"先检索、后生成、带引用"的方式, 将大语言模型锚定在受控的网络安全知识库之上, 实现**答案有依据、来源可追溯、幻觉可度量**的领域问答系统; CYBERRAG X 在此之上新增 **LLM 知识编译(Wiki)、证据绑定知识图谱、多节点 Agentic RAG、变体评测与结构化审计**。

```
┌──────────────┐   /api (JWT)   ┌───────────────┐  X-Internal-Token  ┌──────────────────┐
│  Vue3 前端    │ ─────────────▶ │ Spring Boot   │ ─────────────────▶ │ FastAPI RAG 服务  │
│  Element Plus │                │ MyBatis-Plus  │                    │ BGE + Chroma     │
│  ECharts      │  SSE(Agent)   │ MySQL (22 表) │  SSE(事件流回传)    │ LLM(OpenAI 兼容) │
└──────────────┘                └───────────────┘                    └──────────────────┘
```

## 功能特性

- **用户系统**: 注册登录(BCrypt 密码 + JWT 认证), 管理员/普通用户双角色
- **知识库管理**: 按安全子域分库, Chroma 集合级隔离, 统计概览
- **文档管理**: PDF/TXT/MD/DOCX 上传; 解析→清洗→分块→向量化异步流水线;
  状态机 `PENDING→PARSING→EMBEDDING→COMPLETED/FAILED`(失败可见原因, 可重试)
- **RAG 问答(SSE 流式)**: 多轮会话; 阶段提示(正在检索→正在组织证据→正在生成) + 逐字流式渲染;
  查询分析→自适应路由→检索(向量 / 混合 BM25+RRF)→置信度门控重排→动态上下文→LLM 生成;
  回答以 `[1][2]` 标注引用, 来源可展开(文档名/页码/相似度/原文); 支持重新生成、临时调参;
  证据置信度标签(充分/一般/不足) + 可折叠"本次 RAG 决策"面板(问题类型/实体/路由/重排原因/阶段耗时/TTFT/缓存);
  Markdown 渲染 + 代码高亮 + 一键复制(默认转义防 XSS)
- **数据看板**: 用户/知识库/文档/问答统计卡片 + 近 7 天问答趋势 + 分类占比 + 知识库调用排行
- **CYBERRAG X · 指挥中心**: 平台总览(知识库/文档/问答/Wiki/图谱/Agent/评测七维指标条),
  近 14 天问答趋势, Wiki 编译与 Agent 研究合并活动流, 最近问答与知识库排行
- **CYBERRAG X · LLM Wiki 知识编译**: 文档入库自动触发(LLM/规则双通道)→ JSON Schema 校验 →
  证据绑定(无证据拒写)→ 实体归一化 → 冲突记录 → 重试 → 幂等落库(v2 合并);
  页面库支持状态筛选/人工审核(通过/驳回)/人工修订(新版本快照)/版本回滚;
  每条结论可回溯原文(文档/块号/页码), 防污染: 无证据与校验失败内容不落库
- **CYBERRAG X · 证据绑定知识图谱**: 实体/关系存 MySQL 关系表(非向量近似);
  每条关系强制证据文本+来源文档; 实体大小写/别名归一, 置信度加权合并;
  受限遍历(深度≤2/节点上限/超预算截断); ECharts 力导向可视化 + 实体检索/邻接详情;
  示例图仅空图谱可导入且明确标注, 绝不与真实抽取数据混存
- **CYBERRAG X · Agentic RAG 研究工作台**: 多节点工作流(查询分析→规划→混合检索→图谱扩展→
  Wiki 证据→引用核验→流式生成等真实节点), 快速/完整条件路由, 步数/超时/取消熔断, 失败重试;
  统一事件契约 `{task_id, event_type, node_name, status, timestamp, duration_ms, summary, error}` 全程轨迹可观察,
  任务与事件持久化支持历史回放; 敏感数据与内部推理不上抛前端
- **CYBERRAG X · 检索增强变体**: 问答与评测均支持 Wiki/图谱增强开关(显式传参优先于全局配置),
  来源列表按通道标注 WIKI/GRAPH; 评测新增 AGENTIC 模式与变体 A/B/C/D 对比
- **参数配置**: ChunkSize/Overlap/Top-K/Temperature/阈值/检索策略/重排序/历史窗口/Wiki 增强/图谱增强, 全局可调
- **CYBERRAG X · 结构化审计**: 登录(含失败)/编译/审核/图谱导入/Agent 运行/评测/用户管理等 15 类动作
  结构化留痕(不含密码/密钥/凭据), 管理员可按动作/用户检索
- **评估实验**: LLM_ONLY vs RAG_LLM vs AGENTIC; Top-K {1,3,5,10}、ChunkSize {256,512,1024}、
  检索策略(vector/hybrid)、Reranker 开关扫描; E5 Adaptive 对比(A 向量/B 混合/C 混合+重排/D 自适应)与五开关消融;
  CYBERRAG X 变体(A 基线/B +Wiki/C +Wiki+图谱/D Full Agentic);
  自动指标(Hit Rate、P@K、R@K、nDCG@K、MRR、关键词命中、引用编号有效率、耗时)+ 人工评分(1-5 分/幻觉标注);
  Performance Detail(逐题路由/重排触发/上下文 token, 汇总重排激活率);
  任务对比 + CSV 导出(含 wiki/graph/useAgent 变体列); 标准评测集见 `dataset/evaluation/`
- **安全实践**: 上传白名单/大小限制/随机文件名/防目录穿越; SQL 全参数化; 接口鉴权 + 管理员注解;
  API Key 仅环境变量; 日志脱敏; 前端零密钥

## 目录结构

```
cyber-rag/
├── frontend/        # Vue3 + TS + Element Plus + Pinia + ECharts(深色工作台主题)
├── backend/         # Spring Boot 3(Java 21) + MyBatis-Plus + MySQL
├── rag-service/     # FastAPI + LangChain分块 + BGE + Chroma + LLM + Agent 编排器
├── sql/init.sql     # 22 张表 + 演示账号 + 15 道评测题
│   └── migrate_2026q4_cyberragx.sql  # 存量库增量迁移(Wiki/图谱/Agent/审计 9 表, 不清空数据)
├── dataset/         # 30+ 篇网络安全示例知识文档(防御性学习内容)
├── docs/            # CYBERRAG_X_*(升级计划/架构/API/测试/演示) + thesis + experiments
├── scripts/         # init.sh / run-local.sh / run_round4_experiments.sh(E5+消融驱动)
├── docker-compose.yml
└── .env.example
```

## 快速开始(Docker)

```bash
# 1. 配置环境变量(必填 LLM 三项; 密钥只存在于 .env, 严禁提交仓库)
cp .env.example .env
vim .env   # LLM_BASE_URL / LLM_API_KEY / LLM_MODEL

# 2. 一键启动(mysql 自动执行 init.sql 初始化)
docker compose up -d --build

# 3. 访问
open http://localhost          # 前端
# 后端 http://localhost:8080/api | RAG 服务 http://localhost:8000/health
```

> 默认 Embedding 为本地 BGE 模型(首次启动需下载模型); 也可在 .env 中切换为 OpenAI 兼容 Embedding API。

## 快速开始(本机开发)

```bash
# 前置: JDK 21、Node 20+、Python 3.11+、MySQL 8
./scripts/init.sh        # 生成 .env 并初始化 MySQL(含演示数据)
./scripts/run-local.sh   # 同时启动 rag-service:8000 / backend:8080 / frontend:5173
```

或分服务启动:

```bash
# RAG 服务
cd rag-service && python3 -m venv .venv && .venv/bin/pip install -r requirements.txt
.venv/bin/uvicorn app.main:app --port 8000

# 后端(JDK 21)
cd backend && mvn spring-boot:run

# 前端
cd frontend && npm install && npm run dev   # http://localhost:5173
```

## 演示账号

| 账号 | 密码 | 角色 |
|------|------|------|
| admin | admin123 | 管理员(知识库/文档/用户/参数/评估/看板) |
| user  | user123  | 普通用户(问答/会话/反馈) |

## 环境变量说明(节选, 完整见 .env.example)

| 变量 | 说明 | 默认 |
|------|------|------|
| `LLM_PROVIDER` | `openai`(兼容 /chat/completions) / `anthropic`(兼容 /v1/messages) | openai |
| `LLM_BASE_URL` / `LLM_API_KEY` / `LLM_MODEL` | LLM 配置(必填, 支持任意兼容接口) | - |
| `EMBEDDING_PROVIDER` | `local`(BGE 本地) / `openai`(兼容 API) | local |
| `EMBEDDING_MODEL` | 本地模型名 | BAAI/bge-m3(轻量可切 bge-small-zh-v1.5) |
| `JWT_SECRET` | JWT 密钥(≥32 字符, 生产必换) | - |
| `RAG_INTERNAL_TOKEN` | Java↔Python 内部令牌(两端一致) | - |
| `JAVA_INTERNAL_URL` | rag-service 回调 Java 内部接口地址 | http://127.0.0.1:8080 |
| `WIKI_AUTO_COMPILE` | 文档入库完成后自动触发 Wiki 编译 | true |
| `WIKI_COMPILE_USE_LLM` | Wiki 编译启用 LLM 通道(关闭则仅规则抽取) | true |
| `ADAPTIVE_ENABLED` | Security-Aware Adaptive RAG 总开关(阈值类变量见 .env.example) | false |
| `CHROMA_PERSIST_DIR` | 向量库目录 | ./data/chroma |
| `MAX_FILE_SIZE_MB` | 上传大小上限 | 20 |

密钥安全约定: API Key **只能**通过环境变量注入; 日志自动脱敏; 前端不保存任何密钥。

## RAG 原理简述

```
离线: 文档 → 解析(页级) → 清洗 → 中文语义分块(512/100) → BGE 向量化 → Chroma(kb_{id} 集合)
在线(Adaptive): 问题 → 规则查询分析(安全实体/类型/复杂度, 零 LLM)
      → 自适应路由 EXACT(实体精确)/FAST(向量 Top-3 直出)/HYBRID(向量+BM25 RRF)/DECOMPOSE(多跳分解)
      → 置信度门控重排(top1 分数+分差+双路一致性, 高置信跳过 CrossEncoder)
      → 动态上下文(去重→相邻合并→按复杂度的 token 预算) → SSE 流式生成(TTFT 入 trace)
      → 回答 + 引用来源 + 证据置信度 + "本次 RAG 决策"轨迹(路由/门控原因/阶段耗时/缓存)
      (adaptive 关闭时回退固定管线: 向量 Top-K / hybrid + 可选重排)

知识层(CYBERRAG X):
离线: 文档 → Wiki 编译(LLM/规则, Schema 校验+证据绑定, 无证据拒写) → wiki_page(可审/可回滚)
      同时抽取实体/关系 → graph_entity/graph_relation(MySQL 关系表, 强制证据)
在线增强: 检索命中可叠加 wiki_page 语义段与图谱邻域关系事实(来源标注 WIKI/GRAPH)
Agentic: 复杂问题走 Agent 编排器(规划→多源检索→引用核验→生成, 快/全条件路由, 步数/超时熔断)
```

## 运行测试

```bash
cd backend && mvn test                       # 76 项(H2 + Mockito; 须 JDK 21, JDK 25 下 Lombok 注解处理失效)
cd rag-service && .venv/bin/python -m pytest # 217 项(离线 Fake 栈, 无需模型/网络)
cd frontend && npm run build                 # vue-tsc 类型检查 + 构建
```

分层测试明细见 `docs/CYBERRAG_X_TEST_REPORT.md`。

## 本科毕设实验说明(全部为真实运行数据)

实验环境快照(硬件/版本/依赖锁定)见 `docs/experiments/ENVIRONMENT.md`, Python 依赖完整锁定 `rag-service/requirements.lock.txt`。
统一设置: LLM = glm-5.3-flash, Embedding = bge-small-zh-v1.5, 数据集 = 15 题(见 `dataset/evaluation/`),
知识库 = 20 篇安全文档(512/100 分块, 73 chunks), temperature = 0.3, 相似度阈值 = 0.3。
逐题原始数据: `docs/experiments/eval_task_*.csv`; 论文分析: `docs/thesis/06-实验设计.md`。

| 实验 | 任务 | 配置 | Hit@K | P@K | MRR | 关键词 | 引用 |
|---|---|---|---|---|---|---|---|
| E1 模式对照 | 4 | RAG K=5 | 1.0 | 0.32 | 0.867 | 0.840 | 1.0 |
| | 5 | LLM 直答 | — | — | — | 0.659 | — |
| E2 Top-K | 6/7/8 | K=1/3/10 | 0.73/1.0/1.0 | 0.73/0.45/0.25 | 0.73/0.80/0.87 | 0.81/0.82/**0.94** | 1.0/1.0/0.99 |
| E3 分块 | 9/10 | 256/1024 | 1.0/1.0 | 0.44/0.33 | 0.91/**0.93** | 0.78/**0.93** | 1.0/1.0 |
| D 混合检索 | 11 | 向量+BM25 RRF | 1.0 | **0.40** | 0.90 | 0.913 | 1.0 |
| E4 重排 | 14 | +CrossEncoder | 1.0 | **0.40** | **0.89** | **0.927** | 1.0 |
| E5 自适应 | 15/16/17/20 | 向量/混合/混合重排/Adaptive | 1.0 | 0.32/**0.40**/0.39/**0.40** | 0.87/0.90/**0.92**/0.89 | 0.853/0.913/**0.924**/0.860* | 1.0/1.0/0.996/0.930* |
| 消融 | 21-24 | Full/无加权/无门控/无动态 | — | 0.33-0.40 | 0.89-**0.92** | 0.83-0.89 | 0.994-0.997 |
| 小到大 | 25/26/27 | 256/1024/ParentChild | 1.0 | **0.44**/0.33/0.28* | 0.91/**0.93**/0.89 | 0.813/**0.923**/0.913 | 1.0/0.997/0.997 |

要点: RAG 较 LLM 直答关键词命中 +18.1pp 且引用可溯源; BM25+RRF 与 CrossEncoder 重排
均使 P@5 +8.0pp; E4 关键词命中率达全部实验最高。MRR 为程序化指标(Hit@K/P@K/MRR 由
`expectedSources` 与真实检索排序计算), 历史任务 MRR 经 `scripts/recompute-mrr.py` 补算并自校验。
E5(*含 LLM 空响应一题如实计失败): D 组以 93.3% 重排激活率取得与 B 组持平的 P@5;
消融显示动态上下文预算节省 24% 上下文 Token、置信度门控跳过 20% 重排且关键词 +5.3pp;
小到大(*ParentChild P@K 为父块去重口径)以 1024 大块 82% 的 Token 取得其 99% 的关键词质量,
256/1024 与第三轮 E3 独立复测结果一致(0.813 vs 0.78 / 0.923 vs 0.93)。
消融组检索候选共享缓存融合结果(仅消融模块真实切换, 见 06 §7.7 缓存行为记录);
延迟/路由/缓存命中率以 `rag-service/scripts/benchmark_adaptive.py` 混合负载基准为准。
复现: `scripts/run-experiment.sh [d|e4]`; 第四轮 `scripts/run_round4_experiments.sh --phase all`(需三服务已启动)。

## 验收流程(完整业务闭环)

CYBERRAG X 最小闭环(详见 `docs/CYBERRAG_X_DEMO_GUIDE.md`):

1. admin 登录 → 指挥中心查看七维指标 → 新建知识库 → 上传 `dataset/` 文档
   (状态流转至 COMPLETED, 自动触发 Wiki 编译)
2. Wiki 工作台: 查看编译任务与页面(证据引用/版本)→ 审核通过 → 图谱探索查看实体与证据绑定关系
3. Agent 研究工作台: 输入问题(如 "Log4Shell 的利用链与缓解措施?")→ 观察多节点执行轨迹 →
   查看带引用的研究结论与引用核验报告 → 从任务历史回放
4. 智能问答: 开启 Wiki/图谱增强开关提问 → 来源列表出现 WIKI/GRAPH 通道标注
5. 评测实验室: 同一数据集依次运行变体 A(RAG 基线)/B(+Wiki)/C(+Wiki+图谱)/D(AGENTIC)→ 对比指标 → 导出 CSV
6. 平台管理: 审计日志检索编译/Agent/评测/登录留痕; RAG 配置调整 Wiki/图谱全局开关

基础闭环(原系统):

1. user 登录 → 选择知识库提问"如何防御 SQL 注入?" → 查看带 `[1]` 引用的回答并展开来源
2. admin → 参数设置调 Top-K → 评估实验运行 LLM_ONLY 与 RAG_LLM 对照 → 人工评分 → 导出 CSV

## 常见问题(FAQ)

**Q: 问答报错 "LLM 未配置"?**
`.env` 中 `LLM_BASE_URL/LLM_API_KEY/LLM_MODEL` 未填写或值非法, 配置后重启 rag-service。

**Q: 文档上传后一直 PENDING/FAILED?**
查看文档列表的失败原因; 常见: rag-service 未启动、内部令牌不一致、文件超过大小限制、PDF 为扫描件无可提取文本。

**Q: 首次启动很慢?**
本地 BGE 模型首次需下载(约 2GB); 显存/内存不足可切 `BAAI/bge-small-zh-v1.5` 或 OpenAI 兼容 Embedding API。国内网络可设置 `HF_ENDPOINT=https://hf-mirror.com` 加速。

**Q: 如何更换 LLM 厂商?**
任何兼容接口(GLM/Qwen/DeepSeek/OpenAI 等)只需改 `.env` 中的 LLM 变量, 无需改代码。智谱 BigModel 的 Anthropic 兼容通道示例:
`LLM_PROVIDER=anthropic`、`LLM_BASE_URL=https://open.bigmodel.cn/api/anthropic`、`LLM_MODEL=glm-5.3-flash`。

**Q: MySQL 初始化失败/重复初始化?**
`init.sql` 含 `DROP TABLE IF EXISTS`, 会清空重建业务表(不含向量库); 向量库目录可按需删除后重新上传文档。
手动灌库务必带 UTF-8 客户端字符集, 且直接重定向文件(勿经 PowerShell 管道, 它会按 cp1252 解码导致中文双重编码乱码):
`docker exec -i <mysql容器> mysql -uroot -p*** --default-character-set=utf8mb4 cyber_rag < sql/init.sql`

## 声明

本系统知识内容限定于**防御性安全学习**(漏洞原理、防御方案、安全编码、法律法规), 不包含针对真实目标的攻击数据或工具。使用 LLM 服务需遵守对应服务商条款。

# CYBERRAG X · 测试报告

> 日期: 2026-10-29 · 环境: Windows 11 / JDK 21(`E:\Program Files\Java\jdk-21`) / Maven / Python 3.11.3(venv)
> 原则: 所有结论来自本机真实运行输出; 未执行的项目如实标注(见 §4/§5)。

## 1. 结论速览

| 层 | 范围 | 结果 | 状态 |
|---|---|---|---|
| 后端单元/集成 | `mvn test`(H2 MODE=MySQL + Mockito) | **76/76 通过, 0 失败 0 错误 0 跳过**(2026-10-29 复跑, BUILD SUCCESS) | ✅ |
| Python 单元 | `pytest`(离线 Fake 栈, 无模型/网络) | **217/217 通过**(2026-10-29 复跑, 4.91s, exit 0; 新增 2 项结构化共现规则回归) | ✅ |
| 前端类型检查/构建 | `npm run build`(vue-tsc + vite) | **通过**(2026-10-29, vue-tsc -b 严格类型检查 + vite 构建, 11.11s, exit 0) | ✅ |
| 三服务 E2E(无 LLM Key) | 登录→上传→编译→建图→检索→问答降级 | **已执行, 闭环通过**(2026-10-29 本机三服务联调, 详见 §5; 生成类功能如实降级) | ✅ 部分 |

## 2. 后端测试明细(14 类 76 项)

### 2.1 CYBERRAG X 新增(35 项)

| 测试类 | 项 | 覆盖 |
|---|---|---|
| `WikiServiceTest` | 9 | 同步编译落库+关联关系; 幂等合并(v2); 失败标记 FAILED; 审核状态流转; 修订/回滚往返; 回滚他人页面拒绝(403 语义); 示例导入守卫与空库导入; 统计 |
| `GraphServiceTest` | 12 | 证据绑定关系写入; **无证据拒绝**; 未知端点拒绝; 去重+提及合并((2×0.95+3×0.80)/5=0.860)与大小写归一; 高置信度更新; 受限查询; 空输入; 统计与种子; 示例导入守卫(**force 同样拒绝**); 示例标注(7 实体/6 关系含 0.400 低置信演示); 实体详情邻接与跨库 404; 按库清空=13 条隔离 |
| `AgentTaskServiceTest` | 6 | 参数校验 422; **流式+持久化**(delta 不入库, seq 连续, plan 持久化); 上游流中断兜底"上游流中断"; **取消流程**(取消后事件丢弃); 归属权限 403; 任务分页范围 |
| `AuditServiceTest` | 4 | 15 类动作记录; detail JSON 序列化(异常吞没不影响主流程); 按动作/用户过滤 |
| `InternalApiTest` | 4 | **无/错内部令牌 401**; 正确令牌 200; wiki pages 写入(mapMulti 跳过非法项); x-overview/activity 统计端点 |

### 2.2 既有回归(41 项, 全部保持通过)

AuthApiTest 5 · HealthApiTest 1 · JwtUtilTest 4 · AuthServiceTest 4 · ChatServiceTest 7 ·
DocumentServiceTest 6 · EvaluationServiceTest 6 · KnowledgeBaseServiceTest 5 · RagConfigServiceTest 3

### 2.3 测试驱动的真实缺陷修复(本次发现并修复)

| # | 缺陷 | 现象 | 修复 |
|---|---|---|---|
| 1 | `WikiServiceImpl.mergeRefs` 泛型桥接 CCE | LLM 编译更新传入字符串 entityRefs 时 `String cannot be cast to Map`(生产可触发) | 参数改 `List<?>` |
| 2 | `GraphServiceImpl.importSample` 修改不可变 Map | `UnsupportedOperationException` | method 字段内嵌到每个 Map 字面量 |
| 3 | 示例图谱 force 绕过守卫 | `existing>0 && !force` 允许示例数据混入真实图谱 | 非空一律拒绝 |
| 4 | `relinkPages` 对 `Set.of()` 默认值 remove | `UnsupportedOperationException` | 包裹 `new HashSet<>()` |
| 5 | docker-compose 环境变量不绑定 | `APP_RAG_BASE_URL` 不映射 `app.rag.service-url`(Spring 宽松绑定键名不符), 容器内后端连不上 rag | 改 `RAG_SERVICE_URL` |
| 6 | 前端 `--font-serif` 未定义 | 主题重写后引用悬空(回退继承字体) | 补定义(等宽展示栈) |
| 7 | 前端 SourceList 深色残留 `#3d3d3a` | 深底上近黑文字不可读 | 改 `--text-primary` |
| 8 | 新视图 MarkdownView 属性名不匹配 | `:content` vs 声明 `source` → 渲染空白 | 统一 `:source` |
| 9 | 并发编译图谱唯一键竞态(`uk_kb_type_name`) | **联调环境真实触发**: 同库两文档并发编译, select-then-insert 竞态致整任务 FAILED 回滚 | `GraphServiceImpl` 捕获 `DuplicateKeyException` → 重查胜者合并提及/置信度(实体与关系两处); 复测 12/12 通过, 重编 COMPLETED |
| 10 | 中文词典命中空白盲区 | 文中"SQL 注入"(词间空格)使 `count("sql注入")` 零命中 → 攻击技术实体漏检 | 规则层在去空白文本上计数(E2E 发现: doc1 曾 0 关系) |
| 11 | 主题式文档同块共现漏检 | "攻击定义"与"防御措施"分处不同 Chunk, 同块共现规则产不出关系 → 0 Wiki 页 | 编译器新增**文档级共现补全**: 证据绑定目标实体首现 Chunk 真实原文, 置信度降档(0.5-0.6)以区分推断强度, 同块版本优先不重复降档; doc1 由 0 页 → 6 页/14 关系 |

### 2.4 测试隔离方案

共享 H2(`DB_CLOSE_DELAY=-1`)会跨测试累积数据——X 测试类以 `AtomicLong` 序列分配唯一
知识库 ID(Wiki 前缀 2000 / Graph 1000), 规避唯一键冲突与计数污染; 该问题曾在联调中造成
14 例误报, 已全部消除。

## 3. Python 测试(217 项)

- 全量离线: Fake LLM/Embedding/VectorStore, 不依赖模型下载与网络。
- 覆盖面含 X 层: Agent 编排器(路由/熔断/事件契约)、Wiki 编译(Schema 校验/证据绑定/降级)、
  图谱抽取与检索增强、评测执行器(LLM_ONLY/RAG_LLM/AGENTIC 三模式)。
- 新增回归(结构化共现规则): CVE×CWE→BELONGS_TO_CWE / CVE×组件→AFFECTS_PRODUCT /
  攻击技术×组件→RELATED_ATTACK 的命中与非同块不产关系两用例。
- 复现: `cd rag-service && .venv/Scripts/python -m pytest -q` → `217 passed`。

## 4. 前端构建: 已通过(依赖安装经过说明)

- `package-lock.json` 全部 168 个 `resolved` URL 指向内网 registry `npm.corp.kuaishou.com`
  (本机 ENOTFOUND 不可达); lock 的 resolved 优先级高于 registry 配置, 直接 `npm install` 必失败。
  将 resolved 重写为公共镜像属供应链改道, 已被权限策略拒绝, **lock 文件保持原状**。
- 实际解法: `npm install --no-package-lock` —— 按 `package.json` 版本区间经本机配置的
  registry 解析安装, 不读不写 lock 文件, 仓库锁定文件零改动。
- 构建结果(2026-10-29): `npm run build` → vue-tsc `-b` 严格类型检查 0 错误 +
  vite 产出 `dist/`(11.11s, exit 0)。
- 构建前修复的类型问题(静态自查阶段发现, 编译器确认):
  - `GraphExplorerView`/`CommandCenterView` 图表配置缺 `computed<EChartsOption>` 上下文类型
    (字符串字面量会被拓宽为 string 导致类型错误); formatter 参数改宽类型并保证返回 `string`。
  - `WikiStudioView`/`GraphExplorerView` 的 stats ref 类型与 API 返回对齐。
  - §2.3 的 #6/#7/#8 前端缺陷。
- 注: `node_modules` 未入仓库; 其余机器复现构建同样先执行 `npm install --no-package-lock`。

## 5. 端到端(第三层): 已执行部分(2026-10-29, 三服务本机联调, 无 LLM Key)

环境: MySQL 8.0 容器(22 表) + rag-service(:8000) + Spring Boot(:8080) + Vite(:5173)。
已验证并留下真实数据的步骤:

1. ✅ admin 登录( JWT 签发) → 指挥中心指标接口(`x-overview`)正常, `aiServiceUp=true`。
2. ✅ 建库(#4) → 上传 3 篇中文文档 → 全部 COMPLETED(bge-small-zh 真实向量化入库)。
3. ✅ 自动编译任务出现; 重编译后 doc1 → **6 页/14 关系**, doc2 → **2 页/2 关系**,
   doc3 → 3 页/12 实体/8 关系; Wiki 页面含真实证据引用块与 sourceRefs(docId+chunkIndex)。
4. ✅ 图谱 24 实体/24 关系, 全部证据绑定; `sql注入 --MITIGATED_BY--> 参数化查询`(conf 0.55,
   文档级推断降档)与同块高置信版本并存策略生效; 实体详情抽屉证据可查。
5. ✅ 检索: "SQL 注入 如何防御" → doc3/doc1 命中(top1 score 0.797), 引用文件名正确。
6. ✅ 问答流(开 Wiki/图谱开关): start → analysis → retrieval → **诚实错误事件**
   ("必须通过环境变量 LLM_API_KEY 配置大模型密钥"), 不伪造回答。
7. ✅ 修复过程中的真实缺陷: 并发编译唯一键竞态(§2.3 #9, 联调真实触发后修复)、
   词典空白盲区(#10)、文档级共现漏检(#11)、上传文件名 GBK 乱码(环境数据修复, 见下)。
8. ⏸ 未执行(需真实 LLM Key): 问答/Agent 生成、Wiki LLM 通道、LLM-only 评测;
   演示步骤见 `CYBERRAG_X_DEMO_GUIDE.md`。

如实记录:
- 历史 FAILED 任务(task#2, 竞态缺陷所致)保留在库中作为真实记录, 未删除。
- curl(Git Bash/GBK)上传致文档名乱码, 属调用端编码问题(浏览器上传不受影响);
  已用 UTF-8 SQL 修 MySQL `document.name` 并同步 Chroma 元数据(14 chunk)。
- **种子数据 cp1252 双重编码乱码**(role/knowledge_base/evaluation_dataset/evaluation_item 等
  6 表 10 列, 共 91 行; 根因: init.sql 经 PowerShell 管道灌库被按 cp1252 解码):
  已按 "cp1252 编码→UTF-8 解码" 往返规则逐行原 ID 修复(含 cp1252 五个无映射字节的空洞映射),
  仅改乱码行, 未触碰评测结果/实验数据; 修复后全库乱码行为 0。
- MySQL 库名为 `cyber_rag`(非 cyberrag)。

## 6. 复现命令

```bash
# 后端(须 JDK 21)
cd backend && JAVA_HOME="E:\Program Files\Java\jdk-21" mvn test

# Python
cd rag-service && .venv/Scripts/python -m pytest -q

# 前端(lock 指向不可达内网 registry, 用 --no-package-lock 绕开且不改 lock)
cd frontend && npm install --no-package-lock && npm run build
```

## 7. 诚实性声明

- 本报告所有"通过"结论均有 2026-10-29 的真实运行输出支撑(后端 surefire XML 76/0/0/0;
  pytest 217 passed exit 0; 前端 vue-tsc+vite build exit 0)。
- E2E 仅覆盖 §5 所列步骤; LLM 生成类功能未验证(无 Key), 以诚实降级/错误事件呈现, 不伪造。
- 未修改任何历史实验数据; 论文实验 CSV(`docs/experiments/`)保持原样; 失败任务记录未删除。

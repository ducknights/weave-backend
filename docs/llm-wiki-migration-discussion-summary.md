# 从 rag-service 到 LLM Wiki：方案讨论总结

> 记录时间：2026-12-30
> 范围：weave-backend 智能问答模块（`rag-service` + `rag-py-service`）的改造方向讨论纪要。
> 说明：本文是讨论结论与方案的汇总，除特别标明外，均尚未落地实施。

---

## 0. 结论速览

| 议题 | 结论 |
|---|---|
| 是否换成 LLM Wiki | **值得换，但换的是「知识层」**：从查询时向量召回改为离线编译成互链 Markdown wiki；在线接口契约可保持不变 |
| 在线运行语言 | **可以砍掉常驻的 Python 服务**，用 Java + Spring AI 在 `rag-service` 内实现（引入前先确认 Spring AI 与 Spring Boot 3.3.4 的版本兼容） |
| 离线知识编译 | Python 不再是服务，只保留为**离线工具**（文档转换 + 编译脚本）；有了现成 PDF→MD 工具后，自研解析代码可删除 |
| 真相源 | **《Student Guide (2020).pdf》是主内容**；4 个 txt 只是表格无法直接切片时转成自然语言的派生产物，不能当唯一真相 |
| Wiki 持久化 | 独立的 Git 仓库作为唯一真相源；部署时只读挂载给服务；Redis/内存/MySQL/ES/MinIO 只做派生数据 |
| 连接方式 | 先用 SSE 即可；可以换 WS，但不是简单复用现有 Socket.IO 推送，需要补有序、不丢、可续传的流协议 |
| 社团/活动信息 | 慢知识（社团简介、积分规则）进 wiki；快事实（活动日期、取消、报名）**运行时调工具实时查 `club-service`**，以“下周三有什么活动”为例 |
| KV 缓存 | 分三层：推理 KV cache（用 API 碰不到）、DeepSeek 自动前缀缓存（改 prompt 布局即可吃）、应用层缓存（编译记忆、答案缓存、路由缓存最值得做） |
| Elasticsearch 对比 | 形似神不同：ES 是符号索引（无损、确定性、不综合），wiki 是语义编译（有损、需评测、会综合）；互补而非替代 |
| PDF 转 MD | 用现成工具（MinerU / Docling / Marker 等）离线转一次，保留原表结构；不再自研剥离+VLM 转述链 |

---

## 1. 现有实现盘点

### 1.1 rag-service（Java，端口 4900）

- 只是薄封装：
  - `RagController` 暴露 `POST /api/rag/ask/stream`（SSE，`SseEmitter(0L)` 无超时），固定线程池 20 个线程，每个流阻塞读取 gRPC。
  - `RagGrpcClient` 通过 `@GrpcClient("ragEngine")`、`discovery:///rag-engine`（Nacos，PLAINTEXT）调用 Python 端 `AskStream`。
  - `GET /api/rag/health` 健康检查。
- 协议 `rag_service.proto`：`Ask(QueryRequest)→QueryResponse`、`AskStream(QueryRequest)→stream StreamChunk`；请求只有 `question` 字段。
- 现状欠账：无多轮上下文、无用户身份透传、无引用来源展示、无鉴权之外的用户级隔离；代码里有 `// TODO:期待以后持久化对话吧`。
- 网关路由：`/api/rag/**` → `lb://rag-service`。

### 1.2 rag-py-service（Python，gRPC 端口 6666，Nacos 服务名 `rag-engine`）

**在线链路**：

1. `Retriever` 用 `Embedder` 把问题向量化：优先 `BAAI/bge-small-zh-v1.5`（本地 `models/` → HuggingFace），失败回退 TF-IDF。
2. 查 ChromaDB（`data/vector_store/chroma`，collection `rag_docs`，cosine），取 top_k=5。
3. `RagPipeline.ask_stream` 把命中拼成 `[参考i] 标题+内容`，交给 `generator.stream_generate`。
4. `generator` 用 LangChain `ChatOpenAI` 调 DeepSeek（`deepseek-chat`，`https://api.deepseek.com`，temperature 0.3，max_tokens 1024，key 读自 `.venv/.env` 的 `OPENAI_API_KEY`），流式产出文本块。
5. Prompt 要求“不要提及参考资料、根据文档等字眼”，用户看不到出处；无答案时提示换问法。

**离线链路**：

- `scripts/ingest.py`：加载 `data/vector_store/chunks.json` → 向量化 → `store.reset()` 全量重建 → 打印几条检索验证。`chunks.json`、向量库、`models/` 均被 `.gitignore` 忽略，不在仓库中。
- `src/document_loader/pdf_loader.py`：用 pymupdf4llm 按页转 Markdown，但 `_strip_tables` 会把表格行全部删掉，只保留纯文本。
- `src/document_loader/image_extractor.py`：用 PyMuPDF 扫描每页矢量图形/图片面积，判定“含流程图/含表格”的页面，渲染成 PNG（200 DPI），注释写明“供视觉语言模型 (VLM) 生成文字描述”。
- `src/document_loader/chunker.py`：按 Markdown 标题（#、##、###）切块，超长按段落再切，单块上限 1500 字符、最小 50 字符，输出带 source/title 元数据。
- `scripts/clean_data.py`：清洗 chunks（去 HTML 注释、去标题前缀、把换行替换成空格、修复中文间多余空格等）。注意它把正文压成单行，会破坏 Markdown 结构。
- `scripts/` 里只有 `clean_data.py`、`client.py`、`download_model.py`、`ingest.py`，**没有生成 4 个 txt 的脚本**——“PDF 表格页 → 图片 → VLM 描述 → txt”目前是仓外手工产物，不可复现，需要固化或替换。

### 1.3 语料（已纠正的关键事实）

- **主干是《Student Guide (2020).pdf》（约 3MB），大部分知识在手册的章节正文里。**
- `data/documents/` 下的 4 个 txt：
  - `credit_arrangement_table.txt`：课程体系与学分安排总表
  - `credit_credit_table.txt`：学分绩点计算规则、成绩等级绩点对照、免听条件等
  - `physical_test_table.txt`：体测单项权重与各年级/性别评分表（约 59KB，数字最密集）
  - `second_classroom_table.txt`：第二课堂成绩单项目积分标准统一表

  它们不是独立资料，而是手册里表格的**派生视图**：表格无法直接切片，于是渲染成页面图片、由 VLM 转成自然语言文本。属于有损转换，不能当作数字规则的唯一权威。
- 特征：官方规则、数字/公式/表格密集、跨章节综合多、更新频率低；手册为 **2020 版**，存在被新规修订的可能，回答需要带版本口径。

---

## 2. LLM Wiki 是什么

### 2.1 定义

来源：Andrej Karpathy 的 gist <https://gist.github.com/karpathy/442a6bf555914893e9891c11519de94f>（2026-04）。它是**一套模式/想法文件，不是框架、不是软件、不是标准服务**。

> 一句话：**LLM Wiki 不是一本书，而是“由 LLM 当编辑的维基百科”——一堆互相链接的 Markdown 笔记，加一套告诉 LLM 怎么维护它们的规矩。**

三层结构：

1. **Raw sources（原始资料）**：策展好的文档集合（文章、论文、图片、数据文件）。不可变，LLM 只读不写，是事实来源。
2. **The wiki（wiki 页面）**：LLM 生成并拥有的 Markdown 目录：摘要页、实体页、概念页、对比页、总览、综合。LLM 负责创建、更新、维护交叉引用、保持一致性。人只读。
3. **The schema（编辑规范）**：一份文档（如 CLAUDE.md / AGENTS.md 形态），规定 wiki 的结构、约定、摄入/问答/维护流程。这是让 LLM 从“通用聊天机器人”变成“守规矩的 wiki 维护者”的关键配置，由人和 LLM 共同演进。

辅助文件：

- **`index.md`**：面向内容的目录，每页一行链接 + 一句摘要 + 可选元数据（日期、来源数），按类别组织；每次摄入都要更新。回答问题时先读索引定位页面，再深入阅读。
- **`log.md`**：只追加的时间线，记录摄入、问答、lint；建议统一前缀（如 `## [2026-04-02] ingest | 标题`）便于 grep。

### 2.2 三个操作

- **Ingest（摄入）**：放入新资料 → LLM 阅读 → 写摘要页 → 更新索引 → 更新相关实体/概念页 → 追加日志。一份资料可能触及 10–15 个页面。原帖建议一次一份、人保持参与；也可批量低监督摄入。
- **Query（查询）**：针对 wiki 提问，LLM 先找相关页、阅读、综合作答并带引用。**好的回答可以存回 wiki 成为新页面**（对比、分析、新连接），让探索也复利。
- **Lint（体检）**：定期让 LLM 检查页面间矛盾、被新资料推翻的过期断言、无入链的孤儿页、提到但没成页的重要概念、缺失的交叉引用、可补的数据缺口。

### 2.3 规模与工具

- 原帖称 `index.md` 导航在中等规模（约 100 个来源、几百个页面）工作得相当好，不需要向量 RAG 基础设施。
- 规模变大后可选 CLI 搜索工具，如 `qmd`（本地 Markdown 混合 BM25/向量检索 + LLM 重排，有 CLI 和 MCP server）；也可以自写简单搜索。
- 原帖提到 Obsidian 作为人的查看/审阅界面（graph view、Dataview 等），这只是个人使用场景的可选工具，不是必需组件。
- 社区已有多种实现形态（桌面应用如 `nashsu/llm_wiki`、CLI/MCP 引擎等），**没有统一的可直接嵌入后端的服务 API**，运行时仍需自己实现“选页 → 读页 → 流式生成”。

### 2.4 类比

- raw = 图书馆里不许动的原始档案；wiki = LLM 读完档案后持续维护的百科；schema = 给这位编辑的写稿规范。
- 也可以看作**语义层的物化视图（materialized view）**：把“读多份文档再综合”这个昂贵查询的结果提前物化。
- 不是模型微调（知识不进权重）；不是向量数据库同类；不是一本从头读到尾、成稿后固定的书，而是网状、持续修订的百科（对人完全可读）。

---

## 3. 为什么适配本项目

1. **综合成本从查询时挪到摄入时**：像“评奖学金要满足哪些条件”“体测总分怎么算”这类跨章节问题，现在每次靠 top5 拼碎片；wiki 里关联已提前写好。
2. **把一本手册编译成 companion wiki** 正是原帖的典型场景（读一本书逐章建档）：`学籍与注册`、`课程考核`、`学分绩点计算`、`转专业`、`奖助学金`、`违纪处分`、`第二课堂`、`体质测试`……`index.md` 相当于目录加概念图。手册规则天然跨章节（如转专业学分认定牵涉课程考核和学分规则），纯向量 top5 容易漏。
3. **小、稳、有边界**：官方手册更新频率低，git 里 markdown 可审 diff、可回滚；学生只读，是天然只读知识产品。
4. **可解释性有基础**：每页每条结论带原文出处（章节/页码/条款），比现在 prompt 要求“别提出处”更可信。

### 3.1 风险与对策

| 风险 | 说明 | 对策 |
|---|---|---|
| 没有开箱服务 | LLM Wiki 是模式；社区实现不是 Spring Cloud 能直接调的 | 运行时自建“路由到页面 → 读页 → 流式生成”，复用现有 JAVA 网关与生成逻辑 |
| 数字/表格准确性（最大风险） | 体测评分表成百上千个分段数值；LLM 转述/摘要可能错一个数 | PDF 原表为唯一权威；表格结构化保留、逐字保留；wiki 只做规则解读和引用；数值题走结构化查表工具；评测集专测 |
| 编译是重工程 | 摄入变成依赖 LLM 的流水线，一份资料改十几页，需要幂等、单写者、重试、回滚、审阅 | 每次摄入一个 commit + 人工 review；内容哈希记忆；lint；定期整理 |
| 查询延迟 | 多步读页/工具调用比单次检索+生成多几轮 | 便宜模型/关键词选页，只流式生成一次最终答案；路由缓存 |
| 规模与膨胀 | 页面、索引、矛盾、重复会积累 | 见第 6 节治理 |
| 不解决的欠账 | 多轮、引用展示、查询改写、权限不会自动有 | 单独设计；proto 加字段向后兼容 |

### 3.2 建议的 PoC 步骤（原始方案）

1. **建评测集**：从语料出 30–50 道题：数值查表（BMI 评分、1000 米及格线）、公式计算（绩点）、跨文档综合（评优/毕业条件）、无答案题（应拒答）；记录现有 RAG 基线准确率、延迟、token 成本。
2. **搭 `wiki/`**：`raw/` 不可变原始转换稿，`pages/` 按 schema 生成的互链页面（规则页/概念页/表格页/FAQ），每条结论带来源文件+章节，`index.md` + `log.md` 齐全。先一次性离线编译，人工过一遍数值。
3. **换 `rag-py-service` 内部检索环节**：新增 `wiki_pipeline`，问题 → 读 `index.md` 选 1–3 页 → 载入 → 现有生成器流式输出；选不中时回退旧向量检索（混合过渡）。Java 网关和 proto 不动，后续给 `StreamChunk` 加引用字段。
4. **补摄入脚本 + lint**：一条命令处理新文档，产出可审阅 diff；人工确认后提交推送；服务按快照只读加载。
5. **按评测切换**：数值题不达标就把数值型问题交给结构化查表，wiki 负责规则解释和综合。

> 后续讨论后的修订：第一步应是**用现成工具把 PDF 稳定转成带原表的 Markdown，并固化可复现的预处理链**。

---

## 4. LLM Wiki 与 Elasticsearch 的异同

### 4.1 相似：都是“写入时多干活，查询时少干活”

- ES 的 analyzer 在索引期做分词、转小写、去停用词、同义词归一，建倒排表；查询时只匹配和打分。
- Wiki 在摄入期让 LLM 摘要、归类、建交叉引用、标注冲突；查询时读已组织好的知识。
- 两者都是原始资料的**派生层**：raw 是真相源，索引/wiki 可重建；都会遇到资料更新后的过期与重建问题；都有导航入口（词项表 vs `index.md`）。

### 4.2 不同

| 维度 | Elasticsearch | LLM Wiki |
|---|---|---|
| 存什么 | 词项→文档/位置的倒排表（另有 doc values、向量等） | LLM 写的自然语言页面：摘要、实体、规则、对比、结论 |
| 是否保真 | 保真，原文不动只建索引 | 有损压缩，取决于模型与 schema |
| 查询返回 | 按相关度排序的文档/片段 + 分数，不负责回答 | 查询侧 LLM 读页、综合、带出处作答 |
| 会不会综合 | 不会：能找出两处都提到奖学金，但不告诉你规则如何叠加、哪条已过时 | 核心能力正是跨页综合与标注矛盾 |
| 确定性 | 高，可复现易调试 | 概率性，编译和生成都有随机性，需评测与 review |
| 更新 | 文档级增量索引 | 一份资料可能改写十几页，需 diff 审阅、回滚、lint |
| 主要失效 | 词不匹配、同义词/缩写漏召回 | 数字转述错、断言无出处、页面不一致、过期结论 |
| 擅长 | 大规模、精确关键词、过滤聚合、低延迟找“提到 X 的文档” | 小规模、稳定、规则密集、需要解释“为什么/怎么算/哪个优先” |

一句话：**ES 记录“资料在哪里提到了什么”，LLM Wiki 记录“这些资料目前意味着什么”。**

### 4.3 与本项目

- `search-service` 已在用 ES（`SearchDocument` 索引 `search_documents`，MQ `PostSyncConsumer` 增量同步帖子），用于**帖子搜索**：量大、更新频繁、要精确命中和列表排序——ES 是对的工具。
- RAG 语料是官方手册：量小、稳定、要综合解释——LLM Wiki 的甜点区。两者不是替代关系。
- 结合形态：wiki 页面/原始片段可以进 ES 做检索后端，LLM 把搜索当工具（先查 wiki，遇到没覆盖的词条或要核对数字时搜原文）；wiki 页面也可同步进搜索服务被站点用户搜到。
- 当前规模不需要：`index.md` 足够；等 wiki 几百页、或语料扩到帖子/社团/多学院政策时再加混合检索。

---

## 5. 存储与持久化

Markdown 只是格式，不是存储方案。分三层：

### 5.1 真相源：独立 Git 仓库（如 `weave-wiki`）

- `raw/`、`pages/`、`schema.md`、`index.md`、`log.md` 全放进去；Git 负责持久化、版本、diff、回滚。
- 每次摄入 = 一次 commit，`git diff` 可审，不满意 `git revert`。
- Git 本身是内容寻址键值存储（SHA 为 key），与哈希缓存、内容寻址思路一致。
- 远端（GitHub/Gitee/自建）即异地备份；打 tag 标记知识发布快照。
- 3MB PDF + 几十 KB 文本放 Git 无压力；以后大文件（扫描件、视频）放 MinIO，Git 里只存 `objectKey + sha256`。

### 5.2 运行期加载

```
weave-wiki 远端仓库
      │  git pull / CI 检出（只写发生在这里，单一写者）
      ▼
宿主机 /data/weave-wiki  ──只读挂载──▶  服务容器内 /app/wiki
                                        启动/版本变化时载入内存快照
```

- 沿用项目 Compose 的宿主机目录挂载模式（`deploy/docker-compose.yml` 里 Redis、Nacos 均为 `./data/...:/data`），加一行 `./data/weave-wiki:/app/wiki:ro`。
- 不要把 wiki 只放进容器可写层或镜像里，容器重建即丢失历史。
- 更新用发布模型：摄入在运维机/CI 完成 → 提交推送 → 打 tag → 服务切到新快照（校验后原子替换/软链）→ 重新加载。多实例读同一份不可变快照，运行期服务从不写 wiki。
- 也可把某版本打进镜像作为发布物，但真相源仍是仓库。

### 5.3 派生数据（可重建）

- **内存快照**：启动时读 `pages/` 入内存，按文件哈希缓存——热缓存，非持久化。
- **Redis（已有 redis-stack）**：答案缓存、路由缓存、编译任务锁等，挂了回源。
- **MySQL**：仅当以后要做网页版编辑、权限、审批流时存变更记录/元数据；正文真相源仍建议留 Git。现阶段不需要。
- **MinIO（file-service 已在用）**：大体积原始文档、旧快照归档、原文下载；对象存储整对象读写、无 diff/merge，不适合做编辑主库。
- **ES**：搜索索引，随时重建，不是真相源。

---

## 6. Wiki 的知识增长与治理

### 6.1 两种增长

- **源驱动**：来自 `raw/`。手册不新增，wiki 不会凭空变多；一份新资料多半是“改已有页 + 补少量新页”，页面数增长慢于资料量，趋向收敛。
- **问答回流**：原帖“好答案存回 wiki”是复利来源，也是唯一可能失控的入口。**默认不自动回流**，只把确有复用价值的综合经人工确认后存页；普通问答只进可过期的答案缓存。

### 6.2 查询成本不随总量线性增长

```
问题 → 读 index.md（每页一行标题+摘要）→ 选 1~3 页 → 只把这几页放上下文 → 生成
```

- 单次成本 ≈ 索引大小 + 几页正文，不随总页数线性增长；一行十几字，几百页几千 token。
- 拐点：索引太大或摘要关键词对不上 → 加一层检索（BM25/ES/已有 search-service/qmd），模型先搜候选页再读。
- 以当前语料边界，大概率到不了拐点；先按实际评测决定。

### 6.3 治理风险不是“多”而是“乱”

- **重复**：同一规则三页都写，改一忘二。schema 约定主题唯一、优先更新已有页、确需拆分才新建，文件名/标题作唯一键。
- **过期与矛盾**：新规发布后旧引用没跟着改。每页 frontmatter 记 `sources`（文件+条款/页码）、`updated_at`、`effective_year`；旧规则显式标“已被 X 取代”；lint 扫矛盾与悬空引用。
- **孤儿页/死链**：lint 检查，合并或删除。
- **摘要膨胀**：定期让 LLM 整理（合并、去重、重写摘要），作为一次可审阅 commit。
- **手册版本**：2020 版手册的口径要写进页面元数据，回答带版本说明。

### 6.4 与前缀缓存的交互

`index.md` 若放进所有请求的稳定前缀，每摄入一次索引变化 → 前缀缓存整体失效一次。手册更新频率低，可接受；布局上把永久规范（角色、schema）放最前，`index.md` 作为紧随其后的次稳定段；固定索引摘要格式与排序（只追加不重排）让公共前缀尽量长。

---

## 7. 社团信息与活动问答（“下周三有什么活动吗”）

### 7.1 核心区分

| 类型 | 例子 | 放哪 |
|---|---|---|
| 慢知识 | 社团简介、宗旨、常规活动、招新条件、第二课堂加分规则、场地借用流程 | ✅ 可编译进 wiki 实体页/规则页，带来源（clubId + updated_at） |
| 快事实 | 活动日期/时间/地点、取消/改期、报名截止、名额、线上链接 | ❌ 不进 wiki，运行时用工具查 `club-service` 实时数据 |

原因：wiki 是摄入时刻快照且经 LLM 转述，改期/取消/报满无法及时反映；每场活动一页会无限膨胀；而“下周三有什么”本质是结构化范围查询，SQL/API 毫秒级，准确又实时。

### 7.2 推荐流程：wiki 管“是什么”，工具管“此时此刻”

```
用户："下周三有什么活动？"
  │ 服务端注入当前时间（Asia/Shanghai，今天日期+星期几）
  ▼
LLM 判断需实时数据 → 调工具 search_activities(start_date=下周三, end_date=下周三)
  │
  ▼ rag-service / rag-py-service 调 club-service
  │   GET /api/activity/week?startDate=...T00:00:00&endDate=...T23:59:59
  │   → [{id, title, clubName, date, startTime, endTime, location}, ...]
  ▼
LLM 整理成自然语言（必要时再读 wiki 规则页）→ 流式输出
```

多跳例子：“下周三有什么能加第二课堂分的活动？”→ 工具查活动列表 + wiki 读 `第二课堂积分.md` 判断类别是否计分 → 合并回答。

### 7.3 现有可用接口与注意点

- `GET /api/activity/week`（`ActivityController`）：参数 `startDate`、`endDate`（ISO `LocalDateTime`，内部取 `LocalDate`，start 不能晚于 end），返回 `ApiResult<List<ActivityCardVo>>`。
- `ActivityCardVo`：`id, title, clubName, date, startTime, endTime, location`（无简介、报名状态）。
- `Activity` 实体：`id, clubId, title, date, startTime, endTime, location, description, createdAt, updatedAt`（**无 status 字段**）。
- `ActivityStatus` 枚举：`PENDING(1,审核中) UPCOMING(2,即将开始) ONGOING(3,进行中) ENDED(4,已结束)`——存在但实体未携带，需要核对 `queryActivity` 的 SQL 是否会把审核中的活动返回，**这是直接暴露给 AI 前必查项**。
- `ActivityServiceImp.queryActivityByDate` 带 `@Cacheable(CacheKey.ACTIVITY, key='activities:'+startDate+':'+endDate)`，创建/更新/删除有缓存失效注解；可复用，但注意取消/改期是否触发正确失效。
- 补充信息可再挂 `get_activity(id)` 查 `GET /api/activity/{id}`；社团信息查 `/api/club/{clubId}` 等（GET `/api/club/**` 在白名单，`/api/activity/**` 目前不在白名单）。

### 7.4 设计要点

- **时间解析放服务端**：注入“今天日期+星期”，工具只收 `YYYY-MM-DD` 并校验（不超过未来 N 天、不查过去）；“今天/明天/下周三/本周末”等常见说法最好确定性解析，模型只决定调哪个工具。
- **权限与状态过滤在查询层**：只返回审核通过、未取消、当前用户可见的活动；不要靠 prompt 约束。
- **内部调用别绕网关**：Java 侧用 `RestClient`/`Feign` 服务发现直连；若 Python 侧则走内网/服务发现；不复用终端用户 token；只读、只开放工具定义的查询。
- **工具先少而精**：`search_activities(start_date, end_date, keyword?, club_id?)`、`get_activity(id)` 两个起步。
- **空结果明说没有**：提示词要求回答“下周三暂时没有查到已发布的活动”，禁止用常规活动凑数。
- **社团页进 wiki 可选**：社团改简介/改名后要有 MQ 事件触发重编译或定时同步；当前阶段先让社团信息也走工具，等出现跨资料综合需求再沉淀进 wiki。
- **活动历史归档可选**：已结束活动由程序模板化生成静态页，不走 LLM 改写；实时活动永不这样做。
- **缓存**：带相对时间的回答不进普通答案缓存（key 含解析后日期区间+查询时刻，TTL 极短或不缓存）；回答带“数据截至 HH:mm”；club-service 挂了明说拿不到实时活动，不回退过期 wiki。
- **写入类动作不归 AI 管**：“帮我报名”需要用户身份透传与授权，当前 proto 只有 `question`，先只做只读问答。

---

## 8. SSE 换成 WebSocket？

### 8.1 结论

- **可以换，但单纯为了 RAG 问答没必要**：SSE 本就是服务器单向吐文本，对这个场景能力等价。
- 若要“全站统一一条实时连接（助手流式 + 通知推送 + 多轮/中断）”，走 **HTTP 提问 + 现有 Socket.IO 推流** 合理，但必须补可靠传输。
- 传输方式与 wiki 改造互不阻塞：Python/Java 内部只负责产出文本流，`AskStream`/SSE 只是边缘适配器。

### 8.2 现有 WS 是什么

- 不是原生 WebSocket，是 **Socket.IO**（`netty-socketio` 2.0.14，端口 4302），前端 `chatSocket.ts` 用 `socket.io-client`，`transports: ['websocket','polling']`、`autoConnect:false`、`reconnection:false`（断线手动重连）、token 放握手 query。
- 设计原则（`docs/ws-service-split-plan.md` v2）：**上行全部走网关 HTTP，`ws-service` 只做下行推送**。没有业务请求处理器，只有 `ConnectionHandler`（建连/断连/延迟离线判定）、`ConnectionRegistry`（本地连接表，userId→Set<SocketIOClient>，支持多端）、`OnlineStateService`（Redis 在线态 TTL 90s）、`PushConsumer`/`PushService`。
- 推送链路：`push.exchange` fanout → 每个 ws 实例一条匿名队列 → `PushConsumer` → `PushService.push` 推本实例上该用户的所有连接。
- 注释明确：**推送尽力而为，失败只记日志、不重试、无离线队列**。
- 握手鉴权：`SocketAuthenticator` 从 query `token` 或 `Authorization` 头解析 JWT，只校验一次。
- 网关有 `/socket.io/**` 路由（`uri: http://localhost:4302`）和 GET/POST 白名单；前端 `SOCKET_URL='http://127.0.0.1'`。

### 8.3 方案 A：复用现有推送链路（推荐，若要统一到 WS）

```
浏览器 ──POST /api/rag/ask {question}──▶ rag-service ──gRPC/Java 调用──▶ 生成端
   ▲        返回 {streamId}                    │
   │                                          ├─ 分片按 streamId 写入缓冲（Redis Stream/List + TTL）
   └──── Socket.IO 事件 ◀── ws-service ◀──MQ 唤醒/投递──┘
```

- 入口仍是 HTTP，符合现有约定，自然过网关鉴权。
- WS 事件：`rag:start {streamId}`、`rag:delta {streamId, seq, content}`、`rag:done {streamId,...}`、`rag:error {streamId, code, message}`；以后加引用扩 payload。
- **不要每个 token 发一条 MQ 广播**：尽力而为推送会丢分片导致答案残缺，且 N token × 每实例一条队列的 fanout 开销大。
- 正确做法：分片带 `seq` 写入流缓冲，MQ 只通知“有新块”，ws-service 从缓冲按序拉取推给本地连接；前端发现 `seq` 跳号就调 `GET /api/rag/streams/{streamId}?afterSeq=n` 补齐 → 顺带获得断线续传。
- **SSE 现在也没有续传**（无 `Last-Event-ID` 处理，重连即重新生成）；换 WS 不会自动得到。

### 8.4 方案 B：让 ws-service 承载 RAG 业务

不推荐：违背其“零业务、无 Feign、无 MySQL”的定位；阻塞 gRPC/LLM 流不能跑在 Netty 事件线程上。真要做双向直连，应在 `rag-service` 新开独立 WS 端点。

### 8.5 其他注意

- 当前 [RagController] 每流占固定线程池一个线程阻塞读 gRPC，池仅 20；换 WS 后更危险，必须改成异步消费（Flux/异步 gRPC）。
- 长连接握手只验一次 token，RAG 走 WS 要明确 token 过期策略；SSE 每次请求经网关鉴权。
- 建议顺序：先把知识层 PoC 和评测跑通，传输维持现状；确定做统一实时助手/多轮时再按方案 A 迁，同时做 `streamId + seq + 缓冲续传 + 停止生成`。

---

## 9. 用 Java + Spring AI 替代 Python 服务

### 9.1 判断

- **在线问答：可以完全搬到 Java + Spring AI，砍掉常驻的 `rag-py-service`**。Python 原来独有的价值（向量检索、本地 embedding、Chroma）在 wiki 方案下消失。
- **离线编译：不要用 Java 重写文档处理**。Python 只作为离线工具保留（或直接被现成转换器替代，见第 11 节）。

### 9.2 在线侧工作映射

| Python 原职责 | Java + Spring AI |
|---|---|
| 加载 BGE / 算 embedding / 查 Chroma | 删除；改为 `WikiStore` 启动加载只读目录 Markdown（内存快照 + 内容哈希） |
| top_k 召回 | `WikiRouter` 读 `index.md` 让模型选页或关键词/小模型路由 |
| generator 调 DeepSeek 流式 | `ChatClient` `.prompt(...).stream().content()` → `Flux<String>`；`SseEmitter` 订阅推送，或模块改 WebFlux `Flux<ServerSentEvent>` |
| 活动等实时数据 | Spring AI `@Tool` 方法 + `.tools(...)`；方法内 `RestClient`/`Feign` 调 `club-service`，自动处理工具调用循环，流式吐最终答案 |
| 缓存 | 本地 Caffeine / 现有 Redis starter；答案缓存 key 可直接用 DB/目录版本 |
| gRPC + Nacos `rag-engine` | 删除 proto、`RagGrpcClient`、gRPC starter、protobuf 插件；Nacos 只保留 `rag-service` 自身注册给网关 |

- 依赖：Spring AI 的 OpenAI starter 指向 DeepSeek（`base-url: https://api.deepseek.com`，`model: deepseek-chat`，key 走环境变量，不再读 `.venv/.env`）。
- 代码大致构成：`WikiStore`、`WikiRouter`、`RagService`（拼 prompt + ChatClient 流式）、`ActivityTools`，Controller 改薄。接口路径 `/api/rag/**`、SSE 契约不变。
- 可测试性更好：选页、提示词拼装、工具方法可脱离真实模型单测（Spring AI 可 mock ChatModel）。
- 不要因为引入 Spring AI 就把 `QuestionAnswerAdvisor`/vector store 等向量 RAG 组件带回来；纯 wiki 不需要。

### 9.3 版本兼容（唯一要先验证的坑）

- 根 `pom.xml`：Spring Boot **3.3.4**，Spring Cloud **2023.0.3**，Java **21**。
- Spring AI 1.x GA 主线一般与 Spring Boot 3.4+/3.5.x 对齐；3.3.x 属于较早 milestone 时代。引入前按所选 Spring AI 版本的官方文档核对矩阵：要么选仍支持 Boot 3.3 的版本，要么升级 Boot（会影响整个多模块工程，Spring Cloud 版本可能跟着动；能只动 `rag-service` 最好）。这是最大不确定性，其余是常规编码。
- 流式 usage 指标：若要在 Java 侧监控 DeepSeek 前缀缓存命中（`prompt_cache_hit_tokens`/`prompt_cache_miss_tokens`），需确认 Spring AI 是否把这些字段映射到 metadata，否则要自定义拦截/直接用原始响应。

### 9.4 Spring AI 不做什么

它省的是 HTTP/流式/工具调用循环的样板代码；不会替你解决 wiki 的编译质量、选页策略、数字准确性、入库治理——那些是知识层自己的设计。

### 9.5 迁移顺序

1. 确认 Spring AI 与 Boot 版本兼容；
2. 固化离线 PDF 转换与 wiki 编译产物；
3. `rag-service` 内实现 wiki 读取 + 选页 + 流式生成，评测对齐或超过旧 RAG；
4. 加活动/表格工具；
5. 再删 Python 常驻服务与 gRPC 依赖，离线脚本留下当工具。

---

## 10. KV 缓存

### 10.1 三种“KV 缓存”要分清

| 层 | 是什么 | 与项目关系 |
|---|---|---|
| 推理引擎 KV cache | 模型前向的 attention K/V 张量（PagedAttention、prefix caching） | 调 DeepSeek API 不可见也控制不了；只有自托管（vLLM/SGLang）时由引擎管理，自己手写无意义 |
| API 上下文缓存 | DeepSeek 自动前缀缓存，命中后输入 token 降价、prefill 变快 | **现在就能用、零基础设施** |
| 应用层 KV 缓存 | 自存的 问题→答案、问题→路由页、文档哈希→编译产物 | 换 wiki 后真正有设计空间的一层，值得自己做的模块 |

### 10.2 DeepSeek 前缀缓存（官方文档 <https://api-docs.deepseek.com/zh-cn/guides/kv_cache/>）

- 所有用户默认开启，无需改代码；每个请求都会触发缓存构建。
- 只认从第 0 个 token 开始的**完整前缀匹配**；当前规则是“缓存前缀单元”：
  - 每次请求的“用户输入结束位置”和“模型输出结束位置”各产生一个前缀单元；
  - 检测到多次请求公共前缀时，会把公共前缀单独落盘为一个单元；
  - 长输入/输出会按固定 token 间隔截单元；
  - 后续请求必须完整匹配某个已落盘单元才命中（`A+B` 后 `A+C` 不直接命中，但 `A` 会被落盘，之后 `A+D` 可命中 `A`）。
- 缓存是**尽力而为**，不保证命中；落盘秒级；不再使用后自动清空，一般几小时到几天。
- 输出仍照常推理，受 temperature 影响，缓存不改变结果。
- 观测：响应 `usage.prompt_cache_hit_tokens` / `prompt_cache_miss_tokens`。
- 命中输入 token 单价显著低于未命中（具体单价见 DeepSeek 定价页）。

### 10.3 现状与改造

- 现状 prompt：`system: 角色要求 + 参考资料(每题不同)`，`human: 问题`。每条请求只有开头一小段角色说明相同，其余是变化的召回 chunk，命中极少。
- 改造为**稳定内容在前、变化内容在后**：

```
system: 角色要求 + schema + index.md（甚至固定核心规则页）   ← 所有请求逐字节相同
user:   [本次路由到的 wiki 页面] + 问题                      ← 变化部分放最后
```

- 编译期（若保留 LLM 调用生成页面）收益更大：同一批生成页面调用共享“schema + index + 现有页面”前缀，只把新资料放末尾。
- 注意：前缀里不能夹时间戳、requestId、随机分隔符；system 文案改一个字后续全部失效；流式需开启 usage 采集（langchain-openai 需 `stream_usage`，或直接用 openai client）。
- 它省的是 **prefill**：输入费用与首 token 延迟；输出 token 照常逐字生成与收费，用户感知的输出速度不变。回答通常几百字，输出才是延迟大头，别当加速神器。
- 若 `index.md` 在稳定前缀里，每次摄入导致索引变化会使缓存失效一次；官方手册更新频率低可接受（见 6.4）。

### 10.4 应用层缓存（按收益排序）

**1) 编译记忆（最高价值）**

```
key   = sha256(源文档字节) + schema_version + prompt_version + model
value = 该源产生的页面/更新集合、编译日志
```

- 源文档未变整体跳过；页面级哈希只重写受影响页，未动页面复用。
- 官方资料更新少，命中率确定、几乎必赚；schema/prompt/模型任何变化，版本号一变旧结果自然不用，不存在过期知识风险。
- 本质是内容寻址的编译产物缓存，产物直接落 git markdown，与“数据库选型”无关。

**2) 答案缓存（exact-match FAQ）**

```
key   = hash(归一化问题 + 知识快照版本 + prompt版本 + 模型/温度等参数)
value = 完整答案 + 引用来源 + finish_reason + 生成时间
```

- 当前系统无用户个性化上下文（proto 只有 question），同一问题答案对所有人相同，跨用户共享安全。
- 知识快照版本 = `wiki/` 目录（raw+pages）总哈希；文档一更新旧 key 不再命中。**版本失效为主、TTL 为辅**（如 7 天）+ 容量上限。
- 只缓存成功完成的完整回答；错误、空答、被截断不入缓存；并发同问 single-flight 只放一个请求生成。
- 流式命中把答案按原分片或固定大小回放。
- 归一化只做 trim、大小写、全半角、首尾标点；**不要语义相似匹配**（“60 分及格吗”与“60 分不及格吗”向量很近，复用即事故）。语义缓存最多以后对人工维护 FAQ 白名单开放。
- 命中率受长尾问题限制，统计口径区分“重复率”。

**3) 页面路由缓存**

`key = hash(归一化问题 + index.md 哈希)` → 选中的页 id 列表；重复问题省掉路由用的小模型调用；索引一更新自动失效。

**4) 嵌入缓存（仅当保留混合检索时）**

`hash(文本) + 模型名` → 向量；增量更新跳过未变块重算，纯确定性。

**5) 运行期页面快照**：内存中按内容哈希缓存，简单读缓存。

### 10.5 实施顺序与不做清单

1. 先加指标：每次调用的命中/未命中 token、TTFT、总耗时；统计真实请求重复问题比例，判断答案缓存值不值得做。
2. 零基础设施：改 prompt 为“稳定前缀 + 变化尾部”并接 usage 观测；wiki 编译脚本一开始就写内容哈希记忆。
3. 答案缓存带开关上线，盯命中率、节省 token、错误命中次数。
4. 不做：手写 attention KV cache、GPU 分页缓存（API 场景碰不到）、语义答案缓存（暂不做）。
5. 若“KV 缓存”指把 wiki 页面存进 KV 数据库当主库：不建议；source of truth 是 git markdown，KV 只做派生缓存。

---

## 11. PDF → Markdown：用现成工具

### 11.1 现状

已经在用 [PyMuPDF4LLM](https://github.com/pymupdf/pymupdf4llm)，但外面手写了一层：剥掉表格→表格页渲图→VLM 转自然语言。表格是规则数字的核心载体，这条链有损且不可复现（生成脚本缺失），应替换。

### 11.2 候选工具

| 工具 | 特点 | 适配度 |
|---|---|---|
| [MinerU](https://github.com/opendatalab/MinerU) | OpenDataLab 开源，中文版面优化，版面分析、公式、表格转 HTML/Markdown、扫描件 OCR，输出含图片目录 | 中文学生手册首选，表格和复杂版面完成度高；注意许可证（AGPL 类） |
| [Docling](https://github.com/docling-project/docling) | IBM 开源，模块化，TableFormer 表格结构识别，输出 Markdown/JSON | 也很合适，MIT 宽松许可，生态活跃 |
| [Marker](https://github.com/datalab-to/marker) | 精度高，支持表格、公式、图片，GPU 更快 | 英文强，中文备选；许可证有附加条款需核实 |
| PyMuPDF4LLM（现用） | 轻量快，表格主要靠线框推断，复杂合并表易散架 | 只适合正文，不足以独自处理 4 张关键表 |
| PaddleOCR PP-StructureV3 / 云端（LlamaParse、Mathpix 等） | OCR 或云端高精度解析 | 电子版 PDF 用不上 OCR；云服务涉及资料外传和费用 |

版本号、命令、许可证以各项目当前文档为准；**拿这份 PDF 实测对比**：标题层级、四张表还原度、中文错字率、页眉页脚噪声。

### 11.3 使用姿势

1. **一次性转换、产物进 Git**：`raw/student-guide/StudentGuide.md` + `images/`，记录工具名、版本、参数、源 PDF 的 sha256、转换时间；手册更新才重跑，不是运行时依赖。
2. **让表格留在 Markdown 里**：MinerU/Docling 输出 HTML `<table>` 或 Markdown 网格，行列关系保留。wiki 编译直接读带原表的 markdown；4 个自然语言 txt 可废弃或仅作交叉校验，**原文表格成为数字唯一权威**，去掉“PDF→图→VLM→自然语言→wiki”多层转述。
3. **保留页锚点与原图**：wiki 页 frontmatter 出处引用到 md 章节与原 PDF 页码；疑难宽表（体测“性别×年级×项目×分数段”）附原页图片兜底。
4. **仍要抽检**：自动转换对跨页表、合并单元格、多级表头仍可能错位。逐格核对 4 张关键表的数字和表头结构，抽检正文标题层级；错了调参数或换工具，不自己写解析器。

### 11.4 对架构的影响

原先说“保留 Python 的 PDF 处理能力”更准确是**保留一个现成转换器 CLI 的调用**；自研 `pdf_loader`、`image_extractor`、`chunker` 都可删除。最终链路：

```
Student Guide PDF ──(MinerU/Docling 离线转一次)──▶ raw/StudentGuide.md（含原表、图片、页码）
                                                        │
                   LLM 编译（离线脚本 / Spring AI CLI / agent，人工审阅）──▶ pages/*.md + index.md + log.md（git）
                                                        │
                   rag-service（Java + Spring AI）读快照、选页、调 DeepSeek 流式作答、数字题查结构化表格
```

---

## 12. 目标架构总览

```
                       ┌───────────────────────────── 离线（低频，人工审阅） ─────────────────────────────┐
                       │                                                                                 │
 Student Guide PDF ──▶ MinerU/Docling ──▶ raw/StudentGuide.md（正文 + 原表 + 图片 + 页码元数据）            │
                       │                         │                                                       │
                       │                         ▼                                                       │
                       │        Wiki 编译（LLM 按 schema.md 生成/更新 pages、index.md、log.md）             │
                       │        内容哈希记忆 · lint（死链/孤儿/矛盾） · git commit 审阅 · tag 发布           │
                       │                         │                                                       │
                       │                         ▼                                                       │
                       │                weave-wiki Git 仓库（真相源，远端备份）                             │
                       └─────────────────────────┬───────────────────────────────────────────────────────┘
                                                 │ 只读挂载到 /app/wiki（单一写者，快照切换）
                                                 ▼
 浏览器 ──/api/rag/**──▶ gateway ──▶ rag-service（Java + Spring AI）
   ▲                                    ├─ WikiStore：内存快照、版本哈希
   │                                    ├─ WikiRouter：index.md + 选页（可选路由缓存）
   │                                    ├─ ChatClient → DeepSeek 流式（稳定前缀布局）
   │                                    ├─ @Tool：search_activities / get_activity → club-service 实时活动
   │                                    ├─ （可选）结构化表格查询工具：精确数字
   │                                    └─ 缓存：答案缓存（exact-match、版本失效）/ 路由缓存
   └──── SSE（当前）或 Socket.IO 事件（方案 A，streamId+seq+缓冲续传）
```

- 真相源分层：PDF（原文权威）→ raw md（转换产物，可重建）→ wiki（编译知识，git 版本化）→ 运行期内存快照/Redis 缓存（可丢弃）。
- 在线只保留 Java；Python 仅作为离线转换/编译工具（或直接用现成 CLI + agent/人工编译）。

---

## 13. 遗留问题与待办

| # | 事项 | 状态/说明 |
|---|---|---|
| 1 | 用 MinerU/Docling 实测转换《Student Guide (2020).pdf》 | 待做：对比四张表还原度、标题层级、中文质量 |
| 2 | 固化可复现的预处理脚本，产出带页码/哈希的 raw md | 待做；替换仓外手工 txt 生成 |
| 3 | 建评测集（30–50 题，含数值查表、公式、跨文档综合、无答案） | 待做；旧 RAG 基线 |
| 4 | 设计 `schema.md`、页面类型、frontmatter（sources/updated_at/effective_year） | 待做 |
| 5 | 编写 wiki 编译/增量更新/lint 流程 | 待做；PoC 可由 agent 按 schema 手工编译 |
| 6 | 确认 Spring AI 版本与 Spring Boot 3.3.4 兼容性 | 引入前必须验证 |
| 7 | 核对 `queryActivityByDate` 是否过滤审核中/已取消活动 | 暴露给 AI 前必查 |
| 8 | 相对时间（下周三等）的确定性解析规则 | 设计待定 |
| 9 | 表格类数字题是否走确定性结构化查询工具 | 根据评测结果决定 |
| 10 | 传输层：保留 SSE 或按方案 A 迁 Socket.IO | 暂缓；先跑通知识层 |
| 11 | 缓存指标埋点（DeepSeek usage 命中 token、TTFT、重复问题率） | 可随 PoC 一起做 |
| 12 | 是否引入 ES/混合检索 | 暂不需要；页面到数百或语料扩展后再评估 |
| 13 | 多轮对话、引用展示、用户身份透传、鉴权 | 当前未设计，后续单独立项 |
| 14 | 手册 2020 版可能过期 | 页面标注版本；后续资料更新走增量摄入 |

---

## 14. 参考链接

- Karpathy, *llm-wiki* gist：<https://gist.github.com/karpathy/442a6bf555914893e9891c11519de94f>
- DeepSeek API 上下文硬盘缓存文档：<https://api-docs.deepseek.com/zh-cn/guides/kv_cache/>
- DeepSeek API 定价：<https://api-docs.deepseek.com/quick_start/pricing>
- nashsu/llm_wiki（桌面应用示例）：<https://github.com/nashsu/llm_wiki>
- MinerU：<https://github.com/opendatalab/MinerU>
- Docling：<https://github.com/docling-project/docling>
- Marker：<https://github.com/datalab-to/marker>
- PyMuPDF4LLM：<https://github.com/pymupdf/pymupdf4llm>
- 项目内相关文件：
  - `services/rag-service/src/main/java/com/weave/rag/controller/RagController.java`
  - `services/rag-service/src/main/java/com/weave/rag/client/RagGrpcClient.java`
  - `services/rag-service/src/main/proto/rag_service.proto`
  - `services/rag-py-service/src/pipeline/rag_pipeline.py`
  - `services/rag-py-service/src/generation/generator.py`
  - `services/rag-py-service/src/retrieval/retriever.py`
  - `services/rag-py-service/src/vector_store/store.py`
  - `services/rag-py-service/src/document_loader/{pdf_loader,image_extractor,chunker}.py`
  - `services/rag-py-service/scripts/{ingest,clean_data}.py`
  - `services/ws-service/**`、`docs/ws-service-split-plan.md`
  - `services/club-service/src/main/java/com/weave/club/controller/ActivityController.java`
  - `services/club-service/src/main/java/com/weave/club/model/entity/Activity.java`
  - `services/club-service/src/main/java/com/weave/club/model/vo/ActivityCardVo.java`
  - `services/search-service/**`（现有 ES 帖子搜索）
  - `deploy/docker-compose.yml`

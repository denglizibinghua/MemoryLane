# MemoryLane
接手先读根目录的 [当前架构](ARCHITECTURE.md) 和 [进度](PROGRESS.md)，按 [v1.0.0 开发计划](ROADMAP.md) 继续。评测只用虚构或脱敏样本，每轮记录版本、实测结果和失败案例。

> 项目记忆（本文件随仓库走）。私有档案：C:\Users\dlzbi\.claude\memory\deep\memorylane.md
## 项目定位
跨平台聊天记录 AI 记忆分析工具：粘贴微信/QQ/抖音/短信文本或截图 → AI 识人 → 结构化记忆 → 检索 → 军师回复建议。
面向个人关系管理，同时作开源作品集（简历/客栈）用；不部署公网，不破解任何 App 加密库，只处理用户主动粘贴的数据。
## 技术栈
- 后端：Java 17 + Spring Boot 3.4.4 + Spring AI 1.0.0-M6 + JPA + Flyway（`server/pom.xml`）
- 数据库：PostgreSQL 16 + pgvector + tsvector，向量/全文/JSONB 单库（`db/migration` V1–V17）
- 前端：Vue 3.5 + TypeScript + Element Plus + Vite 6 + Pinia + Chart.js（`web/`）
- AI：OpenAI / DeepSeek / Ollama / Anthropic / DashScope / ZhiPu / Moonshot，配置存 DB 热切换
- 部署：Docker Compose 三段（db / backend 8080 / frontend 宿主 3000→容器 80），镜像内自动下载 Tesseract chi_sim
## 当前状态
- v1.0.0 发布基线包含 V13–V17 和 M5（07b6c5e）。下列各轮的提交状态为当时记录，发布核对见 docs/RELEASE_v1.0.0.md。
- v0.8.0 已发布（git tag `v0.8.0`，master 最新 `2a160c3`）：导入管线、记忆提取、全文检索、联系人合并、OCR 降级、军师 2.0、约定提醒、人设、关系动态、Docker 一键部署均就绪
- 2026-12-19 v1.0.0 第一轮改造（工作区未提交，迁移到 V13）：全文检索改为中文 bigram OR；向量记录模型/维度并隔离空间、回填接口分页幂等、状态与超时/失败可观测；混合检索进 `AdvisorService` 并去掉二次排序，新增引用/原文面板；合并逻辑区分计划/强替换/待确认并可撤销（历史版本 UI）；提取任务 `extraction_tasks` 持久化失败状态/次数/重试；截图 OCR 路径与语言包探测修复、预览警告；`eval/` 下 127 题评测与 M2/M3 实验脚本、实测见 `PROGRESS.md`
- 2026-12-19 v1.0.0 第二轮改造（未提交，迁移到 V14）：军师需求路由 `auto/chat/fact/reply`（`AdvisorIntentClassifier`），闲聊取 5 条、查事实 15 条候选、生成回复 10 条；`ai_settings.fact_rerank_enabled` 开启时仅对查事实调用 `MemoryRerankService`（超时/失败回退混合顺序，返回 `[]` 视为无相关记忆）；前端需求分段按钮、参考依据需求/重排标记、设置页「军师检索」开关；自动检测的提醒改为 `pending`，需用户在提醒页确认后才触发
- 2026-12-19 v1.0.0 第三轮改造（未提交，迁移到 V15）：`memories.event_time`（可空）由提取模型对明确时间输出、解析失败留空，卡片与记录时间分开展示；修复后端 Docker 镜像（安装 `tesseract-ocr` + 语言包），实测旧 V12 数据卷自动迁移到 V15、容器内 OCR 回退与 nginx 全链路（详见 `PROGRESS.md`）
- 2026-12-19 v1.0.0 第四轮改造（已提交前审查）：`POST /api/v1/advisor/ask` 资料查询工具（只读记忆/约定提醒/联系人资料 + 待确认提醒提案），前端军师页「回复建议 / 资料查询」切换与提案确认卡片；发布验收摘要 `docs/RELEASE_v1.0.0.md`、README 更新；`mvn -o test` 33 个测试（`AdvisorToolServiceTest`、`ExtractionTaskServiceTest` 等）
- 2026-12-19 v1.0.0 后续补强（迁移到 V16）：新增 `ai_settings.embedding_api_key`（嵌入专用 Key，留空回退聊天 Key；设置页脱敏显示、改回聊天 Key、`POST /api/v1/settings/embedding/test` 草稿试连，不写库）；离线 OCR 样本 6 张量化并在 `TesseractOcrService` 折叠汉字/标点间空格；真实 BGE 向量 ANN 复测（1k/10k/100k，仍不新增默认索引迁移），详见 `PROGRESS.md` 与 `eval/results/`
- 2026-12-20 M5 记忆人工纠错与并发保护（未提交、迁移到 V17）：手动新增/编辑/软删除记忆（`/api/v1/memories` POST/PUT/DELETE，历史版本恢复），联系人与记忆页均有历史版本/恢复；`memories.edited_at`；`SemanticSearch.generateAndStore` 写回按 `id + content + valid_until IS NULL` 校验并返回 `SKIPPED_STALE`，慢请求不覆盖新向量；54 个后端测试（含 5 个 `memorylane_test` 并发集成测试）、前端构建、浏览器两页验收与 Docker 隔离卷 V16→V17/容器流程通过，详见 `PROGRESS.md`
- README 已挂 B站演示 `BV15dg56tEiF`；客栈开源作品集就绪
- v0.8.0 记录的环境中语义搜索默认关闭，全文检索可用。新环境先核实嵌入模型配置和实际向量覆盖率。军师接入混合检索与索引评测见开发计划。
## 常用命令
```powershell
docker compose up -d                    # 全栈：http://localhost:3000 / :8080
docker compose ps; docker compose logs -f backend
```
```powershell
cd web; npm install --legacy-peer-deps; npm run dev    # 前端 :3000，/api 代理 8080
cd web; npm run build                   # vue-tsc 类型检查 + 打包
```
后端本地：IDEA 打开 `server/pom.xml` 跑 `MemoryLaneApplication`（8080）。机器 PATH 的 java 是 1.8 且无 `mvn`，命令行直接 `mvn` 会失败；JDK 17 在 `C:\Users\dlzbi\.jdks\ms-17.0.19`。
PowerShell 5.1 不支持 `&&`，串联用 `;`。
```powershell
# 后端单测 + 打包（JDK 17，Maven 在 D:\Maven\apache-maven-3.9.9\bin\mvn.cmd）
$env:JAVA_HOME='C:\Users\dlzbi\.jdks\ms-17.0.19'; & 'D:\Maven\apache-maven-3.9.9\bin\mvn.cmd' -o package

# 离线评测（只用独立 *_eval / *_bench 库；详见 eval/README.md）
python eval/local_embed_server.py --model-dir C:\Users\dlzbi\.memorylane\models\bge-small-zh-v1.5 --port 8099
python eval/seed_fixed.py
python eval/run_retrieval_eval.py --mode hybrid --label v1_hybrid
```
## 已知坑
- JDBC URL 必须带 `?stringtype=unspecified`（Hibernate + PG 枚举），漏了枚举列映射报错；`application-dev.yml` 与 compose 已配。
- 枚举字段别用 native query，用 JPQL。曾因 `findAllPromiseMemories` native 映射返回 null，提醒被全部跳过。
- 去重唯一索引是 `(conversation_id, content_hash)`（V7），不是全局 hash；改回全局会误删多联系人聊天。
- `speaker="self"` 是保留值，不能落库成联系人；`platform="auto"` 会毒化数据，导入前必须解析成实际平台。
- Spring AI M6 没有 dashscope starter，通义走 OpenAI 兼容端点（`DynamicChatModelFactory`），不要加 spring-ai-alibaba 依赖。
- 前端装依赖必须 `--legacy-peer-deps`；`npm run build` 先跑 vue-tsc，任何类型错误都会构建失败。
- 本地存在 `docker-compose.override.yml`（git 忽略）把端口改成 5433/8081/3001，与 README 的 5432/8080/3000 不一致。
- IDEA 项目 SDK 配的 24，pom 目标 17；Lombok 锁 1.18.38 才能编译，别降版本。
- 评测/开发环境变量：`SPRING_DATASOURCE_URL` 可覆盖 `application-dev.yml` 指向 `memorylane_eval`；评测后端加 `MEMORYLANE_REMINDER_SCHEDULER_ENABLED=false`（否则定时提醒器会对评测库里的 promise 反复调模型）。本机 `memorylane` 角色不是超级用户，新库要先由 postgres 建库并 `CREATE EXTENSION vector`，再启动后端让 Flyway 跑 V1–V17。并发集成测试 `MemoryEmbeddingConcurrencyTest` 固定使用独立 `memorylane_test` 库（`@BeforeEach` 校验库名并级联清空联系人），需先由 postgres 建库并安装 pgvector，可用 `MEMORYLANE_TEST_DB_URL/USER/PASSWORD` 覆盖连接；不要把它指向 `memorylane` 或 `memorylane_eval`。
- 向量：`memories.embedding_model`（`provider:model`）与 `embedding_dim` 是隔离键；换模型/维度后旧向量必须视为 stale，不得参与检索；回填只处理 `valid_until IS NULL`，按真实 UPDATE 计数。Embedding 端点用 `ai_settings.embedding_api_base`，不要复用聊天模型的 `api_base`。`/api/v1/search` 返回结构化对象（含 `effectiveMode/semantic/latencyMs/results`），`/api/v1/memories/search` 仍返回列表。
- 军师：混合检索结果顺序即 RRF 最终名次，**禁止再按 `score` 重排**；`memories` 引用只保留 reason 里引用的 `记忆#id`（避免无答案问题展示语义近邻）；`trimContext` 的上限为 8 条/2000 字符/每条 300 字符。需求路由规则在 `AdvisorIntentClassifier`（显式 `need` 优先于 auto）；按需重排只在 `intent=fact` 且 `fact_rerank_enabled=true` 时触发，默认关闭；重排超时由 `MEMORYLANE_ADVISOR_RERANK_TIMEOUT_MS`（默认 8000ms）控制，失败必须回退原混合顺序，不要把重排失败变成军师失败。
- 合并：计划类事实只新增不废止；只有强替换证据才过期旧记忆；证据不足时标 `needs_review` 保留双方；`restore` 恢复旧记忆并让替代它的新记忆失效。不要退回“同类别话题重叠>10% 就过期旧记忆”的旧逻辑。
- 截图：Tesseract 的 `dataPath` 可能是 `./tessdata`（下面还有一层 `tessdata/`），`TesseractOcrService` 会解析实际目录并在缺少 `eng` 时只用 `chi_sim`；不要改回固定 `chi_sim+eng`（现在 Docker 镜像同时装了 chi_sim 与 eng，缺 eng 的环境仍需自动降级）。Tesseract 输出的汉字间空格由 `normalizeOcrText` 折叠（保留数字时间），避免“苏 晚 晴”这类结果破坏解析；OCR 仍会丢失气泡说话人/时间，预览必须保留 `needsReview/warnings`。`/import/preview` 的 `hasSelf` 由后端返回，前端不要只靠 `^我[：:]` 正则判断自己。
- Docker 镜像：只下载 `chi_sim.traineddata` 不够，`tess4j` 需要原生 `libtesseract`/`liblept`；`server/Dockerfile` 必须 `apk add tesseract-ocr tesseract-ocr-data-chi_sim tesseract-ocr-data-eng`（Alpine 语言包在 `/usr/share/tessdata/`，再复制到 `/app/tessdata/tessdata/`）。`docker-compose.override.yml` 的端口列表在 Compose v2 中是**追加**而不是替换（会同时映射两套端口），宿主机 8080/3000 被占用时 `docker compose up` 会报 bind 错误。
- 记忆事件时间：`memories.event_time` 表示事情发生/计划的时间，`created_at`/`valid_from` 是记录时间，两者不要混用；提取 prompt 已追加 `eventTime` 说明，模型没给或文本是相对时间时保持 null（不要在前端/后端猜日期）。
- `Evidence` 引用不含 `eventTime`（`MemoryCitation` 仍只有内容/类别/来源），需要时再扩展；Docker 本地完整构建 backend 会从 Maven Central 下载依赖，本机网络下约 9 分钟。
- `deepseek-flash` 是 reasoning 模型：`max_tokens` 太小时 `reasoning_content` 会耗光预算导致 `content` 为空。提取/军师/评测涉及结构化输出时注意留足输出额度，并把空 content 当失败处理。
- 提醒：自动扫描 promise 创建的提醒状态是 `pending`，用户在提醒页确认后才变 `confirmed` 并被 `ReminderScheduler.triggerDueReminders` 触发；手动新建仍为 `confirmed`。不要改回自动 `confirmed`，否则用户没确认就会触发。
- 前端本地浏览器访问用 `http://localhost:3000`；Vite `--host 127.0.0.1` 时 `http://127.0.0.1:3000` 调后端会被 CORS 白名单拒绝（403）。
- 资料查询工具：`propose_reminder` 只把提案放进 session 内存列表，**绝不能直接写 reminders 表**；前端只有在用户点「确认创建」后调用现有 `POST /api/v1/reminders`。所有工具绑定 `contactId`，不要做跨联系人查询。Spring AI M6 用 `.tools(session)` + `@Tool`/`@ToolParam`（`org.springframework.ai.tool.annotation`）。
- 提醒默认列表：`ReminderService.getReminders(null,null)` 必须包含 `pending`（以及 dismissed）供提醒页筛选与确认；`triggerDueReminders` 只查 `confirmed`。自动提醒创建为 `pending`。
- 提取任务：`ExtractionTaskService.enqueue` 必须用 `REQUIRES_NEW` 事务提交 task 后再启动异步线程（`afterCommit` 回调里直接 save 可能挂到已提交事务资源上）；`retry` 保持 `synchronized`。
- 嵌入：一个 `SemanticSearch` 调用内先捕获 `modelKey` 再嵌入，缓存维度要绑定 model key；端点与密钥均独立：`embedding_api_base` / `embedding_api_key`（为空回退 `api_key`，工厂解析见 `DynamicEmbeddingModelFactory.resolveApiKey`）。设置更新语义：`embeddingApiKey` 为 `null` 保持、空串清除回退、脱敏/掩码值忽略；`POST /api/v1/settings/embedding/test` 只读草稿配置并返回 `dimension/modelKey/latencyMs`，绝不保存。前端未修改嵌入 Key 时不要发送该字段。
- 记忆维护与向量并发：手动新增 `POST /api/v1/memories`（`sourceMsgIds=null`、`confidence=1`）；编辑 `PUT /api/v1/memories/{id}` 只允许有效记忆，内容变化时在同一 `TransactionTemplate` 事务内保存并 `MemoryRepository.clearEmbedding`，事务提交后（模型调用必须在 DB 事务外）再按新内容生成向量；仅改类别/事件时间不重算。删除是软删除（`valid_until=now`，移入历史版本），可经 `/memories/{id}/restore` 恢复。`SemanticSearch.generateAndStore` 必须用调用前的 `contentSnapshot` 做 `UPDATE ... WHERE id=? AND content=? AND valid_until IS NULL`，0 行返回 `SKIPPED_STALE`（调用方不得计为成功/生成）；`reindex-embeddings` 将 stale 计入 skipped；不可退回仅按 id 更新。`V17` 新增 `memories.edited_at`；手动新增记忆/已编辑标记由前端 `MemoryItem`/`MemoryFormDialog` 展示，联系人页与记忆页均可恢复历史版本。
- 历史版本/编辑校验：`MemoryMaintenanceService` 拒绝编辑 `valid_until IS NOT NULL` 的历史版本（400）；本轮修改 DTO 与响应是 `MemoryMaintenanceService.MemoryMutationResult{memory, embeddingStatus, embeddingError}`；前端 `MemoriesView` 也加载 `/memories/contact/{id}/history` 供恢复，不能只保留联系人页历史。
- 评测脚本写完数据会 TRUNCATE 联系人相关表（带库名 `_eval` 守卫），绝不能指向 `memorylane` 生产库。`eval/results/` 保留各轮 JSON；本地 embedding 模型在仓库外 `C:\Users\dlzbi\.memorylane\models\bge-small-zh-v1.5`（约 95MB）。
## 上下文边界
公开仓库 `github.com/denglizibinghua/MemoryLane`，协议 AGPL-3.0（见 `LICENSE`）。
AGPL-3.0：修改后分发或对外提供网络服务，必须同样以 AGPL-3.0 开源并保留版权声明；闭源商用需另行授权，不要擅自改协议。
生产库凭据不在本文件：`<见 deep/env.md>`。任何 key/token 不进仓库（`.env` 已 gitignore）。
## 前端改造完成（2026-11-11）
- 设计系统：`web/src/styles/app.css`（暖纸/墨色/钢笔蓝/朱砂红）；新增 `AppShell` + PageHeader/EmptyState/MonogramAvatar/CategoryPill/MemoryItem。
- 9 个页面全部重做，390px 可用；记忆库全局搜索 + 引用原文；军师支持新话题/重试/联系人深链；设置修复保存条遮挡。
- 验收：`npm run build` 通过；43 项交互断言；18 张 1440/390 截图 0 溢出；真实 Docker 全栈（4 联系人/163 消息/11 记忆/5 提醒）。
- GitHub：`69fe320`（代码）、`c34cfaa`（截图）；`AGENTS.md` 仍未跟踪。
- 本机运行注意：Docker Hub 拉基础镜像可能 IPv6 超时；当前用本地镜像 + `web/dist` 挂载跑。AI key 未配置时军师/记忆提炼报错，页面本身正常。

## 详细档案
`C:\Users\dlzbi\.claude\memory\deep\memorylane.md` — v0.8 决策、架构细节、启动历史、竞品与遗留事项。
架构设计：`docs/ARCHITECTURE.md`（724 行，DDL/API/产品决策）；安装：`docs/SETUP.md`；演示稿：`docs/DOUYIN_SCRIPT.md`。

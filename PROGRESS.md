# 忆路项目进度

## 2026-12-20 · v1.0.0 发布准备

- M5 已提交 07b6c5e，合并远端工程详解视频链接。重做 README，新增封面、127 题全量指标和代码导航，前后端版本统一为 1.0.0。
- Java 17 下 mvn -o package 通过，54 项测试无失败或跳过。web 下 npm run build 通过，保留大分块警告。本次未重跑浏览器业务流程、Docker 升级或模型评测，沿用下方验收记录。
- 发布目标为 master 和 v1.0.0 标签，发布后以 GitHub Releases 为准。后续优先扩充复杂对话和 OCR 样本。

## 2026-12-20 · M5 记忆人工纠错与向量并发保护（V17）

**下次继续**：本轮 M5 计划项已全部完成并验证，功能冻结；按停止条件**未提交、未打 tag、未推送**，改动保留在 `5b48e86` 之上的工作区。后续若要继续，只有前一轮列出的规模化索引、非本地鉴权/CSRF 等可选项，没有强制未完成项。

### 并发问题、失败复现与修复

- 根因：`MemoryMaintenanceService.update` 提交后再生成向量；`SemanticSearch.generateAndStore` 原来只按 `WHERE id = ?` 写回。较早请求的模型调用较慢返回时，会把较新编辑的向量覆盖成旧内容向量。
- 先写并运行失败测试 `MemoryEmbeddingConcurrencyTest#slowEditOfVersionACannotOverwriteNewerVersionB`：测试库用可控 `EmbeddingModel` 让编辑 A 的嵌入请求等待，编辑 B 提交并写完后再放行 A。修复前断言 `distance(embedding, VEC_B) == 0.0` 实测为 `1.0`（行内正文是 B，向量被 A 覆盖），修复后通过。
- 修复（检查了全部向量写回入口：新增、编辑、回填、提取；统一走 `SemanticSearch.generateAndStore`）：
  - `generateAndStore` 在嵌入调用前保存实际输入 `contentSnapshot`；写回 SQL 条件为 `WHERE id = ? AND content = ? AND valid_until IS NULL`；模型调用与写回在数据库事务之外。
  - 新增 `WriteStatus.SKIPPED_STALE`：更新 0 行时返回过期结果，不计成功、不覆盖新向量；`SemanticSearch` 不改变新向量的模型/维度。
  - `MemoryMaintenanceService.generateEmbedding` 透传 `SKIPPED_STALE`，前端对保存期间被并发更新的场景提示“过期向量未写回”；`AiSettingsController.reindexEmbeddings` 将过期写回计入 `skipped` 而非 `generated/failed`，连续失败计数不增加；`MemoryExtractionService` 记录过期为 info，不误报失败。
  - 内容编辑仍在同一 `TransactionTemplate` 事务内更新正文/类别/事件时间/`edited_at` 并调用 `clearEmbedding` 清空旧向量 provenance；事务提交后再调用嵌入模型和受保护写回。仅改类别/事件时间不重算向量；最新生成失败时保留 `embedding=NULL, embedding_model=NULL, embedding_dim=NULL`。
- 并发测试（`MemoryEmbeddingConcurrencyTest`，独立测试库 `memorylane_test`，不触碰 `memorylane` / `memorylane_eval`）5 个用例全部通过：
  1. 慢编辑 A 与编辑 B 交错：正文和向量均属于 B，A 返回 `SKIPPED_STALE`，嵌入调用期间确认事务未激活。
  2. 慢新增与随后编辑交错：新增的迟到向量不覆盖编辑结果。
  3. 回填与编辑交错：回填旧内容的慢请求返回后文档/向量仍是新内容，回填接口 `generated=0, skipped=1, failed=0, remaining=0`。
  4. 生成中软删除：迟到的向量写回被拒绝；历史版本恢复后回填重新生成向量。
  5. 最新生成失败：保留空向量，全文索引仍可查最新正文，随后回填生成向量并可通过语义检索召回。
- 测试库环境准备（一次性）：`CREATE DATABASE memorylane_test OWNER memorylane;`，在 `memorylane_test` 执行 `CREATE EXTENSION IF NOT EXISTS vector;`；测试默认连接 `jdbc:postgresql://localhost:5432/memorylane_test?stringtype=unspecified`，可用 `MEMORYLANE_TEST_DB_URL/USER/PASSWORD` 覆盖。测试在 `@BeforeEach` 校验 `current_database()` 必须是 `memorylane_test` 并级联清空联系人数据。
- 本轮命令与结果：`cd server; mvn -o test` → **54 个测试全部通过**（原 49 + 5 个并发集成测试；含 `MemoryMaintenanceServiceTest` 9 个）；`mvn -o -q package -DskipTests` 通过；`cd web; npm run build` 通过（仅既有 chunk 大小警告）。

### 记忆人工纠错功能与两页浏览器验收

- 后端：`V17__memory_edit_tracking.sql` 增加 `memories.edited_at`；`MemoryMaintenanceService` 提供 `POST /api/v1/memories`（手动新增，`sourceMsgIds=null`、`confidence=1`、`embeddingStatus`）、`PUT /api/v1/memories/{id}`（编辑，历史版本拒绝，内容变更清旧向量并重算）、`DELETE /api/v1/memories/{id}`（软删除，`valid_until=now`，可经现有 `/restore` 恢复）。新增 `CreateMemoryRequest`/`UpdateMemoryRequest` 与 `MemoryMaintenanceServiceTest` 9 用例；`MemoryItem` 显示「手动」来源和「已编辑」标记。
- 前端：新增 `MemoryFormDialog.vue` 与 `api/memories.ts`；联系人页和记忆页都可新增/编辑/删除；记忆页补上历史版本区域与「恢复/撤销合并」按钮（与联系人页一致）；事件时间按北京时间输入并转换为 ISO Instant。前端 `npm run build` 通过。
- 浏览器（本地后端 `memorylane_eval` + Vite `http://localhost:3000`，合成固定数据 4 联系人/63 条记忆，先回填 57 条向量）：
  - 联系人页 `/contacts/1`（苏晚晴）：新增 #64「验收联系人页记忆：苏晚晴喜欢桂花拿铁，不加糖。」事件 `2026-12-28 19:30`（API 为 `2026-12-28T11:30:00Z`），来源=手动、无原文引用、无已编辑；刷新后仍在，混合搜索「桂花拿铁」首条即 #64（`fulltext+semantic`）。编辑为「验收联系人页记忆（已改）：苏晚晴最近改喝乌龙茶。」事件 `2026-12-29 08:15`（API `2026-12-29T00:15:00Z`），出现「已编辑」；旧词「桂花拿铁」关键词不再命中 #64，新词混合检索首条 #64，`embedding-status` 为 58/58、stale 0、missing 0。删除后活跃列表消失、历史版本出现 #64 且有「恢复」；刷新后状态保持；恢复后重新活跃，`editedAt` 和事件时间保留，混合检索仍首条命中 #64，历史版本恢复为 3 条。
  - 记忆页 `/memories` 选陆子昂：新增 #65（事件类别、无事件时间）——来源=手动；编辑为偏好类别、正文「验收记忆页（已改）：陆子昂改为周六下午去奥帆中心拍照。」事件 `2026-12-27 17:45`（API `2026-12-27T09:45:00Z`），出现「已编辑」，旧词「日落」关键词不再命中 #65，新词混合检索首条 #65（联系人陆子昂，`fulltext+semantic`），`embedding-status` 59/59、stale 0、missing 0。删除后记忆页下方历史版本显示 #65 且可「恢复」；刷新后保持在历史；恢复后回到活跃列表，事件时间和 `editedAt` 保留。刷新与切换联系人确认：苏晚晴页面只有 #64、没有 #65；陆子昂页面只有 #65、没有 #64；全局搜索结果卡片的联系人标签分别正确显示「苏晚晴」「陆子昂」。
  - 失败路径：非法类别 `400`（`无效的记忆类别`）、空内容 `400`（`记忆内容不能为空`）；并发编辑过期写回由上面的 `SKIPPED_STALE` 测试覆盖；历史版本直接编辑由单测 `updateRejectsHistoryRows` 覆盖（`历史版本不可直接编辑，请先恢复为有效记忆`）。

### Docker V16→V17 隔离升级与容器端流程

- 用上一提交构建的旧镜像（标签临时保存为 `memorylane-backend:v16-before-m5` / `memorylane-frontend:v16-before-m5`）和独立的 Compose 项目 `memorylane_m5verify`/独立卷创建隔离库（临时 overlay 只映射 25432/28080/23000，不影响本机 5432/8080/3000）：启动日志显示迁移到 **V16**（`Successfully applied 16 migrations`），库内无 `edited_at` 列；通过旧后端 API 创建联系人「迁移保留验证」（id=1）并插入一条记忆「迁移前已存在的记忆」。
- 用当前工作区重新构建最终镜像（`docker compose build backend frontend`，backend Maven 阶段 195.9s，frontend `npm run build` 通过；旧的 v16 标签在验证后清理）；在同一个隔离卷上启动新镜像：日志显示 `Migrating schema "public" to version "17 - memory edit tracking"`、`Successfully applied 1 migration, now at version v17`；`edited_at` 列出现，联系人 1 条/记忆 1 条保留且原正文仍为「迁移前已存在的记忆」；`/api/v1/settings/ai` 经 nginx 代理可访问，前端 `http://localhost:23000/` 返回 200。
- 容器端同一流程（嵌入服务用本机 BGE `0.0.0.0:8099`，容器内 `embeddingApiBase=http://host.docker.internal:8099`，隔离库设置专用测试 Key）：`POST /settings/embedding/test` 返回 512 维；先回填旧记忆 `generated=1`；新增记忆 id=2 `WRITTEN`（`sourceMsgIds=null`，事件时间 `12/30 10:00Z`），混合检索首条即 #2 且 `fulltext+semantic`；编辑正文/事件时间后 `WRITTEN`、`editedAt` 写入，旧词「清汤火锅」关键词失效、新词「番茄锅」混合检索首条 #2 且联系人=迁移保留验证；删除后活跃无 #2、历史有 #2；恢复后活跃有 #2、历史无 #2、`editedAt` 与事件时间保留；另一联系人列表不含 #2；最终 `embedding-status` 2/2、stale 0、missing 0。前端静态入口 `/memories` 200，加载的 `assets/index-Ca1mc5Mk.js` 200。
- 清理：隔离 Compose 项目 `down -v`（删除 `memorylane_m5verify_pgdata`）；临时 compose overlay 删除；旧镜像标签删除；本地 embed 服务/后端/Vite/Playwright 均已停止。原始 `memorylane_pgdata`、本机 `memorylane` 数据库未改动，`memorylane_eval` 是合成评测库（已重新种子并验收），`memorylane_test` 为并发测试专用库。

### 遗留/限制（本轮未处理）

- 并发测试依赖本机独立 `memorylane_test` PostgreSQL（未使用 Testcontainers 自动拉起；本机 Docker 29/Testcontainers 1.20.6 的 Docker API 探测返回 BadRequest，故选用独立库；在无该库环境运行 `mvn -o test` 需先按下文命令初始化或设置 `MEMORYLANE_TEST_DB_URL`）。
- 向量写回按 `id + content + valid_until IS NULL` 校验，未引入内容版本列；若正文完全相同但模型热切换/同一正文重新生成的极端竞态，可能留下旧模型标记（检索按 `embedding_model` 过滤不会误用，但需回填补齐当前模型向量）。
- 全局搜索结果卡片仍是只读展示；手动编辑/删除/恢复入口位于联系人详情页和记忆库按联系人视图。OCR 说话人恢复、ANN 正式索引、鉴权/CSRF 等原有剩余限制不变。

## 2026-12-19 · v1.0.0 后续补强（独立嵌入 API Key、真实向量基准、OCR 多样本）

**下次继续**：本轮计划项已全部完成并验证；可选后续只剩规模化部署评估（数据量达到数万时按需加 IVFFlat 并做带 `embedding_model/embedding_dim/contact_id` 过滤的召回测试）、更细的需求分类模型（当前规则零 token、够用），以及非本地部署时的鉴权/CSRF。没有强制未完成项。

### 独立 Embedding API Key 与草稿试连（V16）

- 新增 `V16__embedding_api_key.sql`：`ai_settings.embedding_api_key VARCHAR(512)`（可空，旧数据无需回填）。
- `DynamicEmbeddingModelFactory.resolveApiKey`：专用嵌入 Key 非空时优先使用（trim），否则回退 `ai_settings.api_key`；兼容旧的共用 Key 配置。`.env.example` 同步说明可在设置页单独填写（语义搜索仍在设置页开启）。
- 设置更新语义（`AiSettingsService.updateSettings` 与 `/settings/embedding/test` 共用）：`embeddingApiKey=null` 保持原值，空字符串清除并回退聊天 Key，脱敏/掩码值（`***` 或带 `...` 的短串）忽略，绝不把脱敏串写回。响应新增 `embeddingApiKey`（脱敏）与 `embeddingKeySource`（`custom/chat/none`）。
- 新增 `POST /api/v1/settings/embedding/test`：读取已保存配置 + 请求草稿覆盖（provider/model/base/key，含聊天草稿 Key 作为回退），临时构建 EmbeddingModel 调一次 `embed("连接测试")`，返回 `{success,message,dimension,modelKey,latencyMs}`；任何情况下不保存设置。前端语义搜索区新增 Embedding API Key 密码框（占位/脱敏提示、聚焦自动全选脱敏串）、「改用聊天模型 API Key」按钮与「测试嵌入连接」状态条。
- 实测（本地 `memorylane_eval` 从 V15 自动迁移 V16）：
  - 本地 BGE 服务 `bge-small-zh-v1.5`：草稿测试成功返回 512 维 / 180ms；保存专用 Key 后脱敏 `sk-em...4321`、`source=custom`，聊天 Key 仍为 `sk-e7...cc64` 不受影响；回传脱敏值仍保持 custom；清空后 `source=chat` 且无脱敏值。
  - 独立 8098 鉴权 Mock（只接受 `Bearer embed-secret-123456`，返回 8 维）：草稿专用 Key 成功（8 维）；草稿 Key 为空回退聊天 Key → 401 失败；错误 Key → 401；把专用 Key + base 保存后不带 body 测试 → 8 维成功；清空专用 Key 后再次测试 → 401。证明实际请求头按专用 Key 发送与回退。
  - 浏览器（Vite `http://localhost:3000/settings`）：无专用 Key 时提示“当前沿用聊天模型 API Key”；点测试按钮显示“连接成功，返回 512 维向量（23ms）”；输入 `ui-embed-key-abcdef123456` 保存后显示脱敏 `ui-em...3456` 与「改用聊天模型 API Key」；点击后提示保存将清除，保存后恢复“当前沿用聊天模型 API Key”。
  - 语义检索回归：本地评测库 `modelKey=openai:bge-small-zh-v1.5`，覆盖率 60/60，混合搜索仍返回 `matchedBy=fulltext+semantic`。

### 真实 BGE 向量上的 ANN 复测（M3 后续）

- 新增 `eval/real_vector_ann_eval.py`，并让 `eval/bench_vector_index.py` 的 `bench_scale` 接受真实向量池/问题嵌入（原合成路径不变，另跑 1k 冒烟确认）。语料：63 条数据集记忆 + 模板扩展至 600 条唯一虚构短句，用本地 BGE-small-zh-v1.5 嵌入（512 维）；查询：127 条标注问题中每个规模抽样 40 条真实问题嵌入。规模超过 600 时其余行从真实向量池重采样并加 σ=0.03 高斯噪声、归一化（模拟近义/近重复记忆，不同于首轮各向同性随机向量的悲观最坏情况）。
- 结果（`eval/results/m3_real_vector_ann.json`，P95 毫秒；重合率=与精确 top10 的集合重合）：

| 规模 | 精确全局 / 小联系人 / 大联系人 P95 | HNSW 构建 / 大小 | HNSW ef100 全局重合（P95） | IVFFlat lists / 构建 | IVF probes10 重合（P95） | IVF probes30 重合（P95） |
|---|---|---|---|---|---|---|
| 1k | 3.01 / 0.50 / 1.53 ms | 0.2s / 2.68MB | 1.000（3.11ms） | 32 / 0.0s | 0.927（0.48ms） | 1.000（2.72ms） |
| 10k | 27.5 / 1.51 / 15.08 ms | 2.4s / 26MB | 1.000（1.07ms） | 100 / 0.7s | 0.957（1.05ms） | 0.993（2.31ms） |
| 100k | 354.8 / 14.3 / 331.9 ms | 11.9s / 260MB | 0.352（5.84ms） | 316 / 6.1s | 0.955（8.04ms） | 0.995（19.53ms） |

- 要点：真实嵌入空间更聚簇，10k 内精确已很快（≤28ms），HNSW/IVFFlat 均能召回；但 100k 时 HNSW 在近邻簇上召回明显下降（ef40 0.227、ef100 0.352、ef200 0.467、ef400 0.535，ef400 小联系人还出现过滤后返回不足 7.7/10），而 IVFFlat(lists≈√N) probes30 全局/大联系人重合 0.995/0.997、P95 约 20ms。**结论不变：当前个人规模不新增默认索引迁移，保留精确 `<=>` 搜索；数据量到数万以上时，部署侧优先评估 IVFFlat 并用实际过滤条件做 EXPLAIN/召回测试**（`DROP INDEX` 可回退；不能直接照搬现有基准，因为真实查询还带 `embedding_model/embedding_dim/contact_id` 过滤）。

### 离线 OCR 多合成样本量化与空格归一化

- 新增 `eval/generate_ocr_samples.py` 生成 6 张虚构截图到 `eval/results/ocr_samples/`（浅色微信单人、深色单人、群聊带发送者名、QQ 浅色、纯文本带时间戳导出、加噪+轻度模糊）及 `ground_truth.json`；新增 `eval/ocr_fallback_eval.py` 通过容器内 `/api/v1/import/screenshot/preview`（`LLM_API_KEY=dummy` 强制视觉失败）跑 Tesseract 回退并保存 `eval/results/ocr_fallback_eval.json`。
- 修复体验问题：chi_sim 输出会在每个汉字及标点间插空格，新增 `TesseractOcrService.normalizeOcrText` 折叠汉字/中英文标点间空格（保留数字时间与行结构），并补单测。纯文本导出样本解析条数由 5/6 提升到 6/6。
- 结果（6/6 均 `engine=tesseract`、`needsReview=true`；平均字符相似度 0.759、字符召回 0.696、解析条数比 0.717、说话人恢复 0/6、`hasSelf` 正确 0/6）：

| 样本 | 解析条数/期望 | 字符相似度 | 字符召回 | 说话人恢复 | 耗时 |
|---|---|---|---|---|---|
| 微信浅色单人 | 4/6 | 0.673 | 0.543 | 0/1 | 1971ms |
| 微信深色单人 | 4/5 | 0.721 | 0.596 | 0/1 | 1041ms |
| 微信群聊（带名字） | 5/6 | 0.789 | 0.740 | 0/3 | 2558ms |
| QQ 浅色单人 | 1/5 | 0.630 | 0.657 | 0/1 | 1261ms |
| 纯文本时间戳导出 | 6/6 | 0.992 | 0.992 | 0/1 | 2494ms |
| 加噪+模糊 | 4/5 | 0.750 | 0.649 | 0/1 | 5911ms |

- 失败样例：彩色气泡里的短句会被漏检或合并（QQ 只解析 1/5）；形近字错误如 清汤锅→清汤锡/清汤锯、周末→周未、哪里→哨里；纯文本样本 OCR 丢了行首 `[` 且时间戳前缀被解析成说话人（`2026-12-19 09`），因此 `hasSelf=false`；气泡截图无逐条 sender 文本，离线引擎无法判断左右气泡归属。预览警告与校对流程仍是必需的安全网，本轮未尝试用规则猜测说话人。

### 本轮验证与环境

- 单测：`cd server; mvn -o test` → **40 个测试全部通过**（新增 `DynamicEmbeddingModelFactoryTest` 2、`AiSettingsServiceTest` 4、`TesseractOcrServiceTest` +1；原有 33 个）。
- 前端：`cd web; npm run build` → 通过（仅既有 chunk 大小警告；最终包括嵌入 Key UI 与聚焦全选）。
- 本地评测：`python eval/real_vector_ann_eval.py`（1k/10k/100k）+ `python eval/bench_vector_index.py` 合成 1k 冒烟；`python eval/generate_ocr_samples.py` + `python eval/ocr_fallback_eval.py --base http://localhost:18080`（Docker 最终后端镜像、6 样本）。
- Docker 最终镜像：`docker compose up -d --build` 构建 backend / frontend；因本机 PostgreSQL 服务占用 5432，测试用临时 Compose overlay `!override` 映射 15432/18080/13000（临时文件已删），复用数据卷 `memorylane_pgdata`：Flyway 自动应用 V16、原 4 联系人/11 条有效记忆保留、`/api/v1/settings/ocr-status` 返回 `tesseractAvailable=true`、`/api/v1/settings/ai` 新字段正常、经 nginx 代理访问 API 正常；同代码镜像内 `POST /settings/embedding/test` 草稿请求 `http://host.docker.internal:8099` 返回 512 维成功。验证后容器已 `down`（Docker Desktop 保持运行），本地后端/Vite/嵌入服务均已停，临时 Compose 文件已删除。
- 未验证/限制：没有修改生产/演示库 `memorylane` 的数据；V16 在其 Docker 卷上已应用但未写入专用嵌入 Key；“数万以上加 IVFFlat”的方案未形成迁移（仅基准结论）；OCR 仍只有合成样本，无真实截图/更多字体与机型覆盖。

## 2026-12-19 · v1.0.0 第四轮改造（资料查询工具、提醒提案确认、发布整理）

**下次继续**：
1. 可选后续：真实嵌入向量上复测 HNSW/IVFFlat（当前结论为不建索引）；更多合成截图量化离线 OCR；如需更细路由可在服务端引入轻量分类模型。
2. 代码已进入提交前审查：`git diff --check`、测试、构建通过后提交（未打 tag，除非另行决定）。

### 只读工具与资料查询页

- 新增 [AdvisorToolService](server/src/main/java/com/memorylane/service/AdvisorToolService.java)：为单个联系人创建 `ContactToolSession`，提供 4 个 Spring AI `@Tool`：
  - `search_contact_memories(query)`：调用现有混合检索（限当前联系人、前 5 条）并返回 `记忆#id`/类别/内容/事件时间；
  - `list_contact_agreements()`：返回有效 promise 记忆 + 已保存提醒（时间、状态）；
  - `get_contact_profile()`：联系人称呼/平台/资料 JSON/有效记忆分类计数；
  - `propose_reminder(title, eventTime, sourceText)`：只生成待确认提案（不写库）；解析 ISO 8601，拒绝过去时间/无法解析/空标题，按 title+eventTime 去重，`remindAt = eventTime - 30 分钟`。
- 新增 [AdvisorAskService](server/src/main/java/com/memorylane/service/AdvisorAskService.java) 与 `POST /api/v1/advisor/ask`（`{contactId, question}` → `{answer, toolCalls, reminderProposals, error}`）：系统提示词限定只能查当前联系人、只依据工具结果、引用 `记忆#id`、无记录直说；用户要求创建提醒时只能调提案工具并告知尚未创建。工具调用过程由 session 记录为 `toolCalls`。
- 前端军师页新增「回复建议 / 资料查询」模式切换：资料查询为空态提供示例问题；消息展示回答、调用工具 chip（悬停看参数与结果摘要）；提醒提案卡片展示标题/事件时间/提醒时间/依据，并提供「确认创建」「忽略」。确认后才调用现有 `POST /api/v1/reminders`（创建为 `confirmed`），状态变为「已创建」。
- 实测（本地后端 + `memorylane_eval` + `deepseek-flash`）：
  - 「她有什么约定？她喜欢吃什么？」耗时约 2.6s，调用 `list_contact_agreements` + `search_contact_memories`，答案引用记忆#7/#13/#1/#5。
  - 「她开什么车？」调用 `search_contact_memories` + `get_contact_profile`，回答没有查到记录，未编造车型。
  - 「提醒我 12月25日晚上7点给她带咖啡」生成提案 `2026-12-25T11:00:00Z` / 提醒 `10:30:00Z`，询问前后提醒数量不变（数据库未被工具写入）；通过手动接口确认后生成提醒 #1。
  - 浏览器资料查询：问「她有什么约定？」显示工具 chip「约定与提醒」与回答；问「提醒我 12月26日早上9点给她发消息」展示提案卡片，点击「确认创建」后显示「已创建提醒」，提醒页/API 出现提醒 #2（confirmed，`remindAt=2026-12-26T00:30:00Z`）。
- 单测：`AdvisorToolServiceTest`（6 个用例：记忆检索格式化/空结果、约定与联系人资料、提案生成与去重、过去/非法时间拒绝、临近事件提醒时间钳制）。注意：`proposeReminder` 仅写 session 内存提案，不触碰 `ReminderRepository`。

### 发布整理

- 新增 [docs/RELEASE_v1.0.0.md](docs/RELEASE_v1.0.0.md)：汇总验证环境、M1–M4 实测表、失败样例与修复、5 分钟演示路径、剩余限制。
- README 更新到 v1.0.0 状态与能力列表（混合检索、事件时间/版本、资料查询工具、Docker OCR、实测摘要链接）。
- 本轮命令：`mvn -o test`（最终 33 个测试通过）、`mvn -o package`、`npm run build`（通过）；后端/前端实测使用本地评测库与 Vite，结束后停止。
- 提交前代码审查发现并修复的问题：
  - `ExtractionTaskService.enqueue` 使用 `REQUIRES_NEW` 的 `TransactionTemplate` 先提交 task 再启动异步线程（原实现从 `ImportController.saveConversation` 的 `afterCommit` 回调调用时，save 可能挂在已提交事务资源上导致任务丢失）；新增 `ExtractionTaskServiceTest` 验证 commit 先于 `runTaskAsync`。`retry` 加 `synchronized` 防止双击并发重复执行。
  - `ReminderService.getReminders(null,null)` 默认返回全部状态（含 `pending`/`dismissed`），修复待确认提醒在提醒页默认列表看不到的问题；新增单测。
  - `SemanticSearch` 在嵌入前捕获模型 key，维度缓存绑定 model key，修复模型热切换时向量来源错标/维度缓存不失效的问题。
  - `AdvisorService` LLM 失败或 JSON 解析失败时返回空引用，不再展示未经引用的候选记忆。
  - `MemoryRerankService.parseIds` 严格校验整数数组（null/小数/对象/非数字字符串一律按非法响应回退原顺序）。
  - `MemoryExtractionService` 对非空但全部条目无效的分类/提取结果抛错（任务 failed 可重试），不再静默 `succeeded 0 条`。
  - `MemoryMerger`：明确「搬到/搬去…」+ 旧记忆为居住/工作地状态时允许零 bigram 重叠的强替换；合并时如果新事实给出明确 `eventTime` 则更新旧值。新增对应单测。
  - `DynamicEmbeddingModelFactory` 智谱嵌入使用 `embedding_api_base`，设置页占位符同步；`ReminderProposal` 自带 `contactId`、提醒时间过近时钳制到未来、前端确认前再次校验时间；`HomeView` 重复导入只轮询有新增消息的联系人、Tesseract 预览回到可编辑文本再解析、重试按钮加禁用态；时间显示统一按 Asia/Shanghai。`TesseractOcrServiceTest` 补语言选择断言（共 33 测试）。

## 2026-12-19 · v1.0.0 第三轮改造（事件时间、Docker 全栈与容器 OCR 实测）

**下次继续**：
1. M4 最后一项（可选/发布整理）：只读查记忆/约定/联系人资料的 LLM 工具；README/演示稿/发布说明与实测表归档。
2. 真实嵌入向量上复测 HNSW/IVFFlat 召回（当前结论是不加索引，优先级低）。
3. 如需更细的“查事实”路由，可把规则分类器换成一次轻量 LLM 分类（当前规则不额外消耗 token）。

### 事件时间（V15）

- 新增 `V15__memory_event_time.sql`：`memories.event_time TIMESTAMPTZ`（可空）；`Memory.eventTime` 随 API 返回。
- 提取：`FactExtractor` 在用户提示词末尾追加可选字段说明与当前时间（Asia/Shanghai）；`MemoryExtractionService.parseFacts` 读取 `eventTime`（兼容 `event_time`），支持 ISO instant/offset、本地日期时间或纯日期（按 Asia/Shanghai，纯日期取当天 00:00），无法解析/未给/`null` 一律留空，不猜测。`ExtractedFact` 增加 `eventTime`，`MemoryMerger` 写入新记忆。
- 前端：`MemoryItem` 在卡片底部把“记录时间（#id · 相对日期，即 `createdAt`）”与“事件 MM/DD（`eventTime`）”分开展示，完整时间在 title 中。
- 实测（本地后端 + `memorylane_eval`，`deepseek-flash`）：虚构联系人「时雨」导入 5 条消息 → 提取任务 succeeded（3 条记忆）：
  - promise「12月25日晚上7点一起去看电影」→ `eventTime=2026-12-25T11:00:00Z`（北京时间 19:00），`createdAt/validFrom=2026-12-19T06:14:47Z`（记录时间）；
  - event「12月12日去爬了崂山」→ `eventTime=2026-12-11T16:00:00Z`（北京时间 12 月 12 日 00:00）；
  - preference「最近特别喜欢喝热可可」→ `eventTime=null`。
  - 浏览器联系人页渲染：「#65 · 今天」与「事件 12/25」分开展示，#66 无事件时间标签。
- 单测：`EventTimeParsingTest`（2 个用例：offset/本地时间/纯日期，及 null/非法文本/相对时间文本）。

### Docker 全栈与容器内 OCR

- 修复 `server/Dockerfile`：原镜像只下载 `chi_sim.traineddata`，**没有安装 Tesseract 原生引擎/语言包**，容器内 Tess4J 无法加载 `libtesseract`。现改为 `apk add --no-cache tesseract-ocr tesseract-ocr-data-chi_sim tesseract-ocr-data-eng`，并从 `/usr/share/tessdata/` 复制 `chi_sim/eng.traineddata` 到 `/app/tessdata/tessdata/`（不再依赖 GitHub 下载语言包）。
- 旧数据卷升级实测：启动 Docker Desktop → 用 `memorylane_pgdata`（原 V12、4 联系人/11 条记忆）执行 `docker compose up -d --build`。备份先存到 `%TEMP%\memorylane_v12_backup.dump`；后端启动日志显示 Flyway 依次应用 V13、V14、V15（`now at version v15`），旧数据保留（联系人 4，联系人1有效记忆 6）。
- 镜像内环境：`tesseract 5.5.2 / leptonica-1.87.0`，`/usr/lib/libtesseract.so.5` 存在；后端日志 `Tesseract OCR available, data path: ./tessdata (resolved: /app/tessdata/tessdata, language: chi_sim+eng)`；`GET /api/v1/settings/ocr-status` → `tesseractAvailable=true, unavailableReason=null, fallbackEnabled=true`。
- 容器内真实回退：用 `eval/results/screenshot_sample.png`（合成微信 6 气泡图）调用 `POST /api/v1/import/screenshot/preview`。容器里 LLM 为 dummy key 返回 401 → 自动回退 Tesseract：`engine=tesseract`、`parsedCount=6`、`needsReview=true`、`warnings` 明确提示“AI 识图失败…已切换离线 OCR，请校对后再导入”；正文中文被识别（带空格如「周 末 一 起 去 吃 火 锅 吗 ?」），说话人/时间缺失属离线引擎局限。预览接口只返回文本不改库，仍需前端确认导入。
- 前端与反向代理：`http://localhost:3000/` 返回 200；经 nginx `/api/v1/settings/ocr-status` 与 `/api/v1/contacts` 均可访问（3001 同样可用）。
- 发现的环境事实：`docker-compose.override.yml` 的端口列表在 Docker Compose v2 里是**追加**而非替换（最终同时映射 5432+5433、8080+8081、3000+3001）；若宿主机端口被占用，`docker compose up` 会在对应端口报 bind 错误。本次测试前先停掉本机 8080 后端与 3000 Vite，容器即可启动。

### 本轮验证命令与结果

- 本地：`cd server; mvn -o test`（22 个测试通过）、`mvn -o -q package -DskipTests`；`cd web; npm run build` 通过（仅既有 chunk 警告）。
- Docker：`docker compose up -d --build`（frontend/backend 成功构建，backend 首次在容器内从 Maven Central 下载依赖约 9 分钟）→ `docker compose ps` 三容器运行 → 日志/Flyway/OCR 接口/截图预览/nginx 代理均验证。
- 未做/仍限制：只读 LLM 工具、发布演示稿整理未做；离线 Tesseract 对说话人和时间识别仍缺失（已在警告中提示校对）；本轮只用了 1 张合成截图样本。

## 2026-12-19 · v1.0.0 第二轮改造（M2 需求路由 / 按需重排、提醒确认）

**下次继续**：
1. M4：Docker 容器内 Tesseract 实测、更多模拟截图样本；决定是否为记忆单独保存 `event_time`；只读工具与发布整理尚未做。（已在第三轮完成 Docker 实测与 `event_time`）
2. 真实嵌入向量上复测 HNSW/IVFFlat 召回（本轮合成随机向量是偏悲观的最坏情况）。
3. 如需更细的“查事实”路由，可把规则分类器换成一次轻量 LLM 分类（当前规则不额外消耗 token）。

### 本轮改动与实测（M2 路由 / 按需重排）

- 新增 `V14__advisor_fact_rerank.sql`：`ai_settings.fact_rerank_enabled BOOLEAN NOT NULL DEFAULT FALSE`（默认关闭，设置页「军师检索」可开关）。
- 需求路由：[AdvisorIntentClassifier](server/src/main/java/com/memorylane/service/AdvisorIntentClassifier.java) 支持 `need=auto|chat|fact|reply`（也接受中文别名）；显式 `need` 优先，`auto` 用可解释规则：以第三方（她/他/TA/对方）为主语且带疑问词（或“帮我查/回忆一下…”）→ 查事实；简短寒暄/应答/情绪表达 → 闲聊；其余 → 生成回复。`POST /advisor/suggest` 响应 `retrieval.intent` 返回实际需求。
- 路由后的检索策略：闲聊取混合前 5 条且不重排；查事实取前 15 条，若设置开启则调用重排、最多保留 10 条；生成回复取前 10 条；上下文上限仍是 8 条/2000 字/每条 300 字。系统提示词按需求追加对应规则（闲聊不强行引用、查事实准确作答且不知道就直说、生成回复沿用原规则）。
- 按需重排：[MemoryRerankService](server/src/main/java/com/memorylane/service/MemoryRerankService.java) 用当前聊天模型对候选做相关性筛选，返回 JSON 整数数组（`[]` 表示没有相关记忆）；超时（`memorylane.advisor.rerank-timeout-ms`，默认 8000，可用 `MEMORYLANE_ADVISOR_RERANK_TIMEOUT_MS` 覆盖）、异常、非法 JSON 或全部 ID 不在候选中都回退混合顺序并记录 `rerankReason`，不影响军师主流程。
- 前端：军师输入框上方新增「需求：自动 / 闲聊 / 查事实 / 生成回复」分段按钮与提示；参考依据标题显示「需求 · 检索模式 · 已重排/重排原因 · N 条记忆」；AI 设置新增「军师检索」分区与「查事实时按需重排」开关、上下文上限说明。
- 实测（`memorylane_eval`，`deepseek-flash` + 本地 `bge-small-zh-v1.5`，V14 已迁移）：
  - 默认（重排关闭）：「她有什么忌口吗？」`intent=fact`、`rerankApplied=false`、候选 15、记忆 10、3 条建议；「周末有空吗？」`intent=reply`、候选 10；「哈哈哈」`intent=chat`、候选 5。
  - 显式 `need=chat` 覆盖「周末有空吗？」→ `intent=chat`、候选 5、不重排。
  - 开启重排：「她有什么忌口吗？」`rerankApplied=true`，重排 15 → 2 条（日志重排耗时 670ms），回复引用记忆#2、#1；陆子昂「他开什么车？」重排返回 `[]` → 0 条记忆、无引用、回复明确说不知道（3 条建议均说明无相关记忆依据）。
  - 超时回退：以后端 `MEMORYLANE_ADVISOR_RERANK_TIMEOUT_MS=1` 启动 → `rerankApplied=false`、`rerankReason=重排超时（>1ms）`，仍返回原混合前 10 条和 3 条建议（日志中后台重排线程被中断的 Retry 警告属预期取消）。
  - 浏览器（`http://localhost:3000`，注意 `--host 127.0.0.1` 访问会因既有 CORS 白名单返回 403）：军师页显示需求分段按钮；发送查事实问题后参考依据显示「查事实 · 混合检索 · 已重排 · 2 条记忆」；切到「闲聊」发送「哈哈哈」显示「闲聊 · 混合检索 · 4 条记忆」且无「已重排」；设置页显示「军师检索 / 按需重排已开」、开关已选和上下文上限说明。
- 单测：`AdvisorIntentClassifierTest`（显式覆盖/第三方查事实/闲聊/回复路径，4 个用例）、`MemoryRerankServiceTest`（数组解析、去重与非法输入，2 个用例）。

### 本轮改动与实测（M4 提醒确认）

- `ReminderService.createReminder`（由定时扫描 promise 记忆自动创建）状态由 `confirmed` 改为 `pending`：定时器只触发 `confirmed`，因此自动检测到的约定必须在提醒页点击「确认」后才会变成可触发提醒；提醒页原有的待确认筛选/确认按钮/忽略按钮无需改动。手动新建（`createManual`）仍是用户主动填写，保持 `confirmed`。
- 单测 `ReminderServiceTest` 验证自动创建的提醒 `status=pending` 且保留联系人/记忆关联。

### 本轮验证命令

- `cd server; mvn -o test` → 20 个测试全部通过（新增 `AdvisorIntentClassifierTest`、`MemoryRerankServiceTest`、`ReminderServiceTest`）；`mvn -o -q package -DskipTests` → 打包成功；后台实测后重启使用默认超时（8000ms）。
- `cd web; npm run build`（vue-tsc + Vite）→ 通过（仅既有 chunk 警告）。
- 未验证：Docker 容器内 Tesseract（daemon 未运行）；提醒 `pending` 的完整导入→调度端到端（评测后端关闭了调度器，以单测覆盖创建状态；提醒页确认/触发逻辑为既有代码）。

## 2026-12-19 · v1.0.0 第一轮改造（M0–M4 部分落地）

### 样本、环境与复现入口

- 代码基于 v0.8.0 系列工作区，未提交、未打 tag；新增 Flyway `V13__retrieval_memory_v1.sql`。仓库全部新增/修改文件见 `git status`。
- 评测库 `memorylane_eval`（独立库，脚本强制库名以 `_eval` 结尾）：4 位虚构联系人（苏晚晴/陆子昂/沈听澜/顾南乔）、63 条固定记忆（6 条已过期）、对应原始消息；127 条标注问题（dev 96 / holdout 31：direct 55、short 24、no_answer 20、synonym 15、contradiction 8、ellipsis 5）。有效时间统一为 `eval/dataset/memories.json` 的 `as_of=2026-12-19`。
- 本地 PostgreSQL 16.14 + pgvector 0.8.6；`memories.embedding` 列类型为无维度上限的 `vector`。
- 嵌入模型：本地 `Xenova/bge-small-zh-v1.5` ONNX（512 维，`eval/local_embed_server.py` 模拟 OpenAI 兼容 `/v1/embeddings`，仅离线评测用）；聊天/QA/评审：`deepseek-flash`（temperature 0）。未改仓库/系统配置，密钥只在环境里。
- 后端启动覆盖（详细命令见 `eval/README.md`）：`SPRING_DATASOURCE_URL=...memorylane_eval?stringtype=unspecified`、`MEMORYLANE_REMINDER_SCHEDULER_ENABLED=false`（避免评测库里 promise 被定时提醒反复调用模型）、`MEMORYLANE_EMBEDDING_TIMEOUT_MS=4000`（超时测试）。本地 Tesseract 数据在 `server/tessdata/tessdata/{chi_sim,eng}.traineddata`。

### M0 · 反例、基线、数据与完整导入

- 复现原 `FullTextSearch.toTsQuery`：中文逐字拆开并全部 AND，自然语言问题全部漏检。127 题（107 可答）baseline **Recall@5 0.0 / MRR 0.0**（holdout 24 可答同样 0）；对照结果保留在 `eval/results/baseline_v080_keyword.json`、`baseline_v080_hybrid.json`。
- 修复：连续中文按 bigram 组成 `(字 & 字)`，bigram 间 OR，ASCII 词加 `:*` 前缀，保留 `ts_rank` 排序；fts 触发器/历史数据无需重建。修复后纯全文：**Recall@5 0.8879 / MRR 0.8629 / P95 2.79ms**（全 127）；holdout 0.9167 / 0.9167 / 2.67ms。
  - 失败样本：q002「她有什么忌口吗？」（记忆里没有“忌口”二字，0 命中）；q099「她从青岛搬去哪了？」只命中青岛计划项、未召回上海；q012/q029/q078 等同义/绕弯问法漏检。全局 q087 命中 1 条软干扰（苏晚晴也爱吃火锅，标注 forbidden 的是此条）。
- 模拟聊天完整导入（API + 浏览器）：
  - 首页粘贴虚构微信记录（许知夏×3 + 我×1）→ 预览显示「我（自己）」已选 + 许知夏、4 条消息 → 导入 202 → 浏览器轮询任务变 succeeded（attempts=1, memoryCount=4）→ 4 条记忆入库 → 记忆库全局混合搜索「下周二喝咖啡」首条即新记忆 #64。
  - 浏览器实测发现并修复：WeChat 头部格式「我  下午 3:21」被 `SpeakerExtractor` 归一化为 self 后，前端 `pasteHasSelf` 旧正则识别不到，预览没有“我（自己）”选项。现在 `/import/preview`（及 screenshot/preview）返回 `hasSelf`，前端据此选中「我（自己）」。
  - 另一虚构联系人「林栖」导入：任务 succeeded（attempts=1, memoryCount=3）；重复导入同一批记录 → `newMessages=0, duplicates=4`，不新建任务，记忆数不变；对 succeeded 任务再 retry 返回 `started=false`（“任务已完成，不会重复提取”）。
  - 失败重试：临时换无效 API Key 导入「季川」→ 任务 failed（attempts=1，lastError 含 `401 Authentication Fails`）；恢复 Key 后 `POST /import/extraction-tasks/{id}/retry` → succeeded（attempts=2，memoryCount=2）；再次 retry 仍 `started=false`，记忆数保持 2。
  - 提取解析不再静默吞错：模型空响应/非 JSON/数组畸形 → 抛异常并把任务标 failed（以前解析失败返回空数组，任务会“成功 0 条”）。

### M1 · 向量状态可信

- 状态接口 `GET /api/v1/settings/embedding-status`：扩展版本、列类型、模型键、维度、有效记忆总数、当前向量/旧模型向量/缺失数、lastError。设置页显示并带“回填缺失向量”按钮。
- V13 给每条向量记录 `embedding_model`（`provider:model`）与 `embedding_dim`；检索只比较当前模型键+当前维度的有效记忆。模型切换后旧向量保留为 stale，不参与检索。
- 回填 `POST /api/v1/settings/reindex-embeddings?limit=`：keyset 分页（每页 100）、只处理有效且非空内容、已当前的行计入 skipped、真实 UPDATE 1 行才算 generated、失败单列、连续 3 次失败中止并保留 remaining，可重入续跑：
  - 初始：57 有效 / 0 当前 / 57 缺失。
  - `limit=10`：generated 10, remaining 47（195ms）；再 `limit=10`：skipped 10, generated 10, remaining 37（121ms）；全量：generated 37, skipped 20, remaining 0（343ms）；重复全量：generated 0, skipped 57（2ms）。
  - 新记忆写入：许知夏导入产生的 4 条记忆在提取完成后自动写入向量（状态 61/61 当前）。
- 边界实测：
  - 未启用：status enabled=false；hybrid 搜索 `effectiveMode=keyword`、`semantic.active=false`、reason=语义检索未启用，仍返回全文结果。界面显示「仅全文检索」标签和“当前仅全文检索可用：…”提示，空结果文案区分“全文检索没有找到相关记忆”并说明启用语义后可按意思查找（浏览器已核对）。
  - 维度不符：把 1 条记忆 `embedding_dim` 改成 128 → 该行被检索排除并计入 stale；reindex 只重新生成 2 条（1 条 stale + 1 条 missing），其余 63 跳过，修复后 stale 0。
  - 模型切换：切 `bge-alt-v1` → current 0 / stale 65；hybrid 搜索只返回全文命中（matchedBy=fulltext），不混用旧空间；reindex 65 条后再切回 `bge-small-zh-v1.5`，旧向量立即变 stale，再 reindex 65 条恢复。
  - 部分失败：embedding 地址指向不可达端口 → 搜索回退 keyword（reason 含 ClosedChannelException）；reindex attempted 3 / failed 3 / generated 0 / aborted=true / remaining 65。
  - 超时：6 秒慢嵌入服务 + 4 秒超时配置 → 搜索 4.01s 返回 keyword 回退，reason=「Embedding 调用超时（>4000ms）」，仍返回全文 3 条结果。
  - 恢复健康端点后 reindex → 65/65 当前，stale/missing 0。

### M2 · 混合检索进军师与对比实验

- `SearchResult` 增加 `matchedBy`（fulltext/semantic/fulltext+semantic）；RRF 同分按 id 稳定；`/api/v1/search` 返回 `{query, requestedMode, effectiveMode, semantic{active,modelKey,dimension,reason}, latencyMs, results}`；`/api/v1/memories/search` 保留列表兼容并支持 `mode`。
- `SemanticSearch` 查询改用 `ORDER BY embedding <=> ?::vector LIMIT ?`（展示分 `1 - distance`），为索引留出可用的 SQL 形态；嵌入调用有超时上限与错误分类。
- `AdvisorService`：删除按原始分数二次排序，直接取混合检索结果前 10 条；上下文截断为最近 8 条/总 2000 字符/每条 300 字符；联系人不存在返回 400；system prompt 增加“只依据给出的记忆、无依据不编造、reason 用 记忆#编号”；返回 `memories` 引用（含来源消息 `sources`）和 `retrieval` 元数据；按 reason 中实际引用的 记忆#id 过滤引用（没有引用且无全文直接命中 → 引用为空）。前端军师页在建议下方显示“参考依据”、命中方式（全文+语义/语义命中等）、可展开原文；无引用时显示“没有找到可引用的历史记忆…”。
- 浏览器链路（Vite 3000 → 后端 8080 → `memorylane_eval`）：
  - 苏晚晴「周末一起吃火锅吗？」→ POST /advisor/suggest 200，`memories` ids [1,7,12,8,2,11,5,10]，全部 `contactId=1`；回复引用 记忆#1/#2/#11/#12/#10；原文可展开（如 #1 对应“我超爱吃火锅，但是完全不能吃辣，每次都点清汤锅～”）。
  - 切到陆子昂（确认未保存对话弹窗）重复同一句 → `memories` ids [19,25,26,27,34,24]，全部 `contactId=2`，无苏晚晴条目串入；引用原文来自陆子昂会话。
  - 陆子昂「他开什么车？」→ 回复明确说没记过、不知道；没有编造车型/事实。
  - 记忆库搜索「周末一起吃火锅吗？」网络响应 `effectiveMode=hybrid`，首条 #1 苏晚晴火锅忌口（fulltext+semantic）、原文可展开。
- 检索对比（dev 96 题，并发 4-5，P95 含客户端排队所以偏高；tokens 为检索额外 LLM 用量）：

| 方案 | Recall@5 | MRR | P95 | 检索额外 tokens/题 | 无答案题仍返回候选 |
|---|---|---|---|---|---|
| 混合（基线） | 1.0 | 0.9538 | 27.9ms | 0 | 13/13 |
| 关键词提取 | 1.0 | 0.9498 | 2068ms | 270.1 | 13/13 |
| 上下文改写 | 1.0 | 0.9408 | 3281ms | 370.4 | 13/13 |
| LLM 重排 | 1.0 | 1.0 | 1909ms | 419.2 | 1/13 |

  重排 holdout（31 题）：Recall@5 1.0 / MRR 1.0 / P95 1407.7ms / +408.3 tokens/题；无答案题 1/7 仍返回候选（混合基线 7/7），forbidden 命中 0（混合基线 1）。
- 回答质量（holdout 31 题；输入为该模式 top-5 记忆，`deepseek-flash` 严格“无依据就说不知道”，再由独立评审调用判分；回答+评审约 528–616 tokens/题）：

| 方案 | Recall@5 | MRR | 检索 P95 | 回答正确率 | 无依据回答数 | 串人/过期 | 每题检索额外用量 |
|---|---|---|---|---|---|---|---|
| 全文 | 0.9167 | 0.9167 | 2.67ms | 30/31 = 96.77% | 0 | 0 / 0 | 0 tokens |
| 语义 | 1.0 | 0.9792 | 11.0ms | 31/31 = 100% | 0 | 0 / 0 | 0 tokens（另一次嵌入 ~9ms） |
| 混合 | 1.0 | 0.9792 | 11.0ms | 31/31 = 100% | 0 | 0 / 0 | 0 tokens（另一次嵌入） |
| 混合加重排 | 1.0 | 1.0 | 1407.7ms | 31/31 = 100% | 0 | 0 / 0 | ~408 tokens |

  全量 127 题：纯全文 Recall@5 0.8879 / MRR 0.8629；纯语义 1.0 / 0.9751；混合 1.0 / 0.9595（P95 11.1ms，均值 ~9.4ms）。
- 失败案例与决策：
  - 首轮实验 LLM 参数给太小，`deepseek-flash` 的 reasoning 把 max_tokens 耗尽导致 content 为空（关键词/改写全部回退成原问题，重排 42/96 输出空）；调大 max_tokens 后重跑得到上表。这类“空 content”在应用侧也应留意（本次提取/军师既有代码会走异常或空结果）。
  - 关键词与上下文改写没有带来增益（holdout 中省略问法只有 4 题且混合已召回），却多 1.4–3.3s 和 270–370 tokens/题，不进入默认路径。
  - 重排把 MRR 提到 1.0 并显著减少无答案候选，但每题多 ~408 tokens、约 0.8–1.4s；holdout 混合与重排回答正确率同为 100%，因此**暂不作为默认**，留作后续按“查事实”类问题按需启用。
  - M2 第 3 个 checkbox 的“按需求区分闲聊/查事实/生成回复”尚未实现成路由，保留未勾。

### M3 · 精确搜索 vs HNSW / IVFFlat

- 脚本 `eval/bench_vector_index.py`（独立库 `memorylane_bench`），合成 512 维随机单位向量（高维近似正交的最坏情况），12 条查询（6 随机 + 6 扰动真实向量）；每档全局 / 小联系人（2% 行，至少 20）/ 大联系人（50% 行）。HNSW `m=16, ef_construction=64`；IVFFlat `lists=round(sqrt(N))`，probes 1/10/30；HNSW ef_search 40/100/200/400（另测 iterative_scan=relaxed_order）。
- 结果摘要（P95 / 平均返回条数 / 相对精确 top10 重合率）：

| 规模 | 表 / 精确全局 P95 | HNSW 构建 / 大小 / ef100（重合） | IVFFlat 构建 / 大小 / probes10（重合） | 精确小联系人 / 大联系人 P95 |
|---|---|---|---|---|
| 1k | 2.9MB / 2.53ms | 0.24s / 2.7MB / 计划器仍选 Seq Scan（—；ef40 0.77ms 重合 0.90） | 0.02s / 2.8MB / 0.42ms（0.62） | 0.45ms / 1.58ms |
| 10k | 28MB / 27.7ms | 5.2s / 26MB / 1.91ms（0.61；ef400 6.38ms 0.92） | 1.0s / 27MB / 1.01ms（0.26；probes30 2.93ms 0.53） | 1.55ms / 14.9ms |
| 100k | 275MB / 361.7ms | 44.0s / 260MB / 19.0ms（0.09；ef400 52.9ms 0.30） | 6.5s / 262MB / 5.4ms（0.12；probes30 16.0ms 0.24） | 14.8ms / 355ms |

- 100k 构建内存（轮询 PostgreSQL backend 进程 RSS）：HNSW 峰值 414.1MB（较构建前 +260.8MB），IVFFlat 峰值 353.5MB（+199.5MB）；`maintenance_work_mem=512MB`。
- 计划验证（`EXPLAIN (ANALYZE, BUFFERS)` 存于 `eval/results/m3_index_bench.json`）：把排序从 `ORDER BY 1 - (embedding <=> q) DESC` 改成 `ORDER BY embedding <=> q` 后，10k/100k 走 `Index Scan using idx_bench_hnsw / idx_bench_ivf`；旧表达式排序一律 `Seq Scan + Sort`。1k 时 HNSW 的代价估计仍高于顺序扫描，计划器不选索引。带联系人过滤时，小联系人由计划器走精确扫描（100k 仅 14.8ms）；大联系人 HNSW 100k ef40 时出现过滤后返回不足（平均 1.0/10、最少 0），ef400 小联系人也有返回 7.17/10 的情况。
- 结论：个人记忆库通常在千～万条内，精确余弦搜索已经 ≤28ms（1 万全局）/ ≤15ms（大联系人过滤）；随机高维向量上 ANN 召回损失明显且索引体积接近表体。按计划“只有实测值得时才迁移”，**不新增正式向量索引迁移**，代码保留直接 `<=>` 排序，可以在确有需要时按部署配置 HNSW（回退 = DROP INDEX，无数据变更）。真实嵌入向量上的召回需后续验证，本轮结论对 ANN 偏悲观。

### M4 · 合并逻辑、提取任务与截图可靠性

- 合并逻辑（`MemoryMerger` + 单测 `MemoryMergerTest`）：
  - 计划类（计划/打算/准备/月底/明年/寒假…）只新增，不废止当前状态；
  - 只有 `personal_info/preference/relationship` 且存在强替换证据（新内容含 搬到/已经/现在/不再/换了…，或旧内容带 以前/之前/曾经 而新内容不带）时，才把旧记忆写 `valid_until` + `superseded_by`；
  - 证据不足的话题重叠（bigram overlap ≥0.2 无强证据）新旧都保持有效，新记忆 `needs_review=true` + `review_reason`；事件/约定/人设等类别不因新同类而作废旧条目。
  - 测试：在青岛工作 → 已搬到上海（旧失效、superseded_by 指向新）→ 计划回青岛（即使被误分到 personal_info 也不废止上海）；“养柯基豆包” vs “养橘猫年糕” 保留双方并标待确认；相同内容重复只涨置信度不新增行。
  - 撤销：`POST /api/v1/memories/{id}/restore`（恢复旧记忆、让替代它的新记忆失效并标待确认）、`POST /{id}/dismiss-review`、`GET /memories/contact/{contactId}/history`；联系人详情页新增“历史版本”区块 + “撤销合并”确认（浏览器已看到 3 条历史版本渲染）。API 实测恢复 #4「在青岛工作」后 #4 重新有效、#3「搬到上海」失效并带 review_reason。
  - 局限：未单独持久化事件发生时间（`valid_from` 仍是记录时间；来源消息的 rawTime 可用于展示）；规则启发式，不是语义模型。
- 提取任务：新增 `extraction_tasks` 表与 `/api/v1/import/extraction-tasks`（列表、`POST /{id}/retry?force=`）。状态 pending/running/succeeded/failed、attempts/max_attempts(3)、memory_count、last_error、时间戳均持久化；任务改为同步建行后异步执行；已成功任务/已被成功任务处理过的消息幂等跳过；首页回执按任务状态显示“提炼中 / N 条记忆 / 提炼失败+重试”，不再以“记忆数>0”猜完成。测试覆盖：正常、重复导入、succeeded 重试空操作、无效 Key 失败 + 恢复重试、attempts 上限逻辑（force 重置）。
- 截图 OCR：
  - 发现并修复真实 bug：`TesseractOcrService` 旧代码把 `./tessdata` 直接交给 Tesseract（实际文件在 `./tessdata/tessdata/`），且探测只查 chi_sim 文件、代码却请求 `chi_sim+eng`（Dockerfile 也只下载 chi_sim）→ 真实 `doOCR` 必然失败。现在自动解析 `dataPath` 或 `dataPath/tessdata` 中含 `chi_sim.traineddata` 的目录；有 eng 用 `chi_sim+eng`，无 eng 用 `chi_sim`；用 16x16 白图实际 `doOCR` 探测；失败原因暴露到 `/api/v1/settings/ocr-status` 的 `unavailableReason`。本地探测：resolved `server/tessdata/tessdata`, language `chi_sim+eng`, available=true；设置页显示“离线可用”。
  - `ScreenshotAdapter.ocrDetailed`：视觉模型空响应/空白/异常 → 尝试 Tesseract（OcrResult 带 engine 与警告）；非空但格式不对 → 原样返回，供预览校对；两者都失败 → 异常信息包含双方原因。`/import/screenshot/preview` 新增 `engine, lineCount, parsedCount, needsReview, warnings, hasSelf`；前端首页在文本框上方展示 OCR 警告，流程仍是识别 → 可编辑文本 → 确认解析/导入。
  - 单测 `ScreenshotAdapterTest`（空响应回退、非空畸形透传、无本地 OCR 报因）与 `TesseractOcrServiceTest`（缺目录/语言包探测、两种目录布局）。
  - 真实截图样本 `eval/results/screenshot_sample.png`（虚构微信样式，6 条气泡）：deepseek-flash 视觉识别 engine=vision，6/6 行、说话人“夏柚/我”正确、正文完整（长句拆成多条消息），needsReview=false；强制视觉失败（无效 Key）→ engine=tesseract、needsReview=true、警告已给出；正文识别 5/6 行（漏绿色气泡“好呀，你想吃什么锅底？”），说话人和时间全缺失，抬头“夏柚”误识为“Sti”，解析出 6 条 generic 消息但 speakers 为空。结果存 `eval/results/screenshot_preview_result.json`、`screenshot_preview_tesseract.json`。
  - 未验证：本机 Docker daemon 停止，容器内离线 OCR 未实测；按修复后的语言选择逻辑容器（仅 chi_sim）应能启动本地 OCR，但需下次 Docker 验证。

### 测试与构建（本轮实际执行）

- `cd server; mvn -o package`（JDK 17，含 13 个单测）→ BUILD SUCCESS；测试类：`FullTextSearchTest`、`HybridRankerTest`、`MemoryMergerTest`、`MemoryVersionServiceTest`、`ScreenshotAdapterTest`、`TesseractOcrServiceTest`。
- `cd web; npm run build`（vue-tsc + Vite）→ 通过（仅既有 chunk>500kB 警告）。
- 评测脚本全部实际运行：`seed_fixed.py`、`run_retrieval_eval.py` × keyword/semantic/hybrid、`experiments_m2.py`（dev 全变体 + holdout rerank）、`qa_answer_eval.py`（holdout 4 模式）、`bench_vector_index.py`（1k/10k/100k + 100k 内存采样）。
- 浏览器（Playwright）：记忆库搜索与原文展开、仅全文模式提示、军师两联系人引用对比、无答案问法、首页导入→预览→提取成功、设置页向量状态、联系人详情历史版本渲染。Vite dev 3000 与后端 8080 仅在评测库上运行。
- 未做/未验证：Docker 全栈与容器 OCR；真实嵌入向量的 ANN 召回；正式发布演示稿更新；生产库 `memorylane` 未改动（本轮只在 `memorylane_eval`/`memorylane_bench` 上运行；`memorylane` 仅早期只读核对过状态）。

## 2026-12-12 · v1.0.0 准备阶段

**下次从 [M0 固定评测样本](ROADMAP.md) 开始。** 先用两个虚构联系人复现“周末一起吃火锅吗”的漏检，保存当前军师实际检索结果，再核实历史记忆有没有向量。第一轮只改变一个因素，方便解释差异。

- 当前基础为 v0.8.0 系列。保留 [原架构设计](docs/ARCHITECTURE.md)，补充 [实际实现概览](ARCHITECTURE.md)。v1.0.0 是目标版本。
- 本次用 `git status --short --branch` 确认当前为 master。通过 `rg`、`Get-Content` 核对军师、混合检索、向量回填、V3 迁移和记忆合并逻辑。未启动服务、调用模型、修改数据库或运行评测。
- 待验证项包括向量扩展安装、向量数据覆盖、排序能否使用索引、错误合并能否恢复以及本地 OCR 是否真正可用。现有工作区未跟踪的文件要保留。

### 每轮记录

记录样本版本、模型与维度、实验配置、执行命令、实测结果和一个失败案例。只保留虚构或脱敏数据。把下一步写到新条目首行，已通过的任务再到计划中勾选。

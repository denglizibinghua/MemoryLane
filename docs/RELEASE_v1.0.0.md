# 忆路 MemoryLane v1.0.0 验收摘要

本文件用于发布前核对：实测表、失败样例、演示路径和剩余限制。完整过程与命令见 [PROGRESS](../PROGRESS.md)，计划见 [ROADMAP](../ROADMAP.md)。

## 验证环境

- 代码基线：`v0.8.0` 系列 + v1.0.0（`fddb7b1`）及后续 V16 补强 + M5 记忆纠错（07b6c5e），新增 Flyway `V13`–`V17`。
- 后端：Java 17、Spring Boot 3.4.4、Spring AI 1.0.0-M6；前端：Vue 3.5 + Vite 6。
- 数据库：PostgreSQL 16 + pgvector 0.8.6；本地与 Docker（`pgvector/pgvector:pg16`）均验证。
- 评测模型：`deepseek-flash`（temperature 0）；本地嵌入 `Xenova/bge-small-zh-v1.5` ONNX（512 维）。
- 所有评测数据均为虚构：`eval/dataset/`（4 位联系人、63 条记忆、127 条标注问题）。

## 实测结果速览

### 1. 检索（127 题：dev 96 / holdout 31）

| 模式 | Recall@5 | MRR | 说明 |
|---|---|---|---|
| 修复前全文（基线） | 0.0000 | 0.0000 | 中文逐字 AND 导致自然语言全部漏检 |
| 修复后全文 | 0.8879 | 0.8629 | 中文 bigram `(字 & 字)` 之间 OR |
| 语义 | 1.0000 | 0.9751 | 仅当前模型/维度/有效记忆 |
| 混合（默认） | 1.0000 | 0.9595 | RRF 融合，holdout 1.0 / 0.9792，P95 约 11ms |

holdout 回答质量（top-5 记忆 + 独立评审）：全文 96.77%，语义/混合/重排 100%；无依据回答 0；跨联系人/过期命中 0。

### 2. 军师需求路由与按需重排

| 需求 | 候选数 | 重排 | 实测 |
|---|---|---|---|
| 闲聊 | 5 | 否 | 「哈哈哈」不强行引用记忆 |
| 查事实 | 15 | 开启且 `fact_rerank_enabled=true` 时调用 | 15 → 2 条，引用记忆#1/#2 |
| 生成回复 | 10 | 否 | 沿用混合顺序 |

- 重排默认关闭；只对 `fact` 生效；超时（默认 8s）、异常、非法 JSON 回退原混合顺序；模型返回 `[]` 视为无相关记忆。
- 实测超时（1ms）返回 `rerankApplied=false`、`重排超时（>1ms）`，军师仍正常给出 3 条建议。

### 3. 向量索引（合成 512 维，1k/10k/100k）

- 100k 精确全局查询 P95 约 362ms；HNSW 索引 260MB、构建 44s；IVFFlat 262MB、构建 6.5s，但随机高维向量上 top10 重合率低。
- 结论：当前个人记忆库规模保留精确余弦搜索（`ORDER BY embedding <=> ?::vector`），不新增正式索引迁移。

### 4. 长期记忆与可靠性

- 合并序列「在青岛工作 → 已搬到上海 → 计划年底回青岛」：第二条过期第一条并写 `superseded_by`，计划只新增不废止上海；撤销合并恢复旧记忆并令新记忆待确认。
- 「养柯基」vs「养橘猫」证据不足：双方有效，新记忆 `needs_review=true` + `review_reason`，联系人页可查看历史版本。
- `event_time` 实测：12 月 25 日 19:00（+08:00）→ `2026-12-25T11:00:00Z`；12 月 12 日 → `2026-12-11T16:00:00Z`；无明确时间 → `null`。
- 提取任务：失败保留 attempts/error；无效 Key 失败后恢复重试成功且不产生重复记忆；成功任务重跑为空操作。
- 自动提醒以 `pending` 创建，用户在提醒页确认后才触发；手动新建保持 `confirmed`。

### 5. 截图 OCR 与 Docker 全栈

- 本地与容器均验证：视觉模型失败（空响应/401）自动回退 Tesseract；合成微信截图 `eval/results/screenshot_sample.png` 在容器内识别出中文正文（6 行解析），`needsReview=true` 并给出校对提示。
- 旧 V12 数据卷启动后自动应用 V13/V14/V15，保留原 4 联系人/11 条记忆。
- 容器内 `tesseract 5.5.2`、`/usr/lib/libtesseract.so.5`、`/app/tessdata/tessdata/{chi_sim,eng}.traineddata` 均正常；nginx `/api` 代理与前端设置页“离线可用”已验证。

### 6. 资料查询工具与提醒确认

- `POST /api/v1/advisor/ask` 使用 Spring AI 工具调用：只读工具 `search_contact_memories`、`list_contact_agreements`、`get_contact_profile` 均绑定单个联系人。
- 实测「她有什么约定？她喜欢吃什么？」调用约定 + 记忆检索并引用记忆#7/#13/#1/#5；「她开什么车？」调用记忆检索 + 联系人资料后回答没有记录。
- 提醒提案：`propose_reminder` 只生成提案（实测询问后数据库提醒数不变、回复明确“尚未创建”）；前端「资料查询」展示提案卡片，点「确认创建」才调用现有创建接口写入（实测生成提醒#2，状态 confirmed）。

## 失败样例与修复

| 问题 | 现象 | 修复 |
|---|---|---|
| 原全文查询 | 中文整句逐字 AND，Recall@5=0 | 中文 bigram 之间 OR，保留 `ts_rank` |
| pgvector 字面量带引号 | `?::vector` 传入 `"[...]"` SQL 报错 | 传裸 `[...]`，改为 `ORDER BY <=> ?::vector` |
| reasoning 模型输出为空 | `deepseek-flash` 小 `max_tokens` 被 reasoning 耗尽 | 调大输出预算，空响应记为失败 |
| 自动提醒未确认即触发 | `createReminder` 直接写 confirmed | 自动提醒改为 pending |
| 容器 OCR 不可用 | 镜像只有语言包，没有原生引擎/路径不对 | Dockerfile 安装 `tesseract-ocr` + 语言包并复制到 `/app/tessdata/tessdata` |
| 视觉 Key 无效 | 401 直接失败 | 回退 Tesseract，预览带 `needsReview/warnings` |
| 127.0.0.1 访问前端 | CORS 403 | 本地浏览器统一用 `http://localhost:3000` |

## 演示路径（约 5 分钟）

1. `docker compose up -d` → 打开 `http://localhost:3000`，在设置页确认模型与 OCR 状态。
2. 首页粘贴虚构聊天 → 预览选择「我」→ 导入 → 查看提取任务成功/失败重试。
3. 记忆库搜索「周末一起吃火锅吗？」→ 查看混合检索、命中方式与引用原文。
4. 联系人页查看记忆卡片（记录时间 vs 事件时间）与历史版本撤销。
5. 军师「回复建议」：发送「她有什么忌口吗？」→ 参考依据与引用；设置开启按需重排后再试。
6. 军师「资料查询」：问「她有什么约定？」→ 工具调用；说「提醒我 12月25日晚上7点给她带咖啡」→ 提案卡片 → 确认创建。
7. 提醒页确认自动检测的 pending 提醒。

## 后续补强（当前代码状态，V16）

- **独立 Embedding API Key + 草稿试连**（迁移 `V16__embedding_api_key.sql`）：`ai_settings.embedding_api_key` 与 `embedding_api_base` 一样独立于聊天模型；留空回退聊天 `api_key`。设置页脱敏显示专用 Key、支持「改用聊天模型 API Key」和「测试嵌入连接」；`POST /api/v1/settings/embedding/test` 只用已保存值+草稿覆盖试连、不写库，返回维度/模型空间/耗时。实测独立鉴权 Mock 下专用 Key 成功（8 维）、空 Key 回退聊天 Key 返回 401；本地 BGE 返回 512 维；浏览器 UI 保存/脱敏/清除全流程通过。
- **真实 BGE 向量 ANN 复测**（`eval/real_vector_ann_eval.py`，`eval/results/m3_real_vector_ann.json`）：600 条虚构语料 + 127 条真实问题嵌入，1k/10k/100k、40 查询/规模。10k 精确全局 P95 27.5ms、小联系人 1.5ms；100k 精确全局 354.8ms，HNSW ef100 重合仅 0.352（ef400 0.535），IVFFlat(lists=316) probes30 重合 0.995、P95 19.5ms。个人规模仍不新增默认索引迁移；数万以上部署优先评估 IVFFlat 并以实际过滤条件复测。
- **离线 OCR 多样本量化**（`eval/generate_ocr_samples.py`、`eval/ocr_fallback_eval.py`）：6 张虚构截图（浅/深色、群聊、QQ、纯文本、噪声模糊）均回退 Tesseract 且 `needsReview=true`；平均字符相似度 0.759、字符召回 0.696、解析条数比 0.717；纯文本导出最好（相似度 0.992、6/6 解析），气泡截图说话人恢复 0/6。`TesseractOcrService.normalizeOcrText` 折叠 chi_sim 汉字/标点间空格后，纯文本样本解析由 5/6 提升到 6/6，预览更可读。
- **M5 记忆人工纠错与并发向量保护（V17）**：`V17__memory_edit_tracking.sql` 增加 `memories.edited_at`；`POST /api/v1/memories` 手动新增（来源为手动、无原始消息引用、事件时间可选）、`PUT /api/v1/memories/{id}` 编辑（历史版本拒绝；内容变更清空旧向量后按新内容重算，模型调用在数据库事务外）、`DELETE /api/v1/memories/{id}` 软删除并由历史版本 `/restore` 恢复；联系人与记忆页均支持新增/编辑/删除/恢复，卡片显示「手动」「已编辑」与事件时间。`SemanticSearch.generateAndStore` 保存内容快照并条件写回 `WHERE id=? AND content=? AND valid_until IS NULL`，0 行返回 `SKIPPED_STALE` 不再计成功或覆盖新向量；新增 5 个独立 `memorylane_test` PostgreSQL 并发用例（A/B 编辑、创建/编辑、回填/编辑、生成中软删除、生成失败后全文可查并可回填）。本地修复前失败：期望行向量属于 B（距离 0.0）实际被 A 覆盖为 1.0；修复后全部通过。实测：`mvn -o test` 54 个测试通过、`npm run build` 通过；浏览器联系人页/记忆页分别跑通新增→编辑→删除→恢复→刷新、搜索与跨联系人隔离；Docker 在隔离卷用旧镜像升到 V16 写入保留数据，再用当前镜像升到 V17，原数据保留并完成容器端新增/编辑/删除/恢复+混合检索，嵌入覆盖 2/2。

## 剩余限制

- 向量索引：未建立 HNSW/IVFFlat 正式迁移，当前个人规模保留精确搜索；真实向量基准显示 100k 全局精确约 355ms、IVFFlat probes30 可降至约 20ms/0.995 重合，但真实查询还带模型/维度/联系人过滤，数万以上部署需按实际过滤条件验证后再加索引（可 `DROP INDEX` 回退）。
- 需求路由：`auto` 使用可解释规则（非模型分类），对复杂/混合意图可能保守地落到「生成回复」；可手动选择需求。
- 重排：仅对查事实且开启设置时生效，会增加约 0.8–1.5 秒与模型 tokens；不改变查事实以外的延迟。
- OCR：离线 Tesseract 在 6 张合成样本上平均字符相似度 0.759、解析比 0.717、说话人恢复 0/6；彩色气泡短句会漏检、形近字与时间戳前缀易错，依赖 `needsReview/warnings` 与预览校对，尚无真实截图/多字体覆盖。
- 事件时间：只提取文本中明确给出的日期/时刻；相对时间（「下周」「过几天」）或未给时间时保持为空，不推算。
- 资料查询工具：仅支持单个联系人和只读查询 + 提醒提案；不支持跨联系人全局查询或自动修改记忆。
- 记忆纠错：并发测试依赖本机独立 `memorylane_test` 库（需先建库并安装 pgvector；可用环境变量覆盖连接），测试会在非 `memorylane_test` 库上拒绝执行；向量写回按 `id + 正文 + 有效状态` 校验，不记录内容版本号，正文完全相同但模型热切换的极窄竞态未专门覆盖；全局搜索卡片仍只读，编辑/删除/恢复入口在联系人页与记忆页按联系人视图。
- 聊天与嵌入现可分别配置 API Base 与 API Key（V16，嵌入 Key 留空回退聊天 Key）；设置页可测试嵌入连接后再回填向量。
- 知识库仍为单用户本地部署，无多租户/登录鉴权与 CSRF 防护（只应在可信本地网络使用）；AGPL-3.0 协议不变。

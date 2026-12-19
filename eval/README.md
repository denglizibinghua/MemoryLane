# MemoryLane v1.0.0 评测与实验工具

所有数据均为虚构样本。评测数据库独立于日常库，默认库名必须以 `_eval` 结尾（脚本会拒绝其它库名），
M3 基准库名必须以 `_bench` 结尾。请勿把真实聊天记录或生产库用于这些脚本。

## 目录

| 路径 | 用途 |
|---|---|
| `dataset/memories.json` | 4 位虚构联系人、63 条固定记忆（含 6 条已过期）、对应原始消息 |
| `dataset/questions.jsonl` | 127 条标注问题（dev 96 / holdout 31），含期望记忆键、禁止命中、是否应回答 |
| `seed_fixed.py` | 清空并重建评测库的固定数据，输出 `dataset/seeded_ids.json` |
| `local_embed_server.py` | 本地 BGE-small-zh-v1.5 (ONNX, 512 维) 的 OpenAI 兼容 `/v1/embeddings` 服务，仅用于离线评测 |
| `run_retrieval_eval.py` | 对 `/api/v1/search` 跑 keyword / semantic / hybrid，计算 Recall@5、MRR、P95、串人/过期命中 |
| `experiments_m2.py` | M2 检索改动实验：hybrid、关键词提取、问题改写、LLM 重排（DeepSeek） |
| `qa_answer_eval.py` | M2 回答质量评测：把 top-5 记忆交给模型回答，再用独立评审打分 |
| `bench_vector_index.py` | M3 合成向量基准：1k / 10k / 100k，精确 vs HNSW vs IVFFlat |
| `real_vector_ann_eval.py` | M3 后续：真实 BGE 嵌入（600 条虚构语料 + 127 问题）上复测 1k/10k/100k ANN |
| `generate_ocr_samples.py` | 生成 6 张虚构聊天截图（浅色/深色/群聊/QQ/纯文本/噪声模糊）与 `ground_truth.json` |
| `ocr_fallback_eval.py` | 调用容器内 `/import/screenshot/preview` 量化 Tesseract 回退的文本相似度、解析条数与说话人恢复 |
| `results/` | 各轮结果 JSON、OCR 样本与截图预览结果 |

## 环境准备

```powershell
python -m pip install -r eval/requirements.txt
# 模型放到仓库外（或任意路径），通过 --model-dir 指定
# 下载 Xenova/bge-small-zh-v1.5 的 config.json、tokenizer.json 与 onnx/model.onnx
python eval/local_embed_server.py --model-dir C:\Users\<you>\.memorylane\models\bge-small-zh-v1.5 --port 8099
```

创建独立评测库（需要 PostgreSQL 超级用户安装 pgvector 扩展）：

```powershell
psql -h localhost -U postgres -c "CREATE DATABASE memorylane_eval OWNER memorylane;"
psql -h localhost -U postgres -d memorylane_eval -c "CREATE EXTENSION IF NOT EXISTS vector;"
```

启动后端指向评测库（工作目录 `server/`，JDK 17）：

```powershell
$env:SPRING_DATASOURCE_URL='jdbc:postgresql://localhost:5432/memorylane_eval?stringtype=unspecified'
$env:SPRING_DATASOURCE_USERNAME='memorylane'
$env:SPRING_DATASOURCE_PASSWORD='memorylane123'
$env:SPRING_PROFILES_ACTIVE='dev'
$env:MEMORYLANE_REMINDER_SCHEDULER_ENABLED='false'
$env:MEMORYLANE_EMBEDDING_TIMEOUT_MS='4000'
java -jar target/memorylane-0.1.0-SNAPSHOT.jar
```

在设置页或通过 `PUT /api/v1/settings/ai` 配置聊天模型（DeepSeek 等）与 Embedding（provider=openai，
`embeddingApiBase=http://127.0.0.1:8099`，`embeddingModel=bge-small-zh-v1.5`）。不要把真实 API Key 写进仓库。

## 复现步骤

```powershell
python eval/seed_fixed.py
# 首次载入/切换模型后回填向量（幂等，可分次传 limit）
curl.exe -X POST "http://localhost:8080/api/v1/settings/reindex-embeddings"

# M0/M1/M2 检索指标
python eval/run_retrieval_eval.py --mode keyword  --label v1_keyword
python eval/run_retrieval_eval.py --mode semantic --label v1_semantic
python eval/run_retrieval_eval.py --mode hybrid   --label v1_hybrid

# M2 查询改写 / 重排实验（需要 DEEPSEEK_API_KEY）
python eval/experiments_m2.py --split dev --variants hybrid,keywords,rewrite,rerank --workers 5
python eval/experiments_m2.py --split holdout --variants rerank --workers 4
python eval/qa_answer_eval.py --split holdout --workers 6

# M3 精确搜索 vs HNSW vs IVFFlat（独立 *_bench 库）
python eval/bench_vector_index.py --scales 1000,10000,100000 --queries 12

# M3 后续：真实嵌入向量上复测（先启动 local_embed_server，本地评测库独立）
python eval/real_vector_ann_eval.py --embed-base http://127.0.0.1:8099 --scales 1000,10000,100000 --queries 40

# OCR 回退量化：生成虚构截图（只需一次），对无可用视觉 Key 的后端跑预览评测
python eval/generate_ocr_samples.py
python eval/ocr_fallback_eval.py --base http://localhost:8080
```

## 数据口径

- `as_of` = 2026-12-19；`validUntil` 早于该时间的记忆为过期，检索必须排除。
- Recall@5：前 5 条覆盖的期望记忆比例（多期望取平均）；MRR：首个期望记忆名次的倒数，找不到记 0。
- `forbidden` 是人工标注的干扰/过期项；跨联系人与过期命中在评测脚本中按记忆元数据另外自动统计。
- M2 QA 表：`correct` 对照期望记忆内容；`no_basis` 指回答声称了输入 top-5 记忆无法支持的具体事实，与事实真假分开。
- 真实向量基准：`real_vector_ann_eval.py` 的池外行由真实向量池重采样并加 σ=0.03 噪声后归一化（模拟近义/近重复记忆），查询为 127 条标注问题中抽样的真实问题嵌入；结果衡量 ANN 与精确 top-10 重合率，不是标注召回率。
- OCR 回退：`ocr_fallback_eval.py` 的 `char_similarity`/`char_recall` 只比较中日韩文字与字母数字，忽略空格标点；`speakers_*` 来自预览解析结果，离线 Tesseract 不保证能恢复说话人。

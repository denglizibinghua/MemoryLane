# MemoryLane · 忆路

> 跨平台聊天记录 AI 记忆分析工具 —— 粘贴聊天文本，AI 自动识人、归档、记忆，帮你记住每段关系里的一切。

[![License](https://img.shields.io/badge/license-AGPL--3.0-green)](LICENSE)
[![Status](https://img.shields.io/badge/status-v1.0.0-blue)]()

---

## ✨ 做什么的

从微信、QQ、抖音、短信等任何平台复制聊天记录，粘贴进来——AI 自动：

- 🧑‍🤝‍🧑 **区分说话人**，自动识别微信/QQ/QQ PC/抖音/短信 5 种格式
- 🗂️ **结构化存储**到 Postgres，按联系人/会话归类，SHA-256 去重
- 🧠 **提炼长期记忆**：约定、偏好、个人信息、事件、人设、关系动态（6 类）
- 🔍 **混合检索**：中文 bigram 全文 + pgvector 语义向量 + RRF 融合；语义未启用/失败时自动回退全文并说明原因，向量状态、模型维度与缺失回填在设置页可见；嵌入服务地址与 API Key 可与聊天模型独立配置
- 📇 **联系人管理**：多选合并、自动去重检测、profile 深合并、级联删除
- 🖼️ **截图导入**：上传聊天截图 → AI OCR 识别 → 自动填入文本解析管线
- 💬 **军师模式**：微信风聊天模拟器，逐句 AI 建议 → 点选回复 → 全程保存。按需求路由（闲聊/查事实/生成回复），参考依据可展开到原始消息，查事实可按需重排；6 种回复风格
- 🛠️ **资料查询工具**：军师页「资料查询」通过只读工具查询联系人的记忆、约定与提醒；创建提醒只生成提案，用户点「确认创建」后才写入
- 🧾 **记忆纠错与版本**：支持手动新增、编辑、软删除记忆，历史版本可恢复；区分事件时间与记录时间；计划不覆盖现状，强替换才过期旧记忆，冲突证据不足标「待确认」；并发编辑时向量写回按正文和有效状态校验，慢请求不会覆盖新向量
- 👤 **用户人设**：手动编辑 + LLM 自动分析（读取 self 消息推断性格/说话风格）
- 📊 **关系动态**：Chart.js 三线图 + 统计卡片，量化每段关系
- ⏰ **约定提醒**：自然语言时间解析（「明天下午三点」），定时推送
- ⚙️ **Prompt 模板**：10 个种子模板 + 自定义编辑，运行时生效
- 🔄 **OCR 容错**：LLM 识别失败自动降级 Tesseract（chi_sim + eng）

> ⚠️ 本项目不需要破解任何 app 的加密数据库。所有数据由用户主动粘贴，隐私可控。

![MemoryLane 首页](docs/screenshots/home-desktop.png)

## 🖼️ 界面预览

| 记忆库 · 检索 | 军师模式 |
|---|---|
| ![记忆库](docs/screenshots/memories-desktop.png) | ![军师模式](docs/screenshots/advisor-desktop.png) |

| 关系动态 | 移动端 |
|---|---|
| ![关系动态](docs/screenshots/analytics-desktop.png) | ![移动端](docs/screenshots/home-mobile.png) |

> 截图为演示数据；实际内容来自你主动导入的聊天记录。

## 🎬 演示视频

> 📺 **[B 站工程详解](https://www.bilibili.com/video/BV1LDy6ziE4z/)**（4 分 34 秒）｜用一段示例聊天讲清导入、会话内去重、异步提炼、中文全文检索和本地部署。

> 📺 **B站演示**：https://www.bilibili.com/video/BV15dg56tEiF — 3 分钟带你看完“粘贴聊天 → AI 识人 → 提炼记忆 → 军师建议”全流程

---

## 🏗️ 技术栈

| 层 | 技术 |
|---|---|
| 后端 | Java 17 + Spring Boot 3.4 + Spring AI 1.0.0-M6 |
| 数据库 | PostgreSQL 16 + pgvector + tsvector（全功能单库） |
| 前端 | Vue 3 + Element Plus + Vite |
| AI | OpenAI / DeepSeek / Ollama / Anthropic / DashScope / ZhiPu / Moonshot（DB 热切换） |
| 部署 | Docker Compose |

---

## 🚀 快速开始（Docker，推荐）

> 📖 **从零开始？** 看这篇：[完整安装指南 →](docs/SETUP.md)
>
> 包含：Docker 安装教程 + 国内镜像加速 + DeepSeek/通义 API Key 申请 + 图文全流程。

不用装 JDK、不用装 Maven、不用装 Postgres。只要装个 Docker Desktop。

```bash
# 1. 下载项目
git clone https://github.com/denglizibinghua/MemoryLane.git
cd MemoryLane

# 2. 配置 AI API Key（支持 OpenAI / DeepSeek / 通义 / Ollama / 智谱 / Moonshot）
cp .env.example .env
# 编辑 .env → 填入你的 API Key，选填模型名

# 3. 一键启动（首次构建大约 3-5 分钟，之后秒起）
docker-compose up -d

# 4. 打开浏览器
# http://localhost:3000  ← 前端
# http://localhost:8080  ← 后端 API（如需直连）
```

> 💡 启动后在「设置」页面可以随时切换 AI provider，API Key 热更新，不用重启。
>
> 💡 截图 OCR 降级（Tesseract）的引擎与中英文语言包已打进后端镜像，容器内可直接离线识别，开箱即用。

---

### 🛠️ 手动开发（需要本地 Java + Node 环境）

```bash
# 数据库
docker run -d --name memorylane-db -p 5432:5432 \
  -e POSTGRES_DB=memorylane -e POSTGRES_USER=memorylane -e POSTGRES_PASSWORD=memorylane123 \
  pgvector/pgvector:pg16

# 后端（JDK 17 + IDEA → Open server/pom.xml → Run MemoryLaneApplication）
# 端口：8080

# 前端
cd web
npm install --legacy-peer-deps
npm run dev
# 端口：3000，代理 /api → localhost:8080
```

---

## 📋 当前进度（v1.0.0）

**v1.0.0 重点**（详见 [开发计划](ROADMAP.md)、[实测记录](PROGRESS.md) 与 [发布验收摘要](docs/RELEASE_v1.0.0.md)）

- [x] 检索评测 127 题（dev 96 / holdout 31）：中文 bigram 修复后混合检索 Recall@5=1.0、MRR=0.9792（holdout），回答正确率 100%
- [x] 向量状态可信：记录 `embedding_model/embedding_dim` 隔离模型空间，回填接口 keyset 分页、幂等、可中断续跑，超时/失败可观测并回退全文
- [x] 军师需求路由与引用：RRF 顺序不再二次排序，引用定位原始消息；查事实按需重排默认关闭（超时自动回退）
- [x] 精确向量搜索 vs HNSW/IVFFlat 基准（1k/10k/100k）：当前规模保留精确搜索，不新增索引迁移
- [x] 长期记忆可靠性：计划/强替换/待确认规则、`superseded_by` 历史版本与撤销、`event_time`、提取任务持久化失败状态/重试
- [x] 截图 OCR：修复语言包路径与原生引擎，容器内 Tesseract 离线回退实测通过；Docker 全栈启动并自动迁移到 V15
- [x] Docker Compose 一键部署：db / backend / frontend 三容器 + 旧数据卷自动迁移
- [x] 独立 Embedding API Key 与草稿试连（V16）：留空回退聊天 Key，设置页脱敏显示/一键改回/测试连接不写库
- [x] 真实 BGE 嵌入向量 ANN 复测（1k/10k/100k）与 6 张合成截图离线 OCR 量化（后续补强，见 [PROGRESS](PROGRESS.md)）
- [x] M5 记忆人工纠错与并发向量保护（V17）：联系人页/记忆页均可新增、编辑、删除与恢复历史版本；`edited_at`、手动来源、事件时间；向量写回条件校验防旧请求覆盖；54 个后端测试、浏览器两页验收与 Docker 隔离卷 V16→V17/容器流程通过

### v0.8.0 基础能力

- [x] 竞品调研（WeLink、ChatLab、Graphiti、Mem0）
- [x] 架构设计文档（724 行，覆盖 DDL/API/产品决策）
- [x] 项目脚手架：Spring Boot 3.4 + Vue 3
- [x] 7 种 AI provider：DB 配置热切换，无需重启
- [x] 文本导入管线：5 种格式识别（微信/QQ/QQ PC/抖音/短信）→ 多联系人分发 → 去重入库
- [x] 记忆提取：@Async 异步 → LLM 重要性分类 → 6 类结构化记忆 → 3 层合并
- [x] 全文搜索：CJK 字级分词 + tsvector，支持按联系人过滤
- [x] 联系人管理：多选合并、自动去重检测、profile 深合并、级联删除
- [x] 记忆详情：点击展开源消息气泡
- [x] 截图 OCR 导入：LLM 识别 → Tesseract 自动降级 → 统一文本解析管线
- [x] 军师模式 2.0：微信风聊天模拟器 + 6 种 AI 回复风格
- [x] Prompt 模板系统：10 个种子模板 + 自定义编辑 + 运行时生效
- [x] 关系动态面板：Chart.js 趋势图 + 统计卡片
- [x] 用户人设系统：手动编辑 + LLM 分析推断（self 消息 → 性格/风格/关系）
- [x] 约定提醒：自然语言时间解析 + 定时通知
- [x] pgvector 扩展已安装，语义搜索代码就绪
- [x] 稳定性修复：platform 真实检测、self 防误入联系人、按会话去重、截图导入统一流
- [x] Docker 一键部署：docker-compose up -d，零环境依赖，含 Tesseract OCR

---

## 📂 项目结构

```
MemoryLane/
├── server/                          # Spring Boot 后端
│   └── src/main/java/com/memorylane/
│       ├── adapter/                 # 输入适配器（文本粘贴）
│       ├── parser/                  # 平台格式识别 + 说话人提取
│       ├── memory/                  # 记忆引擎（重要性分类 + 事实提取 + 合并）
│       ├── retrieval/               # 检索层（全文 + 语义 + 混合排序）
│       ├── service/                 # 业务服务（联系人合并、AI 设置、军师）
│       ├── controller/              # REST API
│       ├── config/                  # Spring AI 配置 + 动态模型工厂
│       ├── entity/                  # JPA 实体
│       ├── repository/              # Spring Data Repositories
│       └── dto/                     # 请求/响应 DTO
├── web/                             # Vue 3 前端
│   └── src/
│       ├── views/                   # 页面（首页、联系人、记忆库、军师、动态、提醒、人设、设置）
│       ├── stores/                  # Pinia 状态管理
│       ├── api/                     # axios API 封装
│       └── router/                  # 路由配置
├── docs/ARCHITECTURE.md             # 架构设计文档
└── docker-compose.yml               # Docker 部署
```

---

## 📄 License

AGPL-3.0 — 使用本代码的项目必须同样以 AGPL-3.0 开源。

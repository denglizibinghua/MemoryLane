![忆路 MemoryLane · 让每条记忆都有迹可循](docs/cover.svg)

<p align="center">
  <strong>Java 17　·　Spring Boot　·　Spring AI　·　PostgreSQL + pgvector　·　Vue 3</strong>
</p>
<p align="center">
  <a href="#start">本地运行</a>　 /　 <a href="#results">检索实测</a>　 /　 <a href="ARCHITECTURE.md">架构设计</a>　 /　 <a href="docs/RELEASE_v1.0.0.md">v1.0 验收报告</a>
</p>

**忆路是一款本地部署的个人聊天记忆助手。** 粘贴微信、QQ、抖音或短信对话，或上传截图，按联系人整理偏好、经历和约定。需要时可以查回原话，也可以让 AI 帮你拟一条回复。

> **「周末约她吃火锅，怎么问？」**<br>
> 她上个月说过「我爱吃火锅，但一点辣都不能吃」。即使这次没提到辣，忆路也能找回这条偏好，建议你问「周六去吃菌汤锅怎么样？」<br>
> 展开回复下方的依据，就能核对她当时说了什么。以上为虚构示例。

![忆路首页 · 导入聊天与查看近期动态](docs/screenshots/home-desktop.png)

| 记忆库 · 找回原话 | 军师 · 拟写回复 |
| :--- | :--- |
| [![记忆库](docs/screenshots/memories-desktop.png)](docs/screenshots/memories-desktop.png) | [![军师](docs/screenshots/advisor-desktop.png)](docs/screenshots/advisor-desktop.png) |
| 按联系人查找有效记忆。记错了可以编辑，误删了可以恢复。 | 按闲聊、查事实、写回复选择检索范围。提醒提案经你确认后才创建。 |

<details>
<summary>查看更多界面与早期演示视频</summary>

演示数据来自早期版本，部分控件与 v1.0 有差异。

<img src="docs/screenshots/analytics-desktop.png" width="72%" alt="关系动态"> <img src="docs/screenshots/home-mobile.png" width="23%" alt="移动端首页">

[产品演示 · 3 分钟](https://www.bilibili.com/video/BV15dg56tEiF)　·　[工程详解 · 4 分 34 秒](https://www.bilibili.com/video/BV1LDy6ziE4z/)

</details>

<a id="results"></a>

## 哪种检索更容易找对记忆？

用 **127 道虚构问题**测试同义表达、短句、矛盾事实和无答案场景。下表为全量结果，包含 96 道开发题和 31 道留出题。

| 检索方式 | Recall@5 ↑ | MRR ↑ | 实验记录 |
| :--- | ---: | ---: | :--- |
| 中文全文 | 0.8879 | 0.8629 | [逐题结果](eval/results/v1_keyword.json) |
| 语义向量 | **1.0000** | **0.9751** | [逐题结果](eval/results/v1_semantic.json) |
| 全文 + 语义 | **1.0000** | 0.9595 | [逐题结果](eval/results/v1_hybrid.json) |

Recall@5 衡量前五条结果找回了多少目标记忆，MRR 衡量首条相关记忆排得有多靠前。**这组题上，纯语义的首条相关结果平均更靠前。** 混合检索保留关键词匹配和语义匹配两条路径，按名次融合。向量服务不可用时仍能查全文。

在 31 道留出题中，混合检索未命中其他联系人或过期记忆。数据来自固定样本，实际聊天中的省略、反讽和指代仍需更多验证。

[复现实验](eval/README.md)　·　[评测数据](eval/dataset/)　·　[10 万条向量索引对照与已知限制](docs/RELEASE_v1.0.0.md)

## 从一句话到一条可核对的记忆

| 关键问题 | 实现 | 代码 |
| :--- | :--- | :--- |
| 截图认错了人怎么办？ | 先预览并校对说话人。视觉模型不可用时可回退本地 Tesseract，气泡归属仍需人工确认。 | [截图导入](server/src/main/java/com/memorylane/adapter/ScreenshotAdapter.java) |
| 提炼中断会丢进度吗？ | 按联系人持久化任务状态、次数与错误，失败后可重试，跳过已处理的消息。 | [提取任务](server/src/main/java/com/memorylane/service/ExtractionTaskService.java) |
| 「计划回青岛」会覆盖「现居上海」吗？ | 计划另存。明确搬迁才让旧状态失效，证据有冲突时保留双方待确认。 | [记忆合并](server/src/main/java/com/memorylane/memory/MemoryMerger.java) |
| 如何防止张冠李戴？ | 军师限定当前联系人和有效记忆，向量检索再校验模型与维度。回复可沿引用追到原文。 | [检索融合](server/src/main/java/com/memorylane/retrieval/SearchService.java) |
| 连续编辑时，旧请求最后返回怎么办？ | 在数据库事务外生成向量。写回时核对 ID、原正文和有效状态，跳过已过期的结果。 | [并发集成测试](server/src/test/java/com/memorylane/service/MemoryEmbeddingConcurrencyTest.java) |

<a id="start"></a>

## 本地运行

准备好 Git 和 Docker Compose，复制示例配置后填写聊天模型参数。

```bash
git clone https://github.com/denglizibinghua/MemoryLane.git
cd MemoryLane
cp .env.example .env
# 编辑 .env，填写模型地址、模型名和 LLM_API_KEY
docker compose up -d --build
```

打开 [localhost:3000](http://localhost:3000)，在「设置」中测试模型连接。语义搜索可单独配置服务地址和密钥，开启后为已有记忆回填向量。

> [!IMPORTANT]
> 适合单用户在可信本地环境运行，未提供登录鉴权，请勿直接暴露到公网。项目只处理你主动导入的内容。使用云端模型时，相关文本或截图会发送给所选服务商。体验时建议使用虚构对话。

[完整安装指南](docs/SETUP.md)　·　[后端源码](server/)　·　[前端源码](web/)　·　[开发计划](ROADMAP.md)　·　[AGPL-3.0](LICENSE)

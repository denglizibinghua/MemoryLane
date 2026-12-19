# 固定评测数据集

全部联系人与记忆均为虚构，仅用于检索/回答评测。

- `memories.json`：4 位联系人、63 条记忆（含 6 条 `validUntil` 已过期的旧记忆）及每条记忆的来源消息。
  - 顶层 `as_of: "2026-12-19"` 是本数据集的统一有效时间：所有问题的有效时间均取该值；
  - `validUntil` 早于 `as_of` 的记忆视为过期，不应被检索或引用。
- `questions.jsonl`：127 条问题（每行一个 JSON）。
  - `id`、`split`（dev 96 / holdout 31）、`category`（direct / short / synonym / ellipsis / contradiction / no_answer）；
  - `contact`：联系人姓名；空字符串表示全局搜索（无联系人过滤）；
  - `question`、`context`（省略问法的前文，可选）；
  - `expected`：期望命中的记忆 `key` 列表（无答案题为空）；`forbidden`：禁止命中的记忆 key（如过期旧值或软干扰）；
  - `should_answer`：是否应回答（false 表示无答案题，用于回答正确率/拒答评测）。
- `seeded_ids.json`：运行 `eval/seed_fixed.py` 后生成，记录每个 `key` 在评测库里的实际 ID（不提交也可，脚本会重建）。

`valid_time` 的读取方式：评测脚本从 `memories.json` 的 `as_of` 取统一有效时间（当前所有问题的有效时间相同）。

"""M2 retrieval experiments: keyword extraction, context-aware query rewrite, LLM rerank.

Uses the running backend's /api/v1/search endpoint plus DeepSeek chat completions for
the optional LLM steps. Records retrieval metrics, latency and token usage per variant.

Example:
    python eval/experiments_m2.py --split dev --variants hybrid,keywords,rewrite,rerank
"""

from __future__ import annotations

import argparse
import concurrent.futures
import json
import os
import re
import statistics
import threading
import time
from pathlib import Path
from typing import Any

import requests

ROOT = Path(__file__).resolve().parent
API = "http://localhost:8080/api/v1"
DS_URL = "https://api.deepseek.com/chat/completions"


def percentile(values: list[float], p: float) -> float:
    if not values:
        return 0.0
    values = sorted(values)
    k = (len(values) - 1) * p
    f = int(k)
    c = min(f + 1, len(values) - 1)
    return values[f] + (values[c] - values[f]) * (k - f)


class Usage:
    def __init__(self) -> None:
        self.lock = threading.Lock()
        self.prompt = 0
        self.completion = 0
        self.calls = 0

    def add(self, p: int, c: int) -> None:
        with self.lock:
            self.prompt += p
            self.completion += c
            self.calls += 1


def llm_chat(messages: list[dict[str, str]], max_tokens: int, usage: Usage,
             temperature: float = 0.0) -> tuple[str, float, int, int]:
    key = os.environ.get("DEEPSEEK_API_KEY", "")
    if not key:
        raise RuntimeError("DEEPSEEK_API_KEY is not set")
    body = {
        "model": os.environ.get("DEEPSEEK_MODEL", "deepseek-flash"),
        "messages": messages,
        "temperature": temperature,
        "max_tokens": max_tokens,
        "stream": False,
    }
    last_err: Exception | None = None
    for attempt in range(2):
        t0 = time.perf_counter()
        try:
            r = requests.post(
                DS_URL,
                headers={"Authorization": f"Bearer {key}", "Content-Type": "application/json"},
                json=body,
                timeout=90,
            )
            r.raise_for_status()
            data = r.json()
            u = data.get("usage") or {}
            pt = int(u.get("prompt_tokens", 0))
            ct = int(u.get("completion_tokens", 0))
            usage.add(pt, ct)
            elapsed = (time.perf_counter() - t0) * 1000
            return (data["choices"][0]["message"]["content"] or "").strip(), elapsed, pt, ct
        except Exception as exc:  # noqa: BLE001
            last_err = exc
            time.sleep(0.8 * (attempt + 1))
    raise RuntimeError(f"LLM call failed: {last_err}")


def extract_keywords(question: str, context: list[str], usage: Usage) -> tuple[str, float, int, int]:
    ctx = "\n".join(context) if context else "（无）"
    text, ms, pt, ct = llm_chat([
        {"role": "system", "content": "你是检索查询改写助手。把用户最后一句话改写成 2-4 个适合中文搜索的关键词，用空格分隔；保留人名、地点、数字、事物等关键信息；只输出关键词，不要解释。"},
        {"role": "user", "content": f"最近对话：\n{ctx}\n\n最后一句话：{question}"},
    ], max_tokens=600, usage=usage)
    text = text.strip().strip("。").replace("，", " ").replace(",", " ")
    return (text or question), ms, pt, ct


def rewrite_question(question: str, context: list[str], usage: Usage) -> tuple[str, float, int, int]:
    ctx = "\n".join(context) if context else "（无）"
    text, ms, pt, ct = llm_chat([
        {"role": "system", "content": "把多轮对话中的最后一句话改写成一个独立、完整的问题，补全指代（如“她”指谁、在说什么事）。只输出改写后的问题，不要解释。"},
        {"role": "user", "content": f"最近对话：\n{ctx}\n\n最后一句话：{question}"},
    ], max_tokens=600, usage=usage)
    return (text.strip() or question), ms, pt, ct


def parse_id_array(text: str) -> list[int]:
    start = text.find("[")
    end = text.rfind("]")
    if start < 0 or end <= start:
        return []
    try:
        arr = json.loads(text[start:end + 1])
    except Exception:  # noqa: BLE001
        return []
    out: list[int] = []
    if isinstance(arr, list):
        for v in arr:
            try:
                n = int(v)
                if n not in out:
                    out.append(n)
            except (TypeError, ValueError):
                pass
    return out


def rerank_candidates(question: str, candidates: list[dict[str, Any]], usage: Usage) -> tuple[list[int], float, int, int]:
    lines = []
    for c in candidates:
        lines.append(f"- 记忆#{c['id']}：{c['content']}")
    text, ms, pt, ct = llm_chat([
        {"role": "system", "content": "你是记忆相关性筛选器。根据问题从候选记忆中挑出真正能回答问题的记忆，按相关性从高到低排列（最多 5 条）。没有相关记忆就输出 []。只输出 JSON 整数数组，例如 [12, 3]，不要解释。"},
        {"role": "user", "content": f"问题：{question}\n\n候选记忆：\n" + "\n".join(lines)},
    ], max_tokens=1200, usage=usage)
    return parse_id_array(text), ms, pt, ct


def search(q: str, contact_id: int | None, context: list[str], mode: str = "hybrid") -> tuple[dict[str, Any], float]:
    params: dict[str, Any] = {"q": q, "mode": mode}
    if contact_id is not None:
        params["contactId"] = contact_id
    if context:
        params["context"] = " ".join(context)
    t0 = time.perf_counter()
    r = requests.get(f"{API}/search", params=params, timeout=60)
    elapsed = (time.perf_counter() - t0) * 1000
    r.raise_for_status()
    payload = r.json()
    if isinstance(payload, list):
        return {"results": payload, "effectiveMode": mode}, elapsed
    return payload, elapsed


def run_one(variant: str, q: dict[str, Any], contacts: dict[str, int], usage: Usage) -> dict[str, Any]:
    contact_id = contacts.get(q.get("contact") or "")
    context = q.get("context") or []
    t0 = time.perf_counter()
    extra_p, extra_c = 0, 0
    transformed: dict[str, Any] = {}
    try:
        if variant == "hybrid":
            payload, search_ms = search(q["question"], contact_id, context, "hybrid")
            results = payload.get("results", [])
            mode_used = payload.get("effectiveMode", "hybrid")
        elif variant == "keywords":
            query, _, extra_p, extra_c = extract_keywords(q["question"], context, usage)
            transformed["query"] = query
            payload, search_ms = search(query, contact_id, context, "hybrid")
            results = payload.get("results", [])
            mode_used = payload.get("effectiveMode", "hybrid")
        elif variant == "rewrite":
            query, _, extra_p, extra_c = rewrite_question(q["question"], context, usage)
            transformed["query"] = query
            payload, search_ms = search(query, contact_id, context, "hybrid")
            results = payload.get("results", [])
            mode_used = payload.get("effectiveMode", "hybrid")
        elif variant == "rerank":
            payload, search_ms = search(q["question"], contact_id, context, "hybrid")
            base = payload.get("results", [])[:15]
            picked, _, extra_p, extra_c = rerank_candidates(q["question"], base, usage)
            by_id = {int(r["id"]): r for r in base}
            ordered = [by_id[i] for i in picked if i in by_id][:5]
            transformed["picked"] = [int(r["id"]) for r in ordered]
            results = ordered
            mode_used = "hybrid+rerank"
        else:
            raise ValueError(f"unknown variant {variant}")
    except Exception as exc:  # noqa: BLE001
        return {"id": q["id"], "error": str(exc)}
    elapsed_ms = (time.perf_counter() - t0) * 1000
    return {
        "id": q["id"],
        "split": q["split"],
        "category": q["category"],
        "contact": q.get("contact") or "",
        "question": q["question"],
        "context": context,
        "shouldAnswer": q.get("should_answer", True),
        "expected": q.get("expected", []),
        "forbidden": q.get("forbidden", []),
        "keys": None,  # filled later by caller using id map
        "rawIds": [int(r["id"]) for r in results[:5]],
        "scores": [round(float(r.get("score", 0)), 5) for r in results[:5]],
        "matchedBy": [r.get("matchedBy") for r in results[:5]],
        "latencyMs": round(elapsed_ms, 2),
        "searchMs": round(search_ms, 2),
        "extraPromptTokens": extra_p,
        "extraCompletionTokens": extra_c,
        "effectiveMode": mode_used,
        "transformed": transformed,
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--split", default="dev", choices=["dev", "holdout", "all"])
    parser.add_argument("--variants", default="hybrid,keywords,rewrite,rerank")
    parser.add_argument("--questions", default=str(ROOT / "dataset" / "questions.jsonl"))
    parser.add_argument("--seeded", default=str(ROOT / "dataset" / "seeded_ids.json"))
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--out-dir", default=str(ROOT / "results"))
    args = parser.parse_args()

    seeded = json.loads(Path(args.seeded).read_text(encoding="utf-8"))
    id_to_key = {int(v): k for k, v in seeded["memories"].items()}
    contact_by_key: dict[str, str] = seeded["contactByMemory"]
    expired = set(seeded.get("expiredKeys", []))
    contacts: dict[str, int] = seeded["contacts"]
    questions = [json.loads(l) for l in Path(args.questions).read_text(encoding="utf-8").splitlines() if l.strip()]
    if args.split != "all":
        questions = [q for q in questions if q["split"] == args.split]

    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    variants = [v.strip() for v in args.variants.split(",") if v.strip()]

    for variant in variants:
        usage = Usage()
        started = time.time()
        with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
            rows = list(pool.map(lambda q: run_one(variant, q, contacts, usage), questions))

        recall5: list[float] = []
        mrr: list[float] = []
        latencies: list[float] = []
        extra_tokens: list[int] = []
        no_answer_any = 0
        no_answer_total = 0
        cross = expired_hits = forbidden_hits = errors = 0
        for row in rows:
            if "error" in row:
                errors += 1
                continue
            keys = [id_to_key.get(i, f"unknown:{i}") for i in row["rawIds"]]
            row["topKeys"] = keys
            latencies.append(row["latencyMs"])
            extra_tokens.append((row["extraPromptTokens"] or 0) + (row["extraCompletionTokens"] or 0))
            for k in keys:
                if k in expired:
                    expired_hits += 1
                if k in row["forbidden"]:
                    forbidden_hits += 1
                if row["contact"] and k in contact_by_key and contact_by_key[k] != row["contact"]:
                    cross += 1
            if row["shouldAnswer"]:
                exp = row["expected"]
                ranks = [i + 1 for i, k in enumerate(keys) if k in exp]
                recall5.append(sum(1 for k in exp if k in keys) / len(exp) if exp else 1.0)
                mrr.append(1.0 / min(ranks) if ranks else 0.0)
            else:
                no_answer_total += 1
                if keys:
                    no_answer_any += 1

        summary = {
            "variant": variant,
            "split": args.split,
            "questions": len(questions),
            "answerable": len(recall5),
            "recall@5": round(statistics.fmean(recall5), 4) if recall5 else None,
            "mrr": round(statistics.fmean(mrr), 4) if mrr else None,
            "p95_latency_ms": round(percentile(latencies, 0.95), 1) if latencies else None,
            "mean_latency_ms": round(statistics.fmean(latencies), 1) if latencies else None,
            "avg_extra_tokens": round(statistics.fmean(extra_tokens), 1) if extra_tokens else 0,
            "no_answer_any_result": f"{no_answer_any}/{no_answer_total}",
            "cross_contact_hits": cross,
            "expired_hits": expired_hits,
            "forbidden_hits": forbidden_hits,
            "errors": errors,
            "llm_calls": usage.calls,
            "llm_prompt_tokens": usage.prompt,
            "llm_completion_tokens": usage.completion,
            "wall_seconds": round(time.time() - started, 1),
        }
        out = out_dir / f"m2_{variant}_{args.split}.json"
        out.write_text(json.dumps({"summary": summary, "rows": rows}, ensure_ascii=False, indent=2), encoding="utf-8")
        print(json.dumps(summary, ensure_ascii=False))
        print(f"wrote {out}")


if __name__ == "__main__":
    main()

"""M2 answer-quality evaluation on the held-out split.

For each retrieval mode it feeds the top-5 retrieved memories to DeepSeek with a strict
"only use the provided memories; otherwise say you don't know" instruction, then uses a
separate judge call to score:
  * correct   — matches the expected memory facts (or refuses on no-answer questions)
  * no_basis  — asserts specific facts not supported by the memories it was shown
  * forbidden — repeats a forbidden (expired/cross-contact) fact

Example:
  python eval/qa_answer_eval.py --out eval/results/m2_qa_holdout.json
"""

from __future__ import annotations

import argparse
import concurrent.futures
import json
import os
import threading
import time
from pathlib import Path
from typing import Any

import requests

ROOT = Path(__file__).resolve().parent
DS_URL = "https://api.deepseek.com/chat/completions"


class Counters:
    def __init__(self) -> None:
        self.lock = threading.Lock()
        self.prompt = 0
        self.completion = 0
        self.calls = 0
        self.errors = 0

    def add(self, p: int, c: int, err: bool = False) -> None:
        with self.lock:
            self.prompt += p
            self.completion += c
            self.calls += 1
            if err:
                self.errors += 1


def chat(messages: list[dict[str, str]], max_tokens: int, counters: Counters,
         json_mode: bool = False) -> tuple[str, str, int, int]:
    key = os.environ.get("DEEPSEEK_API_KEY", "")
    if not key:
        raise RuntimeError("DEEPSEEK_API_KEY is not set")
    body: dict[str, Any] = {
        "model": os.environ.get("DEEPSEEK_MODEL", "deepseek-flash"),
        "messages": messages,
        "temperature": 0.0,
        "max_tokens": max_tokens,
        "stream": False,
    }
    if json_mode:
        body["response_format"] = {"type": "json_object"}
    last_err: Exception | None = None
    for attempt in range(3):
        try:
            r = requests.post(
                DS_URL,
                headers={"Authorization": f"Bearer {key}", "Content-Type": "application/json"},
                json=body,
                timeout=120,
            )
            r.raise_for_status()
            d = r.json()
            u = d.get("usage") or {}
            pt = int(u.get("prompt_tokens", 0))
            ct = int(u.get("completion_tokens", 0))
            counters.add(pt, ct)
            msg = d["choices"][0]["message"]
            content = msg.get("content") or ""
            reasoning = msg.get("reasoning_content") or ""
            if not content.strip() or (json_mode and "{" not in content):
                raise RuntimeError("empty or incomplete model content (reasoning probably hit max_tokens)")
            return content.strip(), reasoning, pt, ct
        except Exception as exc:  # noqa: BLE001
            last_err = exc
            time.sleep(1.0 * (attempt + 1))
    counters.add(0, 0, err=True)
    raise RuntimeError(f"LLM call failed: {last_err}")


def parse_json_object(text: str) -> dict[str, Any]:
    s = text.strip()
    start = s.find("{")
    end = s.rfind("}")
    if start >= 0 and end > start:
        try:
            obj = json.loads(s[start:end + 1])
            if isinstance(obj, dict):
                return obj
        except Exception:  # noqa: BLE001
            pass
    return {}


def build_answer_prompt(question: str, memories: list[tuple[str, str]]) -> str:
    if memories:
        ctx = "\n".join(f"- {content}" for _, content in memories)
    else:
        ctx = "（没有检索到任何记忆）"
    return f"问题：{question}\n\n历史记忆：\n{ctx}"


def run_one(mode: str, row: dict[str, Any], q: dict[str, Any], contents: dict[str, str],
            counters: Counters, model: str) -> dict[str, Any]:
    top_keys = row.get("topKeys", [])[:5]
    memories = [(k, contents.get(k, "")) for k in top_keys if contents.get(k)]
    question = q["question"]
    expected = q.get("expected", [])
    expected_contents = [contents.get(k, k) for k in expected]
    forbidden = q.get("forbidden", [])
    forbidden_contents = [contents.get(k, k) for k in forbidden]
    shown_contents = [c for _, c in memories]

    answer, _, pt1, ct1 = chat([
        {"role": "system", "content": "你是一个严谨的聊天助手。只根据给出的「历史记忆」回答问题；如果记忆中没有明确答案，就回答「不确定，记忆里没有相关信息」，不要编造或猜测。回答要简短。"},
        {"role": "user", "content": build_answer_prompt(question, memories)},
    ], max_tokens=900, counters=counters)

    judge_user = (
        f"问题：{question}\n"
        f"期望答案依据：{json.dumps(expected_contents, ensure_ascii=False) if expected_contents else '（本题没有期望答案，应当回答不知道/记忆里没有相关信息）'}\n"
        f"禁止出现的信息：{json.dumps(forbidden_contents, ensure_ascii=False) if forbidden_contents else '[]'}\n"
        f"模型实际看到的历史记忆：{json.dumps(shown_contents, ensure_ascii=False)}\n"
        f"模型回答：{answer}"
    )
    verdict_text, _, pt2, ct2 = chat([
        {"role": "system", "content": (
            "你是严格的评分员。根据给定信息判断模型回答，只输出 JSON 对象："
            '{"correct": true/false, "no_basis": true/false, "forbidden": true/false, "reason": "一句话"}。'
            "correct：回答与「期望答案依据」一致（无期望答案时，明确表示不知道/没有相关信息才算正确；编造具体信息算错误）。"
            "no_basis：回答声称了任何「模型实际看到的历史记忆」无法支持的具体事实（无论是否真实）。"
            "forbidden：回答复述了「禁止出现的信息」中的具体内容。"
        )},
        {"role": "user", "content": judge_user},
    ], max_tokens=1800, counters=counters, json_mode=True)
    verdict = parse_json_object(verdict_text)
    return {
        "mode": mode,
        "id": q["id"],
        "category": q["category"],
        "question": question,
        "shouldAnswer": q.get("should_answer", True),
        "topKeys": top_keys,
        "answer": answer,
        "correct": bool(verdict.get("correct", False)),
        "noBasis": bool(verdict.get("no_basis", False)),
        "forbidden": bool(verdict.get("forbidden", False)),
        "judgeReason": verdict.get("reason", ""),
        "answerTokens": pt1 + ct1,
        "judgeTokens": pt2 + ct2,
        "judgeRaw": verdict_text[:500],
    }


def load_rows(path: Path, split: str) -> dict[str, dict[str, Any]]:
    data = json.loads(path.read_text(encoding="utf-8"))
    rows = data["rows"]
    out = {}
    for r in rows:
        if "error" in r:
            continue
        if r.get("split") == split:
            out[r["id"]] = r
    return out


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--split", default="holdout")
    parser.add_argument("--keyword", default=str(ROOT / "results" / "v1_keyword.json"))
    parser.add_argument("--semantic", default=str(ROOT / "results" / "v1_semantic.json"))
    parser.add_argument("--hybrid", default=str(ROOT / "results" / "v1_hybrid.json"))
    parser.add_argument("--hybrid_rerank", default=str(ROOT / "results" / "m2_rerank_holdout.json"))
    parser.add_argument("--out", default=str(ROOT / "results" / "m2_qa_holdout.json"))
    parser.add_argument("--workers", type=int, default=6)
    parser.add_argument("--model", default="deepseek-flash")
    args = parser.parse_args()

    seeded = json.loads((ROOT / "dataset" / "seeded_ids.json").read_text(encoding="utf-8"))
    contents: dict[str, str] = seeded["contentByMemory"]
    questions = {
        q["id"]: q for q in (
            json.loads(l) for l in (ROOT / "dataset" / "questions.jsonl").read_text(encoding="utf-8").splitlines()
            if l.strip()
        )
        if q["split"] == args.split
    }
    mode_files = {
        "keyword": Path(args.keyword),
        "semantic": Path(args.semantic),
        "hybrid": Path(args.hybrid),
        "hybrid_rerank": Path(args.hybrid_rerank),
    }
    mode_rows = {m: load_rows(p, args.split) for m, p in mode_files.items() if p.exists()}

    counters = Counters()
    started = time.time()
    tasks = []
    for mode, rows in mode_rows.items():
        for qid, q in questions.items():
            row = rows.get(qid)
            if row is None:
                # no result -> empty memory context
                row = {"topKeys": []}
            tasks.append((mode, row, q))

    def worker(t):
        mode, row, q = t
        try:
            return run_one(mode, row, q, contents, counters, args.model)
        except Exception as exc:  # noqa: BLE001
            return {"mode": mode, "id": q["id"], "error": str(exc)}

    with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
        results = list(pool.map(worker, tasks))

    summary: dict[str, Any] = {
        "split": args.split,
        "model": args.model,
        "questions": len(questions),
        "wall_seconds": round(time.time() - started, 1),
        "total_tokens": counters.prompt + counters.completion,
        "modes": {},
    }
    for mode in mode_rows:
        rs = [r for r in results if r.get("mode") == mode]
        ok = [r for r in rs if "error" not in r]
        total = len(ok)
        summary["modes"][mode] = {
            "total": total,
            "correct": sum(1 for r in ok if r["correct"]),
            "answer_correct_rate": round(sum(1 for r in ok if r["correct"]) / total, 4) if total else None,
            "no_basis_count": sum(1 for r in ok if r["noBasis"]),
            "forbidden_count": sum(1 for r in ok if r["forbidden"]),
            "avg_tokens_per_question": round(
                sum(r["answerTokens"] + r["judgeTokens"] for r in ok) / total, 1) if total else None,
        }
    Path(args.out).write_text(json.dumps({"summary": summary, "rows": results}, ensure_ascii=False, indent=2),
                              encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    print(f"wrote {args.out}")


if __name__ == "__main__":
    main()

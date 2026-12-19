"""Run the labeled retrieval evaluation against a running MemoryLane backend.

Metrics follow ROADMAP.md M0/M2:
  Recall@5  — fraction of labeled expected memories covered in the top 5
              (averaged over answerable questions)
  MRR       — reciprocal rank of the first expected memory (0 if not found)
  P95       — 95th percentile of client-observed search latency in ms
  Cross-contact / expired / forbidden hits — counted in top 5 results

Usage:
  python eval/run_retrieval_eval.py --mode keyword --label baseline_keyword
  python eval/run_retrieval_eval.py --mode hybrid --label v1_hybrid
"""

from __future__ import annotations

import argparse
import json
import statistics
import time
from pathlib import Path
from typing import Any

import requests

ROOT = Path(__file__).resolve().parent
API = "http://localhost:8080/api/v1"


def percentile(values: list[float], p: float) -> float:
    if not values:
        return 0.0
    values = sorted(values)
    k = (len(values) - 1) * p
    f = int(k)
    c = min(f + 1, len(values) - 1)
    return values[f] + (values[c] - values[f]) * (k - f)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", default=API)
    parser.add_argument("--mode", default="keyword", choices=["keyword", "hybrid", "semantic", "hybrid_rerank"])
    parser.add_argument("--label", required=True)
    parser.add_argument("--split", default="all", choices=["all", "dev", "holdout"])
    parser.add_argument("--questions", default=str(ROOT / "dataset" / "questions.jsonl"))
    parser.add_argument("--seeded", default=str(ROOT / "dataset" / "seeded_ids.json"))
    parser.add_argument("--out", default="")
    parser.add_argument("--top-k", type=int, default=5)
    args = parser.parse_args()

    seeded = json.loads(Path(args.seeded).read_text(encoding="utf-8"))
    mem_ids: dict[str, int] = seeded["memories"]
    id_to_key = {int(v): k for k, v in mem_ids.items()}
    contacts: dict[str, int] = seeded["contacts"]
    contact_by_key: dict[str, str] = seeded["contactByMemory"]
    expired_keys = set(seeded.get("expiredKeys", []))

    questions = [
        json.loads(line)
        for line in Path(args.questions).read_text(encoding="utf-8").splitlines()
        if line.strip()
    ]
    if args.split != "all":
        questions = [q for q in questions if q["split"] == args.split]

    session = requests.Session()
    # warmup
    session.get(f"{args.base_url}/search", params={"q": "火锅", "mode": args.mode}, timeout=30)

    rows: list[dict[str, Any]] = []
    latencies: list[float] = []
    recall5: list[float] = []
    mrr: list[float] = []
    no_answer_returns = 0
    no_answer_total = 0
    cross_hits = 0
    expired_hits = 0
    forbidden_hits = 0
    error_count = 0
    meta_samples: list[dict[str, Any]] = []

    for q in questions:
        params: dict[str, Any] = {"q": q["question"], "mode": args.mode}
        contact_name = q.get("contact") or ""
        if contact_name:
            params["contactId"] = contacts[contact_name]
        if q.get("context"):
            params["context"] = " ".join(q["context"])
        t0 = time.perf_counter()
        try:
            resp = session.get(f"{args.base_url}/search", params=params, timeout=60)
            elapsed_ms = (time.perf_counter() - t0) * 1000
            resp.raise_for_status()
            payload = resp.json()
        except Exception as exc:  # noqa: BLE001
            error_count += 1
            rows.append({"id": q["id"], "error": str(exc)})
            continue
        latencies.append(elapsed_ms)

        if isinstance(payload, list):
            results = payload
            meta: dict[str, Any] = {}
        else:
            results = payload.get("results", [])
            meta = {k: v for k, v in payload.items() if k != "results"}
            if meta and len(meta_samples) < 3:
                meta_samples.append(meta)

        top = results[: args.top_k]
        top_keys = [id_to_key.get(int(r["id"]), f"unknown:{r['id']}") for r in top]
        expected = list(q.get("expected", []))
        forbidden = set(q.get("forbidden", []))
        expected_ranks = {}
        for rank, key in enumerate(top_keys, start=1):
            if key in expected and key not in expected_ranks:
                expected_ranks[key] = rank
        row_cross = 0
        row_expired = 0
        row_forbidden = 0
        for key in top_keys:
            if key in expired_keys:
                row_expired += 1
            if key in forbidden:
                row_forbidden += 1
            if contact_name and key in contact_by_key and contact_by_key[key] != contact_name:
                row_cross += 1
        cross_hits += row_cross
        expired_hits += row_expired
        forbidden_hits += row_forbidden

        if q.get("should_answer"):
            covered = sum(1 for k in expected if k in expected_ranks)
            r5 = covered / len(expected) if expected else 1.0
            recall5.append(r5)
            mrr.append(1.0 / min(expected_ranks.values()) if expected_ranks else 0.0)
        else:
            no_answer_total += 1
            if results:
                no_answer_returns += 1

        rows.append({
            "id": q["id"],
            "split": q["split"],
            "category": q["category"],
            "contact": contact_name,
            "question": q["question"],
            "shouldAnswer": q.get("should_answer", True),
            "expected": expected,
            "topKeys": top_keys,
            "topIds": [r["id"] for r in top],
            "topScores": [round(float(r.get("score", 0)), 5) for r in top],
            "expectedRanks": expected_ranks,
            "recall5": (sum(1 for k in expected if k in expected_ranks) / len(expected)) if q.get("should_answer") and expected else None,
            "mrr": (1.0 / min(expected_ranks.values())) if q.get("should_answer") and expected_ranks else (0.0 if q.get("should_answer") and expected else None),
            "crossHits": row_cross,
            "expiredHits": row_expired,
            "forbiddenHits": row_forbidden,
            "latencyMs": round(elapsed_ms, 2),
            "resultCount": len(results),
        })

    def summarize(subset_questions: list[dict], subset_rows: list[dict]) -> dict[str, Any]:
        r5 = [r["recall5"] for r in subset_rows if r.get("recall5") is not None]
        mm = [r["mrr"] for r in subset_rows if r.get("mrr") is not None]
        lats = [r["latencyMs"] for r in subset_rows if "latencyMs" in r]
        return {
            "questions": len(subset_questions),
            "answerable": len(r5),
            "recall@5": round(statistics.fmean(r5), 4) if r5 else None,
            "mrr": round(statistics.fmean(mm), 4) if mm else None,
            "p95_latency_ms": round(percentile(lats, 0.95), 2) if lats else None,
            "mean_latency_ms": round(statistics.fmean(lats), 2) if lats else None,
        }

    by_split = {}
    for split in ("dev", "holdout"):
        idx = [i for i, q in enumerate(questions) if q["split"] == split]
        subset_rows = [rows[i] for i in idx if i < len(rows)]
        by_split[split] = summarize([questions[i] for i in idx], subset_rows)

    by_category: dict[str, Any] = {}
    for cat in sorted({q["category"] for q in questions}):
        idx = [i for i, q in enumerate(questions) if q["category"] == cat]
        by_category[cat] = summarize([questions[i] for i in idx], [rows[i] for i in idx])

    summary = {
        "label": args.label,
        "mode": args.mode,
        "split": args.split,
        "overall": summarize(questions, rows),
        "bySplit": by_split,
        "byCategory": by_category,
        "noAnswerQuestions": no_answer_total,
        "noAnswerWithAnyResult": no_answer_returns,
        "crossContactHitsInTop5": cross_hits,
        "expiredHitsInTop5": expired_hits,
        "forbiddenHitsInTop5": forbidden_hits,
        "apiErrors": error_count,
        "metaSamples": meta_samples,
        "timestamp": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
    }

    out_path = Path(args.out) if args.out else ROOT / "results" / f"{args.label}.json"
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps({"summary": summary, "rows": rows}, ensure_ascii=False, indent=2), encoding="utf-8")

    print(json.dumps(summary["overall"], ensure_ascii=False))
    print("holdout:", json.dumps(by_split["holdout"], ensure_ascii=False))
    print(
        f"cross={cross_hits} expired={expired_hits} forbidden={forbidden_hits} "
        f"no_answer_with_result={no_answer_returns}/{no_answer_total} errors={error_count}"
    )
    print(f"wrote {out_path}")


if __name__ == "__main__":
    main()

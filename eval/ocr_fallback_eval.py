"""Evaluate the offline Tesseract fallback on synthetic chat screenshots.

Requires a running backend with an unusable vision key (for example
LLM_API_KEY=dummy) so /import/screenshot/preview falls back to Tesseract.
Reads eval/results/ocr_samples/ground_truth.json and writes a JSON report.

    python eval/ocr_fallback_eval.py --base http://localhost:18080
"""

from __future__ import annotations

import argparse
import difflib
import json
import re
import time
from collections import Counter
from pathlib import Path

import requests

ROOT = Path(__file__).resolve().parent
SAMPLES = ROOT / "results" / "ocr_samples"
KEEP = re.compile(r"[\u4e00-\u9fffA-Za-z0-9]")


def normalize(text: str) -> str:
    return "".join(KEEP.findall(text or ""))


def char_recall(ocr: str, truth: str) -> float:
    want = Counter(normalize(truth))
    got = Counter(normalize(ocr))
    total = sum(want.values())
    if total == 0:
        return 1.0
    return sum(min(want[ch], got[ch]) for ch in want) / total


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", default="http://localhost:18080")
    parser.add_argument("--samples", default=str(SAMPLES))
    parser.add_argument("--out", default=str(ROOT / "results" / "ocr_fallback_eval.json"))
    args = parser.parse_args()

    samples = Path(args.samples)
    truth = json.loads((samples / "ground_truth.json").read_text(encoding="utf-8"))
    results = []
    for item in truth:
        path = samples / item["file"]
        started = time.perf_counter()
        with path.open("rb") as fh:
            resp = requests.post(
                args.base.rstrip("/") + "/api/v1/import/screenshot/preview",
                files={"image": (path.name, fh, "image/png")},
                timeout=60,
            )
        elapsed_ms = round((time.perf_counter() - started) * 1000, 1)
        resp.raise_for_status()
        body = resp.json()
        ocr_text = body.get("ocrText") or ""
        gt_text = item["full_text"]
        parsed_speakers = set(body.get("speakers") or [])
        gt_speakers = {s for s in item["speakers"] if s != "我"}
        speaker_hits = sorted(gt_speakers & parsed_speakers)
        entry = {
            "id": item["id"],
            "style": item["style"],
            "latency_ms": elapsed_ms,
            "engine": body.get("engine"),
            "line_count": body.get("lineCount"),
            "parsed_count": body.get("parsedCount"),
            "expected_messages": item["message_count"],
            "parse_ratio": round((body.get("parsedCount") or 0) / item["message_count"], 3),
            "needs_review": body.get("needsReview"),
            "has_self": body.get("hasSelf"),
            "expected_has_self": "我" in item["speakers"],
            "speakers_expected": sorted(gt_speakers),
            "speakers_detected": sorted(parsed_speakers),
            "speaker_hits": speaker_hits,
            "speaker_recall": round(len(speaker_hits) / len(gt_speakers), 3) if gt_speakers else None,
            "char_similarity": round(
                difflib.SequenceMatcher(None, normalize(ocr_text), normalize(gt_text)).ratio(), 3),
            "char_recall": round(char_recall(ocr_text, gt_text), 3),
            "warnings": body.get("warnings") or [],
            "ocr_text": ocr_text,
        }
        results.append(entry)
        print(
            f"{item['id']}: engine={entry['engine']} lines={entry['line_count']} "
            f"parsed={entry['parsed_count']}/{item['message_count']} "
            f"sim={entry['char_similarity']} recall={entry['char_recall']} "
            f"speakers={len(speaker_hits)}/{len(gt_speakers)} {elapsed_ms}ms"
        )

    def avg(key):
        vals = [r[key] for r in results if isinstance(r.get(key), (int, float))]
        return round(sum(vals) / len(vals), 3) if vals else None

    report = {
        "source": "synthetic_fictional_screenshots",
        "samples": len(results),
        "summary": {
            "avg_char_similarity": avg("char_similarity"),
            "avg_char_recall": avg("char_recall"),
            "avg_parse_ratio": avg("parse_ratio"),
            "needs_review_count": sum(1 for r in results if r["needs_review"]),
            "has_self_correct": sum(1 for r in results if r["has_self"] == r["expected_has_self"]),
            "speaker_recovered_samples": sum(1 for r in results if r["speaker_hits"]),
            "all_used_tesseract": all(r["engine"] == "tesseract" for r in results),
        },
        "results": results,
    }
    Path(args.out).parent.mkdir(parents=True, exist_ok=True)
    Path(args.out).write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print("summary:", json.dumps(report["summary"], ensure_ascii=False))


if __name__ == "__main__":
    main()

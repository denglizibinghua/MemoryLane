"""M3 follow-up: repeat exact vs HNSW / IVFFlat on real encoder embeddings.

The original M3 benchmark used isotropic random 512-d vectors (pessimistic for ANN).
This script builds a memory-like Chinese corpus, embeds it (plus the annotated
questions) with the local BGE-small-zh-v1.5 server, and runs the same index
comparison in a dedicated *_bench database.

For scales larger than the unique sentence pool, the remaining rows are resampled
from the real embedding pool with small Gaussian perturbation and re-normalized.
That models near-duplicate/paraphrased memories rather than independent isotropic
vectors; results are stored in eval/results/m3_real_vector_ann.json.

Example (local embed server must be running):
  python eval/local_embed_server.py --model-dir C:/Users/<you>/.memorylane/models/bge-small-zh-v1.5 --port 8099
  python eval/real_vector_ann_eval.py --embed-base http://127.0.0.1:8099 --scales 1000,10000,100000 --queries 40
"""

from __future__ import annotations

import argparse
import json
import random
import sys
import time
from pathlib import Path

import numpy as np
import psycopg2
import requests

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))
import bench_vector_index as bench  # noqa: E402


FOODS = ["火锅", "清汤锅", "麻辣烫", "香菜", "海鲜", "芒果", "榴莲", "咖啡", "奶茶", "烧烤",
         "日料", "川菜", "甜点", "螺蛳粉", "牛肉面", "巧克力", "抹茶", "酸奶", "小龙虾", "豆浆"]
DRINKS = ["冰美式", "热拿铁", "桂花乌龙", "柠檬茶", "气泡水", "热可可", "杨枝甘露", "普洱"]
PLACES = ["青岛", "上海", "北京", "杭州", "成都", "厦门", "南京", "苏州", "武汉", "西安",
          "崂山", "西湖", "外滩", "故宫", "洱海", "鼓浪屿", "中山公园", "图书馆"]
JOBS = ["产品经理", "程序员", "老师", "医生", "设计师", "记者", "研究员", "会计", "摄影师", "运营"]
COMPANIES = ["海星科技", "青禾设计", "远山教育", "云帆医疗", "星河传媒", "晨光研究院", "松果工作室"]
ACTIVITIES = ["看电影", "爬山", "逛展", "喝咖啡", "吃火锅", "散步", "打羽毛球", "看海", "拍照",
              "逛书店", "听音乐会", "骑行", "野餐", "做手工"]
TASKS = ["带咖啡", "拿快递", "买药", "订餐厅", "修电脑", "帮忙搬家", "带伞", "借书", "取票"]
DATES = ["明天下午", "周六上午", "周日下午", "下周三晚上", "12月25日晚上", "月底", "元旦假期",
         "周五下班后", "后天中午", "12月31日晚上"]
NAMES = ["苏晚晴", "陆子昂", "沈听澜", "顾南乔", "林知夏", "周予安", "江晚舟", "程亦然",
         "许星野", "唐栖迟", "宋南乔", "季川", "时雨", "夏柚", "陈默", "白露"]
ADJS = ["亲近", "一般", "有点紧张", "很信任", "偶尔联系", "无话不谈"]
STYLES = ["直接利落", "温柔细腻", "幽默爱开玩笑", "慢热", "简短", "喜欢发表情"]
GOALS = ["考研", "换工作", "搬家", "学游泳", "准备旅行", "考驾照", "写论文", "学做饭"]


def build_corpus_texts(limit: int, seed: int) -> list[str]:
    dataset = json.loads((ROOT / "dataset" / "memories.json").read_text(encoding="utf-8"))
    texts: list[str] = []
    for m in dataset.get("memories", []):
        content = (m.get("content") or "").strip()
        if content:
            texts.append(content)

    rng = random.Random(seed)
    seen = set(texts)
    templates = [
        lambda: f"{rng.choice(NAMES)}喜欢吃{rng.choice(FOODS)}，但是{rng.choice(FOODS)}不太行。",
        lambda: f"{rng.choice(NAMES)}平时喜欢喝{rng.choice(DRINKS)}，不太爱喝{rng.choice(DRINKS)}。",
        lambda: f"{rng.choice(NAMES)}和我在{rng.choice(DATES)}约好一起去{rng.choice(ACTIVITIES)}。",
        lambda: f"{rng.choice(NAMES)}答应{rng.choice(DATES)}帮我{rng.choice(TASKS)}。",
        lambda: f"{rng.choice(NAMES)}现在住在{rng.choice(PLACES)}，在{rng.choice(COMPANIES)}做{rng.choice(JOBS)}。",
        lambda: f"{rng.choice(NAMES)}的老家在{rng.choice(PLACES)}，后来搬到了{rng.choice(PLACES)}。",
        lambda: f"{rng.choice(NAMES)}在{rng.choice(PLACES)}的{rng.choice(COMPANIES)}上班，岗位是{rng.choice(JOBS)}。",
        lambda: f"{rng.choice(DATES)}{rng.choice(NAMES)}去了{rng.choice(PLACES)}{rng.choice(ACTIVITIES)}。",
        lambda: f"{rng.choice(NAMES)}上周在{rng.choice(PLACES)}买了{rng.choice(FOODS)}，说味道不错。",
        lambda: f"{rng.choice(NAMES)}最近和{rng.choice(NAMES)}走得很近，关系{ rng.choice(ADJS) }。",
        lambda: f"{rng.choice(NAMES)}说话风格{rng.choice(STYLES)}，回复通常很{rng.choice(STYLES)}。",
        lambda: f"{rng.choice(NAMES)}最近在准备{rng.choice(GOALS)}，压力有点大。",
        lambda: f"{rng.choice(NAMES)}说过自己不吃{rng.choice(FOODS)}，但是可以接受{rng.choice(FOODS)}。",
        lambda: f"{rng.choice(NAMES)}希望{rng.choice(DATES)}去{rng.choice(PLACES)}找{rng.choice(NAMES)}一起{rng.choice(ACTIVITIES)}。",
        lambda: f"{rng.choice(NAMES)}生日在{rng.choice(['三月', '五月', '七月', '九月', '十一月', '十二月'])}，喜欢{rng.choice(FOODS)}和{rng.choice(DRINKS)}。",
        lambda: f"{rng.choice(NAMES)}不太喜欢{rng.choice(ACTIVITIES)}，更愿意去{rng.choice(PLACES)}{rng.choice(ACTIVITIES)}。",
        lambda: f"{rng.choice(NAMES)}最近换到了{rng.choice(PLACES)}的新住处，离{rng.choice(COMPANIES)}不远。",
        lambda: f"{rng.choice(NAMES)}提醒我记得{rng.choice(DATES)}帮她{rng.choice(TASKS)}。",
    ]
    attempts = 0
    while len(texts) < limit and attempts < limit * 80:
        attempts += 1
        sentence = rng.choice(templates)().replace(" ，", "，").replace(" 。", "。")
        if sentence not in seen:
            seen.add(sentence)
            texts.append(sentence)
    return texts[:limit]


def embed_texts(base_url: str, model: str, texts: list[str], batch_size: int = 32) -> np.ndarray:
    url = base_url.rstrip("/") + "/v1/embeddings"
    vectors: list[list[float]] = []
    started = time.perf_counter()
    for start in range(0, len(texts), batch_size):
        batch = texts[start:start + batch_size]
        resp = requests.post(url, json={"model": model, "input": batch}, timeout=120)
        resp.raise_for_status()
        data = sorted(resp.json()["data"], key=lambda x: x["index"])
        vectors.extend(item["embedding"] for item in data)
        if (start // batch_size + 1) % 8 == 0 or start + batch_size >= len(texts):
            print(f"embedded {min(start + batch_size, len(texts))}/{len(texts)}", flush=True)
    arr = np.asarray(vectors, dtype=np.float32)
    norms = np.linalg.norm(arr, axis=1, keepdims=True)
    arr = arr / np.maximum(norms, 1e-12)
    print(f"embedded {len(texts)} texts in {time.perf_counter() - started:.1f}s (dim={arr.shape[1]})",
          flush=True)
    return arr.astype(np.float32)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--embed-base", default="http://127.0.0.1:8099")
    parser.add_argument("--model", default="bge-small-zh-v1.5")
    parser.add_argument("--pool-size", type=int, default=600)
    parser.add_argument("--scales", default="1000,10000,100000")
    parser.add_argument("--queries", type=int, default=40)
    parser.add_argument("--seed", type=int, default=20261219)
    parser.add_argument("--admin-dsn",
                        default="postgresql://postgres:postgres@localhost:5432/postgres")
    parser.add_argument("--dbname", default="memorylane_bench")
    parser.add_argument("--out", default=str(ROOT / "results" / "m3_real_vector_ann.json"))
    args = parser.parse_args()
    if not args.dbname.endswith("_bench"):
        raise SystemExit("dbname must end with _bench")

    corpus_texts = build_corpus_texts(args.pool_size, args.seed)
    corpus_vectors = embed_texts(args.embed_base, args.model, corpus_texts)
    questions_path = ROOT / "dataset" / "questions.jsonl"
    question_texts: list[str] = []
    for line in questions_path.read_text(encoding="utf-8").splitlines():
        if line.strip():
            question_texts.append(json.loads(line)["question"])
    query_vectors = embed_texts(args.embed_base, args.model, question_texts)

    bench.ensure_database(args.admin_dsn, args.dbname)
    dsn = args.admin_dsn.rsplit("/", 1)[0] + "/" + args.dbname
    conn = psycopg2.connect(dsn)
    conn.autocommit = True
    cur = conn.cursor()
    results: list[dict] = []
    scales = [int(x) for x in args.scales.split(",") if x.strip()]
    for n in scales:
        results.append(bench.bench_scale(
            cur, n, args.seed, args.queries,
            real_vectors=corpus_vectors, real_queries=query_vectors))
        Path(args.out).parent.mkdir(parents=True, exist_ok=True)
        payload = {
            "source": "real_local_bge_embeddings",
            "embedding_base": args.embed_base,
            "embedding_model": args.model,
            "embedding_dim": int(corpus_vectors.shape[1]),
            "unique_corpus_texts": len(corpus_texts),
            "question_pool": len(question_texts),
            "queries_per_scale": args.queries,
            "note": "Above pool size rows are resampled real vectors with sigma=0.03 noise; queries are real question embeddings.",
            "scales": results,
        }
        Path(args.out).write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"[{n}] wrote partial results to {args.out}", flush=True)
    cur.close()
    conn.close()


if __name__ == "__main__":
    main()

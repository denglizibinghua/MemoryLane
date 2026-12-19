"""M3: compare exact vector search with HNSW / IVFFlat on synthetic memories.

Uses a dedicated database (default: memorylane_bench, name must end with `_bench`).
For each scale N it measures:
  * exact cosine-distance top-10 (no index) as reference
  * HNSW (ef_search 40 / 100, plus iterative scan with filter)
  * IVFFlat (lists=sqrt(N), probes 1 / 10)
  * scopes: global, a small-memory contact, a large-memory contact
  * index build time, index size, P95 latency, returned row count, overlap@10 vs exact
  * EXPLAIN (ANALYZE, BUFFERS) samples for direct distance ordering and the old
    expression-score ordering

Requires numpy + psycopg2. Example:
  python eval/bench_vector_index.py --scales 1000,10000 --queries 20
"""

from __future__ import annotations

import argparse
import io
import json
import math
import statistics
import time
from pathlib import Path

import numpy as np
import psycopg2
import psycopg2.extras
from psycopg2 import sql

ROOT = Path(__file__).resolve().parent
DIM = 512
SMALL_CONTACT = 11
LARGE_CONTACT = 12
OTHER_CONTACT = 13


def percentile(values: list[float], p: float) -> float:
    if not values:
        return 0.0
    vals = sorted(values)
    k = (len(vals) - 1) * p
    f = int(k)
    c = min(f + 1, len(vals) - 1)
    return vals[f] + (vals[c] - vals[f]) * (k - f)


def ensure_database(admin_dsn: str, dbname: str) -> None:
    if not dbname.endswith("_bench"):
        raise SystemExit(f"refusing non-bench database name: {dbname}")
    conn = psycopg2.connect(admin_dsn)
    conn.autocommit = True
    cur = conn.cursor()
    cur.execute("SELECT 1 FROM pg_database WHERE datname = %s", (dbname,))
    if cur.fetchone() is None:
        cur.execute(sql.SQL("CREATE DATABASE {}").format(sql.Identifier(dbname)))
    cur.close()
    conn.close()
    # make sure pgvector exists in the bench database (needs superuser)
    conn = psycopg2.connect(admin_dsn.rsplit("/", 1)[0] + "/" + dbname)
    conn.autocommit = True
    cur = conn.cursor()
    try:
        cur.execute("CREATE EXTENSION IF NOT EXISTS vector")
    except Exception as e:  # noqa: BLE001
        raise SystemExit(f"cannot create pgvector extension in {dbname}: {e}")
    cur.close()
    conn.close()


def vec_literal(vec: np.ndarray) -> str:
    return "[" + ",".join(f"{float(x):.6f}" for x in vec) + "]"


def generate_vectors(n: int, seed: int) -> np.ndarray:
    rng = np.random.default_rng(seed)
    v = rng.standard_normal(size=(n, DIM), dtype=np.float32)
    norms = np.linalg.norm(v, axis=1, keepdims=True)
    norms = np.maximum(norms, 1e-12)
    return (v / norms).astype(np.float32)


def build_real_corpus(pool: np.ndarray, n: int, rng: np.random.Generator,
                      noise_sigma: float = 0.03) -> np.ndarray:
    """Reuse a pool of real embeddings, adding near-neighbour perturbations when n > pool."""
    pool = np.asarray(pool, dtype=np.float32)
    if pool.ndim != 2 or len(pool) == 0:
        raise ValueError("real embedding pool must be a non-empty 2-D array")
    if n <= len(pool):
        idx = rng.choice(len(pool), size=n, replace=False)
        out = pool[idx].copy()
    else:
        remaining = n - len(pool)
        picks = rng.choice(len(pool), size=remaining, replace=True)
        noise = rng.standard_normal((remaining, pool.shape[1])).astype(np.float32)
        extra = pool[picks] + noise_sigma * noise
        out = np.vstack([pool, extra]).astype(np.float32)
        idx = rng.permutation(len(out))
        out = out[idx]
    norms = np.linalg.norm(out, axis=1, keepdims=True)
    norms = np.maximum(norms, 1e-12)
    return (out / norms).astype(np.float32)


def sample_real_queries(pool: np.ndarray, num_queries: int,
                        rng: np.random.Generator) -> np.ndarray:
    pool = np.asarray(pool, dtype=np.float32)
    if pool.ndim != 2 or len(pool) == 0:
        raise ValueError("real query pool must be a non-empty 2-D array")
    replace = len(pool) < num_queries
    idx = rng.choice(len(pool), size=num_queries, replace=replace)
    out = pool[idx].copy()
    norms = np.linalg.norm(out, axis=1, keepdims=True)
    norms = np.maximum(norms, 1e-12)
    return (out / norms).astype(np.float32)


def assign_contacts(n: int, rng: np.random.Generator) -> np.ndarray:
    small = max(20, n // 50)
    large = n // 2
    other = n - small - large
    contacts = np.concatenate([
        np.full(small, SMALL_CONTACT, dtype=np.int32),
        np.full(large, LARGE_CONTACT, dtype=np.int32),
        np.full(other, OTHER_CONTACT, dtype=np.int32),
    ])
    rng.shuffle(contacts)
    return contacts


def insert_rows(cur, vectors: np.ndarray, contacts: np.ndarray, batch: int = 500) -> None:
    sql_insert = "INSERT INTO bench_memories (contact_id, valid_until, embedding_model, embedding_dim, embedding) VALUES %s"
    for start in range(0, len(vectors), batch):
        chunk = vectors[start:start + batch]
        cchunk = contacts[start:start + batch]
        rows = [
            (int(cchunk[i]), None, "bench:dim512", DIM, vec_literal(chunk[i]))
            for i in range(len(chunk))
        ]
        psycopg2.extras.execute_values(cur, sql_insert, rows, page_size=200)


def timed_query(cur, sql_text: str, params: tuple) -> tuple[list[int], float]:
    t0 = time.perf_counter()
    cur.execute(sql_text, params)
    rows = cur.fetchall()
    ms = (time.perf_counter() - t0) * 1000
    return [r[0] for r in rows], ms


def run_queries(cur, queries: np.ndarray, scope_contact: int | None) -> dict:
    # warmup
    if scope_contact is None:
        base_sql = """SELECT id FROM bench_memories
                      WHERE valid_until IS NULL
                      ORDER BY embedding <=> %s::vector LIMIT 10"""
        warm_params = (vec_literal(queries[0]),)
    else:
        base_sql = """SELECT id FROM bench_memories
                      WHERE valid_until IS NULL AND contact_id = %s
                      ORDER BY embedding <=> %s::vector LIMIT 10"""
        warm_params = (scope_contact, vec_literal(queries[0]))
    cur.execute(base_sql, warm_params)
    cur.fetchall()

    all_ids: list[list[int]] = []
    latencies: list[float] = []
    counts: list[int] = []
    for q in queries:
        if scope_contact is None:
            ids, ms = timed_query(cur, base_sql, (vec_literal(q),))
        else:
            ids, ms = timed_query(cur, base_sql, (scope_contact, vec_literal(q)))
        all_ids.append(ids)
        latencies.append(ms)
        counts.append(len(ids))
    return {
        "ids": all_ids,
        "latencies": latencies,
        "returned": counts,
    }


def summarize_run(run: dict, exact_ids: list[list[int]]) -> dict:
    overlaps = []
    for got, ref in zip(run["ids"], exact_ids):
        if not ref:
            continue
        overlaps.append(len(set(got) & set(ref)) / len(ref))
    return {
        "p50_ms": round(percentile(run["latencies"], 0.50), 2),
        "p95_ms": round(percentile(run["latencies"], 0.95), 2),
        "mean_ms": round(statistics.fmean(run["latencies"]), 2),
        "returned_avg": round(statistics.fmean(run["returned"]), 2),
        "returned_min": min(run["returned"]) if run["returned"] else 0,
        "overlap@10": round(statistics.fmean(overlaps), 3) if overlaps else None,
    }


def explain_text(cur, sql_text: str, params: tuple) -> list[str]:
    cur.execute("EXPLAIN (ANALYZE, BUFFERS) " + sql_text, params)
    return [r[0] for r in cur.fetchall()]


def bench_scale(cur, n: int, seed: int, num_queries: int,
                real_vectors: np.ndarray | None = None,
                real_queries: np.ndarray | None = None) -> dict:
    conn = cur.connection
    conn.autocommit = False
    print(f"[{n}] preparing data ...", flush=True)
    rng = np.random.default_rng(seed + n)
    if real_vectors is not None:
        vectors = build_real_corpus(real_vectors, n, rng)
        corpus_source = "real_embedding_pool_with_perturbation"
    else:
        vectors = generate_vectors(n, seed + n)
        corpus_source = "synthetic_random"
    contacts = assign_contacts(n, rng)
    if real_queries is not None and len(real_queries) > 0:
        queries = sample_real_queries(real_queries, num_queries, rng)
        query_source = "real_embedding_questions"
    else:
        # queries: half random, half slightly perturbed real vectors (valid rows)
        half = num_queries // 2
        random_q = generate_vectors(half, seed + 777 + n)
        idx = rng.choice(n, size=num_queries - half, replace=False)
        perturbed = vectors[idx] + 0.15 * rng.standard_normal((num_queries - half, DIM)).astype(np.float32)
        perturbed = perturbed / np.maximum(np.linalg.norm(perturbed, axis=1, keepdims=True), 1e-12)
        queries = np.vstack([random_q, perturbed.astype(np.float32)])
        query_source = "synthetic_random_and_perturbed"

    cur.execute("DROP TABLE IF EXISTS bench_memories")
    cur.execute(f"""
        CREATE TABLE bench_memories (
            id BIGSERIAL PRIMARY KEY,
            contact_id INT NOT NULL,
            valid_until TIMESTAMPTZ,
            embedding_model VARCHAR(160),
            embedding_dim INT,
            embedding vector({DIM})
        )
    """)
    t0 = time.perf_counter()
    insert_rows(cur, vectors, contacts)
    conn.commit()
    insert_seconds = time.perf_counter() - t0
    cur.execute("ANALYZE bench_memories")
    cur.execute("SELECT pg_size_pretty(pg_total_relation_size('bench_memories'))")
    table_size = cur.fetchone()[0]
    print(f"[{n}] inserted {n} rows in {insert_seconds:.1f}s (table {table_size})", flush=True)

    scopes = [
        ("global", None),
        ("small_contact", SMALL_CONTACT),
        ("large_contact", LARGE_CONTACT),
    ]
    result: dict = {
        "n": n,
        "dim": DIM,
        "queries": num_queries,
        "corpus_source": corpus_source,
        "query_source": query_source,
        "real_corpus_pool": int(len(real_vectors)) if real_vectors is not None else None,
        "real_query_pool": int(len(real_queries)) if real_queries is not None else None,
        "perturbation_sigma": 0.03 if real_vectors is not None and n > len(real_vectors) else None,
        "small_contact_rows": int((contacts == SMALL_CONTACT).sum()),
        "large_contact_rows": int((contacts == LARGE_CONTACT).sum()),
        "insert_seconds": round(insert_seconds, 2),
        "table_size": table_size,
        "configs": {},
    }

    # 1) exact reference (no vector index)
    exact_runs = {}
    for scope, cid in scopes:
        exact_runs[scope] = run_queries(cur, queries, cid)
        result["configs"].setdefault("exact", {})[scope] = summarize_run(exact_runs[scope], exact_runs[scope]["ids"])

    # sample EXPLAIN for exact
    q0 = vec_literal(queries[0])
    result["explain_exact_global"] = explain_text(
        cur,
        "SELECT id FROM bench_memories WHERE valid_until IS NULL ORDER BY embedding <=> %s::vector LIMIT 10",
        (q0,),
    )

    # 2) HNSW
    cur.execute("SET maintenance_work_mem = '512MB'")
    t0 = time.perf_counter()
    cur.execute("""
        CREATE INDEX idx_bench_hnsw ON bench_memories
        USING hnsw (embedding vector_cosine_ops) WITH (m = 16, ef_construction = 64)
        WHERE valid_until IS NULL
    """)
    hnsw_build = time.perf_counter() - t0
    cur.execute("ANALYZE bench_memories")
    cur.execute("SELECT pg_size_pretty(pg_relation_size('idx_bench_hnsw'))")
    hnsw_size = cur.fetchone()[0]
    result["hnsw"] = {"build_seconds": round(hnsw_build, 2), "index_size": hnsw_size}
    print(f"[{n}] HNSW built in {hnsw_build:.1f}s ({hnsw_size})", flush=True)
    for ef in (40, 100, 200, 400):
        cur.execute(f"SET hnsw.ef_search = {ef}")
        cur.execute("SET hnsw.iterative_scan = off")
        for scope, cid in scopes:
            run = run_queries(cur, queries, cid)
            key = f"hnsw_ef{ef}"
            result["configs"].setdefault(key, {})[scope] = summarize_run(run, exact_runs[scope]["ids"])
    cur.execute("SET hnsw.ef_search = 100")
    cur.execute("SET hnsw.iterative_scan = relaxed_order")
    for scope, cid in scopes:
        run = run_queries(cur, queries, cid)
        result["configs"].setdefault("hnsw_ef100_iterative", {})[scope] = summarize_run(
            run, exact_runs[scope]["ids"])
    cur.execute("SET hnsw.ef_search = 100")
    cur.execute("SET hnsw.iterative_scan = off")
    result["explain_hnsw_global"] = explain_text(
        cur,
        "SELECT id FROM bench_memories WHERE valid_until IS NULL ORDER BY embedding <=> %s::vector LIMIT 10",
        (q0,),
    )
    result["explain_hnsw_large_contact"] = explain_text(
        cur,
        "SELECT id FROM bench_memories WHERE valid_until IS NULL AND contact_id = %s ORDER BY embedding <=> %s::vector LIMIT 10",
        (LARGE_CONTACT, q0),
    )
    # old expression-score ordering vs direct operator
    result["explain_old_score_ordering"] = explain_text(
        cur,
        "SELECT id FROM bench_memories WHERE valid_until IS NULL ORDER BY (1 - (embedding <=> %s::vector)) DESC LIMIT 10",
        (q0,),
    )
    cur.execute("DROP INDEX idx_bench_hnsw")

    # 3) IVFFlat
    lists = max(1, int(round(math.sqrt(n))))
    t0 = time.perf_counter()
    cur.execute(f"""
        CREATE INDEX idx_bench_ivf ON bench_memories
        USING ivfflat (embedding vector_cosine_ops) WITH (lists = {lists})
        WHERE valid_until IS NULL
    """)
    ivf_build = time.perf_counter() - t0
    cur.execute("ANALYZE bench_memories")
    cur.execute("SELECT pg_size_pretty(pg_relation_size('idx_bench_ivf'))")
    ivf_size = cur.fetchone()[0]
    result["ivfflat"] = {"lists": lists, "build_seconds": round(ivf_build, 2), "index_size": ivf_size}
    print(f"[{n}] IVFFlat(lists={lists}) built in {ivf_build:.1f}s ({ivf_size})", flush=True)
    for probes in (1, 10, 30):
        cur.execute(f"SET ivfflat.probes = {probes}")
        for scope, cid in scopes:
            run = run_queries(cur, queries, cid)
            key = f"ivfflat_probes{probes}"
            result["configs"].setdefault(key, {})[scope] = summarize_run(run, exact_runs[scope]["ids"])
    cur.execute("SET ivfflat.probes = 10")
    result["explain_ivfflat_global"] = explain_text(
        cur,
        "SELECT id FROM bench_memories WHERE valid_until IS NULL ORDER BY embedding <=> %s::vector LIMIT 10",
        (q0,),
    )
    cur.execute("DROP INDEX idx_bench_ivf")
    cur.execute("DROP TABLE bench_memories")
    conn.commit()
    return result


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--scales", default="1000,10000,100000")
    parser.add_argument("--queries", type=int, default=20)
    parser.add_argument("--seed", type=int, default=20261219)
    parser.add_argument("--admin-dsn", default="postgresql://postgres:postgres@localhost:5432/postgres")
    parser.add_argument("--dbname", default="memorylane_bench")
    parser.add_argument("--out", default=str(ROOT / "results" / "m3_index_bench.json"))
    args = parser.parse_args()
    if not args.dbname.endswith("_bench"):
        raise SystemExit("dbname must end with _bench")
    ensure_database(args.admin_dsn, args.dbname)
    dsn = args.admin_dsn.rsplit("/", 1)[0] + "/" + args.dbname
    conn = psycopg2.connect(dsn)
    conn.autocommit = True
    cur = conn.cursor()
    scales = [int(x) for x in args.scales.split(",") if x.strip()]
    results = []
    for n in scales:
        results.append(bench_scale(cur, n, args.seed, args.queries))
        Path(args.out).parent.mkdir(parents=True, exist_ok=True)
        Path(args.out).write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"[{n}] wrote partial results to {args.out}", flush=True)
    cur.close()
    conn.close()


if __name__ == "__main__":
    main()

"""Seed the isolated evaluation database with fictional contacts, messages and memories.

Usage:
    python eval/seed_fixed.py
    python eval/seed_fixed.py --dsn postgresql://memorylane:memorylane123@localhost:5432/memorylane_eval

Safety: refuses to run against any database whose name does not end with "_eval".
This script deletes existing messages/conversations/memories/contacts in that database.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path

import psycopg2

ROOT = Path(__file__).resolve().parent
DEFAULT_DSN = os.environ.get(
    "EVAL_DATABASE_URL",
    "postgresql://memorylane:memorylane123@localhost:5432/memorylane_eval",
)


def sha256(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--dsn", default=DEFAULT_DSN)
    parser.add_argument("--dataset", default=str(ROOT / "dataset" / "memories.json"))
    args = parser.parse_args()

    conn = psycopg2.connect(args.dsn)
    conn.autocommit = False
    cur = conn.cursor()
    cur.execute("SELECT current_database()")
    dbname = cur.fetchone()[0]
    if not dbname.endswith("_eval"):
        raise SystemExit(f"Refusing to seed non-eval database: {dbname}")

    data = json.loads(Path(args.dataset).read_text(encoding="utf-8"))
    cur.execute("TRUNCATE reminders, messages, conversations, memories, contacts RESTART IDENTITY CASCADE")

    contact_ids: dict[str, int] = {}
    conv_ids: dict[str, int] = {}
    for contact in data["contacts"]:
        cur.execute(
            "INSERT INTO contacts (name, platform, profile) VALUES (%s, %s, %s::jsonb) RETURNING id",
            (contact["name"], contact["platform"], json.dumps({"fictional": True}, ensure_ascii=False)),
        )
        contact_ids[contact["name"]] = cur.fetchone()[0]

    memory_ids: dict[str, int] = {}
    expired_keys: list[str] = []
    per_contact_first_last: dict[str, list[str | None]] = {}

    for mem in data["memories"]:
        name = mem["contact"]
        cid = contact_ids[name]
        if name not in conv_ids:
            cur.execute(
                "INSERT INTO conversations (contact_id, platform) VALUES (%s, %s) RETURNING id",
                (cid, _platform(data, name)),
            )
            conv_ids[name] = cur.fetchone()[0]
        conv_id = conv_ids[name]

        source_msg_ids: list[int] = []
        for msg in mem["messages"]:
            h = sha256(f"{msg['speaker']}|{msg['content']}")
            cur.execute("SELECT id FROM messages WHERE conversation_id = %s AND content_hash = %s", (conv_id, h))
            row = cur.fetchone()
            if row:
                mid = row[0]
            else:
                cur.execute(
                    """INSERT INTO messages (conversation_id, speaker, content, raw_time, content_hash, importance)
                       VALUES (%s, %s, %s, %s, %s, 3) RETURNING id""",
                    (conv_id, msg["speaker"], msg["content"], msg["rawTime"], h),
                )
                mid = cur.fetchone()[0]
            source_msg_ids.append(mid)
            first_last = per_contact_first_last.setdefault(name, [None, None])
            t = msg["rawTime"]
            if first_last[0] is None or t < first_last[0]:
                first_last[0] = t
            if first_last[1] is None or t > first_last[1]:
                first_last[1] = t

        cur.execute(
            """INSERT INTO memories
               (contact_id, category, content, confidence, source_msg_ids, valid_from, valid_until)
               VALUES (%s, %s::memory_category, %s, %s, %s, %s, %s) RETURNING id""",
            (
                cid,
                mem["category"],
                mem["content"],
                mem["confidence"],
                source_msg_ids,
                mem["validFrom"],
                mem["validUntil"],
            ),
        )
        mem_id = cur.fetchone()[0]
        memory_ids[mem["key"]] = mem_id
        if mem.get("validUntil"):
            expired_keys.append(mem["key"])

    for name, conv_id in conv_ids.items():
        cur.execute("SELECT count(*), min(raw_time), max(raw_time) FROM messages WHERE conversation_id = %s", (conv_id,))
        count, first_at, last_at = cur.fetchone()
        cur.execute(
            "UPDATE conversations SET message_count = %s, first_msg_at = %s, last_msg_at = %s WHERE id = %s",
            (count, first_at, last_at, conv_id),
        )

    conn.commit()
    cur.close()
    conn.close()

    out = {
        "database": dbname,
        "as_of": data["as_of"],
        "contacts": contact_ids,
        "memories": memory_ids,
        "expiredKeys": expired_keys,
        "contactByMemory": {m["key"]: m["contact"] for m in data["memories"]},
        "contentByMemory": {m["key"]: m["content"] for m in data["memories"]},
    }
    target = ROOT / "dataset" / "seeded_ids.json"
    target.write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"Seeded {len(contact_ids)} contacts, {len(memory_ids)} memories ({len(expired_keys)} expired) into {dbname}")
    print(f"Wrote {target}")


def _platform(data: dict, name: str) -> str:
    for c in data["contacts"]:
        if c["name"] == name:
            return c["platform"]
    return "other"


if __name__ == "__main__":
    main()

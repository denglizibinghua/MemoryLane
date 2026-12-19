"""Local OpenAI-compatible embedding server for offline evaluation.

This is a development / evaluation helper, not part of the production runtime.
It wraps a local ONNX BGE-small-zh-v1.5 model and exposes:

    POST /v1/embeddings   {"model": "...", "input": "..." | ["...", ...]}
    GET  /health

Point the backend's embedding provider at this server by selecting the
OpenAI-compatible provider with apiBase=http://localhost:8099 and an embedding
model name such as "bge-small-zh-v1.5".

Example:
    python eval/local_embed_server.py --model-dir C:/Users/dlzbi/.memorylane/models/bge-small-zh-v1.5 --port 8099
"""

from __future__ import annotations

import argparse
import os
import time
from typing import List, Union

import numpy as np
import onnxruntime as ort
from fastapi import FastAPI
from pydantic import BaseModel
from tokenizers import Tokenizer


class EmbeddingRequest(BaseModel):
    model: str = "bge-small-zh-v1.5"
    input: Union[str, List[str]]


def load_components(model_dir: str):
    onnx_path = os.path.join(model_dir, "onnx_model.onnx")
    if not os.path.exists(onnx_path):
        onnx_path = os.path.join(model_dir, "onnx", "model.onnx")
    if not os.path.exists(onnx_path):
        raise FileNotFoundError(f"ONNX model not found under {model_dir}")
    tokenizer = Tokenizer.from_file(os.path.join(model_dir, "tokenizer.json"))
    tokenizer.enable_truncation(max_length=512)
    tokenizer.enable_padding(pad_id=0, pad_token="[PAD]")
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = min(4, os.cpu_count() or 1)
    session = ort.InferenceSession(onnx_path, sess_options=opts, providers=["CPUExecutionProvider"])
    return tokenizer, session


def embed_texts(tokenizer: Tokenizer, session: ort.InferenceSession, texts: List[str]) -> List[List[float]]:
    encodings = tokenizer.encode_batch(texts)
    input_ids = np.array([e.ids for e in encodings], dtype=np.int64)
    attention_mask = np.array([e.attention_mask for e in encodings], dtype=np.int64)
    feeds = {}
    for inp in session.get_inputs():
        if inp.name == "input_ids":
            feeds[inp.name] = input_ids
        elif inp.name == "attention_mask":
            feeds[inp.name] = attention_mask
        elif inp.name == "token_type_ids":
            feeds[inp.name] = np.zeros_like(input_ids)
    outputs = session.run(None, feeds)
    hidden = outputs[0]
    cls = hidden[:, 0, :].astype(np.float32)
    norms = np.linalg.norm(cls, axis=1, keepdims=True)
    norms = np.maximum(norms, 1e-12)
    normalized = cls / norms
    return normalized.tolist()


def create_app(model_dir: str, dim: int) -> FastAPI:
    tokenizer, session = load_components(model_dir)
    app = FastAPI(title="MemoryLane local embedding server")

    @app.get("/health")
    def health():
        return {"status": "ok", "dim": dim, "model_dir": model_dir}

    @app.post("/v1/embeddings")
    def embeddings(req: EmbeddingRequest):
        texts = [req.input] if isinstance(req.input, str) else list(req.input)
        if not texts:
            texts = [""]
        vectors = embed_texts(tokenizer, session, texts)
        tokens = sum(len(t) for t in texts)
        return {
            "object": "list",
            "model": req.model,
            "data": [
                {"object": "embedding", "index": i, "embedding": vec}
                for i, vec in enumerate(vectors)
            ],
            "usage": {"prompt_tokens": tokens, "total_tokens": tokens},
        }

    return app


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--model-dir", default=os.environ.get("BGE_MODEL_DIR", "eval/models/bge-small-zh-v1.5"))
    parser.add_argument("--port", type=int, default=8099)
    parser.add_argument("--host", default="127.0.0.1")
    args = parser.parse_args()
    app = create_app(args.model_dir, 512)
    import uvicorn
    uvicorn.run(app, host=args.host, port=args.port, log_level="warning")


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Local FastEmbed cross-encoder reranker with a Jina/Cohere-style HTTP API.

This is a real local reranker (ONNX cross-encoder), not a heuristic. It exposes:
  GET  /health
  POST /v1/rerank  {model?, query, documents[], top_n?}
  -> {"results": [{"index": int, "relevance_score": float}, ...]}

Setup:
  python -m pip install fastembed fastapi uvicorn
  python scripts/local_reranker.py --port 9997 --model BAAI/bge-reranker-v2-m3-int8

Backend configuration:
  KB_RERANK_URL=http://127.0.0.1:9997/v1/rerank
  KB_RERANK_MODEL=BAAI/bge-reranker-v2-m3-int8
  KB_RERANK_API_KEY=            # leave empty
  KB_RETRIEVAL_MODE=hybrid-rerank
  KB_EVIDENCE_MODE=rerank
"""
import argparse
import math
import os
import threading
import time
from typing import List, Optional

import uvicorn
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel


class RerankRequest(BaseModel):
    model: Optional[str] = None
    query: str
    documents: List[str]
    top_n: Optional[int] = None


app = FastAPI(title="FastEmbed local reranker")
_model_name = os.environ.get("RERANK_MODEL", "BAAI/bge-reranker-v2-m3-int8")
_encoder = None
_load_seconds = None
_lock = threading.Lock()


def get_encoder():
    global _encoder, _load_seconds
    if _encoder is None:
        from fastembed.rerank.cross_encoder import TextCrossEncoder

        started = time.time()
        kwargs = {"providers": ["CPUExecutionProvider"]}
        model_dir = os.environ.get("RERANK_MODEL_DIR")
        if model_dir:
            # Offline/manual download layout: config.json, tokenizer*.json and onnx/model_int8.onnx
            kwargs["specific_model_path"] = model_dir
        _encoder = TextCrossEncoder(
            model_name=_model_name,
            cache_dir=os.environ.get("RERANK_CACHE_DIR") or None,
            **kwargs,
        )
        _load_seconds = round(time.time() - started, 2)
        print(f"[reranker] loaded {_model_name} in {_load_seconds}s", flush=True)
    return _encoder


@app.get("/health")
def health():
    return {
        "status": "UP",
        "model": _model_name,
        "loaded": _encoder is not None,
        "loadSeconds": _load_seconds,
    }


@app.post("/v1/rerank")
def rerank(req: RerankRequest):
    if not req.query or not req.documents:
        raise HTTPException(status_code=400, detail="query and documents are required")
    try:
        # ONNX rerankers are CPU-friendly here; serialize to keep the local
        # server predictable when the backend has multiple requests in flight.
        with _lock:
            encoder = get_encoder()
            scores = list(encoder.rerank(req.query, req.documents))
    except Exception as exc:  # pragma: no cover - surfaced through HTTP
        raise HTTPException(status_code=500, detail=str(exc)) from exc

    # FastEmbed returns raw cross-encoder logits for BGE rerankers. Convert to a
    # 0..1 relevance score so the backend evidence threshold (default 0.30) has a
    # stable probability-like meaning; raw_score is kept for diagnostics.
    ranked = sorted(
        [(index, float(score)) for index, score in enumerate(scores)],
        key=lambda item: item[1],
        reverse=True,
    )
    if req.top_n and req.top_n > 0:
        ranked = ranked[: req.top_n]
    return {
        "id": f"local-rerank-{int(time.time() * 1000)}",
        "model": _model_name,
        "results": [
            {
                "index": index,
                "relevance_score": 1.0 / (1.0 + math.exp(-score)),
                "raw_score": score,
            }
            for index, score in ranked
        ],
        "usage": {"total_tokens": 0},
    }


def main():
    global _model_name
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", default=os.environ.get("RERANK_HOST", "127.0.0.1"))
    parser.add_argument("--port", type=int, default=int(os.environ.get("RERANK_PORT", "9997")))
    parser.add_argument("--model", default=os.environ.get("RERANK_MODEL", _model_name))
    parser.add_argument("--model-dir", default=os.environ.get("RERANK_MODEL_DIR", ""),
                        help="optional local directory containing config.json, tokenizer files and onnx/model_int8.onnx")
    parser.add_argument("--preload", action="store_true", help="load the model before accepting requests")
    args = parser.parse_args()
    _model_name = args.model
    if args.model_dir:
        os.environ["RERANK_MODEL_DIR"] = args.model_dir
    if args.preload:
        get_encoder()
    uvicorn.run(app, host=args.host, port=args.port, log_level="info")


if __name__ == "__main__":
    main()

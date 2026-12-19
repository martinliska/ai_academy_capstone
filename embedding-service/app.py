"""Image/text embedding service for fabric swatches.

Wraps a CLIP/SigLIP-family model (default: Marqo-FashionSigLIP, 768 dims) behind a tiny HTTP API.
Image and text vectors live in the same space, so the search service can match a text query
("light blue with red windowpane") or a photo against swatch images.

    GET  /health        -> {"status": "ok", "model": "...", "dimensions": 768}
    POST /embed/image   {"image_base64": "..."} -> {"embedding": [...], "model": "..."}
    POST /embed/text    {"text": "..."}         -> {"embedding": [...], "model": "..."}

Vectors are L2-normalised. Configure with env vars MODEL_NAME, DEVICE (cpu/cuda/mps/auto) and
MAX_IMAGE_BYTES.
"""

from __future__ import annotations

import base64
import binascii
import io
import os
import threading
from contextlib import asynccontextmanager
from typing import Protocol

from fastapi import FastAPI, HTTPException
from PIL import Image, UnidentifiedImageError
from pydantic import BaseModel, Field

DEFAULT_MODEL = "hf-hub:Marqo/marqo-fashionSigLIP"
MAX_IMAGE_BYTES = int(os.environ.get("MAX_IMAGE_BYTES", str(10 * 1024 * 1024)))
MAX_TEXT_CHARS = 1000


class Embedder(Protocol):
    model_name: str
    dimensions: int

    def embed_image(self, image: Image.Image) -> list[float]: ...

    def embed_text(self, text: str) -> list[float]: ...


class OpenClipEmbedder:
    """open_clip model; torch and the weights are loaded once, on first use of the service."""

    def __init__(self, model_name: str = DEFAULT_MODEL, device: str = "auto") -> None:
        import open_clip  # heavy imports kept out of module import so tests need no torch
        import torch

        self._torch = torch
        if device == "auto":
            device = "cuda" if torch.cuda.is_available() else "mps" if torch.backends.mps.is_available() else "cpu"
        self.device = device
        self.model_name = model_name
        self.model, _, self.preprocess = open_clip.create_model_and_transforms(model_name)
        self.tokenizer = open_clip.get_tokenizer(model_name)
        self.model = self.model.to(device).eval()
        self._lock = threading.Lock()
        with torch.no_grad():
            probe = self.model.encode_text(self.tokenizer(["probe"]).to(device))
        self.dimensions = int(probe.shape[-1])

    def _normalise(self, features) -> list[float]:
        features = features / features.norm(dim=-1, keepdim=True)
        return features[0].float().cpu().tolist()

    def embed_image(self, image: Image.Image) -> list[float]:
        with self._lock, self._torch.no_grad():
            tensor = self.preprocess(image).unsqueeze(0).to(self.device)
            return self._normalise(self.model.encode_image(tensor))

    def embed_text(self, text: str) -> list[float]:
        with self._lock, self._torch.no_grad():
            return self._normalise(self.model.encode_text(self.tokenizer([text]).to(self.device)))


class ImageRequest(BaseModel):
    image_base64: str = Field(min_length=1)


class TextRequest(BaseModel):
    text: str = Field(min_length=1, max_length=MAX_TEXT_CHARS)


class EmbeddingResponse(BaseModel):
    embedding: list[float]
    model: str


def decode_image(data: str) -> Image.Image:
    try:
        raw = base64.b64decode(data, validate=True)
    except (binascii.Error, ValueError):
        raise HTTPException(status_code=400, detail="image_base64 is not valid base64")
    if len(raw) > MAX_IMAGE_BYTES:
        raise HTTPException(status_code=413, detail=f"image larger than {MAX_IMAGE_BYTES} bytes")
    try:
        image = Image.open(io.BytesIO(raw))
        image.load()
    except (UnidentifiedImageError, OSError):
        raise HTTPException(status_code=400, detail="not a readable image")
    return image.convert("RGB")


def create_app(embedder: Embedder | None = None) -> FastAPI:
    """App factory; run with `uvicorn app:create_app --factory`. Tests pass a fake embedder."""
    state: dict[str, Embedder] = {}

    @asynccontextmanager
    async def lifespan(_: FastAPI):
        # Load the model before accepting traffic so the first request is not slow and /health is honest.
        state["embedder"] = embedder or OpenClipEmbedder(
            os.environ.get("MODEL_NAME", DEFAULT_MODEL), os.environ.get("DEVICE", "auto"))
        yield

    app = FastAPI(title="fabric-embedding-service", lifespan=lifespan)

    def get() -> Embedder:
        return state["embedder"]

    @app.get("/health")
    def health() -> dict:
        e = get()
        return {"status": "ok", "model": e.model_name, "dimensions": e.dimensions}

    @app.post("/embed/image", response_model=EmbeddingResponse)
    def embed_image(req: ImageRequest) -> EmbeddingResponse:
        e = get()
        return EmbeddingResponse(embedding=e.embed_image(decode_image(req.image_base64)), model=e.model_name)

    @app.post("/embed/text", response_model=EmbeddingResponse)
    def embed_text(req: TextRequest) -> EmbeddingResponse:
        e = get()
        return EmbeddingResponse(embedding=e.embed_text(req.text.strip()), model=e.model_name)

    return app

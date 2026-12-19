import base64
import io
import math

import pytest
from fastapi.testclient import TestClient
from PIL import Image

from app import create_app


class FakeEmbedder:
    model_name = "fake-clip"
    dimensions = 4

    def embed_image(self, image):
        r, g, b = image.resize((1, 1)).getpixel((0, 0))
        return _unit([r, g, b, 1.0])

    def embed_text(self, text):
        return _unit([float(len(text)), 1.0, 0.0, 0.0])


def _unit(v):
    n = math.sqrt(sum(x * x for x in v))
    return [x / n for x in v]


def _png(color=(200, 30, 30)) -> str:
    buf = io.BytesIO()
    Image.new("RGB", (8, 8), color).save(buf, format="PNG")
    return base64.b64encode(buf.getvalue()).decode()


@pytest.fixture
def client():
    with TestClient(create_app(FakeEmbedder())) as c:
        yield c


def test_health_reports_model_and_dimensions(client):
    assert client.get("/health").json() == {"status": "ok", "model": "fake-clip", "dimensions": 4}


def test_image_embedding_is_unit_length(client):
    body = client.post("/embed/image", json={"image_base64": _png()}).json()
    assert body["model"] == "fake-clip"
    assert len(body["embedding"]) == 4
    assert math.isclose(sum(x * x for x in body["embedding"]), 1.0, rel_tol=1e-6)


def test_text_embedding(client):
    body = client.post("/embed/text", json={"text": "light blue windowpane"}).json()
    assert len(body["embedding"]) == 4


@pytest.mark.parametrize("payload,status", [
    ({"image_base64": "not base64!!"}, 400),
    ({"image_base64": base64.b64encode(b"hello").decode()}, 400),
    ({"image_base64": ""}, 422),
])
def test_bad_images_are_rejected(client, payload, status):
    assert client.post("/embed/image", json=payload).status_code == status


def test_empty_text_is_rejected(client):
    assert client.post("/embed/text", json={"text": ""}).status_code == 422

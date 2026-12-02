"""Batch 7: chunking math (no weights) + real MiniLM shapes (cached weights)."""
import numpy as np

from text_embed import chunk_text, embed_texts, DIM


def test_chunking():
    assert chunk_text("") == []
    assert chunk_text("   ") == []
    assert chunk_text("abc") == ["abc"]
    chunks = chunk_text("x" * 4000)
    assert len(chunks) == 3
    assert all(len(c) <= 1500 for c in chunks)
    assert "".join(chunks) == "x" * 4000
    assert len(chunk_text("y" * 20000)) == 8


def test_embed_shapes_and_norm():
    vecs, dim, pretrained = embed_texts(["quarry clearing near the river", "unrelated fiscal policy note"])
    assert dim == DIM == 384
    assert pretrained is True
    assert len(vecs) == 2
    for v in vecs:
        assert len(v) == 384
        assert abs(np.linalg.norm(np.array(v)) - 1.0) < 1e-4
    # Same text twice -> (near-)identical vectors (deterministic inference).
    a, _, _ = embed_texts(["identical sentence here"])
    b, _, _ = embed_texts(["identical sentence here"])
    assert np.allclose(np.array(a[0]), np.array(b[0]), atol=1e-5)


def test_empty_input():
    vecs, dim, pretrained = embed_texts([])
    assert vecs == [] and dim == 384 and pretrained is True

"""E3: response payload carries preprocessing provenance; validation is strict."""
import pytest

from worker import build_response_payload


class FakeAdapter:
    model_id = "ibm-nasa-geospatial/Prithvi-EO-1.0-100M"
    model_version = "1.1.0-s2-hls6-physical"
    model_revision = "f3a9ea7"
    band_configuration = "B02,B03,B04,B8A,B11,B12"
    embedding_dim = 768
    is_pretrained = True
    device = "cpu"


def test_payload_provenance():
    vec = [0.01] * 768
    p = build_response_payload("task-1", vec, 0.5, -0.2, 800.0,
                               [1.0, 2.0, 3.0, 4.0, 5.0, 6.0], FakeAdapter())
    assert p["pooling"] == "mean-excl-cls"
    assert p["normalization"] == "reflectance-dn"
    assert p["device"] == "cpu"
    assert p["modelRevision"] == "f3a9ea7"
    assert len(p["vector"]) == 768
    assert p["isPretrained"] is True


def test_payload_rejects_bad_vector():
    with pytest.raises(ValueError):
        build_response_payload("t", [0.0] * 10, 0, 0, 0, [0] * 6, FakeAdapter())
    with pytest.raises(ValueError):
        build_response_payload("t", [float("nan")] * 768, 0, 0, 0, [0] * 6, FakeAdapter())

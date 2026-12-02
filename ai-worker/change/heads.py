"""Learned change-detection heads: registry + explicit unavailable.

A head is real weights + pinned revision + a fixed input contract. Until a
head's weights are vendored, get_head raises HeadUnavailable — the CVA path
is used instead, and provenance always names the actual method. A learned
head must NEVER silently degrade to CVA output under its own name.
"""
import os

METHOD_FAMILY = "learned-cd-head"

_REGISTRY = {
    # Evaluated reference points (paperswithcode SOTA on LEVIR-CD test).
    # Weights absent in this repo: unavailable until vendored + pinned.
    "sam2-cd": {"params": "~81M (Hiera-S + decoder)", "status": "weights-absent"},
    "sa-cdnet": {"params": "~77M (FastSAM-x frozen + dual-stream decoder)", "status": "weights-absent"},
}


class HeadUnavailable(Exception):
    """No vendored weights for this head. Use CVA; label it CVA."""


class ChangeHead:
    """Interface every learned head must implement (weights-gated)."""

    name = "base"
    revision = None

    def is_available(self):
        return False

    def infer(self, before, after):
        raise HeadUnavailable("%s weights absent" % self.name)


def registered_heads():
    return {k: dict(v) for k, v in _REGISTRY.items()}


def get_head(name):
    if name not in _REGISTRY:
        raise HeadUnavailable("unknown head %r (registered: %s)" % (name, sorted(_REGISTRY)))
    env = os.getenv("CD_HEAD_CHECKPOINT_" + name.upper().replace("-", "_"), "").strip()
    if env and os.path.isfile(env):
        raise HeadUnavailable(
            "%s checkpoint present at %s but no loader is wired yet — "
            "wire the loader before serving (no partial serving)" % (name, env))
    raise HeadUnavailable(
        "%s weights absent (expected %s-class checkpoint). Use method=cva-otsu." % (name, name))


def head_status():
    out = {}
    for k, v in _REGISTRY.items():
        env = os.getenv("CD_HEAD_CHECKPOINT_" + k.upper().replace("-", "_"), "").strip()
        out[k] = {"status": "checkpoint-present-loader-missing" if env and os.path.isfile(env)
                  else v["status"]}
    out["cva-otsu"] = {"status": "available (weight-free)"}
    return out

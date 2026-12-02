"""Public CD dataset readers (LEVIR-CD layout + HF parquet mirror).

Layouts:
- Classic LEVIR-CD split dir: <root>/{train,val,test}/{A,B,label}/*.png
  (A/B: RGB pairs, label: binary masks 0/255).
- HF parquet mirror (e.g. blanchon/LEVIR_CDPlus): image1/image2/mask columns.
  Requires the `datasets` package; import error is explicit, never silent.
"""
import os


def list_classic_triplets(root, split="test"):
    """Return [(a_path, b_path, label_path)] sorted by name. Fail-loud."""
    base = os.path.join(root, split)
    a_dir, b_dir, l_dir = (os.path.join(base, d) for d in ("A", "B", "label"))
    for d in (a_dir, b_dir, l_dir):
        if not os.path.isdir(d):
            raise ValueError("missing split dir (expected A/B/label): %s" % d)
    names = sorted(f for f in os.listdir(a_dir) if f.lower().endswith(".png"))
    if not names:
        raise ValueError("no pairs in %s" % a_dir)
    out = []
    for n in names:
        b = os.path.join(b_dir, n)
        l = os.path.join(l_dir, n)
        if not (os.path.isfile(b) and os.path.isfile(l)):
            raise ValueError("incomplete triplet for %s" % n)
        out.append((os.path.join(a_dir, n), b, l))
    return out


def read_rgb(path):
    from PIL import Image
    import numpy as np
    return np.asarray(Image.open(path).convert("RGB"), dtype=np.float64)


def read_mask(path):
    from PIL import Image
    import numpy as np
    m = np.asarray(Image.open(path).convert("L"))
    return m > 127


def iter_hf_parquet(repo="blanchon/LEVIR_CDPlus", split="test", limit=None):
    """Yield (before, after, truth) float/bool arrays from the HF mirror."""
    try:
        from datasets import load_dataset
    except ImportError as e:
        raise ImportError("the `datasets` package is required for the HF mirror: %s" % e) from e
    import numpy as np
    ds = load_dataset(repo, split=split)
    n = 0
    for row in ds:
        yield (np.asarray(row["image1"].convert("RGB"), dtype=np.float64),
               np.asarray(row["image2"].convert("RGB"), dtype=np.float64),
               np.asarray(row["mask"].convert("L")) > 127)
        n += 1
        if limit and n >= limit:
            return

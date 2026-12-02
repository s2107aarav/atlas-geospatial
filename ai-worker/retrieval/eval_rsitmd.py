#!/usr/bin/env python3
"""RSITMD text<->image retrieval with pinned GeoRSCLIP (zero-shot).

Protocol (RemoteCLIP retrieval.py convention): L2-normalized dot-product
similarity; R@1/R@5/R@10 + mean recall, both directions, official 452-image
test split (split field in dataset_RSITMD.json). Embeddings cached to .npy
so reruns/scoring are cheap.

  python -m retrieval.eval_rsitmd --root data/eval/rsitmd [--limit 20] [--out FILE]
"""
import argparse
import hashlib
import json
import os
import sys
import time


def load_split(root):
    with open(os.path.join(root, "dataset_RSITMD.json")) as f:
        data = json.load(f)
    test = [im for im in data["images"] if im.get("split") == "test"]
    return root, test


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", default="data/eval/rsitmd")
    ap.add_argument("--limit", type=int, default=None)
    ap.add_argument("--out", default="rsitmd_eval.json")
    ap.add_argument("--cache", required=True, help="Fresh directory for embedding outputs from this run")
    args = ap.parse_args()

    import numpy as np
    from PIL import Image
    from clip_branch import get_model, model_provenance
    import torch

    root, test = load_split(args.root)
    if args.limit is not None:
        if args.limit < 1:
            ap.error("--limit must be positive")
        test = test[:args.limit]
    if not test:
        raise ValueError("The selected RSITMD test split is empty")
    print("test images: %d" % len(test), flush=True)
    prov = model_provenance()
    print("model=%s rev=%s" % (prov["model"], prov["revision"]), flush=True)

    cache = args.cache
    os.makedirs(cache, exist_ok=True)
    tag = "n%d" % len(test)
    image_cache = os.path.join(cache, "img_%s.npy" % tag)
    text_cache = os.path.join(cache, "txt_%s.npy" % tag)
    if any(os.path.exists(path) for path in (image_cache, text_cache)):
        ap.error("Choose a fresh --cache directory. Existing embeddings cannot attest inference for this run.")

    model, preprocess, tokenizer = get_model()
    model.eval()

    def image_vecs():
        out = []
        with torch.no_grad():
            paths = [os.path.join(root, "images", im["filename"]) for im in test]
            batch = []
            for index, path in enumerate(paths):
                with Image.open(path) as source:
                    batch.append(preprocess(source.convert("RGB")))
                if len(batch) == 8 or index == len(paths) - 1:
                    features = model.encode_image(torch.stack(batch))
                    features = features / (features.norm(dim=-1, keepdim=True) + 1e-9)
                    out.extend(features.cpu().numpy().astype("float32"))
                    batch = []
                    if len(out) % 80 == 0 or len(out) == len(paths):
                        print("images %d/%d" % (len(out), len(paths)), flush=True)
        return np.stack(out, axis=0)

    captions = [s["raw"] for im in test for s in im["sentences"][:5]]
    if not all(len(im["sentences"]) >= 5 for im in test):
        raise ValueError("Each selected RSITMD image needs at least five captions")

    def text_vecs():
        out = []
        with torch.no_grad():
            for i in range(0, len(captions), 32):
                toks = tokenizer(captions[i:i + 32])
                f = model.encode_text(toks)
                f = f / (f.norm(dim=-1, keepdim=True) + 1e-9)
                out.append(f.cpu().numpy().astype("float32"))
                if (i // 32) % 10 == 0:
                    print("captions %d/%d" % (i, len(captions)), flush=True)
        return np.concatenate(out, axis=0)

    t0 = time.time()
    I = image_vecs()
    T = text_vecs()
    if I.shape != (len(test), 512) or T.shape != (len(captions), 512):
        raise RuntimeError("Unexpected GeoRSCLIP embedding shape")
    if not all(np.all(np.isfinite(matrix)) and np.allclose(np.linalg.norm(matrix, axis=1), 1.0, atol=1e-4)
               for matrix in (I, T)):
        raise RuntimeError("GeoRSCLIP embeddings must be finite and unit normalized")
    for path, matrix in ((image_cache, I), (text_cache, T)):
        with open(path, "xb") as stream:
            np.save(stream, matrix)
    print("encoded in %.0fs" % (time.time() - t0), flush=True)

    # text->image: caption i belongs to image i//5
    sim = T @ I.T
    r = {"t2i": [0, 0, 0], "i2t": [0, 0, 0]}
    n_cap = len(captions)
    for i in range(n_cap):
        rank = int((sim[i] > sim[i, i // 5]).sum())
        for k, K in enumerate((1, 5, 10)):
            if rank < K:
                r["t2i"][k] += 1
    # image->text: image j matches captions 5j..5j+4
    simT = sim.T
    for j in range(len(test)):
        top = set((-simT[j]).argsort()[:10])
        hits = [c for c in range(5 * j, 5 * j + 5) if c in top]
        if not hits:
            continue
        best = min((-simT[j]).argsort().tolist().index(c) for c in hits)
        for k, K in enumerate((1, 5, 10)):
            if best < K:
                r["i2t"][k] += 1
    checkpoint = prov["checkpoint"]
    out = {
        "model": prov["model"], "revision": prov["revision"],
        "checkpoint_sha256": sha256_file(checkpoint),
        "dataset_manifest_sha256": sha256_file(os.path.join(root, "dataset_RSITMD.json")),
        "preprocessing": prov["preprocessing"],
        "n_images": len(test), "n_captions": n_cap,
        "text_to_image": {("R@%d" % K): round(100.0 * r["t2i"][k] / n_cap, 2)
                          for k, K in enumerate((1, 5, 10))},
        "image_to_text": {("R@%d" % K): round(100.0 * r["i2t"][k] / len(test), 2)
                          for k, K in enumerate((1, 5, 10))},
    }
    out["cache"] = {
        "origin": "generated in this run",
        "image_embeddings_sha256": sha256_file(image_cache),
        "text_embeddings_sha256": sha256_file(text_cache),
        "embedding_dimension": int(I.shape[1]),
        "image_shape": list(I.shape),
        "text_shape": list(T.shape),
    }
    out["mean_recall"] = round(100.0 * (
        sum(r["t2i"]) / n_cap + sum(r["i2t"]) / len(test)
    ) / 6.0, 2)
    print(json.dumps(out, indent=1), flush=True)
    with open(args.out, "w") as f:
        json.dump(out, f, indent=2)
    return 0


if __name__ == "__main__":
    sys.exit(main())

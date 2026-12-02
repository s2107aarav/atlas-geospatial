"""Download the pinned assets needed before running the worker tests offline."""
from pathlib import Path
import shutil

from huggingface_hub import hf_hub_download, snapshot_download

from prithvi_v2_temporal import V2_100M_TL_MODEL_ID, V2_100M_TL_REVISION
from text_embed import MODEL_ID, MODEL_REVISION


def main():
    snapshot_download(
        repo_id=MODEL_ID,
        revision=MODEL_REVISION,
        allow_patterns=[
            "config.json", "model.safetensors", "tokenizer.json",
            "tokenizer_config.json", "special_tokens_map.json", "vocab.txt",
        ],
    )
    source = hf_hub_download(
        repo_id=V2_100M_TL_MODEL_ID,
        revision=V2_100M_TL_REVISION,
        filename="prithvi_mae.py",
    )
    target = Path(__file__).resolve().parents[1] / "data/models/prithvi-v2/prithvi_v2_mae.py"
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(source, target)
    print("Prepared the pinned MiniLM checkpoint and Prithvi v2 architecture source.")


if __name__ == "__main__":
    main()

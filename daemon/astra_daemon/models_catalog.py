from __future__ import annotations

from typing import NotRequired, TypedDict


class ModelFile(TypedDict):
    url: str
    sha256: str
    size_bytes: int
    role: str


class CatalogEntry(TypedDict):
    url: str
    sha256: str | None
    size_bytes: int | None
    label: str
    ram_hint: str
    quant: str
    offload_profile: str | None
    tags: list[str]
    files: NotRequired[list[ModelFile]]


# SHA-256 and size come from the Hugging Face LFS metadata for each GGUF.
CATALOG_INFO: dict[str, CatalogEntry] = {
    "qwen2.5-coder-3b-instruct-q4": {
        "url": (
            "https://huggingface.co/Qwen/Qwen2.5-Coder-3B-Instruct-GGUF/resolve/main/"
            "qwen2.5-coder-3b-instruct-q4_k_m.gguf"
        ),
        "sha256": "724fb256bec1ff062b2f65e4569e871ad2e95ab2a3989723d1769c54294730b7",
        "size_bytes": 2104932800,
        "label": "Qwen2.5 Coder 3B Instruct",
        "quant": "Q4_K_M",
        "offload_profile": None,
        "tags": [],
        "ram_hint": "~3.5 GB RAM",
    },
    "qwen3-4b-instruct-q4": {
        "url": (
            "https://huggingface.co/unsloth/Qwen3-4B-Instruct-2507-GGUF/resolve/main/"
            "Qwen3-4B-Instruct-2507-Q4_K_M.gguf"
        ),
        "sha256": "3605803b982cb64aead44f6c1b2ae36e3acdb41d8e46c8a94c6533bc4c67e597",
        "size_bytes": 2497281120,
        "label": "Qwen3 4B Instruct 2507",
        "quant": "Q4_K_M",
        "offload_profile": None,
        "tags": [],
        "ram_hint": "~4 GB RAM",
    },
    "qwen25-coder-7b-q4": {
        "url": (
            "https://huggingface.co/Qwen/Qwen2.5-Coder-7B-Instruct-GGUF/resolve/main/"
            "qwen2.5-coder-7b-instruct-q4_k_m.gguf"
        ),
        "sha256": "509287f78cb4d4cf6b3843734733b914b2c158e43e22a7f4bf5e963800894d3c",
        "size_bytes": 4683073536,
        "label": "Qwen2.5 Coder 7B Instruct",
        "quant": "Q4_K_M",
        "offload_profile": None,
        "tags": [],
        "ram_hint": "~6.5 GB RAM",
    },
    "llama32-3b-instruct-q4": {
        "url": (
            "https://huggingface.co/bartowski/Llama-3.2-3B-Instruct-GGUF/resolve/main/"
            "Llama-3.2-3B-Instruct-Q4_K_M.gguf"
        ),
        "sha256": "6c1a2b41161032677be168d354123594c0e6e67d2b9227c84f296ad037c728ff",
        "size_bytes": 2019377696,
        "label": "Llama 3.2 3B Instruct",
        "quant": "Q4_K_M",
        "offload_profile": None,
        "tags": [],
        "ram_hint": "~3.5 GB RAM",
    },
    "gemma3-4b-it-q4": {
        "url": (
            "https://huggingface.co/bartowski/gemma-3-4b-it-GGUF/resolve/main/"
            "gemma-3-4b-it-Q4_K_M.gguf"
        ),
        "sha256": None,
        "size_bytes": None,
        "label": "Gemma 3 4B IT",
        "quant": "Q4_K_M",
        "offload_profile": None,
        "tags": [],
        "ram_hint": "~4 GB RAM",
    },
}

def _qwen4(quant: str, gib: str, size: int, digest: str) -> CatalogEntry:
    base = f"https://huggingface.co/unsloth/Qwen4-35B-A3B-GGUF/resolve/main/{quant}/Qwen4-35B-A3B-{quant}"
    primary = f"{base}-00001-of-00002.gguf"
    secondary_size = 11520258240
    return {
        "url": primary,
        "sha256": digest,
        "size_bytes": size + secondary_size,
        "label": f"Qwen4 35B-A3B ({quant})",
        "quant": quant,
        "ram_hint": f"~6-8 GB RAM · {gib} GiB UFS (SSD Offload)",
        "offload_profile": "qwen4_ssd_moe",
        "tags": ["35B-A3B MoE · SSD/UFS Offload", "2 shards · Engram UFS"],
        "files": [
            {"url": primary, "sha256": digest, "size_bytes": size, "role": "primary"},
            {
                "url": f"{base}-00002-of-00002.gguf",
                "sha256": "419b93856e79a6f2338160d98d3b6b75042c57786af92c3010405b7b808dc4b4",
                "size_bytes": secondary_size,
                "role": "shard",
            },
        ],
    }


CATALOG_INFO.update({
    "qwen4-35b-a3b-ud-iq1-s": _qwen4(
        "UD-IQ1_S", "20.4", 10373881952, "defe6c22cfd4134054eb8fdd157834f01c69e6c8855b124a170f429f1496c053"
    ),
    "qwen4-35b-a3b-ud-iq2-xxs": _qwen4(
        "UD-IQ2_XXS", "22.3", 12396617824, "ec9685f94d5e0340e5a13c1064d6aaaf0b595fc7720ac4c2bc808fc5a5d5fa80"
    ),
    "qwen4-35b-a3b-ud-q2-k-xl": _qwen4(
        "UD-Q2_K_XL", "25.8", 16161538144, "ba1ed0ef5fb65487e798b3cda07960e525329a6de4f99370507962f0cf124e70"
    ),
})

CATALOG: dict[str, str] = {mid: entry["url"] for mid, entry in CATALOG_INFO.items()}

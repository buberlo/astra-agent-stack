from __future__ import annotations

from typing import TypedDict


class CatalogEntry(TypedDict):
    url: str
    sha256: str | None
    size_bytes: int | None
    label: str
    ram_hint: str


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
        "ram_hint": "~4 GB RAM",
    },
}

CATALOG: dict[str, str] = {mid: entry["url"] for mid, entry in CATALOG_INFO.items()}

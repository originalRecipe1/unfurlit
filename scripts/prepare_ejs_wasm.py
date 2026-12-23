#!/usr/bin/env python3
"""Replace native esbuild only in an exported EJS build tree, retaining all other pins."""

import argparse
from copy import deepcopy
import json
from pathlib import Path


WASM_ESBUILD = {
    "name": "esbuild-wasm",
    "version": "0.28.2",
    "resolved": "https://registry.npmjs.org/esbuild-wasm/-/esbuild-wasm-0.28.2.tgz",
    "integrity": "sha512-GccVwhv3mmOUVQHCQm2Ox/rby8n/EqUwvZxE6Pjfikrq/lWw9g9WX/u9EykWnpot3Ko6j426DgQdea2xWKIAQA==",
    "dev": True,
    "license": "MIT",
    "bin": {"esbuild": "bin/esbuild"},
    "engines": {"node": ">=18"},
}


def wasm_manifests(manifest: dict, lock: dict) -> tuple[dict, dict]:
    version = WASM_ESBUILD["version"]
    native = lock["packages"].get("node_modules/esbuild")
    if native is None or "esbuild" not in manifest.get("devDependencies", {}):
        raise ValueError("EJS no longer bundles with esbuild; review its build before updating")
    if (manifest["devDependencies"]["esbuild"] != version or native["version"] != version
            or lock["packages"][""]["devDependencies"]["esbuild"] != version):
        raise ValueError("esbuild version changed; review and update the matching WASM version and integrity pin")
    if native.get("dependencies"):
        raise ValueError("esbuild dependencies changed; review the WASM lockfile replacement")
    manifest, lock = deepcopy(manifest), deepcopy(lock)
    alias = f"npm:esbuild-wasm@{version}"
    # A direct dependency alias keeps the package importable and runnable as
    # "esbuild". npm 9 rejects this alias in an `overrides` entry with "Invalid comparator".
    manifest["devDependencies"]["esbuild"] = alias
    lock["packages"][""]["devDependencies"]["esbuild"] = alias
    lock["packages"]["node_modules/esbuild"] = deepcopy(WASM_ESBUILD)
    for name in list(lock["packages"]):
        if name.startswith("node_modules/@esbuild/"):
            del lock["packages"][name]
    return manifest, lock


def prepare(directory: Path) -> None:
    if (directory / ".git").exists():
        raise ValueError("Refusing to modify a Git checkout; pass the exported EJS build directory")
    manifest_path = directory / "package.json"
    lock_path = directory / "package-lock.json"
    manifest, lock = wasm_manifests(
        json.loads(manifest_path.read_text()), json.loads(lock_path.read_text()),
    )
    manifest_path.write_text(json.dumps(manifest, indent=2) + "\n")
    lock_path.write_text(json.dumps(lock, indent=2) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    prepare(parser.parse_args().directory)

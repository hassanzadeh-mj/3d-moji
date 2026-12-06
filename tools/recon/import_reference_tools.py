#!/usr/bin/env python3
"""Reuse the verified Strata:3D 0.9.0 ARM64 engine for a local pilot build."""
import argparse
import hashlib
import struct
from pathlib import Path
from zipfile import ZipFile

SHA256 = "2bec8a4c3c82c610816bc52b9a1b001f76f16c00965be218f7ba4cd6abebe317"
TOOLS = (
    "makescene", "sfmrecon", "objbox", "groundcut", "meshclean",
    "texrecon", "omvs_import", "omvs_densify", "omvs_mesh",
)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    options = parser.parse_args()

    with options.apk.open("rb") as apk:
        if hashlib.file_digest(apk, "sha256").hexdigest() != SHA256:
            parser.error("APK checksum does not match Strata:3D v0.9.0")
    with ZipFile(options.apk) as apk:
        binaries = {
            name: apk.read(f"lib/arm64-v8a/libmve_{name}.so") for name in TOOLS
        }
    for name, binary in binaries.items():
        if binary[:6] != bytes.fromhex("7f454c460201") or struct.unpack_from("<H", binary, 18)[0] != 183:
            parser.error(f"{name} is not an Android ARM64 ELF binary")

    bin_dir = Path(__file__).resolve().parent / "work" / "bin"
    bin_dir.mkdir(parents=True, exist_ok=True)
    for name, binary in binaries.items():
        destination = bin_dir / name
        if destination.exists() and destination.read_bytes() != binary:
            parser.error(f"{destination} already exists with different content")
    for name, binary in binaries.items():
        destination = bin_dir / name
        if not destination.exists():
            with destination.open("xb") as output:
                output.write(binary)
            destination.chmod(0o755)
    print(f"Verified {len(binaries)} ARM64 reconstruction tools in {bin_dir}")


if __name__ == "__main__":
    main()

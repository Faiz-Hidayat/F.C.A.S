#!/usr/bin/env python3
"""Build the APK-local QuickJS runtime using the Android NDK."""
import argparse
import hashlib
from pathlib import Path
import shutil
import subprocess
import tarfile
from tempfile import TemporaryDirectory
from urllib.request import urlopen


ROOT = Path(__file__).resolve().parents[1]
RELEASE = "quickjs-2026-06-04"
SHA256 = "b376e839b322978313d929fd20663b11ba58b75df5a46c126dd19ea2fa70ad2a"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ndk", type=Path, required=True)
    parser.add_argument("--archive", type=Path)
    parser.add_argument("--qa-x86-output", type=Path)
    options = parser.parse_args()
    compiler = "x86_64-linux-android34-clang" if options.qa_x86_output else "aarch64-linux-android34-clang"
    prebuilt = options.ndk.resolve() / "toolchains" / "llvm" / "prebuilt"
    clang = next(iter(sorted(prebuilt.glob(f"*/bin/{compiler}"))), None)
    if clang is None:
        parser.error(f"NDK compiler {compiler} was not found")
    output = options.qa_x86_output or ROOT / "app/src/main/jniLibs/arm64-v8a/libfcas_policy.so"
    with TemporaryDirectory(prefix="fcas-policy-") as directory:
        scratch = Path(directory)
        archive = options.archive or scratch / f"{RELEASE}.tar.xz"
        if options.archive is None:
            with urlopen(f"https://bellard.org/quickjs/{RELEASE}.tar.xz", timeout=90) as source, archive.open("wb") as target:
                shutil.copyfileobj(source, target)
        with archive.open("rb") as content:
            if hashlib.file_digest(content, "sha256").hexdigest() != SHA256:
                raise SystemExit("Unexpected QuickJS archive checksum")
        with tarfile.open(archive) as package:
            package.extractall(scratch, filter="data")
        source = scratch / RELEASE
        files = ["quickjs.c", "dtoa.c", "libregexp.c", "libunicode.c", "cutils.c"]
        output.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run([clang, "-shared", "-fPIC", "-fwrapv", "-O2", "-fvisibility=hidden", "-D_GNU_SOURCE",
                        '-DCONFIG_VERSION="2026-06-04"', "-Wl,-z,max-page-size=16384",
                        "-I", source, ROOT / "app/src/main/cpp/policy.c", *(source / name for name in files),
                        "-lm", "-o", output], check=True)
    print(f"Built {output}")


if __name__ == "__main__":
    main()

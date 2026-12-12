#!/usr/bin/env python3
"""Build the packaged Android Stockfish 19 executable with 16 KiB ELF alignment."""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
from tempfile import TemporaryDirectory
from urllib.request import urlopen


ROOT = Path(__file__).resolve().parents[1]
TAG = "sf_19"
RELEASE = f"https://github.com/official-stockfish/Stockfish/releases/download/{TAG}"
ASSET = "stockfish-android-arm64-universal.tar.gz"
ARCHIVE_SHA256 = "ebb24051aa4a222b4daaf049b882ecf1163d370c128fe02316602643f4d5e426"
NETWORK = "nn-1a298aa575a0.nnue"
NETWORK_SHA256 = "1a298aa575a085434d29027978dc36867fe9c5bcea9376654b7a8eba1e52dfc2"


def check_file(path: Path, expected_hash: str) -> None:
    with path.open("rb") as data:
        if hashlib.file_digest(data, "sha256").hexdigest() != expected_hash:
            raise SystemExit(f"Checksum mismatch: {path.name}")


def download(url: str, path: Path) -> Path:
    with urlopen(url, timeout=120) as response, path.open("wb") as output:
        shutil.copyfileobj(response, output)
    return path


def embed_network(source: Path, clang: Path, network: Path) -> None:
    build = source / "temp_builds"
    build.mkdir()
    (build / ".net-done").touch()
    assembly = build / "fcas_nnue.S"
    assembly.write_text(f'''\
.section .rodata,"a",@progbits
.balign 64
.global gEmbeddedNNUEData
.type gEmbeddedNNUEData,@object
gEmbeddedNNUEData:
.incbin "{NETWORK}"
.size gEmbeddedNNUEData, .-gEmbeddedNNUEData
.balign 4
.global gEmbeddedNNUESize
.type gEmbeddedNNUESize,@object
gEmbeddedNNUESize:
.long {network.stat().st_size}
.size gEmbeddedNNUESize, 4
''')
    subprocess.run([clang, "-c", assembly, "-o", build / "nnue_embed.o"], cwd=source, check=True)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--ndk", required=True, type=Path, help="Android NDK r28c directory")
    parser.add_argument("--archive", type=Path, help="Use a previously downloaded official release archive")
    parser.add_argument("--network", type=Path, help="Use a previously downloaded official NNUE file")
    parser.add_argument("--qa-x86-output", type=Path, help="Write an Android x86_64 QA executable to this path")
    parser.add_argument("--jobs", type=int, default=4)
    args = parser.parse_args()
    if args.jobs < 1:
        parser.error("--jobs must be a positive integer")
    arch = "x86-64-sse41-popcnt" if args.qa_x86_output else "arm64-universal"
    compiler = "x86_64-linux-android29-clang" if args.qa_x86_output else "aarch64-linux-android29-clang"
    prebuilt = args.ndk.resolve() / "toolchains" / "llvm" / "prebuilt"
    toolchain = next((d / "bin" for d in sorted(prebuilt.glob("*")) if
                      (d / "bin" / compiler).is_file()), None)
    if toolchain is None:
        parser.error("NDK toolchain for Linux or macOS not found")

    with TemporaryDirectory(prefix="fcas-stockfish-") as temp:
        scratch = Path(temp)
        archive = args.archive or download(f"{RELEASE}/{ASSET}", scratch / ASSET)
        check_file(archive, ARCHIVE_SHA256)
        with tarfile.open(archive) as release:
            members = [member for member in release if member.name.startswith(("stockfish/src/", "stockfish/scripts/"))
                       or member.name == "stockfish/Copying.txt"]
            release.extractall(scratch, members=members, filter="data")
        source = scratch / "stockfish" / "src"
        network = args.network or download(f"https://tests.stockfishchess.org/api/nn/{NETWORK}", scratch / NETWORK)
        check_file(network, NETWORK_SHA256)
        shutil.copyfile(network, source / NETWORK)
        embed_network(source, toolchain / compiler, network)
        env = dict(os.environ, PATH=f"{toolchain}{os.pathsep}{os.environ['PATH']}")
        subprocess.run(["make", f"-j{args.jobs}", "build", f"ARCH={arch}", "COMP=ndk",
                        "EXTRALDFLAGS=-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384"],
                       cwd=source, env=env, check=True)
        main = ROOT / "app" / "src" / "main"
        executable = args.qa_x86_output or (main / "jniLibs" / "arm64-v8a" / "libfcas_stockfish.so")
        executable.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run([toolchain / "llvm-strip", "-o", executable, source / "stockfish"], check=True)
        if not args.qa_x86_output:
            shutil.copyfile(scratch / "stockfish" / "Copying.txt", main / "assets" / "Stockfish-COPYING.txt")
    print(f"Stockfish {TAG} built for Android {'x86_64' if args.qa_x86_output else 'arm64-v8a'}")


if __name__ == "__main__":
    main()

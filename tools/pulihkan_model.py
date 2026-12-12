#!/usr/bin/env python3
"""Pulihkan bobot FP16 hanya dari berkas lokal yang cocok dengan snapshot F.C.A.S."""
import argparse
import hashlib
import os
from pathlib import Path
import tempfile
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
REL = Path("app/assets/engines/Maia3/model/maia3_simplified.onnx")
FCAS = Path("FCAS/app/src/main/assets/acas-engines") / REL
TARGET = ROOT / FCAS
SIZE = 45683686
DIGEST = "405bf76c15727dad8728b352c06a8f3c1b80fb2760e8d666b32485c63d75b856"

def verify(f):
    h = hashlib.sha256()
    with f.open("rb") as stream:
        for block in iter(lambda: stream.read(1048576), b""):
            h.update(block)
    if f.stat().st_size != SIZE or h.hexdigest() != DIGEST:
        raise SystemExit("Bobot tidak cocok dengan snapshot. Tidak ada berkas yang ditimpa.")

def copy_model(stream):
    TARGET.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=TARGET.parent, delete=False) as temp:
        p = Path(temp.name)
    try:
        with p.open("wb") as out:
            total = 0
            while True:
                b = stream.read(1048576)
                if not b:
                    break
                total += len(b)
                if total > SIZE:
                    raise SystemExit("Ukuran bobot melebihi ukuran yang diharapkan.")
                out.write(b)
        verify(p)
        os.link(p, TARGET)
    finally:
        p.unlink(missing_ok=True)

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, nargs="?", help="ZIP GitHub, folder proyek lengkap, checkout A.C.A.S., atau berkas ONNX")
    source = parser.parse_args().source
    if TARGET.exists():
        verify(TARGET)
    elif source is None:
        raise SystemExit("Model belum ada. Berikan lokasi ZIP lengkap atau checkout A.C.A.S. Lihat README.md.")
    elif source.is_file() and source.suffix.lower() == ".zip":
        with ZipFile(source) as z:
            matches = [i for i in z.infolist() if i.file_size == SIZE and
                       (i.filename == str(REL.as_posix()) or i.filename.endswith("/" + REL.as_posix()))]
            if len(matches) != 1:
                raise SystemExit("Harus ada tepat satu model Maia yang sesuai di dalam ZIP.")
            with z.open(matches[0]) as stream:
                copy_model(stream)
    else:
        options = [source / FCAS, source / FCAS.relative_to("FCAS"), source / REL] if source.is_dir() else [source]
        candidate = next((p for p in options if p.is_file() and p.stat().st_size == SIZE), None)
        if candidate is None:
            raise SystemExit("Bobot Maia FP16 tidak ditemukan atau ukurannya salah.")
        with candidate.open("rb") as stream:
            copy_model(stream)
    verify(TARGET)
    print("OK  Maia 3 FP16", DIGEST, FCAS)

if __name__ == "__main__":
    main()

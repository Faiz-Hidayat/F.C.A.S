"""Build the isolated board and same-signature observation APKs."""

import argparse
import os
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parent


def run(*command, output=False):
    result = subprocess.run([str(part) for part in command], check=True, text=True,
                            stdout=subprocess.PIPE if output else None)
    return result.stdout if output else None


def signer(tools, apk):
    result = run(tools / "apksigner", "verify", "--print-certs", apk, output=True)
    return re.search(r"certificate SHA-256 digest: ([0-9a-f]+)", result).group(1)


def build(tools, platform, jdk, name, target, keystore, output):
    with TemporaryDirectory(prefix="fcas-qa-") as tmp:
        stage = Path(tmp)
        work = ROOT / name
        manifest = stage / "AndroidManifest.xml"
        manifest.write_text((work / manifest.name).read_text().replace("__FCAS_TARGET__", target))
        classes = stage / "classes"
        classes.mkdir()
        sources = sorted(work.glob("*.java"))
        run(jdk / "javac", "--release", "17", "-classpath", platform, "-d", classes, *sources)
        archive = stage / "classes.jar"
        run(jdk / "jar", "cf", archive, "-C", classes, ".")
        run(tools / "d8", "--lib", platform, "--min-api", "34", "--output", stage, archive)
        unsigned = stage / "unsigned.apk"
        resources = ROOT.parents[1] / "app/src/main/assets/pieces/cburnett"
        assets = ["-A", resources] if name == "fixture" else []
        run(tools / "aapt2", "link", "-I", platform, "--manifest", manifest,
            "--min-sdk-version", "34", "--target-sdk-version", "35", "-o", unsigned, *assets)
        with ZipFile(unsigned, "a") as apk:
            apk.write(stage / "classes.dex", "classes.dex")
        aligned = stage / "aligned.apk"
        run(tools / "zipalign", "-f", "4", unsigned, aligned)
        run(tools / "apksigner", "sign", "--ks", keystore, "--ks-key-alias", "androiddebugkey",
            "--ks-pass", "pass:android", "--key-pass", "pass:android", "--out", output, aligned)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--keystore", type=Path, required=True, help="Same debug keystore as --apk")
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    sdk = Path(os.environ["ANDROID_HOME"])
    jdk = Path(os.environ["JAVA_HOME"]) / "bin"
    tools = sdk / "build-tools/35.0.0"
    platform = sdk / "platforms/android-35/android.jar"
    target = re.search(r"^package: name='([^']+)'", run(tools / "aapt", "dump", "badging",
                                                        args.apk, output=True), re.M).group(1)
    args.out.mkdir(parents=True, exist_ok=True)
    digest = signer(tools, args.apk)
    for name in ("fixture", "oracle"):
        output = args.out / f"{name}.apk"
        build(tools, platform, jdk, name, target, args.keystore, output)
        if signer(tools, output) != digest:
            raise SystemExit(f"{name} does not share the target APK signature")
    print(f"Companions ready for {target}")


if __name__ == "__main__":
    main()

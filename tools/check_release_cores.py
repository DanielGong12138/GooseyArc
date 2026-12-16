#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Compare final APK/AAB contents to the intended profile. Never grants release rights."""
import argparse
import json
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64")
sys.path.insert(0, str(ROOT / "tools"))
from candidate import CORES, PRODUCTION_CORES, notices

PROFILES = {"trial": {"mockcore"}, "internal": PRODUCTION_CORES | {"mockcore"},
            "internalNoFc": CORES["dual"] | {"mockcore"}, **CORES,
            "webProduction": PRODUCTION_CORES, "playProduction": PRODUCTION_CORES}


def check(archive, profile):
    expected = PROFILES[profile]
    names = archive.namelist()
    if len(names) != len(set(names)):
        raise ValueError("duplicate archive entry")
    if any(n.lower().endswith(".nes") for n in names):
        raise ValueError("unexpected FC cartridge image")
    prefix = "base/" if "BundleConfig.pb" in names else ""
    wanted = {prefix + "lib/%s/libga_%s.so" % (abi, core)
              for core in expected | {"runtime"} for abi in ABIS}
    actual = {n for n in names if Path(n).name.startswith("libga_") and n.endswith(".so")}
    if actual != wanted:
        raise ValueError("missing or unexpected core/ABI: " + str(sorted(actual ^ wanted)))
    assets = prefix + "assets/notices/"
    if profile in ("webProduction", "playProduction"):
        expected_notices = {assets + k: v for k, v in notices("playProduction").items()}
        if ({n for n in names if n.startswith(assets) and not n.endswith("/")} != expected_notices.keys()
                or any(archive.read(k) != v for k, v in expected_notices.items())):
            raise ValueError("production notice mismatch")
        return
    for target, source in (("inventory.json", "components.json"), ("components.json", "dependencies.json")):
        if archive.read(assets + target) != (ROOT / "compliance" / source).read_bytes():
            raise ValueError("inventory mismatch: " + target)
    components = json.loads(archive.read(assets + "inventory.json"))["components"]
    if profile in CORES:
        # Legacy internal candidates have their own audit_candidate verification.
        # Approving the integrated production profile does not release these test packages.
        raise ValueError("internal candidate has no production profile approval: " + profile)
    texts = {f for c in components if c["scope"] == "shipped" for f in c.get("licenseFiles", [])}
    texts.update(c["licenseFile"] for c in json.loads(archive.read(assets + "components.json"))["components"]
                 if c.get("licenseFile"))
    if profile in ("internal", "internalNoFc"):
        texts.update(f.name for f in (ROOT / "licenses").iterdir() if f.is_file())
    directory = assets + "licenses/"
    if {n for n in names if n.startswith(directory) and not n.endswith("/")} != {directory + f for f in texts}:
        raise ValueError("license set mismatch")
    for f in texts:
        if archive.read(directory + f) != (ROOT / "licenses" / f).read_bytes():
            raise ValueError("license text mismatch: " + f)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--profile", choices=PROFILES, default="trial")
    parser.add_argument("packages", nargs="+")
    args = parser.parse_args()
    for p in args.packages:
        try:
            with zipfile.ZipFile(p) as z:
                check(z, args.profile)
        except (ValueError, KeyError, OSError, zipfile.BadZipFile) as error:
            print("FAIL", p, error)
            return 1
        print("PASS", args.profile, p)
    return 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Build per-profile attribution. Production needs separate scope and explicit grants."""
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
from repro.artifacts import MODELS

CORES = {"mgba": {"mgba"}, "melonds": {"melonds"}, "dual": {"mgba", "melonds"}}


def check_play_scope(selected):
    # Check the complete transitive set, including native subcomponents, not just two core IDs.
    ids = {c["id"] for c in selected}
    required = {"gooseyarc", "core-mgba", "core-melonds", "mgba-adapter", "melonds-adapter",
                "mgba-blip-buf", "melonds-blip-buf", *MODELS}
    if len(selected) != len(ids) or not required <= ids or {"mockcore", "dex-fictional-data"} & ids:
        raise ValueError("unexpected Play inventory")
    missing = []
    for c in selected:
        if c["id"] == "gooseyarc":
            credit = (c.get("copyright") or "").strip()
            if not credit or "pending owner confirmation" in credit.casefold():
                missing.append("product copyright")
        grant = (c.get("audit") or {}).get("ownerConfirmed")
        # A previous internal-only review must not become public by merely renaming the scope.
        cid = c["id"]
        if (cid in MODELS or cid.startswith(("core-", "mgba-", "melonds-"))) and (
                c.get("review") or {}).get("publicRelease") != "APPROVED":
            missing.append(c["id"])
            continue
        if (c["scope"] != "shipped" or c["status"] != "APPROVED" or c.get("conditions") or c.get("openQuestions")
                or not isinstance(grant, str) or not grant.strip()):
            missing.append(c["id"])
    if missing:
        raise ValueError("missing public distribution grants: " + ", ".join(sorted(missing)))
    # Apply the same exact dual-core inventory check as for local validation.
    check_local_scope(selected)


def check_local_scope(selected):
    # Same binary inventory as the integrated application. This does not grant
    # public distribution, and cannot add an arbitrary internal component.
    expected = set(("gooseyarc androidx protobuf-lite-androidx kotlin-stdlib kotlinx-coroutines "
                    "kotlinx-serialization okio jspecify jetbrains-annotations guava-listenablefuture "
                    "llvm-libcxx wordmark-noto-sans-sc brand-artwork brand-names ui-icons core-mgba "
                    "mgba-blip-buf mgba-inih mgba-hash-crc32 mgba-adapter core-melonds melonds-freebios "
                    "melonds-fatfs melonds-sha1 melonds-tiny-aes-c melonds-xxhash melonds-teakra "
                    "melonds-blip-buf melonds-adapter").split()) | set(MODELS)
    if len(selected) != len(expected) or {c["id"] for c in selected} != expected:
        raise ValueError("local Play inventory mismatch")
    for c in selected:
        if c["scope"] not in ("shipped", "internal-test") or c["status"] not in ("PENDING", "CONDITIONAL", "APPROVED"):
            raise ValueError("component unavailable for validation: " + c["id"])


def notices(profile):
    production = profile == "playProduction"
    local = profile == "playCandidate"
    if production or local:
        profile = "dual"
    inventory = json.loads((ROOT / "compliance/components.json").read_bytes())
    deps = json.loads((ROOT / "compliance/dependencies.json").read_bytes())["components"]
    for entry in deps:
        entry.pop("audit", None)
    def included(c):
        cid = c["id"]
        if cid in MODELS:
            return profile == "dual"
        for core in CORES["dual"]:
            if cid == "core-" + core or cid.startswith(core + "-"):
                return core in CORES[profile]
        return c["scope"] == "shipped" and cid not in ("mockcore", "dex-fictional-data")

    selected = [c for c in inventory["components"] if included(c)]
    if production:
        check_play_scope(selected)
    elif local:
        check_local_scope(selected)
    models = [c for c in selected if c["id"] in MODELS]
    required = sorted(MODELS) if profile == "dual" else []
    if sorted(c["id"] for c in models) != required or any(
            (c["scope"] != "internal-test" and not (
                c["scope"] == "shipped" and c["status"] == "APPROVED" and
                (c.get("audit") or {}).get("ownerConfirmed"))) or c["license"] != "MIT"
            or c["version"] != MODELS[c["id"]].revision
            or Path(MODELS[c["id"]].license_file).name not in c["licenseFiles"] for c in models):
        raise ValueError("unexpected model scope, licence or profile")
    texts = {f for c in selected for f in c.get("licenseFiles", [])}
    texts.update(c["licenseFile"] for c in deps if c.get("licenseFile"))
    # Distribute licence information, keeping internal review notes out of the app.
    fields = ("id", "name", "name_zh", "kind", "scope", "group", "purpose", "purpose_zh", "version",
              "license", "licenseFiles", "copyright", "source", "modifications")
    packaged = [{k: c[k] for k in fields if k in c} for c in selected]
    return {"inventory.json": json.dumps({"components": packaged}, ensure_ascii=False).encode(),
            "components.json": json.dumps({"components": deps}, ensure_ascii=False).encode(),
            **{"licenses/" + f: (ROOT / "licenses" / f).read_bytes() for f in texts}}


def write_notices(output, profile, payload):
    if profile in ("playProduction", "playCandidate"):
        expected = {"notices/" + k for k in payload}
        if output.is_symlink() or any(
                f.is_symlink() or (f.is_file() and f.relative_to(output).as_posix() not in expected)
                for f in output.rglob("*")):
            raise ValueError("Unexpected file in generated Play notices")
    for name, data in payload.items():
        path = output / "notices" / name
        if path.is_file() and path.read_bytes() == data:
            continue
        path.parent.mkdir(exist_ok=True, parents=True)
        path.write_bytes(data)


if __name__ == "__main__":
    profile = sys.argv[1]
    output = Path(sys.argv[2])
    payload = notices(profile)
    if profile == "playProduction":
        from check_licenses import check
        if check(strict=True)[4]:
            raise SystemExit("Strict project gate failed")
    write_notices(output, profile, payload)

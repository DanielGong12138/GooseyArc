#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Build per-profile attribution. Production needs separate scope and explicit grants."""
import hashlib
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
from repro.artifacts import MODELS

CORES = {"mgba": {"mgba"}, "melonds": {"melonds"}, "dual": {"mgba", "melonds"}}
PRODUCTION_CORES = CORES["dual"] | {"fc"}
FC_COMPONENTS = {"core-binjnes", "fc-adapter"}
FC_REVISION = "e2f5871a28ff189daa82b70be9324a42e2aaf9fd"
FC_LICENSE_SHA256 = "85a646746fecd24ea3dcfdfe814a614419826a2119048e69f09b5c62a6b1e420"
FC_UPSTREAM_SHA256 = "83b31650fdd423cab22d8324a32b2eed5ced97e66f2cd9b5f7135b077b285f23"
FC_HEADERS = {name: "Copyright (C) " + year + " Ben Smith"
              for year, files in (("2017", ("src/common.h",)), ("2018", ("src/memory.h",)),
                                  ("2021", ("src/cartdb.h", "src/emulator.c", "src/emulator.h", "src/vec.h")))
              for name in files}


def check_fc_source(content):
    """Verify the MIT text, dated modifications and the exact reviewed compilation subset."""
    root = "third_party/binjnes/"
    if hashlib.sha256(content(root + "UPSTREAM.sha256")).hexdigest() != FC_UPSTREAM_SHA256:
        raise ValueError("binjnes upstream manifest changed")
    if hashlib.sha256(content("licenses/MIT-binjnes.txt")).hexdigest() != FC_LICENSE_SHA256:
        raise ValueError("binjnes MIT notice differs")
    def manifest(name):
        rows = [line.split("  ", 1) for line in content(root + name).decode("ascii").splitlines()]
        files = {path: digest for digest, path in rows}
        if len(files) != len(rows) or files.get("LICENSE") != FC_LICENSE_SHA256:
            raise ValueError("invalid binjnes manifest")
        return files
    upstream = manifest("UPSTREAM.sha256")
    local = manifest("SHA256SUMS")
    if upstream.keys() != local.keys():
        raise ValueError("binjnes source subset differs")
    changes = content(root + "CHANGES.md")
    for name, digest in local.items():
        data = content(root + name)
        if hashlib.sha256(data).hexdigest() != digest:
            raise ValueError("binjnes source checksum mismatch: " + name)
        header = data[:512]
        if name != "LICENSE" and (FC_HEADERS[name].encode() not in header or b"MIT license" not in header):
            raise ValueError("missing binjnes copyright: " + name)
        if digest != upstream[name]:
            mark = re.search(rb"Modified (20\d\d-\d\d-\d\d(?: and 20\d\d-\d\d-\d\d)*) by ", header)
            if not mark or name.encode() not in changes or any(d not in changes for d in mark[1].split(b" and ")):
                raise ValueError("undocumented binjnes modification: " + name)
    changed = sorted(name for name in local if local[name] != upstream[name])
    return {"input": FC_UPSTREAM_SHA256, "modified": changed,
            "matching": len(local) - len(changed), "omitted": []}


def check_play_scope(selected):
    # Check the complete transitive set, including native subcomponents.
    ids = {c["id"] for c in selected}
    required = {"gooseyarc", "core-mgba", "core-melonds", "mgba-adapter", "melonds-adapter",
                "mgba-blip-buf", "melonds-blip-buf", *FC_COMPONENTS, *MODELS}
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
        if (cid in MODELS or cid in FC_COMPONENTS or cid.startswith(("core-", "mgba-", "melonds-"))) and (
                c.get("review") or {}).get("publicRelease") != "APPROVED":
            missing.append(c["id"])
            continue
        if (c["scope"] != "shipped" or c["status"] != "APPROVED" or c.get("conditions") or c.get("openQuestions")
                or not isinstance(grant, str) or not grant.strip()):
            missing.append(c["id"])
    if missing:
        raise ValueError("missing public distribution grants: " + ", ".join(sorted(missing)))
    # Apply the same exact production inventory check as for local validation.
    check_local_scope(selected)


def check_local_scope(selected):
    # Same binary inventory as the integrated application. This does not grant
    # public distribution, and cannot add an arbitrary internal component.
    expected = set(("gooseyarc androidx protobuf-lite-androidx kotlin-stdlib kotlinx-coroutines "
                    "kotlinx-serialization okio jspecify jetbrains-annotations guava-listenablefuture "
                    "llvm-libcxx wordmark-noto-sans-sc brand-artwork brand-names ui-icons core-mgba "
                    "mgba-blip-buf mgba-inih mgba-hash-crc32 mgba-adapter core-melonds melonds-freebios "
                    "melonds-fatfs melonds-sha1 melonds-tiny-aes-c melonds-xxhash melonds-teakra "
                    "melonds-blip-buf melonds-adapter").split()) | set(MODELS) | FC_COMPONENTS
    if len(selected) != len(expected) or {c["id"] for c in selected} != expected:
        raise ValueError("local Play inventory mismatch")
    for c in selected:
        if c["scope"] not in ("shipped", "internal-test") or c["status"] not in ("PENDING", "CONDITIONAL", "APPROVED"):
            raise ValueError("component unavailable for validation: " + c["id"])


def notices(profile):
    production = profile in ("playProduction", "webProduction")
    local = profile == "playCandidate"
    if production or local:
        profile = "dual"
    inventory = json.loads((ROOT / "compliance/components.json").read_bytes())
    deps = json.loads((ROOT / "compliance/dependencies.json").read_bytes())["components"]
    for entry in deps:
        entry.pop("audit", None)
    def included(c):
        cid = c["id"]
        if cid in FC_COMPONENTS:
            return production or local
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
    if production or local:
        check_fc_source(lambda path: (ROOT / path).read_bytes())
        fc = {c["id"]: c for c in selected if c["id"] in FC_COMPONENTS}
        core = fc["core-binjnes"]
        if (core["version"] != FC_REVISION or core["license"] != "MIT" or "MIT-binjnes.txt" not in core["licenseFiles"]
                or "Copyright 2021 Ben Smith" not in core["copyright"]
                or any(header not in core["copyright"] for header in FC_HEADERS.values())
                or fc["fc-adapter"]["license"] != "GPL-3.0-only"
                or "GPL-3.0.txt" not in fc["fc-adapter"]["licenseFiles"]):
            raise ValueError("invalid FC component identity or licence")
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
    if profile in ("playProduction", "webProduction", "playCandidate"):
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
    if profile in ("playProduction", "webProduction"):
        from check_licenses import check
        if check(strict=True)[4]:
            raise SystemExit("Strict project gate failed")
    write_notices(output, profile, payload)

#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Generate the CycloneDX 1.5 SBOM of GooseyArc (compliance/sbom.cdx.json).

Inputs (all local, no network):
  compliance/components.json       licence inventory (status, licence, Maven patterns)
  compliance/runtime-artifacts.txt resolved Maven artifacts packaged in the release build
  gradle.properties                product version

Usage:
  python tools/gen_sbom.py                       # rewrite compliance/sbom.cdx.json
  python tools/gen_sbom.py --check               # exit 1 if the file is stale (writes nothing)
  python tools/gen_sbom.py --gradle-deps FILE    # first refresh runtime-artifacts.txt from the output of
        ./gradlew :app:dependencies --configuration playReleaseRuntimeClasspath  (saved to FILE)

The output is deterministic (timestamp = registry "reviewed" date, serial = UUIDv5 of the content), so
the release gate can compare it byte for byte.
"""
import argparse
import hashlib
import json
import os
import sys
import uuid

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import compliance_lib as cl  # noqa: E402

TYPE_BY_KIND = {
    "first-party": "library", "library": "library", "native-runtime": "library", "font": "file",
    "brand": "file", "data": "data", "test-asset": "file", "build-tool": "application",
    "documentation": "file", "core": "library",
}
SCOPE_MAP = {"shipped": "required", "internal-test": "optional", "source": "excluded", "build": "excluded"}


def licence_entry(expr):
    if expr is None:
        return []
    ids = cl.spdx_ids(expr)
    if len(ids) == 1 and not ids[0].startswith("LicenseRef-"):
        return [{"license": {"id": ids[0]}}]
    return [{"expression": expr}]


def props(c, extra=None):
    p = [{"name": "gooseyarc:component", "value": c["id"]},
         {"name": "gooseyarc:status", "value": c["status"]},
         {"name": "gooseyarc:scope", "value": c["scope"]}]
    for k, v in (extra or {}).items():
        p.append({"name": k, "value": v})
    return p


def build_sbom():
    reg = cl.load_registry()
    comps = reg["components"]
    version = cl.read_version_name()
    artifacts = cl.load_artifacts()
    out = []
    shipped_refs = []

    for gav in artifacts:
        g, a, v = gav.split(":")
        owners = cl.maven_owner(gav, comps)
        purl = "pkg:maven/%s/%s@%s" % (g, a, v)
        entry = {"type": "library", "bom-ref": purl, "group": g, "name": a, "version": v, "purl": purl,
                 "scope": "required"}
        if len(owners) == 1:
            c = owners[0]
            entry["licenses"] = licence_entry(c["license"])
            entry["properties"] = props(c, {"gooseyarc:bom": "true"} if a.endswith("-bom") else None)
        else:
            entry["properties"] = [{"name": "gooseyarc:status", "value": "UNKNOWN"}]
        out.append(entry)
        shipped_refs.append(purl)

    for c in comps:
        if c["scope"] not in SCOPE_MAP or c.get("maven") or c["id"] == "gooseyarc":
            continue
        if c["kind"] == "trademark":
            continue  # a name is not a deliverable artifact; covered by RIGHTS_CHECKLIST.md
        ref = "gooseyarc:" + c["id"]
        entry = {"type": TYPE_BY_KIND.get(c["kind"], "file"), "bom-ref": ref, "name": c["name"],
                 "version": c.get("version") or "n/a", "scope": SCOPE_MAP[c["scope"]],
                 "licenses": licence_entry(c["license"]), "properties": props(c)}
        if c.get("copyright"):
            entry["copyright"] = c["copyright"]
        if c.get("source", "").startswith("http"):
            entry["externalReferences"] = [{"type": "vcs", "url": c["source"]}]
        out.append(entry)
        if c["scope"] == "shipped":
            shipped_refs.append(ref)

    app = next(c for c in comps if c["id"] == "gooseyarc")
    body = {
        "bomFormat": "CycloneDX",
        "specVersion": "1.5",
        "version": 1,
        "metadata": {
            "timestamp": reg["reviewed"] + "T00:00:00Z",
            "tools": {"components": [{"type": "application", "name": "tools/gen_sbom.py", "version": "1"}]},
            "component": {
                "type": "application", "bom-ref": "gooseyarc:app", "name": "GooseyArc", "version": version,
                "purl": "pkg:generic/gooseyarc@" + version, "licenses": licence_entry(app["license"]),
                "properties": props(app),
            },
            "properties": [
                {"name": "gooseyarc:artifactSource", "value": cl.ARTIFACTS},
                {"name": "gooseyarc:inventory", "value": cl.REGISTRY},
                {"name": "gooseyarc:note", "value": "Candidate cores and not-shipped data sources are tracked in the inventory but are not part of this product."},
            ],
        },
        "components": out,
        "dependencies": [{"ref": "gooseyarc:app", "dependsOn": sorted(shipped_refs)}],
    }
    digest = hashlib.sha256(json.dumps(body, sort_keys=True).encode("utf-8")).hexdigest()
    body["serialNumber"] = "urn:uuid:" + str(uuid.uuid5(uuid.NAMESPACE_URL, "gooseyarc-sbom:" + digest))
    ordered = {k: body[k] for k in ["bomFormat", "specVersion", "serialNumber", "version", "metadata", "components", "dependencies"]}
    return json.dumps(ordered, indent=2, ensure_ascii=False) + "\n"


def refresh_artifacts(deps_file):
    with open(deps_file, encoding="utf-8", errors="replace") as f:
        gavs = cl.parse_gradle_dependencies(f.read())
    if not gavs:
        raise SystemExit("no dependencies parsed from " + deps_file)
    header = [
        "# Resolved runtime Maven artifacts packaged in the playRelease build (web is identical).",
        "# Generated by tools/gen_sbom.py --gradle-deps from",
        "#   ./gradlew :app:dependencies --configuration playReleaseRuntimeClasspath",
        "# Licence grouping: compliance/components.json (maven patterns)",
    ]
    with open(cl.path(cl.ARTIFACTS), "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(header + gavs) + "\n")
    print("wrote %s (%d artifacts)" % (cl.ARTIFACTS, len(gavs)))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--check", action="store_true", help="only compare, exit 1 if stale")
    ap.add_argument("--gradle-deps", metavar="FILE", help="refresh runtime-artifacts.txt from gradle output first")
    args = ap.parse_args()
    if args.gradle_deps and not args.check:
        refresh_artifacts(args.gradle_deps)
    text = build_sbom()
    target = cl.path(cl.SBOM)
    current = open(target, encoding="utf-8").read() if os.path.exists(target) else None
    if args.check:
        print("SBOM up to date" if current == text else "SBOM STALE: run python tools/gen_sbom.py")
        return 0 if current == text else 1
    with open(target, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    print("wrote %s (%d components)" % (cl.SBOM, json.loads(text)["components"].__len__()))
    return 0


if __name__ == "__main__":
    sys.exit(main())

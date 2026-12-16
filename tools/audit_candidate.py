#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Check APKs against stripped Gradle outputs. Play also requires the external identity checks."""
import hashlib
import json
import sys
import uuid
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from candidate import CORES, PRODUCTION_CORES, ROOT, notices
from compliance_lib import load_artifacts
import make_source_pack as pack
from repro.artifacts import check_model_bom, is_model_path, model_components, sha as file_sha, stream_digest

ABI = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86_64": (2, 62)}
ANDROIDX = {"libandroidx.graphics.path.so", "libdatastore_shared_counter.so"}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def reference(profile, abi, lib):
    if lib in ANDROIDX:
        module = "app"
        variant = profile if profile in ("webProduction", "playProduction") else "web" + profile.capitalize()
    else:
        module = "engine/runtime" if lib == "libga_runtime.so" else "cores/" + lib[6:-3]
        variant = "release"
    base = ROOT / module / "build/intermediates/stripped_native_libs" / variant
    path, = base.glob("*/out/lib/" + abi + "/" + lib)
    return sha(path.read_bytes())


def inspect(z, profile, lookup=reference, *, model_records=None):
    production = profile in ("webProduction", "playProduction")
    cores = PRODUCTION_CORES if production else CORES[profile]
    names = z.namelist()
    require(len(names) == len(set(names)), "duplicate ZIP entry")
    require(not any(n.lower().endswith(".nes") for n in names), "unexpected FC cartridge image")
    libs = ANDROIDX | {"libga_runtime.so"} | {"libga_" + c + ".so" for c in cores}
    expected = {"lib/" + a + "/" + f for a in ABI for f in libs}
    require({n for n in names if n.endswith(".so")} == expected, "unexpected native set")
    assets = {"assets/notices/" + k: v for k, v in notices(profile).items()}
    require({n for n in names if n.startswith("assets/notices/") and not n.endswith("/")} == set(assets),
            "notice set mismatch")
    for n, data in assets.items():
        require(z.read(n) == data, "wrong notice " + n)
    has_model = any(is_model_path(n) for n in names)
    require(production or profile == "dual" or not has_model, "unexpected model profile")
    if production or profile == "dual":
        verified = model_components(z)
        if model_records is not None:
            model_records.extend(verified)
    result = {}
    for n in names:
        if is_model_path(n):
            continue  # Verified against the pinned hashes without materialising the weights.
        if n in expected:
            data = z.read(n)
            _, abi, lib = n.split("/")
            require(data[:4] == b"\x7fELF" and data[5:6] == b"\x01" and
                    (data[4], int.from_bytes(data[18:20], "little")) == ABI[abi], "wrong ELF ABI")
            digest = sha(data)
            require(digest == lookup(profile, abi, lib), "module digest mismatch " + n)
            result[n] = digest
        else:
            with z.open(n) as stream:
                require(stream.read(4) != b"\x7fELF", "hidden native file")
                if not n.endswith(".dex"):
                    stream_digest(stream)  # Drain through CRC without buffering arbitrary assets.
        if n.endswith(".dex"):
            data = z.read(n)
            for token in (b"Mossbun", b"Tidebell", b"Emberwisp", b"Pebblefife", b"Duskveil",
                          b"Goosebeacon", b"mock-options.txt", b"androidx/compose/ui/test/"):
                require(token not in data, "unexpected development code")
    return result


def bom(profile, apk, graph, *, verified_manifest=None):
    production = profile in ("playProduction","webProduction")
    cores = PRODUCTION_CORES if production else CORES[profile]
    variant = profile if production else "web" + profile.capitalize()
    rows = graph.read_text(encoding="utf8").splitlines()
    require({r for r in rows if r.startswith(":cores:")} == {":cores:" + c for c in cores},
            "unexpected core dependency")
    require(sorted(r for r in rows if not r.startswith(":")) == sorted(load_artifacts()), "Maven graph mismatch")
    models = []
    with zipfile.ZipFile(apk) as z:
        native = inspect(z, profile, model_records=models)
    inventory = json.loads(notices(profile)["inventory.json"])["components"]
    ids = {c["id"] for c in inventory}
    doc = json.loads((ROOT / "compliance/sbom.cdx.json").read_bytes())
    def owner(c):
        return next(p["value"] for p in c["properties"] if p["name"] == "gooseyarc:component")
    components = [c for c in doc["components"] if owner(c) in ids]
    for c in components:
        c["scope"] = "required"
    for core in cores:
        require(("core-binjnes" if core == "fc" else "core-" + core) in {owner(c) for c in components}, "core missing from SBOM")
    for name, digest in sorted(native.items()):
        lib = Path(name).name
        group = "androidx" if lib in ANDROIDX else "gooseyarc" if lib == "libga_runtime.so" else lib[6:-3]
        refs = [c["id"] for c in inventory if c["id"] in (group, "core-" + group) or c["id"].startswith(group + "-")]
        if group == "fc":
            refs.append("core-binjnes")
        components.append({"type": "file", "bom-ref": name, "name": name,
                           "hashes": [{"alg": "SHA-256", "content": digest}],
                           "properties": [{"name": "gooseyarc:owners", "value": ",".join(refs)}]})
    components.extend(models)
    doc["components"] = components
    doc["dependencies"] = [{"ref": "gooseyarc:app", "dependsOn": sorted(c["bom-ref"] for c in components)}]
    if production or profile == "dual":
        check_model_bom(doc, models)
    digest = file_sha(apk)
    meta = doc["metadata"]
    meta.pop("timestamp", None)
    meta["component"]["hashes"] = [{"alg": "SHA-256", "content": digest}]
    if production:
        expected = pack.production_version((ROOT / "release-config/channels.properties").read_text("ascii"), profile)
        require(verified_manifest and verified_manifest["versionName"] == expected[0] and
                str(verified_manifest["versionCode"]) == expected[1] and
                verified_manifest["package"] == "com.gooseyarc.emulator", "production manifest required")
        meta["component"]["version"] = verified_manifest["versionName"]
    else:
        meta["component"]["version"] += "-internal-" + profile
    meta["component"].pop("purl", None)
    meta["properties"] = [{"name": "gooseyarc:variant", "value": variant},
                          {"name": "gooseyarc:graphSha256", "value": sha(graph.read_bytes())}]
    if production:
        meta["properties"].extend([{"name": "gooseyarc:" + field, "value": verified_manifest[field]}
                                   for field in ("package", "versionCode")])
    doc["serialNumber"] = "urn:uuid:" + str(uuid.uuid5(uuid.NAMESPACE_URL, digest))
    return doc


if __name__ == "__main__":
    profile, apk, graph, target = sys.argv[1:]
    require(profile in CORES, "use play_artifacts.py for production")
    doc = bom(profile, Path(apk), Path(graph))
    Path(target).write_text(json.dumps(doc, indent=2) + "\n", encoding="utf8")
    print("PASS internal", profile, apk)

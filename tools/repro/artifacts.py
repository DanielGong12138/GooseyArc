# SPDX-License-Identifier: GPL-3.0-only
"""Source-pack and artifact checks for the internal dual build. Standard library only."""
import hashlib
import json
import re
import struct
import tarfile
import uuid
import zipfile
from pathlib import Path, PureWindowsPath
from typing import NamedTuple

SRC = "gooseyarc-src"
META = {"SOURCE_PACK/" + name for name in ("SOURCE_PACK.json", "MANIFEST.sha256", "BUILD_INSTRUCTIONS.md")}
GATE = "release-config/local-signing.properties"
APK = "app-web-dual.apk"
AAB = "app-web-dual.aab"
GRAPH = "dual.runtime.txt"
BOM = "dual.cdx.json"
BUNDLE_BOM = "dual.aab.cdx.json"
DEPENDENCIES = "BUNDLE-METADATA/com.android.tools.build.libraries/dependencies.pb"
ROOT = Path(__file__).resolve().parents[2]
WEIGHTS = "translation/weights.gam"
MARKER = "translation/weights.sha256"
EXTERNAL_WEIGHTS = "gooseyarc:on-demand:" + WEIGHTS


class Model(NamedTuple):
    upstream: str
    revision: str
    manifest: str
    license_file: str
    exporters: tuple
    assets: tuple

    @property
    def sources(self):
        return (self.manifest, *self.exporters, self.license_file)


MODELS = {
    "m2m100-418m": Model("facebook/m2m100_418M", "55c2e61bbf05dfb8d7abccdc3fae6fc8512fd636",
                          "tools/translation/model-origin.json", "licenses/MIT-M2M100.txt",
                          ("tools/translation/export_vocab.py", "tools/translation/export_m2m100.py"),
                          (WEIGHTS, "translation/bpe.gam")),
    "braille-ml-v2": Model("WvdL12/MultilabelBrailleOCR/base_ml_model_v2", "ac4141943cf026c3cba247ec40cf653e349cb995",
                           "tools/translation/braille-origin.json", "licenses/MIT-Braille.txt",
                           ("tools/translation/export_braille.py",), ("translation/braille.gam",)),
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def stream_digest(stream, length=None):
    h = hashlib.sha256()
    while length is None or length:
        part = stream.read(1 << 20 if length is None else min(length, 1 << 20))
        if not part:
            require(length is None, "short read")
            break
        h.update(part)
        if length is not None:
            length -= len(part)
    return h.hexdigest()


def sha(path):
    with path.open("rb") as stream:
        return stream_digest(stream)


def model_assets():
    assets = {}
    for spec in MODELS.values():
        origin = json.loads((ROOT / spec.manifest).read_bytes())
        require(origin.get("model") == spec.upstream and origin.get("declared_license") == "MIT"
                and origin.get("revision") == spec.revision and set(origin.get("assets", {})) == set(spec.assets),
                "model origin " + spec.manifest)
        assets.update(origin["assets"])
    for entry in assets.values():
        require(isinstance(entry["bytes"], int) and entry["bytes"] > 0
                and re.fullmatch("[0-9a-f]{64}", entry["sha256"]), "invalid model digest or size")
    return assets


def model_delivery(on_demand):
    """Uncompressed bytes. The marker is part of the archive, the referenced file is not."""
    packaged = model_assets().copy()
    external = {}
    if on_demand:
        external[WEIGHTS] = packaged.pop(WEIGHTS)
        marker = (external[WEIGHTS]["sha256"] + "\n").encode("ascii")
        packaged[MARKER] = {"bytes": len(marker), "sha256": digest(marker)}
    return {"mode": "on-demand" if on_demand else "bundled",
            "packaged": packaged, "packagedBytes": sum(x["bytes"] for x in packaged.values()),
            "onDemand": external, "onDemandBytes": sum(x["bytes"] for x in external.values())}


def is_model_path(name):
    low = name.lower()
    return (low.endswith((".gam", "/weights.sha256")) or low == "weights.sha256"
            or ("/assets/translation/" in "/" + low and not low.endswith("/")))


def model_components(archive, prefix="", hashes=None):
    """Validate the packaged assets against the pinned source manifest, then describe those exact bytes."""
    marker = prefix + "assets/" + MARKER
    found = [n for n in archive.namelist() if is_model_path(n)]
    delivery = model_delivery(marker in found)
    assets = {prefix + "assets/" + name: spec for name, spec in delivery["packaged"].items()}
    require(sorted(found) == sorted(assets), "missing, duplicate or unexpected translation asset")
    owners = {prefix + "assets/" + asset: cid for cid, model in MODELS.items() for asset in model.assets}
    owners[marker] = owners[prefix + "assets/" + WEIGHTS]
    licenses = {prefix + "assets/notices/" + m.license_file: sha(ROOT / m.license_file) for m in MODELS.values()}
    for name in licenses:
        require(archive.namelist().count(name) == 1, "model licence missing or duplicated " + name)
    for name, spec in assets.items():
        info = archive.getinfo(name)
        if name == marker:
            require(info.file_size == 65 and info.compress_type in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED),
                    "invalid weights checksum marker")
            continue
        # AAB is a transport archive. Bundletool applies BundleConfig when creating mmap-ready APKs.
        stored = info.compress_type == zipfile.ZIP_STORED and info.file_size == info.compress_size
        if prefix == "base/" and not stored and "BundleConfig.pb" in archive.namelist():
            config = archive.read("BundleConfig.pb")
            globs = (b"**[gG][aA][mM]", b"**.gam", b"**.[gG][aA][mM]", b"**/*.gam", b"**/*.[gG][aA][mM]")
            stored = info.compress_type == zipfile.ZIP_DEFLATED and any(
                b"\x0a" + bytes([len(g)]) + g in config for g in globs)
        require(stored and info.file_size == spec["bytes"],
                "model must be stored uncompressed in the APK at the expected size " + name)
    if hashes is None:
        hashes = {}
        for name in [*licenses, *assets]:
            with archive.open(name) as stream:
                hashes[name] = stream_digest(stream)
    for name, expected in licenses.items():
        require(hashes.get(name) == expected, "model notice mismatch " + name)
    if delivery["onDemand"]:
        weights = delivery["onDemand"][WEIGHTS]
        for info in archive.infolist():
            if info.file_size == weights["bytes"]:
                if info.filename in hashes:
                    value = hashes[info.filename]
                else:
                    with archive.open(info) as stream:
                        value = stream_digest(stream)
                require(value != weights["sha256"], "unexpected embedded on-demand weights")
    components = []
    for name, spec in sorted(assets.items()):
        info = archive.getinfo(name)
        require(hashes[name] == spec["sha256"], "model payload mismatch " + name)
        components.append({"type": "file", "bom-ref": name, "name": name, "scope": "required",
                           "licenses": [{"license": {"id": "MIT"}}],
                           "hashes": [{"alg": "SHA-256", "content": hashes[name]}],
                           "properties": [{"name": "gooseyarc:owners", "value": owners[name]},
                                          {"name": "gooseyarc:bytes", "value": str(info.file_size)}]})
        if name == marker:
            components[-1].pop("licenses")  # Generated checksum, not a copy of the third-party model.
            components[-1]["properties"].append({"name": "gooseyarc:verifies", "value": EXTERNAL_WEIGHTS})
    if delivery["onDemand"]:
        components.append({"type": "file", "bom-ref": EXTERNAL_WEIGHTS, "name": WEIGHTS, "scope": "optional",
                           "licenses": [{"license": {"id": "MIT"}}],
                           "hashes": [{"alg": "SHA-256", "content": weights["sha256"]}],
                           "properties": [{"name": "gooseyarc:owners", "value": owners[marker]},
                                          {"name": "gooseyarc:bytes", "value": str(weights["bytes"])},
                                          {"name": "gooseyarc:delivery", "value": "on-demand"}]})
    return components


def check_model_bom(doc, files):
    components = doc["components"]
    dependencies = set(doc["dependencies"][0]["dependsOn"])
    registry = json.loads((ROOT / "compliance/components.json").read_bytes())["components"]
    for cid, spec in MODELS.items():
        entry, = [c for c in registry if c["id"] == cid]
        scope = entry["scope"]
        require(scope == "internal-test" or (scope == "shipped" and entry["status"] == "APPROVED"
                and (entry.get("audit") or {}).get("ownerConfirmed")), "unapproved model scope " + cid)
        ref = "gooseyarc:" + cid
        owners = [c for c in components if c["bom-ref"] == ref]
        require(len(owners) == 1 and ref in dependencies, "missing or duplicate model SBOM component " + cid)
        owner = owners[0]
        props = {p["name"]: p["value"] for p in owner["properties"]}
        require(owner["scope"] == "required" and owner["version"] == spec.revision
                and props.get("gooseyarc:component") == cid and props.get("gooseyarc:scope") == scope
                and owner["licenses"] == [{"license": {"id": "MIT"}}], "model SBOM component " + cid)
    actual = [c for c in components if is_model_path(c["bom-ref"])]
    require(actual == files and {c["bom-ref"] for c in files} <= dependencies,
            "model SBOM file mismatch")


def save(path, record):
    path.write_bytes((json.dumps(record, ensure_ascii=False, indent=2) + "\n").encode())


def safe_name(name):
    require(name in META or name.startswith(SRC + "/"), "unexpected source prefix")
    require(len(name) <= 240 and not re.search(r'[<>:"\\|?*\x00-\x1f]', name), "unsafe name")
    for part in name.split("/"):
        require(part and not part.endswith((".", " ")) and not PureWindowsPath(part).is_reserved()
                and part.casefold() not in {".git", ".gradle", ".cxx", "local.properties", Path(GATE).name}
                and not part.lower().endswith((".jks", ".keystore", ".p12")), "unsafe source path")


def unpack(pack, directory=None, *, variant="dual"):
    """Check every source member before writing it. Do not use tar metadata as output paths blindly."""
    h = sha(pack)
    require(Path(str(pack) + ".sha256").read_text("utf8").strip() == h + "  " + pack.name, "source SHA-256")
    members, names, total = {}, set(), 0
    with tarfile.open(pack, "r:gz") as tf:
        for m in tf:
            safe_name(m.name)
            total += m.size
            require(m.type in (tarfile.REGTYPE, tarfile.AREGTYPE) and not m.linkname and not m.sparse
                    and 0 <= m.size <= 150 << 20 and total <= 640 << 20 and len(names) < 15000,
                    "unexpected source member or size")
            require(m.name.casefold() not in names, "duplicate source member")
            names.add(m.name.casefold())
            members[m.name] = m

        def read(key):
            return tf.extractfile(members[key]).read()

        info = json.loads(read("SOURCE_PACK/SOURCE_PACK.json"))
        commit = info["commit"]
        require(info["schema"] == "gooseyarc-source-pack/2" and info["variant"] == variant and variant in ("dual", "playProduction", "webProduction")
                and re.fullmatch("[0-9a-f]{40}", commit)
                and pack.name.endswith("-" + variant + "-source-" + commit[:12] + ".tar.gz"), "source identity")
        entries = {}
        for line in read("SOURCE_PACK/MANIFEST.sha256").decode().splitlines():
            expected, name = line.split("  ", 1)
            require(name.startswith(SRC + "/") and name not in entries, "manifest duplicate or prefix")
            entries[name] = expected
        require(set(members) == set(entries) | META and len(entries) == info["files"], "source coverage")
        if directory is not None:
            directory.mkdir()
            require(directory.resolve() == directory, "unexpected checkout redirection")
        for name in members:
            data = read(name)
            if name in META:
                entries[name] = digest(data)
            require(digest(data) == entries[name], "source entry mismatch")
            if directory is not None:
                path = directory / name
                require(directory in path.resolve().parents, "source path escapes checkout")
                path.parent.mkdir(parents=True, exist_ok=True)
                with path.open("xb") as output:
                    output.write(data)
        return {"commit": commit, "source": h, "files": info["files"],
                "manifest": entries["SOURCE_PACK/MANIFEST.sha256"], "toolchain": info["toolchain"]}, entries


def check_disk(directory, entries):
    require(not (directory / SRC / GATE).exists(), "local configuration still attached")
    for name, expected in entries.items():
        path = directory / name
        require(path.resolve() == path and sha(path) == expected, "source changed: " + name)


def zip_hashes(path):
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        require(len(names) == len(set(names)), "duplicate ZIP entry")
        hashes = {}
        for name in names:
            with archive.open(name) as stream:
                hashes[name] = stream_digest(stream)
        return hashes


def apk_info(path, signed):
    entries = zip_hashes(path)
    with zipfile.ZipFile(path) as archive:
        cd = archive.start_dir
        model_components(archive, hashes=entries)
    with path.open("rb") as raw:
        require(cd >= 24, "short ZIP prefix")
        raw.seek(cd - 24)
        size, magic, marker = struct.unpack("<Q16s4s", raw.read(28))
    require(marker == b"PK\x01\x02", "ZIP central directory")
    block = magic == b"APK Sig Block 42"
    require(block == signed and not any(re.fullmatch(r"META-INF/[^/]+\.(RSA|DSA|EC|SF)", n, re.I)
                                        for n in entries), "unexpected APK signature layout")
    require({"classes.dex", "AndroidManifest.xml", "assets/dexopt/baseline.prof", "assets/dexopt/baseline.profm"}
            <= entries.keys(), "required DEX, manifest or baseline profile missing")
    require(not any("version-control-info.textproto" in n or n.endswith("mockcore.so") for n in entries),
            "unexpected VCS metadata or development core")
    pairs = {}
    if block:
        begin = cd - size - 8
        require(0 <= begin < cd-24, "APK block bounds")
        with path.open("rb") as raw:
            raw.seek(begin)
            require(struct.unpack("<Q", raw.read(8))[0] == size, "APK block size")
            offset = begin + 8
            while offset < cd-24:
                require(offset + 12 <= cd-24, "short APK block entry")
                length, key = struct.unpack("<QI", raw.read(12))
                end = offset + length + 8
                require(length >= 4 and end <= cd-24 and hex(key) not in pairs, "APK block entry")
                pairs[hex(key)] = stream_digest(raw, length - 4)
                offset = end
        require(offset == cd-24 and "0x504b4453" not in pairs and "0x7109871a" in pairs,
                "expected v2 signature without the encrypted SDK data pair")
    return entries, pairs


def check_bom(apk, sbom, graph):
    doc = json.loads(sbom.read_bytes())
    meta = doc["metadata"]
    props = {p["name"]: p["value"] for p in meta["properties"]}
    require(props["gooseyarc:variant"] == "webDual" and props["gooseyarc:graphSha256"] == sha(graph)
            and meta["component"]["hashes"] == [{"alg": "SHA-256", "content": sha(apk)}], "APK SBOM identity")
    hashes = zip_hashes(apk)
    with zipfile.ZipFile(apk) as archive:
        check_model_bom(doc, model_components(archive, hashes=hashes))
    native = {n: h for n, h in hashes.items() if n.endswith(".so")}
    expected = {c["bom-ref"]: c["hashes"][0]["content"] for c in doc["components"] if c["bom-ref"].endswith(".so")}
    require(native == expected and native, "APK SBOM native mismatch")
    return native


def pair_bundle(bundle, apk, sbom, output):
    """Bind an additional CycloneDX document to the exact bundle after matching the base payload."""
    app = zip_hashes(apk)
    data = zip_hashes(bundle)
    pairs = {"base/" + ("dex/" if n.endswith(".dex") else "") + n: h for n, h in app.items()
             if n.endswith((".so", ".dex")) or is_model_path(n) or n.startswith("assets/notices/")}
    observed = {n: h for n, h in data.items() if n.endswith((".so", ".dex")) or is_model_path(n) or n.startswith("base/assets/notices/")}
    require(pairs == observed and DEPENDENCIES in data and "base/manifest/AndroidManifest.xml" in data,
            "bundle payload or dependency metadata mismatch")
    doc = json.loads(sbom.read_bytes())
    with zipfile.ZipFile(apk) as archive:
        check_model_bom(doc, model_components(archive, hashes=app))
    with zipfile.ZipFile(bundle) as archive:
        bundle_models = model_components(archive, "base/", data)
    bundle_sha = sha(bundle)
    apk_sha = sha(apk)
    require(doc["metadata"]["component"]["hashes"] == [{"alg": "SHA-256", "content": apk_sha}],
            "unpaired APK SBOM")
    doc["metadata"]["component"]["hashes"] = [{"alg": "SHA-256", "content": bundle_sha}]
    doc["metadata"]["properties"].extend([
        {"name": "gooseyarc:format", "value": "AAB"},
        {"name": "gooseyarc:pairedApkSha256", "value": apk_sha},
        {"name": "gooseyarc:bundleDependenciesSha256", "value": data[DEPENDENCIES]},
    ])
    doc["metadata"]["tools"]["components"].append({"type": "application", "name": "tools/repro/artifacts.py", "version": "1"})
    for c in doc["components"]:
        if c["bom-ref"].startswith(("lib/", "assets/translation/")):
            c["bom-ref"] = c["name"] = "base/" + c["bom-ref"]
            require(c["hashes"][0]["content"] == data[c["bom-ref"]], "bundle file SBOM mismatch")
    doc["dependencies"][0]["dependsOn"] = sorted(c["bom-ref"] for c in doc["components"])
    check_model_bom(doc, bundle_models)
    doc["serialNumber"] = "urn:uuid:" + str(uuid.uuid5(uuid.NAMESPACE_URL, bundle_sha))
    save(output, doc)
    return {"payloadMatches": len(pairs), "dependencySHA256": data[DEPENDENCIES]}

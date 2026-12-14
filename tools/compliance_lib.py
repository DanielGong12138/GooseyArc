#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Shared helpers for the GooseyArc licence tools (check_licenses.py, gen_sbom.py).

Standard library only, Python 3.8+. Nothing here writes files or uses the network.
"""
import fnmatch
import json
import os
import re
import subprocess

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REGISTRY = "compliance/components.json"
ARTIFACTS = "compliance/runtime-artifacts.txt"
NOTICES = "compliance/dependencies.json"
SBOM = "compliance/sbom.cdx.json"
REUSE_TOML = "REUSE.toml"

LEVELS = ["APPROVED", "CONDITIONAL", "PENDING", "BLOCKED", "UNKNOWN"]  # best -> worst
GATE_SCOPES = {"shipped", "source", "build", "internal-test"}
# Third-party source kept exactly as upstream ships it: its licence comes from REUSE.toml, not from SPDX file headers.
UPSTREAM_KINDS = {"core"}

# AGENTS.md §3.1 (licences allowed in anything we distribute).
WHITELIST = {
    "MIT", "BSD-2-Clause", "BSD-3-Clause", "ISC", "Zlib", "Apache-2.0", "Unicode-3.0", "BSL-1.0",
    "OFL-1.1", "GPL-3.0-only", "GPL-3.0-or-later", "GPL-2.0-or-later", "LGPL-2.1-or-later",
    "LGPL-3.0-only", "LGPL-3.0-or-later", "MPL-2.0", "CC0-1.0", "Unlicense",
    "LLVM-exception",  # only valid after "Apache-2.0 WITH"
}
# AGENTS.md §3.2 (never). NC / ND variants are matched by prefix below.
BLACKLIST = {"GPL-2.0-only", "GPL-2.0", "SSPL-1.0", "BUSL-1.1", "CC-BY-NC-4.0", "CC-BY-ND-4.0"}
BLACKLIST_PREFIXES = ("CC-BY-NC", "CC-BY-ND", "LicenseRef-NonCommercial", "LicenseRef-Proprietary")
# Tools that are never redistributed may use these in addition to the whitelist.
BUILD_ONLY_ALLOWED = {"EPL-1.0", "PSF-2.0", "Classpath-exception-2.0", "LicenseRef-Android-SDK-License",
                      "HPND"}  # HPND: Pillow (tools/brand only; D-133, text in the installed Pillow dist-info)
# A GPL-2.0-only *tool* with the Classpath exception is fine for building (the JDK); it is never shipped.
BUILD_ONLY_EXPRESSIONS = {"GPL-2.0-only WITH Classpath-exception-2.0"}
# LicenseRefs that describe non-code material handled outside the gate.
NEUTRAL_REFS = {"LicenseRef-Licence-Text", "LicenseRef-GooseyArc-Internal", "LicenseRef-PokeAPI-Data-Pending"}
# Verified LicenseRefs (D-133 §5.1): licences that have no exact SPDX id, whose original text was read in the
# upstream file and is reproduced in licenses/, and that are permissive and GPL-3.0-compatible on their face.
# Recognising an id here only means "known licence with original text"; it approves no component. A component
# using one must list the text file in licenseFiles (checked by tools/check_licenses.py). Open legal points are
# recorded per component (e.g. effectiveness of public-domain dedications: counsel to confirm).
VERIFIED_LICENSEREFS = {
    "LicenseRef-FatFs": "FatFs-ChaN.txt",                 # melonDS src/fatfs (ChaN); 1-condition BSD-style, text says GPL-compatible
    "LicenseRef-PublicDomain": "PublicDomain-declarations.txt",  # sha1 (melonDS), MurmurHash3 + mingw getopt.h (mGBA)
    "LicenseRef-Gary-Brown-CRC32": "Gary-Brown-CRC32.txt",  # mGBA src/util/crc32.c: "use ... as desired without restriction"
}

CODE_EXT = {".kt", ".kts", ".java", ".c", ".cc", ".cpp", ".h", ".hpp", ".py", ".sh", ".ps1", ".cmake", ".glsl", ".js", ".ts"}
ASSET_EXT = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".svg", ".ttf", ".otf", ".woff", ".woff2",
             ".mp3", ".ogg", ".wav", ".flac", ".mp4", ".webm", ".glsl", ".so", ".dll", ".dylib"}
# Paths handled by their own processes and never part of this repository's packages.
EXCLUDED_PREFIXES = ("website/",)


def path(rel):
    return os.path.join(ROOT, rel)


def read_json(rel):
    with open(path(rel), encoding="utf-8") as f:
        return json.load(f)


def load_registry():
    return read_json(REGISTRY)


def read_version_name():
    with open(path("gradle.properties"), encoding="utf-8") as f:
        for line in f:
            if line.startswith("gooseyarc.versionName="):
                return line.split("=", 1)[1].strip()
    return "unknown"


def load_artifacts(rel=ARTIFACTS):
    out = []
    with open(path(rel), encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line and not line.startswith("#"):
                out.append(line)
    return out


_DEP_LINE = re.compile(r"^[^A-Za-z0-9]*?--- (\S+)(?: -> (\S+))?")


def parse_gradle_dependencies(text):
    """Return sorted 'group:artifact:version' from `gradlew :app:dependencies` output (resolved versions)."""
    found = set()
    for line in text.splitlines():
        m = _DEP_LINE.match(line)
        if not m:
            continue
        coord, repl = m.group(1), m.group(2)
        if coord == "project" or coord.startswith("project"):
            continue
        parts = coord.split(":")
        if len(parts) < 2:
            continue
        group, art = parts[0], parts[1]
        ver = parts[2] if len(parts) > 2 else None
        if repl:
            ver = repl.split(":")[-1]
        if not ver:
            continue
        found.add("%s:%s:%s" % (group, art, ver))
    return sorted(found)


def git_files():
    try:
        out = subprocess.run(["git", "ls-files", "--cached", "--others", "--exclude-standard", "-z"],
                             cwd=ROOT, capture_output=True, check=True).stdout
        files = [p for p in out.decode("utf-8").split("\0") if p]
    except Exception:
        files = []
        # Unpacked source package (tools/make_source_pack.py): its manifest is the exact file list, so local files
        # the builder had to add (local.properties, signing config) are not mistaken for unregistered content.
        manifest = os.path.join(os.path.dirname(ROOT), "SOURCE_PACK", "MANIFEST.sha256")
        prefix = os.path.basename(ROOT) + "/"
        if os.path.isfile(manifest):
            with open(manifest, encoding="utf-8") as f:
                for line in f:
                    name = line.rstrip("\n").split("  ", 1)[-1]
                    if name.startswith(prefix):
                        files.append(name[len(prefix):])
            return sorted(f for f in files if os.path.isfile(path(f)) and not f.startswith(EXCLUDED_PREFIXES))
        for d, dirs, fs in os.walk(ROOT):
            dirs[:] = [x for x in dirs if x not in {".git", ".gradle", "build", ".cxx", "node_modules"}]
            for f in fs:
                files.append(os.path.relpath(os.path.join(d, f), ROOT).replace("\\", "/"))
    return sorted(f for f in files if os.path.isfile(path(f)) and not f.startswith(EXCLUDED_PREFIXES))


def glob_match(rel, pattern):
    if pattern.endswith("/**"):
        return rel.startswith(pattern[:-2])
    return fnmatch.fnmatchcase(rel, pattern)


def owning_component(rel, components):
    """Component whose `paths` pattern matches `rel` most specifically (longest pattern wins)."""
    best, best_len = None, -1
    for c in components:
        for p in c.get("paths", []):
            if glob_match(rel, p) and len(p) > best_len:
                best, best_len = c, len(p)
    return best


def maven_owner(gav, components):
    ga = ":".join(gav.split(":")[:2])
    owners = []
    for c in components:
        if any(fnmatch.fnmatchcase(ga, x) for x in c.get("mavenExclude", [])):
            continue
        if any(fnmatch.fnmatchcase(ga, x) for x in c.get("maven", [])):
            owners.append(c)
    return owners


def spdx_ids(expr):
    """Licence ids in an SPDX expression ('A WITH B AND (C OR D)' -> [A, B, C, D])."""
    if not expr:
        return []
    tokens = re.split(r"[\s()]+", expr)
    return [t for t in tokens if t and t not in {"AND", "OR", "WITH"}]


def classify_licence(expr, scope):
    """Return (level, reason) for a licence expression in a given scope; level None = acceptable."""
    if expr is None:
        return None, None
    if expr in BUILD_ONLY_EXPRESSIONS:
        return (None, None) if scope == "build" else ("BLOCKED", "仅限构建工具的许可证出现在发行范围：" + expr)
    for i in spdx_ids(expr):
        if i in BLACKLIST or i.startswith(BLACKLIST_PREFIXES):
            return "BLOCKED", "黑名单许可证 " + i
        if i in WHITELIST or i in NEUTRAL_REFS or i in VERIFIED_LICENSEREFS:
            continue
        if scope == "build" and i in BUILD_ONLY_ALLOWED:
            continue
        return "UNKNOWN", "许可证不在白名单：" + i
    return None, None


def worst(*levels):
    return max((l for l in levels if l), key=LEVELS.index, default="APPROVED")


# Only a tag at the start of a (comment) line counts, not one quoted inside prose.
_SPDX = re.compile(r"^\s*(?:#|//|/\*|\*|<!--|@?rem|--|;)?\s*SPDX-License-Identifier:\s*([^\n*`]+?)\s*(?:-->|\*/)?\s*$", re.M | re.I)


def spdx_header(rel, max_lines=30):
    try:
        with open(path(rel), encoding="utf-8") as f:
            head = "".join(f.readline() for _ in range(max_lines))
    except (UnicodeDecodeError, OSError):
        return None
    m = _SPDX.search(head)
    return m.group(1).strip().rstrip("-").strip() if m else None


def parse_reuse_toml(rel=REUSE_TOML):
    """Minimal parser for the subset of REUSE.toml used here: [[annotations]] tables whose values are
    strings or arrays of strings (arrays may span lines). Returns a list of dicts."""
    p = path(rel)
    if not os.path.exists(p):
        return []
    with open(p, encoding="utf-8") as f:
        text = f.read()
    text = re.sub(r"(?m)^\s*#.*$", "", text)
    out, cur = [], None
    for block in re.split(r"(?m)^\s*\[\[annotations\]\]\s*$", text)[1:]:
        cur = {}
        for m in re.finditer(r'(?ms)^\s*([A-Za-z0-9_.\-"]+)\s*=\s*(\[.*?\]|"[^"\n]*")', block):
            key = m.group(1).strip('"')
            raw = m.group(2)
            if raw.startswith("["):
                cur[key] = re.findall(r'"([^"]*)"', raw)
            else:
                cur[key] = raw[1:-1]
        out.append(cur)
    return out


def reuse_licence(rel, annotations):
    """Licence declared for `rel` by REUSE.toml (last matching annotation wins)."""
    lic = None
    for a in annotations:
        pats = a.get("path", [])
        if isinstance(pats, str):
            pats = [pats]
        if any(glob_match(rel, p) for p in pats):
            lic = a.get("SPDX-License-Identifier", lic)
    return lic

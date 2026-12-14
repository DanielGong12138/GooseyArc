#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""GooseyArc licence inventory check and release gate.

Read-only and offline: reads files in this repository (and `git ls-files`), never writes, never
connects to the network.

Every component in compliance/components.json gets one of five levels:
  APPROVED · CONDITIONAL · PENDING · BLOCKED · UNKNOWN
The effective level is the worse of the registered status and what this script finds (licence not
on the whitelist, missing licence text, unregistered file or Maven artifact, stale SBOM, ...).
Anything found in the repository that no component covers is reported as UNKNOWN.

Release gate (exit code):
  0  no BLOCKED / UNKNOWN in the release scope (shipped, source, build)
  1  at least one BLOCKED or UNKNOWN  -> gate FAILS
  2  the inventory itself cannot be read
With --strict (use for a public release) PENDING and CONDITIONAL also fail the gate, i.e. only
owner-confirmed APPROVED components may ship.

Usage:  python tools/check_licenses.py [--strict] [--json] [--verbose]
"""
import argparse
import json
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import compliance_lib as cl  # noqa: E402

FIRST_PARTY_LICENCE = "GPL-3.0-only"
DEVELOPMENT_ONLY = {"mockcore", "dex-fictional-data", "test-evidence"}
DOC_DIRS = ("docs/", "compliance/")  # may *mention* candidate names without containing them


class Finding:
    def __init__(self, level, target, message):
        self.level, self.target, self.message = level, target, message

    def as_dict(self):
        return {"level": self.level, "target": self.target, "message": self.message}


def check(strict, registry=None, files=None, check_sbom=True):
    """registry / files / check_sbom exist for tools/tests/test_release_gate.py, which feeds modified
    copies of the real inventory; normal runs use the files in the repository."""
    findings = []
    try:
        reg = registry if registry is not None else cl.load_registry()
        comps = reg["components"]
    except Exception as e:  # noqa: BLE001
        print("cannot read %s: %s" % (cl.REGISTRY, e))
        sys.exit(2)

    ids = [c.get("id") for c in comps]
    for dup in sorted({i for i in ids if ids.count(i) > 1}):
        findings.append(Finding("UNKNOWN", dup, "组件 id 重复"))

    files = cl.git_files() if files is None else files
    effective = {}
    present = set()

    # 1. per-component checks -----------------------------------------------------------------
    for c in comps:
        cid = c.get("id", "?")
        status = c.get("status")
        level = status if status in cl.LEVELS else "UNKNOWN"
        if status not in cl.LEVELS:
            findings.append(Finding("UNKNOWN", cid, "状态值无效：%r" % status))
        scope = c.get("scope")
        if scope not in reg.get("scopes", {}):
            findings.append(Finding("UNKNOWN", cid, "范围值无效：%r" % scope))
            level = "UNKNOWN"
        if scope in cl.GATE_SCOPES or cid in DEVELOPMENT_ONLY:
            lv, why = cl.classify_licence(c.get("license"), scope)
            if lv:
                findings.append(Finding(lv, cid, why))
                level = cl.worst(level, lv)
            if c.get("license") is None and c.get("kind") != "trademark":
                findings.append(Finding("UNKNOWN", cid, "未登记许可证"))
                level = "UNKNOWN"
            if scope == "shipped" and c.get("license") and not c.get("licenseFiles") and not c["license"].startswith("LicenseRef-"):
                findings.append(Finding("UNKNOWN", cid, "随安装包分发但没有许可证原文文件"))
                level = "UNKNOWN"
        for ref in sorted(set(cl.spdx_ids(c.get("license"))) & set(cl.VERIFIED_LICENSEREFS)):
            if cl.VERIFIED_LICENSEREFS[ref] not in c.get("licenseFiles", []):
                findings.append(Finding("UNKNOWN", cid, "%s 需要在 licenseFiles 中附原文 %s" % (ref, cl.VERIFIED_LICENSEREFS[ref])))
                level = "UNKNOWN"
        for lf in c.get("licenseFiles", []):
            if not os.path.isfile(cl.path("licenses/" + lf)):
                findings.append(Finding("UNKNOWN", cid, "缺少许可证原文 licenses/" + lf))
                level = "UNKNOWN"
        if level in ("CONDITIONAL", "PENDING") and not c.get("conditions"):
            findings.append(Finding("UNKNOWN", cid, "%s 状态必须列出条件" % level))
            level = "UNKNOWN"
        if level == "APPROVED" and not (c.get("audit") or {}).get("ownerConfirmed"):
            findings.append(Finding("UNKNOWN", cid, "APPROVED 但没有负责人确认记录（audit.ownerConfirmed）"))
            level = "UNKNOWN"

        # candidates / not-shipped data must not be present
        hits = []
        for pat in c.get("detectPaths", []):
            rx = re.compile(pat)
            hits += [f for f in files if rx.search(f) and not f.startswith(DOC_DIRS) and not f.endswith(".md")]
        content_rx = [re.compile(p) for p in c.get("detectContent", [])]
        if content_rx:
            ignore = c.get("detectContentIgnore", [])
            for f in files:
                if any(cl.glob_match(f, p) for p in ignore):
                    continue
                try:
                    text = open(cl.path(f), encoding="utf-8").read()
                except (UnicodeDecodeError, OSError):
                    continue
                if any(r.search(text) for r in content_rx):
                    hits.append(f)
        if hits:
            present.add(cid)
            findings.append(Finding("BLOCKED", cid, "未经批准的组件出现在仓库中：" + ", ".join(sorted(set(hits))[:5])))
            level = "BLOCKED"
        effective[cid] = level

    # 2. Maven artifacts ------------------------------------------------------------------------
    shipped = [c for c in comps if c["scope"] == "shipped"]
    try:
        artifacts = cl.load_artifacts()
    except OSError:
        artifacts = []
        findings.append(Finding("UNKNOWN", cl.ARTIFACTS, "缺少运行时构件清单"))
    for gav in artifacts:
        owners = cl.maven_owner(gav, shipped)
        if len(owners) != 1:
            findings.append(Finding("UNKNOWN", "maven:" + gav,
                                    "未登记的 Maven 构件" if not owners else "多个组件同时匹配：" + ", ".join(o["id"] for o in owners)))

    # 3. files in the repository -----------------------------------------------------------------
    annotations = cl.parse_reuse_toml()
    uncovered = []
    for f in files:
        owner = cl.owning_component(f, comps)
        ext = os.path.splitext(f)[1].lower()
        if owner is None:
            findings.append(Finding("UNKNOWN", f, "文件不属于任何已登记组件"))
            continue
        header = cl.spdx_header(f)
        declared = header or cl.reuse_licence(f, annotations)
        if ext in cl.CODE_EXT and not header and owner.get("kind") not in cl.UPSTREAM_KINDS:
            findings.append(Finding("UNKNOWN", f, "源码文件缺少 SPDX-License-Identifier 文件头"))
            continue
        if owner.get("kind") in cl.UPSTREAM_KINDS and not header and cl.reuse_licence(f, annotations) is None:
            findings.append(Finding("UNKNOWN", f, "上游源码文件没有 REUSE.toml 许可证声明"))
            continue
        if declared is None:
            uncovered.append(f)
            continue
        lv, why = cl.classify_licence(declared, "source")
        if lv:
            findings.append(Finding(lv, f, "文件声明的许可证：" + why))
        elif owner["kind"] in ("first-party",) and declared != FIRST_PARTY_LICENCE:
            findings.append(Finding("UNKNOWN", f, "自有代码应为 %s，文件声明为 %s" % (FIRST_PARTY_LICENCE, declared)))
        elif owner.get("license") and owner["license"] not in declared and declared not in owner["license"] \
                and not set(cl.spdx_ids(declared)) & set(cl.spdx_ids(owner["license"])) \
                and owner["kind"] not in ("documentation", "brand", "test-asset", "data", "font"):
            findings.append(Finding("UNKNOWN", f, "文件声明 %s 与所属组件 %s（%s）不一致" % (declared, owner["id"], owner["license"])))

    # 4. about-page notices (dependencies.json) stay in sync -------------------------------------
    try:
        notices = cl.read_json(cl.NOTICES).get("components", [])
    except (OSError, ValueError):
        notices = []
        findings.append(Finding("UNKNOWN", cl.NOTICES, "无法读取关于页许可清单"))
    names = {}
    for n in notices:
        match = [c for c in comps if c.get("noticeName", c["name"]) == n.get("name")]
        if not match:
            findings.append(Finding("UNKNOWN", cl.NOTICES, "关于页列出了未登记的组件：" + str(n.get("name"))))
            continue
        names[match[0]["id"]] = n
        if match[0].get("license") != n.get("license"):
            findings.append(Finding("UNKNOWN", match[0]["id"], "关于页许可证 %s 与登记表 %s 不一致" % (n.get("license"), match[0].get("license"))))
    for c in shipped:
        if c["kind"] in ("library", "native-runtime", "font") and c["id"] not in names:
            findings.append(Finding("UNKNOWN", c["id"], "随安装包分发的第三方组件没有出现在关于页许可清单"))

    # 5. SBOM is current ------------------------------------------------------------------------
    try:
        if not check_sbom:
            raise StopIteration
        import gen_sbom
        fresh = gen_sbom.build_sbom()
        current = open(cl.path(cl.SBOM), encoding="utf-8").read() if os.path.exists(cl.path(cl.SBOM)) else None
        if current != fresh:
            findings.append(Finding("UNKNOWN", cl.SBOM, "SBOM 缺失或与登记表不一致：运行 python tools/gen_sbom.py"))
    except StopIteration:
        pass
    except Exception as e:  # noqa: BLE001
        findings.append(Finding("UNKNOWN", cl.SBOM, "无法生成 SBOM：%s" % e))

    # 6. root licence ---------------------------------------------------------------------------
    try:
        lic = open(cl.path("LICENSE"), encoding="utf-8").read()
        if "GNU GENERAL PUBLIC LICENSE" not in lic or "Version 3, 29 June 2007" not in lic:
            findings.append(Finding("UNKNOWN", "LICENSE", "根目录 LICENSE 不是 GPL-3.0 原文"))
        if lic != open(cl.path("licenses/GPL-3.0.txt"), encoding="utf-8").read():
            findings.append(Finding("UNKNOWN", "LICENSE", "LICENSE 与 licenses/GPL-3.0.txt 不一致"))
    except OSError:
        findings.append(Finding("UNKNOWN", "LICENSE", "缺少 LICENSE"))

    failed = gate_failed(strict, comps, effective, findings, present)
    return comps, effective, findings, uncovered, failed, present


def gate_failed(strict, comps, effective, findings, present):
    """Apply one threshold to an existing inventory scan without rescanning the tree."""
    gate_levels = []
    for c in comps:
        if (c["scope"] in cl.GATE_SCOPES or c["id"] in present or
                (c["id"] in DEVELOPMENT_ONLY and effective[c["id"]] in ("BLOCKED", "UNKNOWN"))):
            gate_levels.append(effective[c["id"]])
    targets_of_components = {c["id"] for c in comps}
    for f in findings:
        if f.target not in targets_of_components:
            gate_levels.append(f.level)
    fail_levels = {"BLOCKED", "UNKNOWN"} | ({"PENDING", "CONDITIONAL"} if strict else set())
    return any(level in fail_levels for level in gate_levels)


def main():
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--strict", action="store_true", help="public-release mode: only APPROVED may ship")
    ap.add_argument("--json", action="store_true", help="machine-readable output")
    ap.add_argument("--verbose", action="store_true", help="also list files without explicit licence info")
    args = ap.parse_args()
    comps, effective, findings, uncovered, failed, present = check(args.strict)

    if args.json:
        print(json.dumps({
            "gate": "FAIL" if failed else "PASS", "strict": args.strict,
            "components": [{"id": c["id"], "scope": c["scope"], "registered": c["status"], "effective": effective[c["id"]]} for c in comps],
            "findings": [f.as_dict() for f in findings], "filesWithoutLicenceInfo": uncovered,
        }, ensure_ascii=False, indent=2))
        return 1 if failed else 0

    print("GooseyArc 许可证检查（%s 模式）" % ("严格 / 正式发行" if args.strict else "开发"))
    print("%-26s %-12s %-12s %s" % ("组件", "范围", "生效级别", "许可证"))
    for c in comps:
        mark = "" if c["scope"] in cl.GATE_SCOPES or c["id"] in present else "  (不在发行范围)"
        print("%-26s %-12s %-12s %s%s" % (c["id"], c["scope"], effective[c["id"]], c.get("license") or "—", mark))
    counts = {l: sum(1 for c in comps if c["scope"] in cl.GATE_SCOPES and effective[c["id"]] == l) for l in cl.LEVELS}
    print("\n发行范围内：" + "  ".join("%s %d" % (l, counts[l]) for l in cl.LEVELS))
    if findings:
        print("\n发现的问题：")
        for f in sorted(findings, key=lambda x: (-cl.LEVELS.index(x.level), x.target)):
            print("  [%s] %s: %s" % (f.level, f.target, f.message))
    if uncovered:
        print("\n%d 个文件没有逐文件许可证声明（默认适用根目录 LICENSE）%s" % (len(uncovered), "：" if args.verbose else "；用 --verbose 列出"))
        if args.verbose:
            for f in uncovered:
                print("  " + f)
    print("\n发行闸门：%s" % ("失败" if failed else "通过"))
    print("注意：闸门只核对登记表与仓库内容是否一致，通过不代表负责人或律师已完成法律审核，也不代表已取得任何第三方授权。")
    if not failed and not args.strict:
        print("（开发模式只拦截 BLOCKED / UNKNOWN；正式发行请用 --strict，届时 PENDING / CONDITIONAL 也会失败）")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())

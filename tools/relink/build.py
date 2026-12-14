# SPDX-License-Identifier: GPL-3.0-only
"""Compile both arm64 adapters in an empty external tree. No Gradle, no network."""
import argparse
import difflib
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[2]
CORES = {
    "mgba": ("third_party/mgba/src/third-party/blip_buf/blip_buf.c",
             "adce27f959bb0d07182197b6a6bc3be509a2fa4f80777f6858b80f4dc307ba04"),
    "melonds": ("third_party/melonds/src/blip-buf/blip_buf.c",
                "89e60b129004b756ee34b94c2b01346281eea3ebd0eaff4166d63cfc5ecfb5cd"),
}
COUNTER = b"""/* GooseyArc 2026-12-14: isolated diagnostic only. No sample changes. */
static unsigned long long ga_calls;
__attribute__((visibility("default"))) unsigned long long ga_relink_calls(void) {
    return __atomic_load_n(&ga_calls, __ATOMIC_RELAXED);
}
"""
SIGNATURE = b'int blip_read_samples( blip_t* m, short out [], int count, int stereo )\n{\n'


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def check(ok, why):
    if not ok:
        raise RuntimeError(why)


def run(log, *args):
    with log.open("ab") as f:
        f.write(("$ " + subprocess.list2cmdline([str(a) for a in args]) + "\n").encode())
        f.flush()
        subprocess.run(args, stdout=f, stderr=subprocess.STDOUT, check=True)


def change(path, before, after, patch):
    raw = path.read_bytes()
    check(raw.count(before) == 1, "Unexpected input: " + str(path))
    modified = raw.replace(before, after)
    patch.write_bytes(b"".join(difflib.diff_bytes(difflib.unified_diff,
        raw.splitlines(True), modified.splitlines(True), b"a/" + path.name.encode(), b"b/" + path.name.encode())))
    path.write_bytes(modified)
    return raw


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out", type=Path)
    ap.add_argument("--jobs", default=2, type=int, choices=range(1, 7))
    a = ap.parse_args()
    out = a.out.resolve()
    check(ROOT != out and ROOT not in out.parents, "Use an empty directory outside the source checkout")
    out.mkdir(parents=True, exist_ok=False)
    sdk = Path(os.environ["ANDROID_HOME"]).resolve()
    ndk = sdk / "ndk/28.2.13676358"
    tools = ndk / "toolchains/llvm/prebuilt/windows-x86_64/bin"
    cmake = sdk / "cmake/3.22.1/bin"
    src = out / "src"
    for rel in ["engine/abi/include", "third_party/mgba", "third_party/melonds",
                "cores/mgba/src/main/cpp", "cores/melonds/src/main/cpp"]:
        shutil.copytree(ROOT / rel, src / rel)
    sources = {p.relative_to(src).as_posix(): sha(p) for p in src.rglob("*") if p.is_file()}
    check(all(sha(ROOT / k) == h for k, h in sources.items()), "Source copy changed")
    (out / "inputs.json").write_text(json.dumps(sources, indent=2))
    results = {}
    for core, (rel, expected) in CORES.items():
        target = src / rel
        check(sha(target) == expected, "Unexpected baseline " + rel)
        adapter = src / "cores" / core / "src/main/cpp"
        ver = adapter / "ga_core.ver"
        obj = out / core
        print("Configuring", core, flush=True)
        run(out / (core + ".log"), cmake / "cmake.exe", "-S", adapter, "-B", obj, "-GNinja",
            "-DCMAKE_MAKE_PROGRAM=" + (cmake / "ninja.exe").as_posix(),
            "-DCMAKE_TOOLCHAIN_FILE=" + (ndk / "build/cmake/android.toolchain.cmake").as_posix(),
            "-DANDROID_ABI=arm64-v8a", "-DANDROID_PLATFORM=android-26", "-DANDROID_STL=c++_static",
            "-DCMAKE_BUILD_TYPE=Release", "-DCMAKE_EXPORT_COMPILE_COMMANDS=ON")
        stages = {}
        for stage in ("original", "counted", "restored"):
            print(core, stage, flush=True)
            dest = obj / stage
            dest.mkdir()
            if stage == "counted":
                old = change(target, SIGNATURE, COUNTER + SIGNATURE +
                    b"    __atomic_fetch_add(&ga_calls, 1, __ATOMIC_RELAXED);\n", dest / "counter.patch")
                if core == "melonds":
                    old_ver = change(ver, b"ga_core_get_api;", b"ga_relink_calls;\n    ga_core_get_api;",
                                     dest / "visibility.patch")
            if stage == "restored":
                target.write_bytes(old)
                if core == "melonds":
                    ver.write_bytes(old_ver)
            run(dest / "build.log", cmake / "cmake.exe", "--build", obj, "--verbose", "-j", str(a.jobs))
            name = "libga_" + core + ".so"
            objects = list((obj / "CMakeFiles").rglob("blip_buf.c.o"))
            check(len(objects) == 1, "Expected a single blip_buf object")
            shutil.copyfile(objects[0], dest / "blip_buf.c.o")
            shutil.copyfile(target, dest / "blip_buf.c")
            run(dest / "strip.log", tools / "llvm-strip.exe", "--strip-unneeded", obj / name, "-o", dest / name)
            run(dest / "symbols.log", tools / "llvm-nm.exe", "-D", "--defined-only", dest / name)
            run(dest / "elf.log", tools / "llvm-readelf.exe", "-lW", dest / name)
            check(("ga_relink_calls" in (dest / "symbols.log").read_text()) == (stage == "counted"), "Missing/unexpected probe")
            stages[stage] = {k: sha(dest / v) for k, v in (("source","blip_buf.c"), ("object","blip_buf.c.o"), ("lib",name))}
        check(stages["original"] == stages["restored"], "Did not restore baseline")
        check(all(stages["original"][k] != stages["counted"][k] for k in stages["original"]), "Replacement not effective")
        results[core] = stages
        (out / "native.json").write_text(json.dumps(results, indent=2))
    check(all(sha(src / k) == h for k,h in sources.items()), "Did not restore source files")
    print("Both core source, object and library restorations verified.")


if __name__ == "__main__":
    main()

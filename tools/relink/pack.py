# SPDX-License-Identifier: GPL-3.0-only
"""Generate four isolated, signed diagnostic APKs. Never uses an application signing key."""
import argparse
import json
import os
from pathlib import Path
import re
import secrets
import sys
import tempfile
from zipfile import ZipFile, ZipInfo, ZIP_STORED, ZIP_DEFLATED

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from build import ROOT, CORES, run, sha, check
sys.path.insert(0, str(ROOT / "tools"))
import make_code_test_roms
import make_nds_test_rom


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("build", type=Path)
    ap.add_argument("out", type=Path)
    a = ap.parse_args()
    base, out = a.build.resolve(), a.out.resolve()
    check(out != ROOT and ROOT not in out.parents, "Output must be outside checkout")
    native = json.loads((base / "native.json").read_text())
    out.mkdir(parents=True, exist_ok=False)
    sdk = Path(os.environ["ANDROID_HOME"]).resolve()
    jdk = Path(os.environ["JAVA_HOME"]).resolve() / "bin"
    bt = sdk / "build-tools/36.0.0"
    ndk = sdk / "ndk/28.2.13676358"
    clang = ndk / "toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe"
    jar = sdk / "platforms/android-36/android.jar"
    java = (jdk / "java.exe", "-Xmx256m", "-XX:ActiveProcessorCount=2", "-XX:+UseSerialGC")
    signer = java + ("-jar", bt / "lib/apksigner.jar")
    log = out / "pack.log"
    package = "org.gooseyarc.relink.p" + secrets.token_hex(8)
    manifest = out / "AndroidManifest.xml"
    manifest.write_text(f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="{package}" android:versionCode="1" android:versionName="test">
  <application android:allowBackup="false" android:debuggable="true" android:label="GooseyArc Relink" android:extractNativeLibs="false">
    <activity android:name="org.gooseyarc.relink.Probe" android:exported="true"/>
  </application>
</manifest>""")
    for name in ("probe.c","Probe.java","build.py","pack.py"):
        (out / name).write_bytes((HERE / name).read_bytes())
    run(log, clang, "--target=aarch64-linux-android26", "-O2", "-fPIC", "-shared", "-Wall", "-Wextra", "-Werror",
        "-Wl,-z,max-page-size=16384", "-Wl,--build-id=none", "-Wl,--no-undefined", "-I", base / "src/engine/abi/include",
        out / "probe.c", "-ldl", "-o", out / "librelink.so")
    run(log, jdk / "javac.exe", "-J-Xmx192m", "-J-XX:ActiveProcessorCount=2", "--release", "8", "-cp", jar,
        "-encoding", "UTF-8", "-d", out, out / "Probe.java")
    run(log, *java, "-cp", bt / "lib/d8.jar", "com.android.tools.r8.D8", "--release", "--min-api", "26",
        "--lib", jar, "--output", out, out / "org/gooseyarc/relink/Probe.class")
    run(log, bt / "aapt2.exe", "link", "-I", jar, "--manifest", manifest, "--min-sdk-version", "26",
        "--target-sdk-version", "36", "-o", out / "manifest.apk")
    (out / "mgba.gba").write_bytes(make_code_test_roms.gba_rom())
    m = make_nds_test_rom
    arm9 = m.build(str(ndk), str(out), "arm9", m.ARM9, "armv5te-none-eabi", "arm946e-s", 0x02000000)
    arm7 = m.build(str(ndk), str(out), "arm7", m.ARM7, "armv4t-none-eabi", "arm7tdmi", 0x037F8000)
    (out / "melonds.nds").write_bytes(m.image(arm9, arm7, 0))
    with ZipFile(out / "manifest.apk") as z:
        entries = {k: z.read(k) for k in z.namelist()}
    lib = "lib/arm64-v8a/"
    entries.update({"classes.dex": (out / "classes.dex").read_bytes(),
                    "assets/mgba": (out / "mgba.gba").read_bytes(),
                    "assets/melonds": (out / "melonds.nds").read_bytes(),
                    lib + "librelink.so": (out / "librelink.so").read_bytes()})
    report = {"package": package, "apks": {}, "native": native,
              "inputs": {k: sha(out / k) for k in ("mgba.gba","melonds.nds","Probe.java","probe.c",
                                                   "classes.dex","librelink.so","build.py","pack.py")}}
    with tempfile.TemporaryDirectory(prefix="relink-") as temp:
        tmp = Path(temp)
        ks = tmp / "test.p12"
        os.environ["GA_RELINK_ONCE"] = secrets.token_hex(20)
        run(log, jdk / "keytool.exe", "-J-Xmx128m", "-genkeypair", "-alias", "relink", "-keyalg", "RSA",
            "-keysize", "2048", "-keystore", ks, "-storepass:env", "GA_RELINK_ONCE",
            "-dname", "CN=GooseyArc Local Relink Test", "-validity", "365")
        for name in ("original","mgba","melonds","restored"):
            print(package, name, flush=True)
            for core in CORES:
                stage = "counted" if core == name else ("restored" if name == "restored" else "original")
                path = base / core / stage / ("libga_" + core + ".so")
                check(sha(path) == native[core][stage]["lib"], "Unexpected core")
                entries[lib + path.name] = path.read_bytes()
            raw = tmp / (name + ".zip")
            aligned = tmp / (name + ".apk")
            apk = out / (name + ".apk")
            with ZipFile(raw, "w") as z:
                for k,v in sorted(entries.items()):
                    z.writestr(ZipInfo(k), v, compress_type=ZIP_STORED if k.startswith(lib) or k == "resources.arsc" else ZIP_DEFLATED)
            run(log, bt / "zipalign.exe", "-P", "16", "4", raw, aligned)
            run(log, *signer, "sign", "--ks", ks, "--ks-pass", "env:GA_RELINK_ONCE", "--v4-signing-enabled", "false",
                "--out", apk, aligned)
            verify = out / (name + "-verify.log")
            run(verify, *signer, "verify", "--verbose", "--print-certs", apk)
            run(verify, bt / "zipalign.exe", "-c", "-P", "16", "4", apk)
            with ZipFile(apk) as z:
                check(z.testzip() is None and all(z.read(k)==v for k,v in entries.items()), "Bad APK")
            cert = re.search(r"certificate SHA-256 digest: ([\da-f]{64})", verify.read_text()).group(1)
            check(report.setdefault("certificate", cert) == cert, "Signature changed")
            report["apks"][name] = sha(apk)
    check(report["apks"]["original"] == report["apks"]["restored"], "Restored APK differs")
    check(len(set(report["apks"].values())) == 3, "Unexpected duplicate APK")
    (out / "apk.json").write_text(json.dumps(report, indent=2))
    print("Verified arm64 diagnostic APK set.")


if __name__ == "__main__":
    main()

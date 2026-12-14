# SPDX-License-Identifier: GPL-3.0-only
"""Run only the locally built diagnostic APK set on an explicitly selected, unlocked test device."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import time


def check(ok, msg):
    if not ok:
        raise RuntimeError(msg)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("apks", type=Path)
    ap.add_argument("serial")
    ap.add_argument("report", type=Path)
    ap.add_argument("--restore-only", action="store_true")
    a = ap.parse_args()
    a.report.mkdir(parents=True, exist_ok=False)
    apk = json.loads((a.apks / "apk.json").read_text())
    pkg = apk["package"]
    check(re.fullmatch(r"org\.gooseyarc\.relink\.p[0-9a-f]{16}", pkg), "Wrong package")
    adb = Path(os.environ["ANDROID_HOME"]) / "platform-tools/adb.exe"
    status = {"package":pkg, "certificate":apk["certificate"], "runs":{}, "temperatures":[]}

    def persist():
        (a.report / "device.json").write_text(json.dumps(status, indent=2))

    def cmd(*args, timeout=10):
        ret = subprocess.run([adb, "-s", a.serial, *args], capture_output=True,
                             encoding="utf-8", errors="replace", timeout=timeout)
        check(ret.returncode == 0, ret.stderr + ret.stdout)
        return ret.stdout.strip()

    def shell(*args):
        return cmd("shell", *args)

    def health():
        t = re.search(r"temperature:\s*(-?\d+)",shell("dumpsys","battery"))
        s = re.search(r"Thermal Status:\s*(\d+)", shell("dumpsys","thermalservice"))
        check(t and s, "Cannot read thermal state")
        reading = [int(time.time()), int(t.group(1)), int(s.group(1))]
        status["temperatures"].append(reading)
        persist()
        check(-400 < reading[1] < 500 and reading[2] < 3, "Thermal stop")

    def installed():
        path = shell("pm","path",pkg)
        check(re.fullmatch(r"package:/data/app/[a-zA-Z0-9./_+=~-]+/base\.apk",path), "Unknown path")
        return shell("sha256sum", path[8:]).split()[0]

    stages = ("original","mgba","melonds","restored")
    for stage in stages:
        digest = hashlib.sha256((a.apks / (stage + ".apk")).read_bytes()).hexdigest()
        check(digest == apk["apks"][stage], "Bad APK " + stage)
    check(apk["apks"]["original"] == apk["apks"]["restored"], "Restore is not original")
    health()
    status["device"] = {k:shell("getprop",k) for k in ("ro.product.model","ro.product.cpu.abilist","ro.build.version.sdk")}
    check("arm64-v8a" in status["device"]["ro.product.cpu.abilist"], "Requires arm64")
    status["before"] = shell("pm","list","packages","-u",pkg)
    persist()
    if a.restore_only:
        check(installed() in apk["apks"].values(), "Not the same diagnostic")
        stages = ("restored",)
    else:
        check(not status["before"], "Package already exists. Use a new build for a new trial.")
    prior = None
    for stage in stages:
        print("Starting",stage,flush=True)
        health()
        check("mWakefulness=Awake" in shell("dumpsys","power") and
              "showing=false" in shell("dumpsys","window","policy"), "Device asleep or locked")
        if prior:
            check(installed() == apk["apks"][prior], "Prior package changed")
        stage_record = status["runs"][stage] = {}
        result = cmd("install", *(["-r"] if prior or a.restore_only else []),
                     a.apks / (stage + ".apk"), timeout=45)
        stage_record["install"] = result
        check("Success" in result, "Installation not confirmed")
        digest = stage_record["installed_sha256"] = installed()
        check(digest == apk["apks"][stage], "Device APK differs")
        token = secrets.token_hex(8)
        stage_record["token"] = token
        health()
        try:
            started = shell("am","start","-W","-n",pkg+"/org.gooseyarc.relink.Probe","--es","token",token)
            check("Status: ok" in started, "Launch not confirmed")
            deadline = time.monotonic()+30
            while True:
                health()
                log = shell("run-as",pkg,"sh","-c",'"if [ -f files/result ]; then cat files/result; fi"')
                lines = [line for line in log.splitlines() if token in line]
                stage_record["events"] = lines
                persist()
                check(not any(" FAIL" in line for line in lines), "Probe failure")
                if any(" PASS" in line for line in lines):
                    break
                check(time.monotonic()<deadline, "Probe timeout")
                check(shell("pidof",pkg), "Process lost")
                time.sleep(0.6)
            for core in ("mgba","melonds"):
                rows = [line for line in lines if token+" "+core+" " in line]
                check(len(rows)==1, "Missing or ambiguous core response")
                row = dict(re.findall(r"(\w+)=([-\da-f]+)", rows[0]))
                print(core,row,flush=True)
                stage_record[core] = row
                check(int(row["calls"]) > 0 if stage == core else int(row["calls"]) == -1, "Wrong counter")
                check(int(row["frames"])==90 and int(row["head"])>=int(row["pcm"])>=48000, "Playback incomplete")
                check(int(row["peak"])>=64 and int(row["nonzero"])>=4800 and int(row["changes"])>=100, "Silence")
                if prior:
                    check(row["sha256"] == status["runs"]["original"][core]["sha256"], "PCM changed")
            stage_record["verified"] = True
            persist()
            prior = stage
        finally:
            shell("am","force-stop",pkg)
    health()
    status["verified_restore"] = installed()==apk["apks"]["original"]
    persist()
    check(status["verified_restore"], "Restore failed")
    print("Restored isolated original APK.",flush=True)


if __name__ == "__main__":
    main()

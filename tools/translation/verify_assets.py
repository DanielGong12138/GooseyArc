# SPDX-License-Identifier: GPL-3.0-only
"""Fail closed on unregistered assets or changed grant, notices or content."""
from pathlib import Path
import argparse
import hashlib
import json
import sys
from zipfile import ZipFile


def verify(folder):
    here = Path(__file__).resolve().parent
    manifest = json.loads((here / 'model-origin.json').read_bytes())
    notice = here.parents[1] / 'licenses' / 'MIT-M2M100.txt'
    if (manifest['declared_license'] != 'MIT' or
            manifest['model'] != 'facebook/m2m100_418M' or
            manifest['revision'] != '55c2e61bbf05dfb8d7abccdc3fae6fc8512fd636' or
            hashlib.sha256(notice.read_bytes().replace(b'\r\n', b'\n')).hexdigest() !=
            '52412d7bc7ce4157ea628bbaacb8829e0a9cb3c58f57f99176126bc8cf2bfc85'):
        raise ValueError('model grant or notice changed')
    dots = json.loads((here / 'braille-origin.json').read_bytes())
    dot_notice = here.parents[1] / 'licenses' / 'MIT-Braille.txt'
    if (dots['declared_license'] != 'MIT' or
            dots['model'] != 'WvdL12/MultilabelBrailleOCR/base_ml_model_v2' or
            dots['revision'] != 'ac4141943cf026c3cba247ec40cf653e349cb995' or
            hashlib.sha256(dot_notice.read_bytes().replace(b'\r\n', b'\n')).hexdigest() !=
            '767ec7249b23b3049ae67bd5ce72ac101438de1362e8734e566cac99525e477f'):
        raise ValueError('braille grant or notice changed')
    keys = {'translation/weights.gam', 'translation/bpe.gam', 'translation/braille.gam'}
    if set(dots['assets']) != {'translation/braille.gam'} or set(manifest['assets']) != keys - set(dots['assets']):
        raise ValueError('invalid asset ownership')
    if {
            f.relative_to(folder).as_posix() for f in folder.rglob('*') if f.is_file()} != keys:
        raise ValueError('expected exactly three translation assets')
    for name, spec in {**manifest['assets'], **dots['assets']}.items():
        path = folder / name
        digest = hashlib.sha256()
        with path.open('rb') as stream:
            for chunk in iter(lambda: stream.read(1048576), b''):
                digest.update(chunk)
        if spec != {'bytes': path.stat().st_size, 'sha256': digest.hexdigest()}:
            raise ValueError('unapproved model data ' + name)


def verify_packages(paths, require_on_demand):
    """Check actual archive contents for any build channel, without granting release approval."""
    sys.dont_write_bytecode = True
    sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
    from repro.artifacts import MARKER, model_components, model_delivery, require, sha
    report = {"archives": []}
    for path in paths:
        suffix = path.suffix.lower()
        require(suffix in (".apk", ".aab"), "expected APK or AAB")
        prefix = "base/" if suffix == ".aab" else ""
        with ZipFile(path) as archive:
            model_components(archive, prefix)
            on_demand = prefix + "assets/" + MARKER in archive.namelist()
        require(on_demand or not require_on_demand, "expected on-demand translation weights")
        delivery = model_delivery(on_demand)
        require(report.setdefault("translation", delivery) == delivery, "mixed model delivery modes")
        report["archives"].append({"name": path.name, "bytes": path.stat().st_size, "sha256": sha(path)})
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path, help="External build input directory, always all three assets")
    parser.add_argument("--archive", type=Path, action="append", help="Also verify model delivery in an APK or AAB")
    parser.add_argument("--require-on-demand", action="store_true", help="Refuse legacy all-in-one archives")
    args = parser.parse_args()
    if args.require_on_demand and not args.archive:
        parser.error("--require-on-demand needs --archive")
    verify(args.folder)
    if args.archive:
        print(json.dumps(verify_packages(args.archive, args.require_on_demand), indent=2))

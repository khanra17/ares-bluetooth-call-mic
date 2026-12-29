# SPDX-License-Identifier: Apache-2.0
"""Set ARES_VENDOR to a folder with the phone's audio.primary.mt6893.so (as
hal.so) and audio_param/ to also test against the real vendor files."""
from __future__ import annotations

import hashlib
import importlib.util
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[1]
VENDOR = Path(os.environ["ARES_VENDOR"]) if "ARES_VENDOR" in os.environ else None
MODE = "0x0,0xFD,0x2A04,0x1F,0xE107,0x231F,0x195,{},0xD90,0xC5"
PATHS = {"Normal": 0, "BT_NREC_Off": 1, "Default,BT_Earphone": 2,
         "SWB,BT_NREC_Off": 3, "SWB,4_pole_Headset": 3}
GAINS = {0: "0x40", 1: "0x90", 2: "0x0", 3: "0x40"}


def params(gains):
    tree = "".join(f'    <Param path="{path}" param_id="{unit}"/>\r\n'
                   for path, unit in PATHS.items())
    units = "".join(
        f'    <ParamUnit param_id="{unit}">\r\n'
        f'      <Param name="speech_mode_para" value="{MODE.format(gain)}"/>\r\n'
        f'      <Param name="sph_in_fir" value="{MODE.format("0x0")}"/>\r\n'
        "    </ParamUnit>\r\n" for unit, gain in gains.items())
    return (f"<AudioParam>\r\n  <ParamTree>\r\n{tree}  </ParamTree>\r\n"
            f"  <ParamUnitPool>\r\n{units}  </ParamUnitPool>\r\n</AudioParam>\r\n").encode()


def set_gain(source: bytes, gain: int):
    with tempfile.TemporaryDirectory() as temporary:
        file = Path(temporary) / "in.xml"
        file.write_bytes(source)
        return subprocess.run(
            ["awk", "-v", f"gain={gain}", "-v", "BINMODE=3", "-f", "gain.awk",
             file.as_posix(), file.as_posix()], cwd=ROOT, capture_output=True)


@unittest.skipUnless(shutil.which("awk"), "awk is required")
class GainTests(unittest.TestCase):
    def test_changes_only_units_used_by_bluetooth_alone(self):
        for gain, digit in ((0, "0"), (8, "8"), (15, "F")):
            result = set_gain(params(GAINS), gain)
            self.assertEqual(result.returncode, 0, result.stderr)
            expected = params({**GAINS, 1: f"0x9{digit}", 2: f"0x{digit}"})
            self.assertEqual(result.stdout, expected)

    def test_fails_without_bluetooth_profiles(self):
        source = params(GAINS).replace(b"BT_", b"XX_")
        self.assertNotEqual(set_gain(source, 5).returncode, 0)

    @unittest.skipUnless(VENDOR, "ARES_VENDOR is not set")
    def test_vendor_files(self):
        for name, units in (("VoIPv2", 3), ("Speech", 37)):
            source = (VENDOR / f"audio_param/{name}_AudioParam.xml").read_bytes()
            self.assertEqual(set_gain(source, 0).stdout, source)
            changed = set_gain(source, 15).stdout
            lines = [(old, new) for old, new in
                     zip(source.splitlines(), changed.splitlines(), strict=True) if old != new]
            self.assertEqual(len(lines), units)
            for old, new in lines:
                a, b = old.split(b","), new.split(b",")
                self.assertEqual(a[:7] + a[8:], b[:7] + b[8:])
                self.assertEqual(int(b[7], 16), int(a[7], 16) | 15)


@unittest.skipUnless(shutil.which("sh"), "sh is required")
class ScriptTests(unittest.TestCase):
    def test_syntax(self):
        for script in ROOT.glob("*.sh"):
            subprocess.run(["sh", "-n", script.name], cwd=ROOT, check=True)

    @unittest.skipUnless(VENDOR, "ARES_VENDOR is not set")
    def test_hal_patch(self):
        with tempfile.TemporaryDirectory() as temporary:
            hal = Path(temporary) / "hal.so"
            shutil.copyfile(VENDOR / "hal.so", hal)
            patch = ["sh", "-c", '. ./common.sh; patch_hal "$1"', "sh", hal.as_posix()]
            self.assertEqual(subprocess.run(patch, cwd=ROOT).returncode, 0)
            common = (ROOT / "common.sh").read_text(encoding="utf-8")
            expected = re.search(r"^PATCHED_HAL_SHA256=(\w+)", common, re.M).group(1)
            self.assertEqual(hashlib.sha256(hal.read_bytes()).hexdigest(), expected)

    def test_hal_patch_rejects_another_file(self):
        with tempfile.TemporaryDirectory() as temporary:
            hal = Path(temporary) / "hal.so"
            hal.write_bytes(bytes(1600000))
            patch = ["sh", "-c", '. ./common.sh; patch_hal "$1"', "sh", hal.as_posix()]
            self.assertNotEqual(subprocess.run(patch, cwd=ROOT).returncode, 0)


class PackageTests(unittest.TestCase):
    def test_contents(self):
        spec = importlib.util.spec_from_file_location("build", ROOT / "tools/build.py")
        builder = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(builder)
        with tempfile.TemporaryDirectory() as temporary:
            work = Path(temporary)
            for name in ("app.apk", "mixer_ctl", "call_mirror"):
                (work / name).write_bytes(b"test")
            archive = builder.build(work, work / "app.apk",
                                    [work / "mixer_ctl", work / "call_mirror"])
            with zipfile.ZipFile(archive) as bundle:
                self.assertEqual(set(bundle.namelist()),
                                 {*builder.PAYLOAD, builder.APK, "mixer_ctl", "call_mirror"})
                for info in bundle.infolist():
                    executable = bool(stat.S_IMODE(info.external_attr >> 16) & 0o111)
                    self.assertEqual(executable, info.filename in builder.EXECUTABLES)
                    if info.filename.endswith((".sh", ".awk", ".prop")):
                        self.assertNotIn(b"\r", bundle.read(info))


if __name__ == "__main__":
    unittest.main()

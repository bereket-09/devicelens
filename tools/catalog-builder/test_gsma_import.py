"""Tests for gsma_import with a small synthetic file (made-up TACs and values, not GSMA data)."""
import json
import os
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(__file__)
sys.path.insert(0, HERE)
from gsma_import import parse_bands, resolve_headers, convert  # noqa: E402

SYNTHETIC = (
    "TAC|Marketing Name|Brand Name|Model Name|Manufacturer (or) Applicant|Allocation Date|Device Type|"
    "Operating System|Bands|5G Bands|NFC|Bluetooth|WLAN|Removable EUICC|NonRemovable EUICC|Number of SIM\n"
    "99000101|Lab Phone 5G|LabBrand|LB-500|Lab Devices Ltd|01-Mar-2024|Smartphone|Android|"
    "GSM 900,GSM 1800,WCDMA FDD Band I,WCDMA FDD Band VIII,LTE FDD BAND 3,LTE FDD BAND 20,LTE TDD BAND 40|"
    "NR n78,NR n28|Y|Y|Y|N|Y|2\n"
    "99000202|Lab Router|LabBrand|LR-4|Lab Devices Ltd|11-Jan-2023|WLAN Router||LTE FDD BAND 1,LTE FDD BAND 3||N|N|Y|N|N|1\n"
)


class GsmaImportTest(unittest.TestCase):
    def test_band_parsing(self):
        b = parse_bands("GSM 900,GSM 1800,WCDMA FDD Band I,WCDMA FDD Band VIII,LTE FDD BAND 3,LTE TDD BAND 40,NR n78")
        self.assertEqual(b["gsm"], [900, 1800])
        self.assertEqual(b["umts"], [1, 8])
        self.assertEqual(b["lte"], [3, 40])
        self.assertEqual(b["nr"], ["n78"])

    def test_headers_case_insensitive(self):
        cols = resolve_headers(["tac", "MARKETING NAME", "Brand Name", "5G Bands"], None)
        self.assertEqual(cols["tac"], "tac")
        self.assertEqual(cols["marketing_name"], "MARKETING NAME")
        self.assertEqual(cols["nr_bands"], "5G Bands")

    def test_end_to_end(self):
        with tempfile.TemporaryDirectory() as d:
            src, dst = os.path.join(d, "g.csv"), os.path.join(d, "g.jsonl")
            open(src, "w").write(SYNTHETIC)
            subprocess.run([sys.executable, os.path.join(HERE, "gsma_import.py"), "--in", src, "--out", dst],
                           check=True, capture_output=True)
            recs = [json.loads(l) for l in open(dst)]
        phone, router = recs
        self.assertEqual(phone["tac"], "99000101")
        self.assertEqual(phone["device_type"], "SMARTPHONE")
        self.assertTrue(phone["net_5g"] and phone["net_4g"] and phone["net_3g"] and phone["net_2g"])
        self.assertEqual(phone["bands"]["nr"], ["n28", "n78"])
        self.assertTrue(phone["esim"])
        self.assertEqual(phone["sim_slots"], 2)
        self.assertEqual(phone["evidence"], "confirmed")
        self.assertEqual(router["device_type"], "ROUTER")
        self.assertNotIn("net_5g", router)


if __name__ == "__main__":
    unittest.main()

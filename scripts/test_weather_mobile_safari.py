"""Local harness tests: strict receipts, loopback and unchanged distribution."""
import importlib.util
from pathlib import Path
import tempfile
import unittest
import urllib.error
import urllib.request

SPEC = importlib.util.spec_from_file_location("mobile_safari", Path(__file__).with_name("verify-weather-mobile-safari.py"))
WITNESS = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(WITNESS)


class MobileSafariWitnessTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve() / "dist"
        self.root.mkdir()
        (self.root / "index.html").write_text('<body><script src="weather.js"></script></body>')
        (self.root / "weather.js").write_text('const simpleWasmModule = new Uint8Array([0, 97, 115, 109]); const assets = ["originJsWeather.js","originWasmWeather.js"];')
        for name in ("originJsWeather.js", "originWasmWeather.js"):
            (self.root / name).write_text("fixture")

    def test_mobile_injection_is_loopback_only_for_partial_geocoding(self):
        before = (self.root / "index.html").read_bytes()
        auto = WITNESS.mobile_page(self.root, "auto").decode()
        forced = WITNESS.mobile_page(self.root, "fallback").decode()
        self.assertIn("if (false)", auto)
        self.assertIn("if (true)", forced)
        self.assertIn("const expected = [0, 97, 115, 109]", forced)
        self.assertIn("if (query !== 'тест') return originalFetch('/__query?value='", auto)
        self.assertIn("originalFetch('/__query?value='+encodeURIComponent(query)).then(()=>new Response", auto)
        self.assertEqual(before, (self.root / "index.html").read_bytes())

    def test_receipt_requires_same_two_final_queries_touch_and_actual_bundle(self):
        receipt = {"queries": ["т", "те", "тес", "тест", "тест"], "pointers": ["touch", "touch"],
                   "assets": ["/originWasmWeather.js", "/sample.wasm"]}
        WITNESS.verify_receipt(receipt, "auto")
        WITNESS.verify_receipt(receipt | {"assets": ["/originJsWeather.js"]}, "fallback")
        for data in ({"queries": ["тест"]}, {"queries": ["тест", "тест", "тест"]},
                     {"queries": ["unexpected", "тест", "тест"]}, {"pointers": ["touch"]},
                     {"assets": ["/originWasmWeather.js"]}, {"assets": ["/originWasmWeather.js", "/originJsWeather.js", "/sample.wasm"]}):
            with self.subTest(data=data), self.assertRaises(ValueError):
                WITNESS.verify_receipt(receipt | data, "auto")

    def test_server_tracks_only_successful_assets_and_redacts_unknown_values(self):
        outside = self.root.parent / "private.txt"
        outside.write_text("PRIVATE")
        (self.root / "outside-link").symlink_to(outside)
        with WITNESS.MobileServer(self.root, WITNESS.mobile_page(self.root, "auto")) as server:
            for path in ("__ready", "originWasmWeather.js", "__query?value=PRIVATE", "__pointer?type=touch"):
                with urllib.request.urlopen(server.url + path, timeout=2):
                    pass
            for path in ("outside-link", "missing.js", "__query?value=x&value=y"):
                with self.assertRaises(urllib.error.HTTPError) as error:
                    urllib.request.urlopen(server.url + path, timeout=2)
                error.exception.close()
            self.assertTrue(server.ready.is_set())
            self.assertEqual({"queries": ["unexpected"], "pointers": ["touch"], "assets": ["/originWasmWeather.js"]}, server.receipt())


if __name__ == "__main__":
    unittest.main()

"""Unit tests for local Safari witness preparation and its loopback asset server."""
import importlib.util
import tempfile
import unittest
import urllib.error
import urllib.request
from pathlib import Path

SPEC = importlib.util.spec_from_file_location("weather_safari", Path(__file__).with_name("verify-weather-safari.py"))
WITNESS = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(WITNESS)


class SafariPreparationTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve() / "distribution"
        self.root.mkdir()
        (self.root / "index.html").write_text('<body><script src="weather.js"></script></body>')
        (self.root / "weather.js").write_text(
            'const simpleWasmModule = new Uint8Array([0, 97, 115, 109]); '
            'const assets = ["originJsWeather.js","originWasmWeather.js"];'
        )
        for name in ("originJsWeather.js", "originWasmWeather.js"):
            (self.root / name).write_text("fixture")

    def test_only_exact_probe_override_and_original_files_unchanged(self):
        before = (self.root / "index.html").read_bytes()
        auto = WITNESS.witness_page(self.root, "auto").decode()
        fallback = WITNESS.witness_page(self.root, "fallback").decode()
        self.assertIn("if (false)", auto)
        self.assertIn("if (true)", fallback)
        self.assertIn("const expected = [0, 97, 115, 109]", fallback)
        self.assertIn("WebAssembly.validate = originalValidate;", fallback)
        self.assertIn("url.searchParams.get('name') === 'witness'", fallback)
        self.assertIn("return originalFetch(input, init)", fallback)
        self.assertEqual(before, (self.root / "index.html").read_bytes())

    def test_unexpected_bootstrap_and_missing_asset_rejected(self):
        (self.root / "originJsWeather.js").unlink()
        with self.assertRaises(ValueError):
            WITNESS.witness_page(self.root, "fallback")
        (self.root / "originJsWeather.js").write_text("fixture")
        (self.root / "weather.js").write_text("not the generated loader")
        with self.assertRaises(ValueError):
            WITNESS.witness_page(self.root, "fallback")

    def test_asset_server_tracks_actual_success_and_blocks_outside_files(self):
        outside = self.root.parent / "private.txt"
        outside.write_text("outside")
        (self.root / "outside-link").symlink_to(outside)
        page = WITNESS.witness_page(self.root, "fallback")
        with WITNESS.AssetServer(self.root, page) as server:
            with urllib.request.urlopen(server.url, timeout=2) as response:
                self.assertEqual(page, response.read())
            with urllib.request.urlopen(server.url + "originJsWeather.js", timeout=2) as response:
                self.assertEqual(b"fixture", response.read())
            for path in ("outside-link", "../private.txt", "missing.js"):
                with self.assertRaises(urllib.error.HTTPError) as error:
                    urllib.request.urlopen(server.url + path, timeout=2)
                self.assertEqual(404, error.exception.code)
                error.exception.close()
            self.assertEqual(["/originJsWeather.js"], server.served())


if __name__ == "__main__":
    unittest.main()

"""Host tests for the pinned, opt-in ArkTS renderer experiment."""

import io
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch

from build_renderer_hars import (
    ABC, COMPOSE, INDEX, PROFILE, prepare_pair, read_archive, sha256, source_files, verify_hars,
)


def archive(files):
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode="w:gz") as tar:
        for name, content in files:
            member = tarfile.TarInfo(name)
            member.size = len(content)
            tar.addfile(member, io.BytesIO(content))
    return buffer.getvalue()


class RendererHarsTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.files = {
            PROFILE.as_posix(): (
                b'"compatibleSdkVersion": "5.0.3(15)",\n'
                b'        "runtimeOS": "HarmonyOS",'
            ),
            COMPOSE.as_posix(): b"XComponent({ type: XComponentType.TEXTURE, })",
            "compose/oh-package.json5": b"unchanged",
        }
        self.api = [(INDEX, b"export interface Compose {}"), ("package/extra.d.ets", b"api")]

    def test_rejects_unpinned_renderer_checkout(self):
        with patch("build_renderer_hars.subprocess.check_output", return_value="unknown") as command:
            with self.assertRaisesRegex(ValueError, "expected Tencent renderer checkout"):
                source_files(self.root)
        command.assert_called_once()

    def test_pair_diff_is_only_surface_type(self):
        output = self.root / "pair"
        prepare_pair(self.files, output, self.root)
        def contents(mode):
            base = output / mode
            return {p.relative_to(base): p.read_bytes() for p in base.rglob("*") if p.is_file()}
        texture, surface = contents("texture"), contents("surface")
        self.assertEqual(texture.keys(), surface.keys())
        self.assertEqual([p for p in texture if texture[p] != surface[p]], [COMPOSE])
        self.assertEqual(surface[COMPOSE], texture[COMPOSE].replace(b"TEXTURE", b"SURFACE"))
        self.assertIn(b'"runtimeOS": "OpenHarmony"', texture[PROFILE])
        self.assertIn(b'"compileSdkVersion": 24', texture[PROFILE])
        self.assertEqual(texture[Path("compose/oh-package.json5")], b"unchanged")
        self.assertEqual(self.files[COMPOSE.as_posix()], texture[COMPOSE])

    def test_refuses_missing_or_ambiguous_template(self):
        for value in (b"other", self.files[COMPOSE.as_posix()] * 2):
            with self.subTest(value=value):
                files = {**self.files, COMPOSE.as_posix(): value}
                with self.assertRaisesRegex(ValueError, "expected one instance"):
                    prepare_pair(files, self.root / "pair", self.root)
                self.assertFalse((self.root / "pair").exists())

    def test_does_not_overwrite_existing_output(self):
        with self.assertRaises(FileExistsError):
            prepare_pair(self.files, self.root, self.root)

    def test_rejects_archive_traversal_and_duplicate(self):
        for files in ([("../escape", b"x")], [("/absolute", b"x")],
                      [("same", b"x"), ("same", b"y")]):
            with self.subTest(files=files), self.assertRaisesRegex(ValueError, "unsafe or duplicate"):
                read_archive(archive(files))

    def test_rejects_archive_link(self):
        buffer = io.BytesIO()
        with tarfile.open(fileobj=buffer, mode="w") as tar:
            member = tarfile.TarInfo("link")
            member.type = tarfile.SYMTYPE
            member.linkname = "/outside"
            tar.addfile(member)
        with self.assertRaisesRegex(ValueError, "unexpected archive entry"):
            read_archive(buffer.getvalue())

    def test_valid_pair_keeps_declarations_and_distinct_bytecode(self):
        reference = archive(self.api)
        texture = archive(self.api + [(ABC, b"texture")])
        surface = archive(self.api + [(ABC, b"surface")])
        with patch("build_renderer_hars.REFERENCE_SHA256", sha256(reference)):
            report = verify_hars(reference, texture, surface)
        self.assertEqual(report["declarations"], 2)
        self.assertEqual(report["textureSha256"], sha256(texture))
        self.assertEqual(report["surfaceSha256"], sha256(surface))

    def test_rejects_public_entry_point_change_even_when_pair_matches(self):
        reference = archive(self.api)
        changed = [(INDEX, b"changed"), self.api[1]]
        texture = archive(changed + [(ABC, b"texture")])
        surface = archive(changed + [(ABC, b"surface")])
        with patch("build_renderer_hars.REFERENCE_SHA256", sha256(reference)):
            with self.assertRaisesRegex(ValueError, "public Compose HAR entry point"):
                verify_hars(reference, texture, surface)

    def test_rejects_wrong_reference_abi_or_no_bytecode_difference(self):
        reference = archive(self.api)
        texture = archive(self.api + [(ABC, b"texture")])
        surface = archive(self.api + [(ABC, b"surface")])
        with self.assertRaisesRegex(ValueError, "pinned sample"):
            verify_hars(reference, texture, surface)
        with patch("build_renderer_hars.REFERENCE_SHA256", sha256(reference)):
            for wrong, message in (
                (archive(self.api[:1] + [(ABC, b"surface")]), "declaration sets"),
                (archive(self.api + [(ABC, b"surface"), ("package/libs/libbad.so", b"x")]), "native library"),
                (texture, "distinct compiled"),
            ):
                with self.subTest(message=message), self.assertRaisesRegex(ValueError, message):
                    verify_hars(reference, texture, wrong)


if __name__ == "__main__":
    unittest.main()

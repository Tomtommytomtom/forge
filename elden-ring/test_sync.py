"""Offline tests for card, token and rules helper syncing."""
import base64
import hashlib
import io
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch

import sync


# A one-pixel PNG.
PNG = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGNgYGAAAAAEAAH2FzhVAAAAAElFTkSuQmCC")
VERSION = "3-" + hashlib.sha256(PNG).hexdigest()[:8]


class EditionTest(unittest.TestCase):
    def test_artifact_subtypes_have_singular_and_plural_names(self):
        card = {"collector_number": "1", "rarity": "common",
                "fields": [{"name": "Example", "type_line": "Artifact — Ash Bell"}]}
        with tempfile.TemporaryDirectory() as directory:
            edition = Path(directory, "edition.txt")
            with patch.multiple(sync, EDITION_FILE=str(edition), TOKENS_DIR=directory), \
                    patch.object(sync, "known_subtypes", return_value=set()):
                sync.write_edition({"cards": {"example": card}})
            self.assertIn("[ArtifactTypes]\nAsh:Ashes\nBell:Bells\n", edition.read_text())


class ImageSyncTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        paths = patch.multiple(sync, PICS_DIR=directory.name, TOKEN_PICS_DIR=directory.name)
        paths.start()
        self.addCleanup(paths.stop)
        self.picture = Path(directory.name, "Example.fullborder.png")
        self.card = {"name": "Example", "custom": {"rev": 3},
                     "image_uris": {"png": "https://example.test/card.png?v=" + VERSION}}
        self.entry = {"rev": 3, "images": {"Example": VERSION}}

    def status(self):
        with redirect_stdout(io.StringIO()) as output:
            sync.cmd_status({"cards": {"example": self.entry}}, {"example": self.card}, [])
        return output.getvalue()

    def pull(self, response):
        with patch("urllib.request.urlopen", return_value=io.BytesIO(response)) as fetch:
            with redirect_stdout(io.StringIO()):
                sync.sync_images("example", self.card, self.entry)
        return fetch.call_count

    def test_placeholder_preserves_the_last_good_picture_and_version(self):
        self.picture.write_bytes(PNG)
        self.card["image_uris"]["png"] = "https://example.test/card.png?v=3"
        self.pull(b"<svg/>")
        self.assertEqual(self.picture.read_bytes(), PNG)
        self.assertEqual(self.entry["images"]["Example"], VERSION)
        self.assertIn("image pending", self.status())

    def test_same_revision_rerender_is_visible_and_pulled_once(self):
        self.entry["images"]["Example"] = "3-12345678"
        self.picture.write_bytes(PNG)
        self.assertIn("image pending", self.status())
        self.assertEqual(self.pull(PNG), 1)
        self.assertEqual(self.entry["images"]["Example"], VERSION)
        self.assertIn("1 in sync", self.status())
        self.assertEqual(self.pull(PNG), 0)

    def test_only_the_pending_face_of_a_double_faced_card_is_downloaded(self):
        self.picture.write_bytes(PNG)
        self.card["card_faces"] = [{"name": "Example"}, {"name": "Back"}]
        self.assertIn("image pending", self.status())
        self.assertEqual(self.pull(PNG), 1)
        self.assertEqual(self.picture.with_name("Back.fullborder.png").read_bytes(), PNG)
        self.assertEqual(self.entry["images"], {"Example": VERSION, "Back": VERSION})
        self.assertIn("1 in sync", self.status())

    def test_stale_cache_is_repaired_even_if_manifest_is_current(self):
        for invalid in (b"<svg/>", PNG[:-10], PNG.replace(b"IDAT", b"XXXX")):
            with self.subTest(invalid=invalid):
                self.picture.write_bytes(invalid)
                self.assertIn("image pending", self.status())
                self.assertEqual(self.pull(PNG), 1)
                self.assertEqual(self.picture.read_bytes(), PNG)

    def test_token_retries_after_a_missing_or_mismatched_download(self):
        self.card.update(layout="token", collector_number="10")
        self.entry.pop("images")
        target = self.picture.parent / "10_example.png"
        self.assertIn("image pending", self.status())
        for invalid in (b"<svg/>", PNG[:-1], PNG.replace(b"IDAT", b"XXXX")):
            self.pull(invalid)
            self.assertFalse(target.exists())
            self.assertNotIn("images", self.entry)
        self.pull(PNG)
        self.assertEqual(target.read_bytes(), PNG)
        self.assertIn("1 in sync", self.status())

    def test_helper_tracks_each_side_without_a_script_or_edition_entry(self):
        manifest = {"cards": {}}
        self.card.update(id="printing", oracle_id="oracle", layout="helper", set="elden",
                         collector_number="1", rarity="common", card_faces=[
                             {"name": "Example", "oracle_text": "Front"},
                             {"name": "Example", "oracle_text": "Back"}])
        self.card["custom"]["status"] = "draft"
        remote = {"guide": self.card}
        folder = self.picture.parent / "helpers" / "guide"
        edition = self.picture.parent / "edition.txt"
        self.picture.write_bytes(b"existing playable card")
        with patch.object(sync, "EDITION_FILE", str(edition)), patch.object(sync, "write_script") as script, \
                patch("urllib.request.urlopen", side_effect=lambda *a, **kw: io.BytesIO(PNG)) as fetch, \
                redirect_stdout(io.StringIO()):
            sync.cmd_add(manifest, remote, ["guide"])
            entry = manifest["cards"]["guide"]
            self.assertEqual(entry["images"], {"front": VERSION, "back": VERSION})
            self.assertEqual((folder / "front.png").read_bytes(), PNG)
            self.assertEqual((folder / "back.png").read_bytes(), PNG)
            self.assertEqual(self.picture.read_bytes(), b"existing playable card")
            self.assertNotIn("script", entry)
            self.card["custom"]["rev"] += 1
            self.card["card_faces"][1]["oracle_text"] = "Revised back"
            (folder / "back.png").write_bytes(b"invalid")
            sync.cmd_pull(manifest, remote, ["guide"])
            self.assertEqual(fetch.call_count, 3)
            self.assertEqual((folder / "back.png").read_bytes(), PNG)
            self.assertEqual(entry["fields"][1]["oracle_text"], "Revised back")
            self.assertEqual(sync.classify(entry, self.card), "in sync")
            self.assertNotIn("needs_script", entry)
            script.assert_not_called()
            self.assertFalse(edition.exists())
            sync.write_edition(manifest)
            self.assertNotIn("Example", edition.read_text())
            self.assertNotIn("forge_number", entry)

    def test_layout_conversion_never_rewrites_a_script_as_a_helper(self):
        self.card["layout"] = "helper"
        with patch.object(sync, "write_script") as script, self.assertRaisesRegex(SystemExit, "helper"):
            sync.cmd_pull({"cards": {"example": self.entry}}, {"example": self.card}, ["example"])
        script.assert_not_called()

"""Offline tests for card and token render syncing."""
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

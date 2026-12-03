import hashlib
import importlib.util
import io
import json
from pathlib import Path
import re
import tarfile
import tempfile
import unittest
from unittest.mock import patch
import zipfile


spec = importlib.util.spec_from_file_location("publisher", Path(__file__).with_name("publish-release.py"))
publisher = importlib.util.module_from_spec(spec)
spec.loader.exec_module(publisher)


class PublisherArtifactTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.stage = self.root / "stage"
        self.stage.mkdir()
        files = {"miniwms.jar": b"test jar", "public/index.html": b"test frontend"}
        self.manifest = {"revision": "a" * 40, "backendTree": "b" * 40,
                         "files": {name: hashlib.sha256(data).hexdigest() for name, data in files.items()}}
        self.payload = self.tar({"release.json": json.dumps(self.manifest).encode(), **files})
        self.request = {"version": 1, "revision": "a" * 40, "bytes": len(self.payload),
                        "sha256": hashlib.sha256(self.payload).hexdigest(),
                        "url": "https://productionresultssa0.blob.core.windows.net/actions/artifact?sig=test"}

    def tar(self, files):
        target = io.BytesIO()
        with tarfile.open(fileobj=target, mode="w:gz") as archive:
            for name, data in files.items():
                entry = tarfile.TarInfo(name)
                entry.size = len(data)
                archive.addfile(entry, io.BytesIO(data))
        return target.getvalue()

    def artifact(self, files=None):
        target = self.root / "artifact.zip"
        with zipfile.ZipFile(target, "w") as archive:
            for name, data in (files or {"release.tar.gz": self.payload}).items():
                archive.writestr(name, data)
        return target

    def parse(self, **changes):
        return publisher.read_download_request(io.BytesIO(json.dumps({**self.request, **changes}).encode()))

    def test_rejects_urls_outside_github_storage_before_network_access(self):
        for url in ["http://x.blob.core.windows.net/a", "https://127.0.0.1/a", "file:///etc/passwd",
                    "https://x.blob.core.windows.net.evil.test/a", "https://user@x.blob.core.windows.net/a",
                    "https://x.blob.core.windows.net:8443/a", "https://x.blob.core.windows.net/a#fragment", None]:
            with self.subTest(url=url), self.assertRaises(ValueError):
                self.parse(url=url)

    def test_rejects_invalid_metadata_and_oversized_requests(self):
        for changes in [{"bytes": True}, {"bytes": 0}, {"bytes": publisher.MAX_ARCHIVE_BYTES + 1},
                        {"sha256": "wrong"}, {"revision": "main"}, {"version": 2}]:
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                self.parse(**changes)
        for payload in [b"[]", b"{" + b" " * publisher.MAX_REQUEST_BYTES]:
            with self.assertRaises(ValueError):
                publisher.read_download_request(io.BytesIO(payload))

    def test_valid_artifact_preserves_manifest_and_backend(self):
        self.assertEqual(publisher.receive_artifact(self.artifact(), self.request, self.stage), self.manifest)
        self.assertEqual((self.stage / "miniwms.jar").read_bytes(), b"test jar")

    def test_archive_checksum_mismatch_never_extracts_release(self):
        with self.assertRaisesRegex(ValueError, "checksum"):
            publisher.receive_artifact(self.artifact(), {**self.request, "sha256": "0" * 64}, self.stage)
        self.assertEqual(list(self.stage.iterdir()), [])

    def test_wrong_revision_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "revision"):
            publisher.receive_artifact(self.artifact(), {**self.request, "revision": "c" * 40}, self.stage)

    def test_extra_zip_paths_and_expanded_size_are_rejected(self):
        for files in [{"../release.tar.gz": self.payload},
                      {"release.tar.gz": self.payload, "unexpected": b"extra"},
                      {"release.tar.gz": b"short"}]:
            with self.subTest(files=list(files)), self.assertRaises(ValueError):
                publisher.receive_artifact(self.artifact(files), self.request, self.stage)
        self.assertEqual(list(self.stage.iterdir()), [])

    def test_tar_traversal_and_modified_files_are_rejected(self):
        with self.assertRaises(ValueError):
            publisher.receive(io.BytesIO(self.tar({"../escape": b"bad"})), self.stage)
        self.assertFalse((self.root / "escape").exists())
        tampered = self.tar({"release.json": json.dumps(self.manifest).encode(),
                             "miniwms.jar": b"modified", "public/index.html": b"test frontend"})
        with self.assertRaisesRegex(ValueError, "checksum"):
            publisher.receive(io.BytesIO(tampered), self.stage)

    def test_range_download_assembles_exact_bytes_and_rejects_ignored_ranges(self):
        data = b"artifact data" * 100_000

        class Response(io.BytesIO):
            def __init__(self, payload, status, headers):
                super().__init__(payload)
                self.status, self.headers = status, headers

        class Opener:
            ignore_range = False

            def open(self, request, timeout):
                if request.get_method() == "HEAD":
                    return Response(b"", 200, {"Content-Length": str(len(data))})
                start, end = map(int, re.fullmatch(r"bytes=(\d+)-(\d+)", request.get_header("Range")).groups())
                return Response(data[start:end + 1], 200 if self.ignore_range else 206,
                                {"Content-Range": f"bytes {start}-{end}/{len(data)}"})

        opener = Opener()
        with patch.object(publisher.urllib.request, "build_opener", return_value=opener):
            target = self.root / "download.zip"
            publisher.download_artifact(self.request, target)
            self.assertEqual(target.read_bytes(), data)
            opener.ignore_range = True
            with self.assertRaisesRegex(ValueError, "range"):
                publisher.download_artifact(self.request, self.root / "rejected.zip")


class PublisherDeploymentTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name).resolve()
        self.releases = self.root / "releases"
        self.previous = self.releases / ("a" * 40)
        self.previous.mkdir(parents=True)
        (self.previous / "miniwms.jar").write_bytes(b"old jar")
        (self.previous / "release.json").write_text(json.dumps({"backendTree": "b" * 40, "files": {}}))
        (self.root / "current").symlink_to(self.previous.relative_to(self.root))
        self.release = self.releases / ("c" * 40)

    def publish(self, backend_tree, fail_health=False):
        manifest = {"revision": self.release.name, "backendTree": backend_tree, "files": {}}

        def receive(_source, stage):
            (stage / "miniwms.jar").write_bytes(b"new jar")
            (stage / "release.json").write_text(json.dumps(manifest))
            return manifest

        with patch.object(publisher, "ROOT", self.root), \
             patch.object(publisher, "RELEASES", self.releases), \
             patch.object(publisher, "SITE", "wms.example.com"), \
             patch.object(publisher, "receive_release", side_effect=receive), \
             patch.object(publisher, "start_backend") as start, \
             patch.object(publisher, "wait_for_backend") as wait, \
             patch.object(publisher, "check_public_release", side_effect=RuntimeError("unhealthy") if fail_health else None):
            if fail_health:
                with self.assertRaisesRegex(RuntimeError, "unhealthy"):
                    publisher.main()
            else:
                publisher.main()
            return start, wait

    def test_frontend_only_release_switches_assets_without_restarting_backend(self):
        start, wait = self.publish("b" * 40)
        start.assert_not_called()
        wait.assert_called_once_with()
        self.assertEqual((self.root / "current").resolve(), self.release)

    def test_backend_change_recreates_api(self):
        start, wait = self.publish("d" * 40)
        start.assert_called_once_with(self.release)
        wait.assert_not_called()
        self.assertEqual((self.root / "current").resolve(), self.release)

    def test_failed_frontend_release_rolls_back_without_restarting_backend(self):
        start, _ = self.publish("b" * 40, fail_health=True)
        start.assert_not_called()
        self.assertEqual((self.root / "current").resolve(), self.previous)

    def test_failed_backend_release_restores_previous_api(self):
        start, _ = self.publish("d" * 40, fail_health=True)
        self.assertEqual([call.args[0] for call in start.call_args_list], [self.release, self.previous])
        self.assertEqual((self.root / "current").resolve(), self.previous)


if __name__ == "__main__":
    unittest.main()

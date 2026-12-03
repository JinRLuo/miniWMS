import argparse
import importlib.util
from pathlib import Path
import tempfile
import unittest


spec = importlib.util.spec_from_file_location(
    "render_nginx", Path(__file__).parent / "nginx/render-config.py")
renderer = importlib.util.module_from_spec(spec)
spec.loader.exec_module(renderer)


class NginxConfigTest(unittest.TestCase):
    def test_rejects_config_injection_and_network_trust(self):
        for site in ("https://wms.example.com", "a; include /tmp/x", "a\nb", "*.example.com", "-bad.example"):
            with self.subTest(site=site), self.assertRaises(argparse.ArgumentTypeError):
                renderer.domain(site)
        for address in ("0.0.0.0/0", "192.0.2.0/24", "0.0.0.0", "127.0.0.1", "192.0.2.1;", "::1"):
            with self.subTest(address=address), self.assertRaises(argparse.ArgumentTypeError):
                renderer.address(address)

    def test_render_preserves_direct_access_and_scopes_proxy_trust(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            renderer.render(root, "wms.example.com", "192.0.2.20", "192.0.2.10")
            app = (root / "app-production.conf").read_text()
            self.assertIn("listen 443 ssl;", app)
            self.assertIn("listen 192.0.2.20:18444 ssl proxy_protocol;", app)
            self.assertIn("listen 192.0.2.20:18080 proxy_protocol;", app)
            self.assertIn("set_real_ip_from 192.0.2.10;", (root / "app-realip.conf").read_text())
            ingress = (root / "ingress.conf").read_text()
            self.assertIn("proxy_pass 192.0.2.20:18444;", ingress)
            self.assertIn("proxy_protocol on;", ingress)
            self.assertFalse((root / "legacy-https.conf").exists())
            for path in root.iterdir():
                self.assertNotIn("@@", path.read_text())
                self.assertEqual(path.stat().st_mode & 0o777, 0o600)

    def test_optional_legacy_site_is_rendered(self):
        with tempfile.TemporaryDirectory() as directory:
            renderer.render(directory, "wms.example.com", "192.0.2.20", "192.0.2.10", "old.example.com")
            self.assertIn("server_name old.example.com;", (Path(directory) / "legacy-https.conf").read_text())

    def test_cannot_overwrite_templates(self):
        with self.assertRaises(ValueError):
            renderer.render(Path(renderer.__file__).parent, "wms.example.com", "192.0.2.20", "192.0.2.10")


if __name__ == "__main__":
    unittest.main()

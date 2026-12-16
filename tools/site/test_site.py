"""Checks for the static site in website/. Run: python -m unittest tools/site/test_site.py -v"""
import json
import os
import re
import unittest

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..")
SITE = os.path.normpath(os.path.join(ROOT, "website"))
PAGES = ["index.html", "privacy.html", "terms.html", "licenses.html", "404.html"]
GITHUB = "https://github.com/cocboth1-lab/exopdf"
ALLOWED_HOSTS = (
    "https://fonts.googleapis.com",
    "https://fonts.gstatic.com",
    "https://apps.microsoft.com/detail/9PH3PK3TSGKN",
    "https://play.google.com/apps/testing/app.exopdf",
    "https://apps.apple.com/app/id6847185782",
    GITHUB,
    "https://shanif.app",
    "https://exopdf.shanif.app",
)


def load(name):
    with open(os.path.join(SITE, name), encoding="utf-8") as f:
        return f.read()


def refs(html):
    return re.findall(r'(?:src|href)="([^"]+)"', html)


class Site(unittest.TestCase):
    def test_pages_exist(self):
        for p in PAGES:
            self.assertTrue(os.path.isfile(os.path.join(SITE, p)), p)

    def test_head(self):
        for p in PAGES:
            h = load(p)
            for needle in ("<title>", 'name="description"', 'name="viewport"', 'rel="icon"'):
                self.assertIn(needle, h, f"{p}: {needle}")

    def test_chrome(self):
        for p in PAGES:
            h = load(p)
            for needle in ('class="bar"', 'class="foot"', f'href="{GITHUB}"', 'href="/privacy"', 'href="/terms"', 'href="/licenses"'):
                self.assertIn(needle, h, f"{p}: {needle}")

    def test_no_ingot(self):
        for dirpath, _, files in os.walk(SITE):
            for name in files:
                self.assertNotIn("ingot", name.lower(), name)
                if name.endswith((".html", ".css", ".js", ".json", ".svg", ".txt")):
                    with open(os.path.join(dirpath, name), encoding="utf-8") as f:
                        self.assertNotIn("ingot", f.read().lower(), name)

    def test_no_third_party(self):
        for p in PAGES:
            h = load(p)
            self.assertIsNone(re.search(r'<script[^>]+src="http', h), p)
            for r in refs(h):
                if r.startswith("http"):
                    self.assertTrue(r.startswith(ALLOWED_HOSTS), f"{p}: {r}")

    def test_local_refs(self):
        for p in PAGES:
            for r in refs(load(p)):
                if r.startswith(("http", "#", "mailto:")):
                    continue
                path = r.split("#")[0].split("?")[0]
                if path in ("", "/"):
                    path = "/index.html"
                target = os.path.join(SITE, path.lstrip("/"))
                ok = os.path.isfile(target) or os.path.isfile(target + ".html")
                self.assertTrue(ok, f"{p}: {r}")

    def test_light_scheme(self):
        self.assertIn("color-scheme: light", load("site.css"))

    def test_vercel(self):
        cfg = json.loads(load("vercel.json"))
        self.assertTrue(cfg.get("cleanUrls"))


if __name__ == "__main__":
    unittest.main()

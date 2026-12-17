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
    "https://play.google.com/store/apps/details?id=app.exopdf",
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

    def test_home_sections(self):
        h = load("index.html")
        for sid in ("platforms", "compare", "features", "privacy", "download"):
            self.assertIn(f'id="{sid}"', h, sid)

    def test_home_devices(self):
        h = load("index.html")
        imgs = re.findall(r"<img[^>]*>", h)
        for src in ("img/android.jpg", "img/windows.jpg", "img/duo.jpg", "img/iphone.jpg"):
            tag = next((t for t in imgs if src in t), None)
            self.assertIsNotNone(tag, src)
            self.assertRegex(tag, r'alt="[^"]+"', src)

    def test_store_links(self):
        h = load("index.html")
        for url in ALLOWED_HOSTS[2:5]:
            self.assertIn(f'href="{url}"', h, url)

    def test_compare_slider(self):
        h = load("index.html")
        m = re.search(r'class="compare".*?</section>', h, re.S)
        self.assertIsNotNone(m)
        self.assertRegex(m.group(0), r'<input type="range"[^>]*aria-label="[^"]+"[^>]*value="50"')

    def test_demos(self):
        h = load("index.html")
        for d in ("edit", "sign", "pages"):
            self.assertIn(f'data-demo="{d}"', h, d)

    def test_privacy_matches(self):
        with open(os.path.join(ROOT, "PRIVACY.md"), encoding="utf-8") as f:
            md = f.read()
        h = load("privacy.html")
        date = re.search(r"_Last updated: (.+?)_", md).group(1)
        self.assertIn(date, h)
        for heading in re.findall(r"^## (.+)$", md, re.M):
            self.assertIn(heading.strip(), h, heading)

    def test_terms(self):
        h = load("terms.html")
        for needle in ("free", "as is", "Maldives", "saanifu@gmail.com"):
            self.assertIn(needle, h, needle)

    def test_licenses(self):
        h = load("licenses.html")
        for needle in ("PDFium", "PDFsharp", "pdfbox", "Schibsted Grotesk", "Apache License", "SIL Open Font License"):
            self.assertIn(needle, h, needle)

    # Final review fixes
    def test_fonts_self_hosted(self):
        for p in PAGES:
            h = load(p)
            self.assertNotIn("fonts.googleapis", h, p)
            self.assertNotIn("fonts.gstatic", h, p)
        css = load("site.css")
        m = re.search(r'@font-face\s*{[^}]*url\("?(/fonts/[^")]+)', css)
        self.assertIsNotNone(m)
        self.assertTrue(os.path.isfile(os.path.join(SITE, m.group(1).lstrip("/"))))

    def test_android_is_app_screen(self):
        from PIL import Image
        im = Image.open(os.path.join(SITE, "img", "android.jpg")).convert("RGB").resize((54, 96))
        px = list(im.getdata())
        cobalt = sum(1 for r, g, b in px if b > 200 and r < 110 and g < 130)
        self.assertLess(cobalt / len(px), 0.05)

    def test_tiles_single_column_on_large_phones(self):
        m = re.search(r"@media \(max-width: 480px\) \{([^@]*)\}", load("site.css"))
        self.assertIsNotNone(m)
        self.assertIn(".tiles { grid-template-columns: minmax(0, 1fr); }", m.group(1))

    def test_slider_follows_pointer(self):
        js = load("site.js")
        self.assertIn("pointerdown", js)
        self.assertIn("pointermove", js)
        self.assertIn("range.value =", js)

    def test_app_store_marked_in_review(self):
        h = load("index.html")
        row = re.search(r'<div class="row"><b>iPhone, iPad and Mac</b>.*?</div>', h, re.S).group(0)
        self.assertIn("Coming soon", row)

    def test_play_links_open_the_store_app(self):
        h = load("index.html")
        store = "https://play.google.com/store/apps/details?id=app.exopdf"
        badge = re.search(r'<a href="([^"]+)"><img src="/img/badge-play.png"', h)
        self.assertEqual(badge.group(1), store)
        row = re.search(r'<div class="row"><b>Android</b>.*?</div>', h, re.S).group(0)
        self.assertIn(f'<a href="{store}">Google Play</a>', row)
        self.assertIn('href="https://play.google.com/apps/testing/app.exopdf"', row)

    def test_vercel(self):
        cfg = json.loads(load("vercel.json"))
        self.assertTrue(cfg.get("cleanUrls"))


if __name__ == "__main__":
    unittest.main()

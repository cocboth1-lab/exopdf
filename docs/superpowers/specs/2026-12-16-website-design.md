# ExoPdf website: design

Date: 16 December 2026. Status: waiting for approval.

## Why

ExoPdf is now in three stores (Microsoft Store live, Google Play closed test, App Store in review). It needs one home of its own: a marketing page that sends people to the right store, and a stable place for the privacy policy and other legal pages that the stores link to, instead of GitHub.

## Goals

- A one-page marketing site at `https://exopdf.shanif.app`, built from the **"4 · Device family"** idea, with the before/after comparison from **"2 · Before / after"** as one section, on the design canvas (https://claude.ai/artifact/3N3n2d1ZqnXo1apAgLemjd).
- Legal pages on the same site: privacy, terms, open-source licences.
- Works well on computers, phones and foldables (cover screen and opened).
- Free to host (Vercel Hobby), deployed from this repo.

## Non-goals

- No blog, accounts, analytics, cookies or contact form.
- No framework or build step.

## Anti-goals

- No INGOT invoices or other real customer documents in any picture. Use the app's own sample documents.
- Nothing that tracks visitors: the site must match "Data Not Collected" in the stores.
- No loud, flat blue fields ("blue slop").

## Approaches considered

1. **Plain HTML and CSS in `website/`** (picked). Fast, nothing to maintain, Vercel serves it as static files.
2. Astro or Next.js. Handy for many pages, but adds a build, dependencies and updates for a five-page site.
3. A separate repo. Cleaner split, but the user asked for this repo, and the screenshots and policy already live here.

## The site

**Look**: idea 4. Pale cool ground `#EDF0F7`, ink `#141826`, cobalt `#3346F0` for links and accents, highlighter `#FFD84A`, white tiles, Schibsted Grotesk (the app's font). Rounded device frames in near-black.

**Home page, top to bottom**

1. Top bar: icon and "ExoPdf"; links Features, Platforms, Privacy; a GitHub icon button; a dark "Download free" button.
2. Headline "Your PDFs, on every screen." and one line under it.
3. Device row: Android phone, Windows laptop, iPhone Duo (unfolded), iPhone, using the real screenshots (`android-edit.jpg`, `windows-editor.jpg`, iPad-size iOS screenshot cropped for the Duo, `iphone-reader.png`).
4. Four tiles with small live demos: edit text (30 → 14), sign (signature draws), organise pages (a page slides to a new spot), offline ("0 uploads").
5. **Before / after** (from idea 2, user's "+2"): a dark graphite band (`#111318`) headed "Spot the difference. Your reader can't." A real drag-to-compare slider over the same paragraph: on one side a typical app's white box with "14" pasted over "30" in the wrong font, on the other ExoPdf's real text change. Works with mouse, touch and arrow keys (a labelled range control), and starts at the middle.
6. Features: the six tools (edit text, sign and fill, mark up, organise pages, find and replace, lock it).
7. Privacy band: no account, no ads, no uploads, no data collected, with a link to `/privacy`.
8. Download: the three store badges and one row per platform with its requirements.
9. Footer: Privacy, Terms, Licences, GitHub, contact `saanifu@gmail.com`, "ExoPdf by Ahmed Shanif · shanif.app".

**Motion** (my call): devices rise in once on load; the four tiles loop their small demos while on screen; everything is still under reduced motion. No 3D library.

**Phones and foldables**: one column below 700 px; device row shrinks as one group and stays in one line; tiles 2×2, then 1 column below 420 px; tested at 344, 390, 760 and 1440 px wide.

**Other pages**, same top bar and footer, plain readable text:

- `/privacy`: from `PRIVACY.md`, kept in step with it.
- `/terms`: short terms of use for a free app (as-is, no warranty, the user owns their files, Maldives law). Drafted by Claude; the user reviews before it goes live.
- `/licenses`: the open-source notices (PDFium, PDFsharp, pdfbox-android, Schibsted Grotesk OFL), from the apps' notice files.
- `404`: a short page with a link home.

**Files**: `website/index.html`, `privacy.html`, `terms.html`, `licenses.html`, `404.html`, `site.css`, `img/`, `favicon`, share preview image (1200×630), `vercel.json` with `cleanUrls` so `/privacy` works.

## Hosting

- Vercel project from the GitHub repo, Root Directory `website`, framework "Other", no build command; skip deployments when nothing in `website/` changed.
- Porkbun DNS: `CNAME exopdf → cname.vercel-dns.com`. HTTPS by Vercel.
- The user does the Vercel sign-in and the Porkbun record; Claude gives the exact clicks.

## After it's live

Point the stores' privacy links (and support or marketing links where they exist) at the site: App Store Connect, Google Play Console, Microsoft Partner Center (a new submission there). README links to the site.

## Left to the builder

Exact copy within the facts above, spacing, demo timings, favicon sizes, share image design.

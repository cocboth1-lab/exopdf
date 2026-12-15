<p align="center">
  <img src="docs/banner.png" alt="ExoPdf: edit any PDF, offline, on your device" width="820">
</p>

<p align="center">
  <b>A PDF editor that changes the document itself: its text, its pages, its forms.</b><br>
  For Android, Windows, iPhone and iPad. Works offline. No account, no ads, no uploads.
</p>

<p align="center">
  <a href="https://github.com/cocboth1-lab/exopdf/releases">Download</a> ·
  <a href="#what-it-does">Features</a> ·
  <a href="#screenshots">Screenshots</a> ·
  <a href="#become-a-tester">Become a tester</a> ·
  <a href="#build-it-yourself">Build</a> ·
  <a href="PRIVACY.md">Privacy</a>
</p>

<p align="center">
  <a href="https://apps.microsoft.com/detail/9PH3PK3TSGKN"><img src="docs/badges/microsoft-store.svg" width="176" height="48" alt="Get it from Microsoft"></a>&nbsp;&nbsp;
  <a href="#become-a-tester"><img src="docs/badges/google-play.png" width="161" height="48" alt="Get it on Google Play"></a>&nbsp;&nbsp;
  <a href="https://apps.apple.com/app/id6847185782"><img src="docs/badges/app-store.svg" width="144" height="48" alt="Download on the App Store"></a>
</p>
<p align="center"><sub>Microsoft Store: in review. Google Play: closed testing, join as a tester to install it now. App Store: coming soon.</sub></p>

---

Most free PDF apps let you scribble on top of a page. ExoPdf lets you **tap the words and type**: the original text changes in its own font, paragraphs rewrap, and the file stays a real, searchable PDF. Everything else you'd expect from a full editor is here too: comments, forms, signatures, page tools, and conversions to Word and Excel.

ExoPdf is in **public beta**. Android 0.0.11b · Windows 0.7.0b · iPhone and iPad 0.1.0b.

## Download

| Platform | Get it | Needs |
|---|---|---|
| **Android** phones and tablets | [Google Play](#become-a-tester) (closed test, open to anyone who joins) or the APK on [Releases](https://github.com/cocboth1-lab/exopdf/releases) | Android 8.0 or newer, any processor |
| **iPhone and iPad** | [App Store](https://apps.apple.com/app/id6847185782) (coming soon) | iOS 17 or newer |
| **Windows** | [Microsoft Store](https://apps.microsoft.com/detail/9PH3PK3TSGKN) (in review), or `ExoPdf-Setup.exe` or the portable zip on [Releases](https://github.com/cocboth1-lab/exopdf/releases) | Windows 11, 64-bit |

The Windows installer isn't code-signed yet, so SmartScreen may warn the first time: choose **More info → Run anyway**. The Microsoft Store version is signed by Microsoft and doesn't show this warning.

## Become a tester

ExoPdf is in a closed test on Google Play, and Google needs testers before it can go public. If you have an Android phone or tablet, you can help:

1. Join the [ExoPdf Testers](https://groups.google.com/g/exopdf-testers) group with the Google account you use on Play. It takes one click, and you won't get emails.
2. Open the [Play test link](https://play.google.com/apps/testing/app.exopdf) and tap **Become a tester**.
3. Install ExoPdf from Play and keep it for 14 days. Using it now and then and [reporting anything odd](https://github.com/cocboth1-lab/exopdf/issues) helps a lot.

You can leave the test at any time from the same link.

## Screenshots

<p align="center">
  <img src="docs/screenshots/android-edit.jpg" width="24%" alt="Editing the original text of a PDF">
  <img src="docs/screenshots/android-annotate.jpg" width="24%" alt="Highlights, a callout and a stamp">
  <img src="docs/screenshots/android-forms.jpg" width="24%" alt="Creating form fields">
  <img src="docs/screenshots/android-find.jpg" width="24%" alt="Find and replace">
</p>

<p align="center">
  <img src="docs/screenshots/windows-editor.jpg" width="90%" alt="ExoPdf for Windows: editor with page thumbnails and inspector">
</p>

<p align="center">
  <img src="docs/screenshots/tablet-read-mode.jpg" width="60%" alt="Read mode on a tablet, two pages side by side">
  <img src="docs/screenshots/android-home.jpg" width="19%" alt="Home screen with recent files">
  <img src="docs/screenshots/android-tools.jpg" width="19%" alt="All tools">
</p>

## What it does

**Edit the content**
- Change the PDF's own text in its original font, or retype it in a system font
- Move and resize text, images and drawings; add text, images, shapes and lines
- Find and replace across every page, as one undoable step
- Links to web pages or other pages, crop, and permanent redaction
- Scanned pages become editable through on-device text recognition

**Mark up and review**
- Highlight, underline, strike out or squiggle text
- Text boxes, callouts, stamps (ten built in, or your own from words or a picture), freehand ink
- A comments list you can save as a summary or CSV

**Forms and signatures**
- Fill forms and sign with a saved signature
- Create forms: text fields, tick boxes, radio buttons, lists, dates, signature fields
- Export every answer to a spreadsheet, or clear them all

**Pages**
- Reorder, rotate, duplicate, extract, insert, replace, swap, reverse and interleave
- Resize to A4, Letter, Legal, A3 or A5; header and footer, page numbers, Bates numbers, watermark, background
- Bookmarks, including ones made automatically from your headings

**Files**
- Merge PDFs, images to PDF, PDF to Word and Excel, compress, repair, strip metadata, flatten forms
- Passwords (AES-256) and permission limits; files with owner limits open read-only until unlocked
- Windows only: Word, Excel and PowerPoint to PDF through the Microsoft Office already installed

**Comfort**
- Light and dark appearance, read mode, two pages side by side on wide screens
- Phones, foldables and tablets, portrait and landscape

## Privacy

ExoPdf has no servers. The Android app doesn't even request internet access, so your documents can't leave the device unless you share them yourself. Recent files, your signature and settings are kept in the app's own storage. Details in [PRIVACY.md](PRIVACY.md).

## Build it yourself

**Android** (Kotlin, Jetpack Compose, PdfBox-Android, ML Kit on-device text recognition)

```bash
# JDK 17 and the Android SDK (platform 36)
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew connectedDebugAndroidTest   # engine tests on a device or emulator
```

Release builds are signed with the key named in a `keystore.properties` file at the project root (not in this repository). Without it, they fall back to the debug key.

**Windows** (C#, .NET 9, WinUI 3, PDFium, PDFsharp)

```powershell
# .NET 9 SDK on Windows 11
dotnet build windows/ExoPdf.Win -c Release
windows/tools/build-installer.ps1      # installer + portable zip in windows/dist
ExoPdf.exe --selftest <folder>          # engine self-test
```

**iPhone and iPad** (Swift, SwiftUI, PDFKit, PDFium)

The Xcode project is generated from `ios/project.yml` with XcodeGen, so no Mac-only files live in the repository. Builds run on Codemagic's Macs (`codemagic.yaml`): a quick compile check, App Store screenshots in the simulators, and the TestFlight upload. On a Mac:

```bash
ios/tools/fetch-pdfium.sh               # PDFium for iOS into ios/Vendor
cd ios && xcodegen generate && open ExoPdf.xcodeproj
```

## Project layout

```
app/                 Android app
  src/main/java/app/exopdf/pdf/      PDF engine: text runs, editing, forms, pages, find, rendering
  src/main/java/app/exopdf/editor/   editor screens
  src/androidTest/                   engine tests that run on a device
ios/
  ExoPdf/            iPhone and iPad app (SwiftUI); Pdfium/ holds the PDFium bridge, Editor/ the editor
  tools/             PDFium download, screenshots and TestFlight upload
windows/
  ExoPdf.Win/        Windows app (WinUI 3)
  Installer/         the custom setup program
  tools/             build and UI test scripts
design/              the approved design concepts
licenses/            third-party licence texts
```

## Roadmap

- Google Play and App Store release
- Certificate (digital ID) signatures
- Read aloud
- Compare two versions of a document

Ideas and bug reports are welcome in [Issues](https://github.com/cocboth1-lab/exopdf/issues).

## Credits

Made by **Shanif**.

Built on [PdfBox-Android](https://github.com/TomRoush/PdfBox-Android), [PDFium](https://pdfium.googlesource.com/pdfium/), [PDFsharp](https://github.com/empira/PDFsharp), Jetpack Compose, WinUI 3 and Google ML Kit. Icons by [Phosphor](https://phosphoricons.com) (MIT), interface type [Schibsted Grotesk](https://github.com/schibsted/schibsted-grotesk) (SIL OFL). Licence texts are in [`licenses/`](licenses).

© 2026 Shanif. All rights reserved. Third-party components keep their own licences.

<sub>Google Play and the Google Play logo are trademarks of Google LLC. Apple, the Apple logo, iPhone and iPad are trademarks of Apple Inc., registered in the U.S. and other countries. App Store is a service mark of Apple Inc. Microsoft and the Microsoft Store logo are trademarks of the Microsoft group of companies.</sub>

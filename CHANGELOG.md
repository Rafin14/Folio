# Folio release notes

## [2.2.11](https://github.com/Rafin14/Folio/releases/tag/v2.2.11)

This release brings together the changes in 2.2.9 through 2.2.11 for anyone updating from 2.2.8.

### Library and document navigation

- Folio starts preparing the first document covers during launch. The opening animation adapts to how quickly the Library is ready.
- The search header does less layout work while scrolling. Returning from a document preserves your place in the Library.
- Saving a new document opens its gallery as the naming dialog fades. The dialog keyboard no longer makes the search header collapse and expand behind it.
- Opening a scan from a search result prepares the previews around the matching page.

### PDF previews

- PDFs saved in Folio reuse thumbnails for unchanged pages. Edited pages still render from the working copy so rotations, annotations and replacements appear in the preview.
- The first visible previews appear together. Device PDFs can render unchanged pages directly from the source.
- Going back from a PDF keeps the outgoing gallery visible during the transition, avoiding a brief flash of the PDF Workspace.

### Offline text recognition

- Scan and PDF OCR now adjust CPU use between pages. Device capacity sets a ceiling of two, four or six threads. Battery percentage, charging, Battery Saver, heat and current activity can lower that limit.
- Samsung Exynos devices run page OCR on CPU in a separate process. If the worker disconnects unexpectedly during automatic recognition, Folio pauses the queue so you can retry the page manually.

### Installation

Download [Folio-2.2.11-universal.apk](https://github.com/Rafin14/Folio/releases/download/v2.2.11/Folio-2.2.11-universal.apk) and open it on Android 8.0 or newer. It uses the same signing certificate as the 2.2.8 release, so you can install it over that version. The download is about 500 MB because it includes native libraries for both ARM and x86 devices, in 32-bit and 64-bit versions.

### Verification

The build passed 79 unit tests and 10 focused Android emulator tests. Battery and thermal simulations also confirmed that the thread limits changed as expected. Physical Snapdragon and Exynos performance, including the reported Galaxy S26 OCR crash, still needs device testing.

**APK SHA-256** `80201e6349a5da648a52fceb4731e107388c67eb59ad38fcb4dad19d70053f7a`

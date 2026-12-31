# Folio release notes

## [2.2.18](https://github.com/Rafin14/Folio/releases/tag/v2.2.18)

### PDF filters and import review

- Swipe through the filter strip and combine presets such as Black & White and No Shadow. The active filters stay listed below the strip. Tap **Before** to see the original and **After** to return to your edits.
- Apply changes to one page, selected pages or the whole PDF. Supported edits preserve selectable text. Some PDF graphics and images may stay unchanged.
- Use **Filters**, **Draw**, **Rotate** or **More** in the page editor. Tap **Done** to return to review, then **Save to Folio** to keep a copy. Your source file stays unchanged.

### Images and scans

- See how many images you’re importing before review.
- Select scanned pages to filter, resize or print them together. Find deletion and view options in the document menu.

## [2.2.16](https://github.com/Rafin14/Folio/releases/tag/v2.2.16)

### A smaller download

The universal APK is about 186 MB, down from 500 MB. It still supports all four Android architectures. Scanning, automatic text recognition and Full Page OCR work offline from the first launch.

### Optional PDF layout tools

Layout-Aware OCR, Extract Images and Figures, and PDF to Word share a 130.5 MB model. Folio asks before downloading it from Hugging Face. Your documents stay on your device.

- Download the model when prompted, or use **Settings → Text recognition** to download or remove it.
- Folio reuses a verified model from an earlier installation. Once installed, the tools work offline.
- You can switch apps during the download. If it is interrupted, tap Retry to start again.
- Removing the model keeps your documents and recognized text.

### Saving PDFs

After you save an imported PDF to Folio, Back now checks the saved document state before asking whether to discard it. Unsaved imports still ask for confirmation.

### How to update

Open **Settings → Check for updates**, or install the [universal APK](https://github.com/Rafin14/Folio/releases/tag/v2.2.16) over your existing GitHub version. Keep Folio installed to retain your library.

## [2.2.15](https://github.com/Rafin14/Folio/releases/tag/v2.2.15)

### Password-protected PDF exports

Folio now protects the PDF before opening Android’s Save dialog. This fixes two issues that could leave an empty file or remove password protection if the screen rotated while choosing where to save.

**If you exported a sensitive PDF with an earlier version, check that it asks for a password before sharing it.** Updating Folio does not change files you already exported.

### Library and PDF Workspace

- Opening a folder from search shows its contents. Back restores your folder search.
- In **Generate PDF**, Back returns to the document picker and keeps your page selections.
- **Print** now asks you to save pending edits so the preview includes them.
- PDF source dialogs fade out with their backdrop. Gallery previews and large page selections require less repeated work.

### Scanning and backups

- The torch button reflects the camera’s response and stays disabled on cameras without flash.
- Consecutive OCR jobs can reuse the recognition engine on supported devices.
- Large backups can compress extracted text. Restore checks for name conflicts before transferring files.

**Backup compatibility** · Update Folio on the receiving device before restoring a backup that uses the new compression format.

### Update

Open **Settings → Check for updates** or download [Folio-2.2.15-universal.apk](https://github.com/Rafin14/Folio/releases/download/v2.2.15/Folio-2.2.15-universal.apk). Confirm the installation in Android. You can keep your existing library.

## [2.2.14](https://github.com/Rafin14/Folio/releases/tag/v2.2.14)

### Generate PDF

- **Folio Documents** now shows scans and imported images when you start a PDF or add more pages. PDFs already saved in Folio stay out of this picker.
- If there are no scans or images to choose from, Folio explains how to get started.
- Selecting one page now shows “1 page selected.”

You can still add PDFs from device storage or use **Merge PDF** to combine PDFs saved in Folio.

### Update

On Folio 2.2.13, open **Settings → Check for updates** or use the prompt at startup. Choose **Download**, then **Install**, and confirm the update in Android.

## [2.2.13](https://github.com/Rafin14/Folio/releases/tag/v2.2.13)

### Match pages in a scan

In **Make pages the same size**, choose **First page** or **Choose page**. Enter a page number or use the arrows to preview the reference size. Apply it to the whole document or just the pages you selected. **Fit** keeps all the content. **Fill / crop** trims the edges to fill the page.

### Capture and edit

- Choose a scan resolution for each camera or leave **Highest available** on. The camera shows the active resolution.
- Swipe left or right in **Edit page** to move between scans. Zoomed pages still pan, and edits save as you move.
- Single-line page names now line up with the checkbox and menu.
- Share PDFs and images without an extra preparation dialog. Progress stays in the share sheet, and long documents load previews as you scroll.

### Search and updates

- Scroll your search results to compact the header. Your search stays visible.
- Folio can now check GitHub for updates at startup. You choose when to download and install. Use **Settings → Check for updates** at any time, even with automatic checks off.

### Updating from 2.2.12

Download [Folio-2.2.13-universal.apk](https://github.com/Rafin14/Folio/releases/download/v2.2.13/Folio-2.2.13-universal.apk) and install it over your existing GitHub copy. Keep Folio installed to preserve your library. Future releases will appear in the app.

## [2.2.12](https://github.com/Rafin14/Folio/releases/tag/v2.2.12)

### Split and build PDFs

- Split a PDF into individual pages, groups of a fixed size or custom ranges. Preview the filenames and pages in each file before saving. If an export stops partway through, you can resume it.
- Combine scans from Folio with photos and PDFs from your device. Reorder pages, move a page to a specific position, remove pages or undo a change. Save the finished PDF to Folio or your device.

### Work with text, tables and figures

- OCR PDF, Extract Images and Figures, and PDF to Word now open the source picker directly over the workspace. Cancel to stay where you were.
- Preview a recognized table and copy it as TSV for a spreadsheet or Markdown for an editor. CSV, plain text, HTML and JSON are also available. Use HTML or JSON to preserve recognized merged cells. If Folio can’t identify the grid, you can still copy the region as text.
- Figure extraction now distinguishes embedded images from rendered crops and full-page scans. For cropped or covered images, Folio uses the visible page content.
- Layout analysis reuses the open PDF across pages and releases more working memory between operations.

### Installation

[Download the universal APK](https://github.com/Rafin14/Folio/releases/download/v2.2.12/Folio-2.2.12-universal.apk) (about 500 MB) for Android 8.0 or later. You can install it directly over the GitHub 2.2.11 release.

## [2.2.11](https://github.com/Rafin14/Folio/releases/tag/v2.2.11)

### Library and search

- Folio starts loading document covers as the app opens and remembers your place when you return to the Library.
- Open a search result and Folio loads previews around the matching page first.
- The search bar stays in place as the keyboard closes after you name a new document.

### PDF previews

- When you open a PDF, the first set of page previews appears together.
- Folio reuses saved previews for unchanged pages and refreshes them when you rotate, annotate or replace a page.
- Going back to the Library no longer briefly shows the PDF Workspace.

### Offline text recognition

- Folio adjusts how much processing power it uses for scans and PDFs based on your phone's capabilities, battery level, temperature and current activity.
- On supported devices, you can retry an interrupted text recognition task without rescanning the page.

### Installation

[Download the universal APK](https://github.com/Rafin14/Folio/releases/download/v2.2.11/Folio-2.2.11-universal.apk) (about 500 MB) and open it on Android 8.0 or later. If you're using Folio 2.2.8, you can install this update directly over it.

<details>
<summary>APK checksum (SHA-256)</summary>

`80201e6349a5da648a52fceb4731e107388c67eb59ad38fcb4dad19d70053f7a`

</details>

# Privacy

The GitHub edition contacts GitHub at startup to check for new releases. Turn off **Automatic update checks** in Settings to use manual checks only. GitHub receives normal request information including your IP address. Folio sends no library content or account details for these checks. Downloading an update requires your action. Android controls installation access and confirmation. The Google Play edition uses Play for updates.

Layout-aware OCR, image and figure extraction, and PDF to Word share an optional model. If you choose to download it, Hugging Face and its file delivery providers receive standard network information including your IP address. Folio sends no document content. You can remove the model under Settings → Text recognition.

Folio stores saved PDFs, original/processed page images, thumbnails, library metadata and OCR text in app storage on the Android device. OCR and document detection run locally; no OCR service uploads document content. Folio contains no advertising or analytics SDK. Android OS app backup is disabled.

Camera access is requested for scanning. Device file selection uses Android system pickers; sharing uses the Android Sharesheet, printing uses Android's print framework, and export uses a location chosen by the user. The destination provider, share recipient or print service can receive the selected content. Folio may keep temporary export/print files in app cache.

Google Drive backup is optional and requires authentication/consent. Enabling it sends the backed-up PDFs, document images, metadata and supported OCR results to the selected Google account. Folio stores account identity and durable cloud mappings locally to reconcile and retry operations. Optional read-only Drive metadata access is used to inspect folder ownership safely. See [the Drive guide](docs/GOOGLE_DRIVE_SETUP.md) for access limits, restore and deletion behavior.

Moving a document/page to Recycle Bin retains recoverable data; after permanent deletion or 60 days it is removed locally. Corresponding cloud deletion can remain pending while offline, unauthenticated or awaiting ownership review. Disconnecting Google does not delete an existing backup. Explicit cloud purge leaves local documents intact.

Protect exports and backups appropriately; they can contain sensitive documents. Password protection applies only where explicitly offered for a generated PDF. Do not assume the whole local library is separately encrypted or that deleting app data also deletes exported/cloud copies.


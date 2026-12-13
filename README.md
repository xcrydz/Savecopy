# Save Copy — Android project (prototype 0.1)

This project receives Android Shares (`ACTION_SEND` and `ACTION_SEND_MULTIPLE`) and copies the selected content into a public Downloads subfolder. Images are inserted into MediaStore Images, videos into MediaStore Video, and other files into MediaStore Downloads, all with `RELATIVE_PATH=Download/<source folder>` so gallery/file-manager apps can index media.

## Integrity behavior
- Streams original bytes; does not decode, resize, transcode, recompress, or rewrite EXIF/media metadata.
- Writes with `IS_PENDING=1`, checks the reported byte size when available, rereads the destination and compares SHA-256, then publishes the item.
- Deletes incomplete output if an error occurs.
- Uses collision-safe MediaStore insertion (Android allocates a unique display name when needed).

## Source folder detection
Android does not guarantee that the sender identity is provided to a receiving app. The app uses the activity referrer/calling package when Android supplies it, maps known CX Explorer / Google Files / WhatsApp / Telegram identifiers, and otherwise uses `Compartido`. This fallback is intentional; it must not guess the sender.

## Build
Open this folder in Android Studio (Giraffe or newer), allow Gradle sync, then Build > Build Bundle(s) / APK(s) > Build APK(s). The app uses Android SDK 35 and minimum SDK 29 (Android 10+). No network permission is requested and no runtime storage permission is needed because writes use MediaStore.

## Important testing before daily use
Test with small and large photos/videos, multiple selection, a file with a duplicate name, a revoked/unavailable source URI, and each file manager. Verify that the copies appear in `Download/<folder>` and in the gallery. Source-app attribution varies by sender, Android version, and sharing route, so the fallback folder may be used.


Build is automated with GitHub Actions. The generated debug APK is published as the `SaveCopy-debug-apk` workflow artifact.

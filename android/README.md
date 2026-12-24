# Vanish

An Android writing app: keep typing until you reach your goal. Stop for 5 seconds
and everything is erased.

- Goal by time or by word count, with presets or a custom value (1 to 600 minutes, 1 to 50000 words)
- The clock starts with the first letter; text fades after 1.5 seconds of idling
- Leaving the app does not stop the clock
- Hardcore mode hides the text and locks finished words until the goal is reached
- Settings can export everything into one sealed ZIP and import it again, also on another phone. The seal key is in `Backup.kt`, so publishing the source lets others forge exports
- Daily automatic backup to a folder or file chosen in Android's file screen, optionally encrypted. Cloud apps do the upload, so the app has no internet permission
- Drafts can be exported as .txt files, and folders as a ZIP (AES-256 encrypted if the folder has a password)
- Folders can be locked with a password: AES-256-GCM, key from PBKDF2, locked again on leaving the app
- Light and dark theme, following the phone or chosen in Settings
- Follows the phone's language, or pick one of 26 languages in Settings
- Finished sessions are saved on the device, named after their first few words
- The sidebar organises drafts in folders: rename, drag to move, sort, expand or collapse all

Build with JDK 17+ and the Android SDK (platform 36): `./gradlew assembleDebug`.
Run tests with `./gradlew testDebugUnitTest`. Supports Android 8.0 and later.

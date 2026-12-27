# Rewind

**[Download Rewind.apk](https://github.com/IMadeItFree/Rewind/releases/download/v1.0.0-beta.1/Rewind.apk)** · Android 11+ · v1.0.0-beta.1

Browse your Snapchat Memories and camera roll together offline. Rewind is free, with no ads, subscriptions, trackers or sign-in. It requests no internet permission.

Built by **The Ultimate Vibe Coder**. Rewind is an independent importer for Snapchat exports and has no affiliation with Snap Inc.

## Start your timeline

1. Open the APK on your phone and follow Android’s installation prompts.
2. Start with your own photos or request a Memories export through Snapchat’s **My Data**. Include JSON if available. Download the media and keep the original filenames.
3. Tap **Import memories**. Choose files such as ZIPs, photos, videos or `memories_history.json`, or select an entire folder. Keep Rewind open during import.
4. Search **Timeline** by filename, note or album. Open a memory and tap **Edit** to fix its date, add a note or create an album.

**Keep a backup of your originals.** Rewind makes local copies and skips exact duplicates. Uninstalling the app or clearing its data removes the archive, including private media and notes.

## FAQ

**Why is my timeline empty after importing history?**

History may contain only dates and links. Download the media from your export’s Memories page and import it too. You can add history and media in either order.

**Why is a date missing or off by a day?**

Rewind uses matching history first, then embedded dates, then filenames. Dates display in UTC. Check **Undated** for unmatched items. Your edits take priority.

**What can I import?**

Rewind reads JPEG, PNG, WebP, HEIC, HEIF, MP4 and MOV files that Android can decode. A single media file can be up to 2 GiB. ZIPs may be nested up to three levels. Snap overlays are separate images. Keep original files even after a successful import.

**Where do saved copies go?**

**Save** writes to `Pictures/Rewind` or `Movies/Rewind` in shared storage. In **Recaps**, pick a year and tap **Make video** for a silent vertical MP4 with up to 12 photos or video stills. Gallery and backup apps may access these copies.

**What does Private protect?**

Tap **Private** on a memory to encrypt Rewind’s copy and exclude it from the timeline and future recaps. Choose a password of at least eight characters. **There’s no password recovery.**

Filenames, dates and notes remain unencrypted in the local database. Viewing uses temporary decrypted files in the app’s cache. Originals and previously saved copies stay unchanged.

## Build and test

Rewind uses a bundled WebView interface, native Android playback, SQLite and Android’s file picker. On Linux, install Bash, JDK 21, ZIP, OpenSSL, Android SDK Platform 35 and Build Tools 35.0.1. Set `ANDROID_HOME` to your SDK directory.

```sh
./build.sh
```

The script builds, signs and verifies `Rewind.apk`. Keep the signing files in `~/.local/share/rewind/signing` private and reuse them for updates to your own build.

Run the vault tests on the host with a 24 MB heap.

```sh
sdk="$ANDROID_HOME/platforms/android-35/android.jar"
mkdir -p .build/tests
javac -cp "$sdk" -d .build/tests app/src/main/java/free/rewind/Vault.java tests/VaultTest.java
java -Xmx24m -cp ".build/tests:$sdk" free.rewind.VaultTest
```

For the full offline test suite, set `ROBO_HOME` to a directory containing JUnit 4.13.2, Robolectric 4.14.1 and their runtime dependency jars in `lib/`, plus Robolectric’s instrumented Android 13 and 15 SDK jars in `sdk/`. Run `./tests/run.sh` to exercise the importer, native SQLite archive, vault, recap renderer and launcher. Test real gallery playback and MP4 encoding separately on the target device.

Thanks to the [DM Sans](app/src/main/assets/dm-OFL.txt) and [Fraunces](app/src/main/assets/fraunces-OFL.txt) project authors. Both fonts use the SIL Open Font License 1.1.

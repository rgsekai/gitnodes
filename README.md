# GitNodes

*GitNodes — Configurable Unofficial Android Web Wrapper for Git Hosting*

**Disclaimer:** Independent, unofficial Android wrapper — not affiliated with GitHub, Inc.

---

## Overview

GitNodes is an open-source, lightweight Android WebView wrapper (`moe.rgsekai.gitnodes`) written in Kotlin with Material 3, edge-to-edge UI, and a **zero-hardcoded-URL** architecture. All hosts, allowed subdomains, navigation paths, API endpoints, and banner selectors are supplied externally at build time or configured at runtime via `SetupActivity` and JSON import/export.

### Key Features

- **Zero-Hardcoded-URL Architecture:** Configure endpoints via environment variables, untracked `config.properties`, or runtime `SetupActivity` (including JSON import/export via Storage Access Framework).
- **HTTPS-Only Enforcement:** Network security config disables cleartext traffic, `UrlRouter` and `ConfigStore` reject non-HTTPS schemes, and SSL errors are strictly canceled.
- **Native Shell UX:** Material 3 bottom navigation (*Home*, *Repos*, *Issues*, *Alerts*, *Menu*), slim top progress bar, pull-to-refresh tuned to avoid conflicts with horizontal code/diff scrolling, and offline/WebView-missing fallback screens.
- **Downloads & Uploads:** Bridges WebView downloads to Android `DownloadManager` with session cookie forwarding and supports file/image uploads via `onShowFileChooser`.
- **Power-User Controls:** Modular JS/CSS injection (`hide_banners.js`, `oled_dark.css`), session desktop mode, optional biometric app lock (`BIOMETRIC_STRONG or DEVICE_CREDENTIAL`), dynamic app shortcuts (`ShortcutManagerCompat`), and optional release update checker.

---

## Download & Verification

1. Download `GitNodes-vX.Y.Z.apk` and `GitNodes-vX.Y.Z.apk.sha256` from the repository **Releases** page.
2. Verify the checksum before installing:
   ```bash
   sha256sum -c GitNodes-vX.Y.Z.apk.sha256
   ```
3. **Obtainium:** Add the repository release feed in Obtainium and enable APK asset filtering (`GitNodes-*.apk`).

---

## Configuration

### Build-Time Configuration

Copy `config.properties.example` to `config.properties` (git-ignored) or set matching environment variables:

- `GITNODES_SCHEME` — Must be `https`
- `GITNODES_BASE_HOST` — Primary platform hostname (e.g. your Git hosting domain)
- `GITNODES_ALLOWED_HOSTS` — Comma-separated extra hosts kept inside WebView
- `GITNODES_DOCS_HOST` — Optional secondary documentation host
- `GITNODES_API_HOST` — Optional releases API host for update checks
- `GITNODES_REPO_SLUG` — Optional `owner/repo` slug for About & update checks
- `GITNODES_NAV_PATHS` — Optional JSON object or 6 comma-separated relative paths (`home,repos,issues,notifications,newIssue,profile`)
- `GITNODES_BANNER_SELECTORS` — Optional comma-separated CSS selectors for `hide_banners.js`

### Runtime Configuration

If `GITNODES_BASE_HOST` is omitted at build time, GitNodes launches `SetupActivity` on first run so you can enter your instance details or import a JSON configuration file.

---

## Building from Source

1. Ensure JDK 17 and Android SDK (API 36) are installed.
2. Optionally create `config.properties` from `config.properties.example`.
3. Optionally create `keystore.properties` (git-ignored) for release signing:
   ```properties
   storeFile=path/to/release.jks
   storePassword=...
   keyAlias=...
   keyPassword=...
   ```
4. Build the APK:
   ```bash
   ./gradlew assembleRelease
   ```

> **Maintainer Note:** Keep your `.jks` release keystore backed up securely. Losing or rotating the signing key breaks in-place APK upgrades for existing users and affects Android developer verification continuity for package ID `moe.rgsekai.gitnodes`.

---

## Privacy & Sign-In Notes

- **Privacy:** GitNodes has no custom backend, no analytics, and no ads. Cookies and site storage remain inside Android System WebView's local sandbox and are excluded from cloud/device backups.
- **Sign-In Tip:** Embedded Android WebViews generally do not expose full Credential Manager / FIDO2 passkey APIs like standalone browsers. Use username/password with a TOTP authenticator app (or SMS) for reliable 2FA sign-in.

---

## License

Licensed under the [MIT License](LICENSE).

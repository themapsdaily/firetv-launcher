# Samsung Tizen TV (`UA43DUE70BKLXL` / DU7000, Tizen 8.0)

Connection scripts, backup tools, DNS ad-blocklist, and debloat/optimization guide for the 43" Samsung Crystal UHD TV.

## Quick Commands

`tizen.py` uses Python's standard library only. It automatically discovers the TV on the LAN (port `8001`) and caches its IP in `samsung/.host` (gitignored). Override with `SAMSUNG_HOST=<ip>`.

```powershell
python samsung/tizen.py discover        # Find TV on LAN and cache IP in .host
python samsung/tizen.py status          # Model, power state, Developer Mode, SDB port
python samsung/tizen.py info            # Raw device info JSON from :8001/api/v2/
python samsung/tizen.py backup          # Snapshot device info & apps to samsung/backup/
python samsung/tizen.py apps            # List installed apps via WebSocket (:8002)
python samsung/tizen.py key KEY_HOME    # Send a remote control key
python samsung/tizen.py launch <appId>  # Launch an app by ID
```

## Tizen 8.0 vs Fire TV (What's Possible)

Unlike Fire OS (Android), retail Samsung Tizen 8.0 uses a locked, read-only `squashfs` system partition:

- **Possible:** Disabling ACR/ads/Smart Hub auto-launch, removing/disabling Samsung TV Plus, blocking ad/telemetry domains at DNS level, uninstalling removable store preloads via `sdb`, and sideloading homebrew apps like **TizenBrew** and **TizenTube** (4K ad-free YouTube with SponsorBlock).
- **Not possible (without root exploit):** Disabling core `org.tizen.*` / `com.samsung.*` system services or natively replacing the Home button's default Smart Hub launcher.

Community references:
- `ardazeytin/samsung-tizen-tv-debloat` — SDB capabilities & package maps
- `ramosand/samsung-debloat` — 3-layer native + DNS + SDB debloat toolkit
- `reisxd/TizenBrew` & `reisxd/TizenBrewInstaller` — Homebrew loader & desktop installer
- `reisxd/TizenTube` / `SushyDev/tizen-youtube` — Ad-free YouTube with SponsorBlock

---

## Layer 1: On-TV Settings (Immediate, Zero Risk)

1. **Remove / Disable Samsung TV Plus**
   - From the Home bar, highlight **Samsung TV Plus** → press **Down** → **Remove** (or **Disable** if Remove is greyed out).
   - If channels still appear: **Settings → Broadcasting → Auto Tuning / Channel List → Edit Channels → Select All → Delete**.
2. **Stop Auto-Launching Smart Hub & TV Plus**
   - **Settings → All Settings → General & Privacy → Start Screen Options**
   - Turn **OFF** *Start with Smart Hub Home* and *Autorun Last App*.
3. **Disable ACR Tracking & Targeted Ads**
   - **Settings → All Settings → General & Privacy → Terms & Privacy → Privacy Choices**
   - Turn **OFF** *Viewing Information Services* (ACR).
   - Turn **OFF** *Interest-Based Advertisements*.
   - Select **Reset PSID** (Personal Service ID) to clear existing ad profiling.
4. **Prevent Preloads from Re-installing**
   - Open **Apps → Settings (gear icon)** → turn **OFF** *Auto-Update*.

---

## Layer 2: SDB Debloat & TizenBrew (Requires Developer Mode)

1. **Enable Developer Mode on the TV**
   - Open **Apps** on the Home screen.
   - Using the remote (or on-screen number pad), press: **`1` `2` `3` `4` `5`**.
   - Toggle **Developer Mode** to **ON**.
   - Enter this PC's LAN IP: **`192.168.101.6`**.
   - Click **OK**, then **cold reboot** the TV (hold the remote Power button ~5 seconds until the Samsung logo appears).
   - Verify with `python samsung/tizen.py status` → `developerMode: 1` and `SDB (26101): open`.
2. **Connect via SDB & Snapshot Packages**
   - Download `sdb` (bundled with Tizen Studio CLI tools or `TizenBrewInstaller`).
   - Run:
     ```powershell
     sdb connect 192.168.101.20
     sdb devices
     sdb shell 0 applist > samsung/backup/sdb-applist.txt
     ```
     *(If `applist` is empty, try `sdb shell 0 vd_applist`.)*
3. **Remove Unwanted Preinstalled Store Apps**
   - For removable 10-character prefixed `.wgt`/store apps whose UI Delete button is greyed out:
     ```powershell
     sdb uninstall <package_id>
     # or: sdb shell 0 vd_appuninstall <package_id>
     ```
4. **Install TizenBrew & TizenTube**
   - Download **`TizenBrewInstaller`** from `https://github.com/reisxd/TizenBrewInstaller/releases`.
   - Run the desktop installer, connect to the TV IP (`192.168.101.20`), and sign in with a Samsung account when prompted (required for Tizen 7+ developer certs).
   - Popular apps/modules:
     - **TizenTube** — ad-free 4K YouTube with SponsorBlock
     - **Jellyfin** — open-source local media server client
     - **HyperTizen** — DIY Ambilight capture for Hyperion/HyperHDR
     - **Tessel** — lightweight local media player with better subtitle support

---

## Layer 3: Network DNS Ad Blocking

Import [`samsung/ads.hosts`](ads.hosts) into Pi-hole, AdGuard Home, NextDNS, or your router.

Because Samsung TVs can bypass DHCP DNS using hardcoded resolvers (`8.8.8.8` / `1.1.1.1`) or DoT:
- Redirect outbound UDP/TCP **port 53** to your local DNS filter.
- Block outbound TCP **port 853** (DNS-over-TLS).

---

## Custom Launcher Options

Because Tizen does not let any third-party app hijack the physical **Home** button:

- **Option A — Custom Tizen Web App (`.wgt`)**
  Build a lightweight Tizen web app mirroring the dark glass aesthetic of [`../home/`](../home/) (TMDB shelves, F1/cricket scores, app deep-launch dock via `tizen.application.launch`) and pin it as the first tile on the Home bar.
- **Option B — Clean "Dumb TV" HDMI Boot (Recommended for Zero Bloat)**
  Disable *Start with Smart Hub Home* so the TV boots straight to the HDMI port with the Fire TV Stick running `com.siddh.home` (with full Home-button control, Guard score overlay, half-step volume, and screensaver), while keeping **TizenTube** natively on the Samsung TV for 4K YouTube.

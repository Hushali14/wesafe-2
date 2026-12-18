# WeSafe Android app (v2)

Companion app for the WeSafe band (XIAO ESP32-S3 Sense). It follows `docs/WESAFE_SYSTEM_DOCUMENTATION.md`:

1. Keeps a Bluetooth LE link to the band `WeSafe_ESP32` in a foreground service.
2. Panic characteristic `1` (button or "help help") starts an emergency:
   SMS with a Google Maps link to up to 3 contacts, a local-only WiFi hotspot, hotspot name and password written to the band over BLE, and a photo server on port 8080 (`POST /upload`).
3. Photos are saved on the phone and, if you set a Google Apps Script link, copied to Google Drive.
4. Panic characteristic `0` ends the emergency.

Screens: **Home** (status, setup checklist, photo counters, recent activity), **Contacts** (3 contacts + Drive link), **Settings** (System / Light / Dark mode, permissions, battery help).
The sun/moon button at the top right switches light and dark instantly.

## Get the APK (no Android Studio needed)

1. Create a new GitHub repository (for example `wesafe-app`).
2. Unzip this project and upload **the contents** so that `settings.gradle.kts` and the `app` folder sit at the top level of the repo (not inside another folder).
   If the hidden `.github` folder does not upload by drag and drop: *Add file -> Create new file*, type `.github/workflows/build-wesafe-apk.yml` as the name and paste the file's text.
3. Open the **Actions** tab, wait for **Build WeSafe APK** to turn green (3-5 minutes).
4. Open the run, scroll to **Artifacts**, download **wesafe-apk**, unzip it to get `app-release.apk`.
5. If the run is red, open it and read the **Summary** page: the compiler errors are copied there. Send them to me.

## Install on the phone

- Copy `app-release.apk` to the phone and open it. Allow "Install unknown apps" for the app you opened it from.
- If Play Protect says the app is unknown: tap **More details -> Install anyway**
  (or **Scan app** and then install). This appears for every app that is not from the Play Store.
- Open WeSafe -> **Settings -> Grant permissions**.
- If SMS cannot be allowed: **Settings -> Open App info -> three dots (top right) -> Allow restricted settings**, then grant again.
- Add contacts, then **Home -> Turn on protection**.
- Install builds always use the same signing key, so a new build installs over the old one.

## Google Drive upload (optional)

Follow the steps at the top of `apps_script/Code.gs`, paste the `/exec` link into **Contacts -> Google Drive backup**, and tap **Test Drive link** to verify folder access.
Photos accumulate in the Drive folder until `MAX_FOLDER_MB` (default `100` MB in `Code.gs`) is reached, at which point the oldest files are moved to Trash automatically.

## Testing tools

- **Contacts -> Send a test SMS**: queues a test SMS and logs carrier send status in *Recent activity*.
- **Contacts -> Test Drive link**: checks that your Apps Script URL is deployed as *Anyone* and can open `FOLDER_ID`.
- **Settings -> Test hotspot & photo transfer**: turns on the local hotspot and `:8080/upload` server and sends WiFi details to `WeSafe_ESP32` without sending emergency SMS.
- **Home -> End emergency (Manual reset)**: clears an active emergency from the phone (also writes `"0"` to the band if writable and suppresses duplicate re-alerts while latched).

## Known limits

- Never compiled on a real device by the author of this code: test the full flow (test SMS, test Drive, test hotspot/photo upload, and live panic) before relying on it.
- Some phones make a WPA3-only local hotspot that the ESP32 cannot join. The app logs a warning in *Recent activity* when that happens.
- Location in the SMS uses the phone's last known position and then a fresh fix. Background-location permission is intentionally not requested.
- This app helps raise an alarm; it does not replace calling emergency services (112 in India).

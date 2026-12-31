# gdiscover-morphe

Morphe patch bundle (`.mpp`) ported from [gdiscover-revanced](https://github.com/itseyesack/gdiscover-revanced) that builds a **side-by-side, Discover-only Google App package** authenticated via **Morphe MicroG / GmsCore / microG**, restoring native `-1` Google Discover swipe in third-party launchers (Lawnchair, Nova, etc.) on unrooted Android — **without downgrading the stock Google App, without root, and without Shizuku**.

## Background

Starting with Google App `17.83.19`, Google tightened `com.google.android.apps.gsa.nowoverlayservice.DrawerOverlayService.onBind` in a way that broke Lawnfeed, Nova Google Companion, and other `FLAG_DEBUGGABLE` bridge apps (see [LawnchairLauncher/lawnfeed#18](https://github.com/LawnchairLauncher/lawnfeed/issues/18)):

```java
// 17.32.82 (old):
if ((flags & FLAG_SYSTEM) == 0 && (flags & FLAG_DEBUGGABLE) == 0) reject();

// 17.83.19 (new — hardcoded, no feature flag):
boolean isSystem = (flags & (FLAG_SYSTEM | FLAG_UPDATED_SYSTEM_APP)) != 0;
boolean isAllowedDebug = (Build.TYPE.equals("userdebug") || Build.TYPE.equals("eng"))
                         && (flags & FLAG_DEBUGGABLE) != 0;
if (!isSystem && !isAllowedDebug) reject();
```

On production unrooted `user` builds, `FLAG_DEBUGGABLE` companions can no longer bind to the stock Google App.

### How These Patches Solve It

Your stock `com.google.android.googlequicksearchbox` (`17.83.19+`) stays **100% untouched and auto-updating** for Search, Gemini, Voice, Lens, and Pixel Weather. Alongside it, this bundle produces a dedicated, Discover-only Google App package (`app.morphe.android.googlequicksearchbox` by default) authenticated through Morphe MicroG / GmsCore / microG that third-party launchers can bind to directly.

## Included Patches

1. **`Allow third-party launchers`**
   - Patches `DrawerOverlayService.onBind` to set `FLAG_SYSTEM` on the local `ApplicationInfo.flags` copy while keeping `getPackagesForUid(port)` and `Binder.getCallingUid()` checks intact.
   - Works on both `17.32.x` and `17.83+` — no separate Lawnfeed companion APK or `FLAG_DEBUGGABLE` needed.

2. **`GmsCore support`**
   - Options:
     - `gmsCoreVendorGroupId` (default: `app.morphe`; presets included for `app.morphe` [Morphe MicroG 8.0+](https://github.com/MorpheApp/MicroG-RE), `app.revanced` [ReVanced GmsCore](https://github.com/ReVanced/GmsCore) / legacy MicroG-RE, `com.google` [upstream microG GmsCore](https://github.com/microg/GmsCore), and `com.mgoogle`)
     - `packageName` (default: `app.morphe.android.googlequicksearchbox`)
     - `discoverOnly` (default: `true` — hides duplicate launcher icons, strips AppWidgets, Voice/Hotword/Assistant/Car/IME services, and Assistant/Search implicit intent filters so only the Discover overlay runs and nothing conflicts with the stock Google App)
   - Renames `<manifest package>`, all `<permission>` declarations/references, and all `<provider>` authorities when installing side-by-side.
   - Injects `SPOOFED_PACKAGE_NAME`, `SPOOFED_PACKAGE_SIGNATURE`, and `MICROG_PACKAGE_NAME` metadata for Morphe MicroG / ReVanced GmsCore / compatible forks.
   - Rewrites GMS package/authority/account-type strings and multiprocess names (`com.google.android.googlequicksearchbox:*`) along with their Java `String.hashCode()` literals.
   - Bypasses `GooglePlayServicesUtilLight.isGooglePlayServicesAvailable`, `GoogleSignatureVerifier`, and the GMS Compliance component-disablement kill-switch.
   - Strips Android 17 (SDK 37)-only XML attributes/refs (`intentMatchingFlags`, `<memory-budget>`, `voice_interaction_service` assist attrs, `values-v37` private color refs) so `aapt2` links cleanly on SDK 35 frameworks.

3. **`Fix Discover feed pagination`**
   - Enables the `com.google.android.libraries.search.googleapp.device` Phenotype boolean flag `"45619465"` (`true` by default on `17.83+`, `false` in unauthenticated `17.32.x` builds).
   - Preserves stable `topLevelContentId`s so scroll anchor lookup succeeds when paging past Page 1 instead of stalling the bottom spinner or resetting scroll position when scrolling back up.

4. **`Launcher relay for link launches`**
   - On Android 17 QPR2+, relays `http`/`https` card-tap `startActivity` calls over `ILauncherOverlayCallback` (transaction code `30`) so compatible launchers perform the launch under the exempt home-app UID, falling back to direct launch on unsupported launchers or pre-QPR2 Android.

5. **`Allow Discover activity starts (Android 14-17 QPR1)`** *(optional, disabled by default — targets Lawnchair)*
   - Supports `app.lawnchair`, `app.lawnchair.nightly`, `app.lawnchair.play`, and `app.lawnchair.debug`.
   - Injects `Context.BIND_ALLOW_ACTIVITY_STARTS` (`0x200`, guarded by `SDK_INT >= 34`) right before `Context.bindService(...)` in Lawnchair's `BaseClientService.connect()` (matched via `"Unable to connect to overlay service"`, safe under R8 obfuscation and `byte`-shrunk `mFlags`).
   - Fixes silent card-tap blocking on Android 14 through Android 17 QPR1 without building Lawnchair from source. For Android 17 QPR2+, use a Lawnchair build containing [LawnchairLauncher/lawnchair#7694](https://github.com/LawnchairLauncher/lawnchair/pull/7694).

6. **`Enable in-app Custom Tabs (experimental)`** *(optional, disabled by default — targets Google App)*
   - Unlocks **Settings → Other settings → Open web pages in the app** by forcing `isFirstRunDone = true` and minimum Chrome CCT API version `>= 5` (without claiming `>= 7` `ampcct` or `>= 26` features), and returning `AVAILABLE` from the static availability mapper so stale cached state unlocks immediately.
   - Bypasses Chrome's first-party `extraCommand` (`getSignature`, `isFirstRunDone`) restriction so Discover can open cards as standard Chrome Custom Tabs instead of full Chrome tabs.

7. **`Open web searches in Custom Tabs`** *(optional, disabled by default — targets Lawnchair)*
   - Supports `app.lawnchair`, `app.lawnchair.nightly`, `app.lawnchair.play`, and `app.lawnchair.debug`.
   - Option: `useGoogleApp` (default: `true` — routes App Search web suggestions to the stock Google App via `ACTION_WEB_SEARCH` + `query` extra + `FLAG_ACTIVITY_NEW_TASK`, matching Pixel Launcher behavior, and falls back to a Custom Tab if Google App is unavailable; disable to always open web suggestions in a Custom Tab).
   - Also adds the standard Custom Tabs session extra (`android.support.customtabs.extra.SESSION` = `null` `IBinder`) and drops `FLAG_ACTIVITY_CLEAR_TASK` in `QsbSearchProvider.createWebsiteIntent()` for website fallback launches.

8. **`Fix search bar mic for Gemini`** *(optional, disabled by default — targets Lawnchair)*
   - Supports `app.lawnchair`, `app.lawnchair.nightly`, `app.lawnchair.play`, and `app.lawnchair.debug`.
   - Fixes upstream Lawnchair issues [#7444](https://github.com/LawnchairLauncher/lawnchair/issues/7444) / [#7673](https://github.com/LawnchairLauncher/lawnchair/issues/7673), where `QsbSearchProvider.handleCreateVoiceIntent()` sends `ACTION_VOICE_COMMAND` to `HandsFreeActivity`, which opens and immediately closes when Gemini is enabled.
   - Option: `micMode` (default: `gemini_gateway` → Google App's exported `GeminiGatewayActivity` via `com.samsung.android.intent.action.AI_ASSIST`; presets for `voice_assist` → `ACTION_VOICE_ASSIST`, `assist` → `ACTION_ASSIST`, and `gemini_app` → `com.google.android.apps.bard`). Only affects the Google provider; other search providers keep `ACTION_VOICE_COMMAND`.
   - Also fixes the opened search window (`AllAppsSearchInput`) mic button being covered by the `EditText` overlay (`search_container_all_apps.xml` only leaves `44dp` end clearance while `MIC` sits at `56dp–112dp`) by raising `marginEnd` to `100dp` on both `input` and `hint` in `onFinishInflate()`.

9. **`Put web search before Play Store search`** *(optional, disabled by default — targets Lawnchair)*
   - Supports `app.lawnchair`, `app.lawnchair.nightly`, `app.lawnchair.play`, and `app.lawnchair.debug`.
   - Swaps the App Search action rows in `ActionsSectionBuilder.build()` (via `Collections.swap(targets, 0, 1)` when both rows are present) so **"Search on Google"** appears first and **"Search for more apps"** appears second.

10. **`Add app drawer folders to home screen`** *(optional, disabled by default — targets Lawnchair)*
    - Supports `app.lawnchair`, `app.lawnchair.nightly`, `app.lawnchair.play`, and `app.lawnchair.debug`.
    - Addresses upstream Lawnchair issue [#5975](https://github.com/LawnchairLauncher/lawnchair/issues/5975) by adding an **"Add to home screen"** option (using Lawnchair's localized `add_to_home_screen` string and `ic_home_screen` icon) when long-pressing an app drawer folder.
    - Copies the folder (preserving its title with `FLAG_MANUAL_FOLDER_NAME`) and all of its items (`AppInfo.makeWorkspaceItem()` / `WorkspaceItemInfo`, including apps already on the workspace), places it in the first vacant cell (or a new workspace screen if all are full) via `ModelWriter`, binds it via `Launcher.bindItemsAdded()`, and returns to the home screen.

## Prerequisites

- A GmsCore / microG installation signed into your Google account:
  - **[Morphe MicroG (8.0+)](https://github.com/MorpheApp/MicroG-RE)** (`app.morphe.android.gms`) — recommended on stock Android alongside Google Play Services (works out of the box with default options).
  - **[ReVanced GmsCore](https://github.com/ReVanced/GmsCore)** / legacy MicroG-RE (`app.revanced.android.gms`) — supported by setting `gmsCoreVendorGroupId` to `app.revanced` (and optionally `packageName` to `app.revanced.android.googlequicksearchbox`).
  - **[microG GmsCore](https://github.com/microg/GmsCore)** (`com.google.android.gms`) — supported on microG ROMs with signature spoofing by setting `gmsCoreVendorGroupId` to `com.google` (and optionally setting `packageName` to `com.google.android.googlequicksearchbox` if not installing side-by-side).
- A **monolithic** (non-split) Google App APK (`com.google.android.googlequicksearchbox`) — verified on `17.32.82.sa.arm64`, `17.83.19.sa.arm64`, `17.86.11.sa.arm64`, and `17.88.13.sa.arm64`.

## Usage

### Option 1: Morphe Manager / Morphe Desktop GUI

**Remote auto-updating source (recommended):**
1. Open **Morphe Manager** or **Morphe Desktop** → **Settings / Sources** → **Add Source**.
2. Add GitHub source `kartikbillimoria/gdiscover-morphe` (or enter `https://raw.githubusercontent.com/kartikbillimoria/gdiscover-morphe/main/patches-bundle.json`).
3. Select **Google** (`com.google.android.googlequicksearchbox`) and provide a monolithic APK.
4. Ensure **`Allow third-party launchers`**, **`Fix Discover feed pagination`**, **`GmsCore support`**, and **`Launcher relay for link launches`** are selected, then patch & install.
5. *(Optional, Android 14–17 QPR1 with stock Lawnchair)* Select your Lawnchair APK and enable **`Allow Discover activity starts (Android 14-17 QPR1)`** so card taps can launch activities. Back up your Lawnchair settings first because the re-signed APK requires uninstalling the original before installing.
6. *(Optional, experimental)* Enable **`Enable in-app Custom Tabs (experimental)`** when patching Google App to unlock **Profile → Settings → Other settings → Open web pages in the app**.

**Local file import:**
- Download `gdiscover-morphe-x.y.z.mpp` from [Releases](https://github.com/kartikbillimoria/gdiscover-morphe/releases) and import it directly.

### Option 2: `morphe-desktop` CLI (`v2.9+`)

```bash
java -Xmx8g -jar morphe-desktop-2.9.0-all.jar patch \
  --patches gdiscover-morphe-1.8.0.mpp \
  -o google-discover-microg.apk \
  Velvet.apk

adb install google-discover-microg.apk
```

To also include experimental in-app Custom Tabs, add `-e "Enable in-app Custom Tabs (experimental)"`.

To patch a Lawnchair APK for Android 14–17 QPR1 card taps:
```bash
java -Xmx4g -jar morphe-desktop-2.9.0-all.jar patch \
  --patches gdiscover-morphe-1.8.0.mpp \
  -e "Allow Discover activity starts (Android 14-17 QPR1)" \
  -o lawnchair-patched.apk \
  Lawnchair.apk
```

To also open Lawnchair's own search bar website launches and App Search web suggestions in Custom Tabs, add `-e "Open web searches in Custom Tabs"`.

### Connecting Your Launcher

- **Lawnchair:** Select **Google Discover (MicroG)** (`app.morphe.android.googlequicksearchbox`) under **Home screen → Feed provider** (enable **Ignore feed whitelist** if using a build without the custom package whitelisted).
- Any third-party launcher that lets you pick a `com.android.launcher3.WINDOW_OVERLAY` feed provider can bind directly to `app.morphe.android.googlequicksearchbox`.

## Building from Source

Requires **JDK 21+** (or JDK 17+) and **Android SDK** (`ANDROID_HOME` with `platforms` installed).

```bash
./gradlew :patches:buildAndroid
```

Output bundle (containing both JVM `.class` files for `morphe-desktop` CLI and `classes.dex` for Morphe Manager on Android):
```text
patches/build/libs/gdiscover-morphe-1.8.0.mpp
```

## License

GNU General Public License v3.0 — see [LICENSE](LICENSE).

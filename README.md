# Google Maps cluster patcher

Patches a Google Maps APK for a car whose instrument cluster is a second Android display (built for a Jaecoo J7,
Android Automotive 11, 1920x720 cluster of which a central ellipse is visible). Stock Maps on that display draws its
tablet layout: a turn card across the top-left, a menu sheet over half the map, and the car far to the right. The
patched Maps, while its window is on the cluster:

- shows the turn card narrow (at most 450 px) at the ellipse's north-west, where the patched Waze shows its own;
- keeps the car at the bottom centre of the map (50 % across, 70 % down);
- puts the speedometer, with its speed-limit sign, beside the car;
- shows the trip summary (time left, distance, arrival) as a box at the bottom centre, 50 px above the edge, without
  the menu under it;
- while Maps shows a prompt in the trip summary (a faster route, "still there?", ...), which makes it tall enough
  to cover the car, moves the summary to the right of the car, centred where the patched Waze shows its alert
  (76 % across, 37 % down);
- hides the buttons nobody can touch there (search, sound, overview, compass, my location);
- without a route, shows only the map: no search bar, category chips, explore sheet or tabs.

On the centre display Maps is drawn larger, at the density picked in QuickSettings (`UiScale`, 360 dpi unless changed). Both screens show Maps at once: Maps' own window stays on the centre
display, and Maps opens a second one, `ClusterMapsActivity`, on the cluster as soon as it is opened (see
[Two windows](#two-windows)). [QuickSettings](https://github.com/carlosrpg/QuickSettings) switches the car's
cluster to it.

During a route Maps ignores its own theme and goes light by day and dark after sunset. Here its automatic colours
follow the theme picked in Maps' settings instead (light, dark or the system's), on both displays; a day or night
scheme picked in the navigation settings still wins.

The build also signs in with Google through **microG** and checks this repository for updates.

## Use

Git Bash on Windows, or bash on Linux:

```bash
bash patch.sh maps.apk [out.apk]
```

- The input is APKMirror's universal ("nodpi", Android 10+) APK of Google Maps: one file with every architecture.
  `tools/apkmirror.py <dir>` downloads the latest stable one.
- Output: `<input>-cluster.apk` next to the input by default. Signed with the key named in `signing.properties`
  (gitignored: `storeFile`, `storePassword`, `keyAlias`, `keyPassword`; the same key as the other car apps), or
  `KEYSTORE`/`KS_PASS`/`KS_ALIAS`/`KEY_PASS`; without either, `maps-patch.keystore` (created on first run). Keep
  the key: later builds must use it to install over each other.
- The result keeps Maps' application id, `com.google.android.apps.maps`, so it cannot sit next to another Google
  Maps: uninstall that one first. Install it on the car with a file manager.

Requirements: JDK 17+, the Android SDK (build-tools and a platform; `ANDROID_HOME`), apktool 3.x (`APKTOOL`, the
jar), Python 3. A build takes about six minutes, nearly all of it apktool rebuilding Maps' ten dex files;
`DEX_ONLY=1 bash patch.sh ...` reuses the last rebuild and only recompiles `src/`.

## What it changes

1. **The original certificate** (`tools/signature.py`). Maps sends its signing certificate with its requests, and
   Google's servers answer nothing to another one: a re-signed Maps shows an empty map and "no connection". Every
   read of `PackageInfo.signatures` in Maps' code goes through `OriginalCert`, which answers the certificate of the
   input APK (read from its v2 signing block) for Maps' own package.
2. **The car's place on the map** (`tools/camera.py`). Maps' camera position carries a look-ahead: where its target
   sits in the window. The class is found by its `toString` labels, and the look-ahead goes through
   `ClusterLayout.lookAhead` as each camera position is built.
3. **The cluster window** (`tools/cluster_activity.py`, [Two windows](#two-windows)).
4. **The colours of a route** (`tools/nav_theme.py`, `NavTheme`): the automatic choice of Maps' navigation night mode
   controller is replaced by Maps' theme setting.
5. **microG** (`tools/microg.py`, below).
6. **One call** at the top of the Application's `onCreate` (`tools/hook_oncreate.py`): `ClusterLayout.install`.
7. **The patch classes** (`src/`), compiled to a dex added after Maps' last one, and the install permission in the
   manifest (for the updater).

Maps' dex files are full (65536 method references each), so a class that gains a call to the patch classes moves to
a dex of its own (`tools/smali.py`). Resources and native libraries are copied byte-for-byte from the input; only
the dex files and the manifest differ (`tools/verify.py` checks it).

Nothing depends on Maps' obfuscated names: views are found by resource-id name (`trip_pager_container`, `nav_sheet`,
`speedometer`, `speed_limit`, ...), classes by stable strings, and every tool fails the build loudly when it does not
find what it expects.

## Two windows

Maps' own activity, `MapsActivity`, is singleTask: a second window started through it lands on Maps' own task and
moves it. So `tools/cluster_activity.py` adds `com.carlosrpg.mapscluster.ClusterMapsActivity`, a subclass of
`MapsActivity` (made non-final) declared by a copy of its manifest entry with a standard launch mode and no intent
filters. It runs on the cluster as a document task of its own; Maps' window on the centre display is not touched.

- Maps opens it itself, as its own window is created or comes back, on display 2 (else another 1920x720 display).
  QuickSettings may start it too: the same task comes forward.
- Both windows belong to one Maps: a route started in the centre window shows in the cluster window at once, with
  the cluster layout, and ends in both. A window created while a route is already running does not join it, which
  is why the cluster window is opened at once and kept: a close request during a route is ignored.
- It lives only beside Maps' own window: 3 s without one (closed, or lost with the process) and it closes too.
- The car's place is decided per window. Each map is drawn by a render thread of its own, and a map's frames are
  built on it: `ClusterLayout.lookAhead` replaces the look-ahead only on the render thread of the cluster window's
  map (the thread and the map's surface hold the same renderer object).
- A new cluster window replaces an older one. QuickSettings' bring-back closes it (a package-targeted
  `com.carlosrpg.mapscluster.CLOSE_CLUSTER_WINDOW` broadcast) when no route is running; Maps then leaves it closed
  until its own window is created again.
- Moving Maps' own window to the cluster (QuickSettings does that with an unpatched Maps) still works and gets the
  same layout.

To open and close the cluster window by hand (display 2 is the cluster):

```bash
adb shell am start --display 2 --windowingMode 1 -f 0x10080000 -n com.google.android.apps.maps/com.carlosrpg.mapscluster.ClusterMapsActivity
adb shell am broadcast -a com.carlosrpg.mapscluster.CLOSE_CLUSTER_WINDOW -p com.google.android.apps.maps
```

## microG (no Google Play services)

The car has no Google Play services, so Maps' Play-services client is pointed at **microG**, the way ReVanced/Morphe
builds of YouTube are:

- Maps' references to `com.google.android.gms` (and the permissions, actions and provider authorities microG serves
  under its own name) move to `app.revanced.android.gms`, the package of ReVanced GmsCore and Morphe's MicroG-RE.
- The client's availability check and Google signature checks pass for microG.
- The Google account type, `com.google`, becomes microG's (`app.revanced`): Maps also lists accounts and asks for
  tokens through Android's `AccountManager`, where microG keeps its accounts under its own type.
- Sign-in is the patched Waze's (`MicrogSignIn`): "Sign in", "Add another account" and the account chooser's "add
  account" open microG's own account picker. It lists microG's accounts and adds a new one on microG's own login
  screen. Picking one makes it visible to Maps, and Maps gets it back as the account that was added. Android is
  never asked to add an account: a car's user is not allowed to ("this change isn't allowed by your administrator").
- The first sign-in asks for a permission, microG's `EXTENDED_ACCESS`. ReVanced GmsCore 0.3.13 keeps some calls (its
  account list, an account's capabilities) for apps with Google's real signature, or whose original package is not
  installed. The patched Waze is renamed and passes; Maps keeps its package name, and without the permission it stays
  signed out after the pick. Until it is allowed Maps is given no accounts, so its sign-in button stays and asks again.
- Maps' receiver that renews its geofences after a boot or an update is off: it waits for an answer ReVanced GmsCore
  0.3.13 never gives, and Android closed Maps for it after a minute.
- Maps' position comes from the device's GPS (`FusedShim`). Outside a route Maps takes its position only from Play
  services' fused location client, and these microG builds have no location service: the request is accepted and
  never answered, so the blue dot went stale and a route from "your location" was never found. The client's
  `requestLocationUpdates` and `removeLocationUpdates` now report each callback, and every one is fed from GPS.
- The manifest gets microG's spoof meta-data (Maps' package and the SHA-1 of its certificate), so microG asks Google
  for tokens as the real Maps.

On the car: with microG installed (ReVanced GmsCore, or MicroG-RE,
https://github.com/MorpheApp/MicroG-RE/releases), tap "Sign in" in Maps, allow the permission
(Android calls it "an unknown action") and pick the account. After refusing it twice Android no longer asks; allow it
with `adb shell pm grant --user 10 com.google.android.apps.maps app.revanced.org.microg.gms.EXTENDED_ACCESS`
and open Maps again. `MICROG_SIGNATURE= bash patch.sh ...` builds for Google
Play services instead. Without microG installed Maps still navigates, signed out.

## Updates

Every build from `main` has its own full version, `<Maps version>-build<N>`, where N is main's commit count
(`BUILD_NUMBER` for `patch.sh`). It is the APK's versionName, its file name, the release tag
(`maps-26.49.01.1032234246-build3`) and the number the app compares. Once per start, on the centre display, the app
asks GitHub for this repository's latest release and, when that build is newer, offers to download and install it
(`Updater.java`); Android shows its own confirm screen. If the car has no "install unknown apps" screen for Maps,
allow it once over adb:

```bash
adb shell appops set com.google.android.apps.maps REQUEST_INSTALL_PACKAGES allow
```

A local build (`BUILD_NUMBER` unset) never asks.

## CI

`.github/workflows/build.yml` patches the latest stable Maps and uploads the APK: as a workflow artifact on pull
requests, and as a GitHub release on `main`. Signing comes from the repository secrets `RELEASE_KEYSTORE_BASE64`,
`RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD`.

APKMirror refuses scripted downloads most of the time (HTTP 403), from CI and from a developer's machine alike. The
build then uses the copy in this repository's `maps-input` release: the unmodified APK, a prerelease so the app's
update check never sees it. `tools/maps_input.sh` keeps that copy current, and the pre-push hook runs it:

```bash
git config core.hooksPath .githooks
```

When APKMirror refuses the script, the hook only warns. Download the new version's universal (nodpi, Android 10+)
APK in a browser and run `bash tools/maps_input.sh <downloaded file>`.

## Updating for a future Maps

Re-run `patch.sh` on the new APK. A tool that cannot place its hook stops the build and names what it looked for.
The cluster positions are constants at the top of `ClusterLayout.java`. To see the layout decisions on a device:
`adb logcat -s MapsCluster`.

## Files

- `src/com/carlosrpg/mapscluster/ClusterLayout.java`: the cluster layout and the car's place on the map.
- `src/com/carlosrpg/mapscluster/FusedShim.java`: Maps' position from the device's GPS.
- `src/com/carlosrpg/mapscluster/MicrogSignIn.java`: sign-in through microG's own account picker.
- `src/com/carlosrpg/mapscluster/Updater.java`, `UpdateTag.java`: update check, download and install.
- `tools/signature.py`: original certificate (writes `gen/OriginalCert.java`).
- `tools/camera.py`, `tools/hook_oncreate.py`, `tools/microg.py`, `tools/smali.py`: the hooks in Maps' code.
- `tools/cluster_activity.py`: adds the cluster window class (ClusterMapsActivity).
- `tools/nav_theme.py`, `NavTheme.java`: the colours of a route.
- `tools/ui_scale.py`, `UiScale.java`: the size on the centre display. Asked of QuickSettings at each start (its
  `ui_dpi` provider call) and changed live by its `com.carlosrpg.UI_DPI` broadcast. To try one by hand:
  `adb shell am broadcast --user 10 -a com.carlosrpg.UI_DPI -p com.google.android.apps.maps --ei dpi 420`.
  Android 15's own app scaling (`display_compatibility` setting) overrides it on the AAOS15 emulator: set it to 1.0.
- `tools/assemble.py`, `tools/manifest.py`, `tools/verify.py`: APK assembly, manifest edits and checks.
- `tools/apkmirror.py`, `tools/maps_input.sh`: the input APK.
- `patch.sh`: the whole process.

Not in the repo (see `.gitignore`): APKs, the signing key and `signing.properties`, the `work/` build tree and the
generated `gen/`.

This project is not affiliated with Google. It contains no Google code: it modifies an APK you provide.

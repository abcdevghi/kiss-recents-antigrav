# KISS Recents

A fast, lightweight Android **Recent Apps** replacement forked from [KISS Launcher](https://github.com/Neamar/KISS), built around instant label-first rendering, configurable carousel/list layouts, and an integrated **LSPosed** SystemUI hook.

---

## Features

### Fast Launch & Rendering Priority
- **Labels first**: App titles and list rows render immediately on cold open; icons, task snapshots, and RAM stats populate asynchronously afterward.
- **Unified scroll & snap physics**: Single-owner animation and velocity controller (`CarouselScrollController`) with optional tactile notch detents, momentum sway, elastic edge bounce, and predictable low-velocity snapping to the currently focused card.
- **Single-pass slot layout**: View bounds, banner heights, and section dividers are computed in one pass per frame.

### Cards, Carousel & Visual Effects
- **Compact list or expanded preview cards**: Switch between a plain KISS-style vertical list and an expanded preview card with live task snapshots, optional app icon, and dominant icon-color outline.
- **Multi-banner modes**: Show shorter banners for adjacent items, all items, or smooth position-interpolated card heights (**Calculated banner size**).
- **Curved arc & depth effects**: Arrange entries along a centered circular arc with gradual distance shrink/fade and touch grab feedback.
- **Open Sesame launch**: Expand the tapped preview card smoothly to fill the screen while desaturating -> full color.
- **Preview polish**: Optional greyscale task previews, thumbnail & placeholder icon parallax while scrolling, and **Clear thumbnails for 0 B apps**.
- **Wallpaper & system bars**: Transparent edge-to-edge status/navigation bars, optional dark wallpaper tint, and cached **Dual Kawase** wallpaper blur with wipe transitions.

### Sorting, Memory & Gestures
- **RAM-History-Dead sorting**: Keeps the 5 most recent tasks in History, sorts active cached apps by RAM usage nearest History, and places `0 B` dead tasks on the opposite end, with optional `RAM · HISTORY · DEAD` section dividers.
- **Keep-Alive protection**: Mark apps with a heart (`♥`) so **Clear all** skips them, plus an option to always preserve the top 5 history tasks on Clear all.
- **Swipe & tap controls**:
  - **Swipe right** on an entry to dismiss that task.
  - **Swipe left** or **long-press** to open the curved floating action menu (App info, Uninstall, Don't clear / Allow clearing, Split screen, Pop-up view, Close).
  - **Double-tap Recents** quickly to jump directly back to the previous app.
  - **Draggable scrollbar** along the right edge for fast scrubbing.

### Profiles & KISS Appearance Import
- **4 Config Save Slots**: Save, rename, overwrite, or switch presets anytime, or reset everything back to the minimal empty configuration.
- **Import appearance from KISS Launcher**: Export settings to the clipboard in KISS Launcher and import theme, colors, icon pack, and adaptive shapes into KISS Recents.

---

## Requirements & LSPosed Setup

- **Android**: API 21+ (`targetSdk` 36, `compileSdk` 36)
- **LSPosed (optional, recommended for full integration)**:
  1. Install and enable the **KISS recents** module in **LSPosed Manager**.
  2. Set the module scope strictly to **System UI** (`com.android.systemui`).
  3. Reboot (or soft-reboot SystemUI).

When SystemUI is hooked, pressing the 3-button **Recents** key intercepts stock Overview and launches KISS Recents directly while passing an authenticated Binder bridge (`RecentsBridgeService` / `RecentsBridgeClient`) for:
- High-res & thumbnail task snapshots (`getTaskSnapshot`)
- Active task lists and recent task removal / Clear all
- Per-process RSS memory readings (`show-entry-ram` / RAM sort)
- Intercepting Home key presses while Recents is open for coordinated exit animations

Without the LSPosed bridge, the app still works in standalone mode using Android history/usage data.

---

## Project Structure

```text
kiss-recents/
├── app/
│   ├── build.gradle
│   └── src/main/
│       ├── java/fr/neamar/kiss/
│       │   ├── MainActivity.java                 # Recents screen, bottom bar, quick config, bridge lifecycle
│       │   ├── Appearance.java                   # Themes, wallpaper blur wipe state, preference flags
│       │   ├── ui/
│       │   │   ├── RecentsCarouselView.java      # Custom ViewGroup: O(N) slot geometry, banners, gestures, transitions
│       │   │   └── CarouselScrollController.java # Single-owner scroll, fling, detent, spring snap & sway controller
│       │   ├── result/AppResult.java             # Row & banner ViewHolder binding, dominant color outline, actions
│       │   ├── searcher/HistorySearcher.java     # Recent task loading, RAM-History-Dead grouping
│       │   ├── utils/                            # TaskSnapshotCache, DualKawaseBlur, RunningApps, SystemBars, bridge client
│       │   ├── settings/                         # ConfigSlots, SettingsFragment, AppearanceImport
│       │   └── xposed/                           # RecentsHook, RecentsBridgeService, HookLog
│       └── res/
│           ├── layout/                           # main.xml, main_toolbar.xml, item_app*.xml, popup_list_item.xml
│           └── xml/preferences.xml               # Settings screen & config save slots
└── xposed-api-stubs/                             # Compile-only Xposed API stubs
```

---

## Building from Source

Build inside the `kiss-recents/` directory with Gradle (Java 11+ & Android SDK 36):

```bash
cd kiss-recents
./gradlew assembleDebug
```

For a release build (minified and resource-shrunk, signed with debug key unless `KEYSTORE_FILE` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD` are set):

```bash
cd kiss-recents
./gradlew assembleRelease
```

The build enforces Google ErrorProne static checks during `JavaCompile`.

---

## License

Free software licensed under the **GNU General Public License v3.0 or later (GPLv3+)** — see [`LICENSE`](LICENSE). Forked from [Neamar/KISS](https://github.com/Neamar/KISS).

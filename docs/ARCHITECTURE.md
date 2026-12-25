# HyperGlow Architecture

Status: optional lockscreen + AOD package contract

## Ownership

`HyperGlow` owns lockscreen/AOD lyric delivery and module-owned rendering surfaces across supported
OEM SystemUI hosts (Xiaomi HyperOS/MIUI AOD + lockscreen, and Samsung One UI AOD):

```text
Spotify / Spicy EX
  -> versioned Binder, provider fallback
  -> HyperGlow app process
  -> local playback projection and row selection
  -> UID-validated callback
  -> one validated SystemUI projection (root.projection)
      -> host-neutral lyric renderer (root.render)
      -> host-neutral AOD controller (root.aod + AodHostAdapter)
          -> Xiaomi host (root.xiaomi.*): AODView / mTableModeContainer + lockscreen + linkage
          -> Samsung host (root.samsung): DozeService / PluginAOD / NotificationPanelView
```

## Package Boundaries And OEM Host Separation

All production packages form an acyclic directed graph (`0` package cycles, enforced in
`:app:testDebugUnitTest` by `ArchitectureInvariantsTest` and verified via the matching standalone
CLI checker `scripts/repo_invariants.py`):

- **Zero-dependency floors:** `logging`, `customization`, `root.utils`, and `root.capability`
  (wire-compatible capability models and bundle codec).
- **Host-neutral SystemUI core:**
  - `root.platform`: hook logger/registry, hierarchy reflection helpers, `HostCapabilityRegistry`
    (`HostCapabilityProbeProvider`), and the top-level `SystemUiOemHost` lifecycle contract.
  - `root.symbols`: OEM-neutral reflection + DexKit resolver (`SymbolResolver`, `DexKitRuntime`,
    `SymbolFallbackFilter`, generic `InterfaceMethodQuery`, `SymbolProbeHelpers`).
  - `root.surface` & `root.customization`: placement geometry and compiled customization wire codec.
  - `root.projection`: Binder client (`AodLyricClient`), projection runtime, retention and power
    session policy, and configuration observers.
  - `root.render`: `AodLyricCanvasView`, immutable canvas models (`LyricCanvasModels`), pure line
    layout engine (`LyricLineLayoutEngine`), `LyricCanvasMapper`, `AodOrientationMonitor`, and the
    pluggable `CanvasCadenceDriver` contract.
  - `root.aod`: `AodSurfaceController`, `AodHostAdapter`, `AodSurfaceGeometry`, and
    `AodRetentionPolicy`. Contains no Xiaomi or Samsung imports.
- **Xiaomi host (`root.xiaomi`, `root.xiaomi.{model,power,transition,aod,lockscreen}`):**
  `XiaomiHostModule` registers `XiaomiCapabilityProbes` and `XiaomiSymbolFilter`, installs
  HyperOS/MIUI AOD, brightness, lifetime, wake-broker, linkage-transition, clock-morph, and
  lockscreen hooks, and attaches `XiaomiAodHostAdapter` (`AODView`, `mTableModeContainer`,
  managed burn-in placement, `View.setVisibility` plus `OnPreDrawListener` stock suppression,
  `AODView.mWakeLock` with bounded `SystemDrawWakeLease` fallback on partial builds, and
  `XiaomiHandlerDozeCadence` 16 ms Handler pacing with paced-VSync fallback when neither
  `mWakeLock` nor `AOD_LIFETIME_GUARD` is available).
- **Samsung host (`root.samsung`):**
  `SamsungHostModule` registers `SamsungCapabilityProbes` and `SamsungSymbolFilter`, installs
  `SamsungAodSurfaceHook` (`DozeService` + `PluginAOD` entry), and attaches `SamsungAodHostAdapter`
  (`aod_overlay_container`, `SamsungPluginStockGeometry` leaf scanning & inter-row gap selection,
  `SamsungPluginStockSuppressor` `OnPreDrawListener` hold, `SamsungDrawWakeLease` bounded
  `PowerManager.DRAW_WAKE_LOCK`, and `SamsungAlpmVsyncCadence` 30 Hz ALPM `Choreographer` pacing
  with `VsyncBackpressureTracker`).
- **Composition root (`root`):** `HookEntry` and `SystemUiLifecycleHook` compose
  `listOf(XiaomiHostModule, SamsungHostModule)` behind `SystemUiOemHost` and have zero incoming
  dependencies. Cross-OEM imports between `root.xiaomi.*` and `root.samsung`, as well as upward
  imports from host-neutral packages into OEM packages, fail the unit test gate.

Package identity:

- application ID: `com.eza.hyperglow`
- producer Binder: `com.eza.hyperglow.bridge.SpicyLyricBridgeService`
- provider authority: `com.eza.hyperglow.spicybridge`
- SystemUI callback service: `com.eza.hyperglow.aod.AodLyricBridgeService`
- Xposed scope: `com.android.systemui`

Lockscreen and AOD use separate physical renderer instances backed by one immutable lyric snapshot.
Views are never reparented between hosts. Xiaomi retains ownership of parent visibility, keyguard
authentication, and doze. During a validated lyric keepalive session, HyperGlow may clamp Xiaomi's
low nonzero AOD brightness request to Xiaomi's own readable AOD level only in exact `DOZE_AOD`.
Xiaomi keeps brightness authority in pause, pocket, proximity, off, finish, and inactive-guard states.
On exact verified AOD modes, the optional scene coordinator temporarily owns native AOD content/lyric
burn-in timing and placement while lyrics are active. The native target is Xiaomi's clock container,
including custom-image styles. Xiaomi's natural target is cached and restored when the lyric scene
ends.

## Exclusions

- HyperLyric notification listener and notification renderer
- HyperLyric MediaSession/provider lyric sources
- island hooks and general lyric UI
- frame-level IPC or continuous animation
- stock Xiaomi AOD content replacement, reparenting, measurement, styling, or lifecycle mutation
- arbitrary third-party code, classes, resources, scripts, or Android views in SystemUI
- writing Xiaomi lockscreen/AOD configuration settings

## Surface Contract

- SystemUI owns one Binder client and one cached surface-neutral lyric snapshot.
- Lockscreen and AOD subscribe independently and receive the same content/timing revision.
- The lockscreen renderer is inserted at child index `0` of `keyguard_translation_info`, remains
  visual-only, and inherits Xiaomi parent alpha/scale/swipe/bouncer behavior.
- The default lockscreen policy uses Xiaomi's `getClockBottom()` anchor and places the lyric card
  below visible notification/media/zen content inside the remaining bottom-safe region.
- Native notification layout, top padding, translation, animation, measurement, and scrolling are
  never modified. Insufficient space hides optional rows, shrinks lyrics to the bounded minimum,
  then fails closed.
- Lockscreen collision refreshes are latest-only per display frame. An eligible pre-draw sampler
  watches notification/media translation, alpha, scroll, clip bounds, actual height, and clip amounts;
  unchanged frames do not run the full geometry/reflection scan.
- The optional card scrim follows current rendered row bounds rather than the full canvas. Its
  horizontal footprint follows visible media-card bounds when available, with a bounded 92% fallback.
  The full-screen stack host is never treated as content geometry.
- The AOD renderer remains in the inner `AODView` root overlay. It never participates in Xiaomi
  clock-container measurement.
- Samsung hosts reach the same host-neutral renderer and `AodSurfaceController` through an
  independent `SamsungAodHostAdapter` (`root.samsung`): `DozeService` drives an in-process
  AOD plugin (`com.samsung.android.app.aodservice`, same UID and process as SystemUI) and passes the
  notification panel view to it. `SamsungAodSurfaceHook` takes that view group at
  `startAlwaysOnDisplay()` and attaches `SamsungAodHostAdapter`, detaching at
  `stopAlwaysOnDisplay()`. The stock-content container is the child tagged `aod_overlay_container`,
  which stays empty on Samsung while the plugin draws directly into the panel.
  `SamsungPluginStockGeometry` therefore measures stock rows from views owned by the AOD plugin's
  class loader (resolved from its APK, not from class names), treating panel-spanning bounds as
  unmeasurable rather than reserving the whole panel. With stock content visible the lyrics take
  the free run between the measured rows (below the notification row, above the battery), which
  follows the panel's own measurement rather than any device geometry. Full-screen canvas mode uses
  `SamsungPluginStockSuppressor` to hide those plugin subtrees and hold `View.GONE` across plugin
  ticks via `OnPreDrawListener`, restoring prior visibility on every exit path. Samsung hosts
  resolve only `AOD_SURFACE` until equivalent position, lifetime, brightness, and wake seams exist,
  so every other capability stays fail-closed rather than silently inert. Because Samsung's
  `DozeService` drops to `STATE_DOZE_SUSPEND` unless a client holds `PowerManager.DRAW_WAKE_LOCK`,
  `SamsungDrawWakeLease` renews a bounded non-reference-counted `DRAW_WAKE_LOCK`
  (`HyperGlow:AodDraw`, 5.5 s lease renewed every 2.75 s) only while playing lyrics render or
  animate, settles for 500 ms on pause/hide so SurfaceFlinger composites the frozen or cleared frame
  before returning to `STATE_DOZE_SUSPEND`, and releases immediately on detach or scene exit.
  Xiaomi hosts keep `XiaomiHandlerDozeCadence` (16 ms Handler doze frames); Samsung AOD hosts use
  `SamsungAlpmVsyncCadence` (`Choreographer.FrameCallback` paced at 30 ms / `30.0 Hz`, matching
  Samsung OLED ALPM hardware TE) with a two-frame post-draw sync backpressure drain
  (`VsyncBackpressureTracker`) so 60/120 Hz `VSyncTracker` clocks do not saturate the BLAST
  BufferQueue, while lockscreen uses `UnthrottledVsyncCadence`.
- The optional full-screen canvas mode hides Xiaomi's clock-or-image container only while lyrics
  render and restores it on every exit path; managed translation stays off while hidden. The
  optional orientation mode can hold portrait, hold landscape, or follow the accelerometer in
  snapped 90° steps behind that mode, with the sensor registered only while an auto hidden-stock
  scene renders.
- Shared line-level frame drawing traverses prebuilt layout rows with indexed loops and scalar fill
  math; it does not build filtered row/width/progress collections per frame. Ruby base-run slicing is
  still residual layout debt tracked by the audit.
- AOD lifetime suppression is owned by a permanent SystemUI power coordinator and is active only
  while an AOD surface is attached and the validated projection requests keepalive. Canvas
  visibility, layout success, and linkage presentation do not control Xiaomi lifetime policy.
  A configured 5-minute, 10-minute, 30-minute, 1-hour, 2-hour, or indefinite session deadline bounds
  that keepalive intent; indefinite is the default. The deadline is owned by the projection power
  session policy, which stops requesting keepalive once it elapses, so the coordinator releases
  Xiaomi lifetime suppression through the existing intent path instead of a second timer. The
  deadline spans continuous eligible Spotify playback and is not reset by track/document/heartbeat
  updates. Lockscreen-only playback cannot suppress `smartHide()` or `hideDoze()`.
- Full-screen AOD hosts yield the scene: `XiaomiAodHostAdapter.canPresent()` reads the AOD root's own
  alpha and container attachment, `LinkageTransitionCoordinator` leaves the lockscreen surface
  authoritative while it is false, and that surface takes a `SystemDrawWakeLease` and Handler pacing
  while the panel dozes. The bootstrap marker is `aod_surface_disabled_full_screen`.
- If `AODView.mWakeLock` exists but lacks the expected methods or rejects the call, the adapter uses
  the bounded `SystemDrawWakeLease` for the rest of the attachment.
- Window-scoped listeners go through `WindowListenerRegistration`. The AOD root lives in the
  notification-shade window, and a detached view no longer resolves that window's observer.
- AOD brightness support observes Xiaomi's exact doze state and raw brightness request. While the
  validated lifetime guard is active in `DOZE_AOD`, a low nonzero request is clamped to Xiaomi's
  reflective `CommonUtils.BRIGHTNESS_ON` value. Zero, off, invalid, already-readable, paused,
  pausing, plain-doze, and inactive-guard requests pass through unchanged. Guard activation and
  release re-submit Xiaomi's last raw request through its adapter, preserving Xiaomi timeout policy.
- Linkage uses two renderer instances and bounded geometry/alpha handoff. Stock linkage keeps the
  lockscreen instance as the semantic source through Xiaomi's bright SystemUI clock morph. The AOD
  instance is immediately visible opposite the exact rendered SystemUI clock-morph bounds when they
  are available. A conservative 35% top reserve is the fallback only when that exact view is absent.
  This bright collision phase follows physical clock/display state independently from lyric handoff
  eligibility, so paused retained lyrics remain safe even when the current projection is hidden.
  Normal geometry begins when an API display listener observes `DOZE`. No elapsed-time fallback
  initiates a visual transfer; a missed callback leaves the visible safe layout intact. Xiaomi
  remains authoritative for native parent animation and display-state timing.
- Unknown package versions or missing required symbol signatures disable only dependent features.

## Display Layout Contract

Bridge document version 1 accepts optional row-level `layoutGroups`. Each group carries UTF-16
source range, lexical kind, keep-together intent, and confidence. AOD projects these fields through
Binder without changing timed words. The module-local persisted `Adaptive sectioning` preference
 defaults on: lexical chunks and secondary-row tokens are balanced across the required line count;
 Japanese particles stay with preceding phrases, Chinese dictionary phrases stay together, and Korean
 authored spaces remain break points. Within the minimal line count, a break after clause punctuation
 costs less than an arbitrary split, so phrases break at commas and sentence ends when that needs no
 extra line. Groups wider than the canvas may emergency-break. With the
preference off, AOD ignores layout groups and restores upstream behavior: timed words wrap greedily
in source order without balancing, but transported fragments marked as parts of the same lexical word
remain indivisible. Untimed text uses `Paint.breakText`, and each secondary row stays a single clipped
line. Transported transliteration segments keep their original word timings even on that single line;
wrapping policy never converts them to row-global progress.

Credit filtering is the producer's responsibility. HyperGlow has no local filter or corresponding
preference. It presents supplied timed rows and scalar fallback without classifying their text.
Producer omissions become ordinary gaps; row identity, authored timing, duet selection, and explicit
response attribution retain their existing projection rules.

Each surface profile independently selects a main-lyric wrap limit of 1 through 5 lines or no user
limit. The renderer applies that limit before layout; no-limit layout remains bounded by the validated
500-character/128-word snapshot. Surface safe areas, maximum-height policy, optional-row removal, and
fail-closed placement remain authoritative. Transliteration and translation rows are static; their
profile toggle selects bright or dimmed presentation and never changes timing cadence. Line-level
horizontal approximation traverses the cumulative widths of wrapped main rows sequentially in the
lyric's first-strong reading direction. Existing left-to-right wire/configuration identifiers remain
compatible, but Arabic and Hebrew rows mirror the sweep right-to-left. The explicit whole-block
compatibility mode is the sole exception: it retains the existing simultaneous X sweep across every
visible lyric row, mirrored for RTL lyrics. Word/syllable timing remains unchanged.

## Security And Lifecycle

- Producer endpoints accept only UIDs containing `com.spotify.music`.
- Android's `AppsFilter` honors `android:forceQueryable` only for system/preinstalled apps, so
  package visibility filtering hides user-installed `com.eza.hyperglow` from Spotify's UID.
  `SpotifyBridgeAccess.grant` issues a bridge-provider URI permission grant to `com.spotify.music`,
  which gives Spotify's UID implicit visibility to resolve the producer service and provider.
  Updating Spotify removes non-retained implicit visibility grants for Spotify's UID while
  HyperGlow's foreground-service process stays alive. Because Android 8.0+ blocks manifest
  receivers for `ACTION_PACKAGE_ADDED` and `ACTION_PACKAGE_REPLACED` (only
  `ACTION_MY_PACKAGE_REPLACED` is exempt), HyperGlow registers `SpotifyPackageReceiver` dynamically
  on the application context (`ContextCompat.RECEIVER_NOT_EXPORTED`, which rejects third-party
  senders while accepting `SYSTEM_UID` protected package broadcasts on API 31+) to repeat the grant
  when Spotify is added or replaced, and re-grants on `SpicyLyricBridgeProvider.onCreate`,
  `HyperGlowApplication.onCreate`, `AodLyricBridgeService` create/start/bind, and
  `MainActivity.onStart`. Both producer endpoints validate caller UID.
- AOD callback accepts only system UID containing `com.android.systemui`.
- The app process promotes `AodLyricBridgeService` to a `specialUse` foreground service through
  explicit start attempts at application creation, activity creation, and SystemUI binding, because
  SystemUI only ever binds the service and a bind neither triggers `onStartCommand` nor protects the
  process from OEM background freezing (MIUI Greeze stops AOD/lockscreen lyric updates silently).
  Promotion is process survival only: it never reads or writes wake, lifetime, capability, or
  presentation policy. The battery-optimization allowlist remains a documented prerequisite. The
  app never declares `POST_NOTIFICATIONS`: a foreground service must supply a notification object
  but never needs the posting permission, so no HyperGlow entry can appear in the status bar or
  shade, and the promotion never depends on one being visible.
- Protocol, sequence, payload size, document identity, row count, word count, timing, and text bounds fail closed. Document pipes use the declared compressed byte count as an exact frame boundary and reject short/truncated frames.
- Closed producer render-mode strings are normalized once at bridge ingress. Current values are
  preserved, known legacy aliases are canonicalized, unknown values use producer-safe defaults, and
  custom text size is clamped before state enters projection/rendering.
- A queued sample superseded by a fresh sample of the same validated session is skipped without
  releasing playback. Projection tickers follow session identity and freshness; publication still
  requires the exact current sample and document. Final validation and publication hold the same
  guard monitor as invalidation, so an in-flight visible commit cannot follow a terminal release.
  A rejected projection tick cannot refresh the previous snapshot.
- The producer retains at most one bounded immutable state and one compressed document for the
  current session. Each Binder connection receives state first, then document, once. Android has no
  automatic reconnect for a bound-service client: after the app process dies the client receives
  `onServiceDisconnected` and no later `onServiceConnected`, so rebinding after service process death
  is the producer client's responsibility. HyperGlow cannot recover that binding from its own side and
  must not be specified as if it could. The provider transport is the exception, because every
  `ContentResolver.call` re-acquires the provider and therefore survives app process death.
  Explicit clear and disable discard both retained payloads. A clear does not retire the generation:
  the producer follows a clear with its next update, and retiring it previously rejected every later
  payload at or below the cleared generation. A null
  state edge may retain the current document in app memory for one bounded 30-second transport
  grace; the returning state reuses it while the track URI matches and the durations agree within a
  second, because the producer advances its session id and generation while a document for the
  previous value is still in flight and a discarded document is never re-requested.
- App-to-SystemUI lyric state keeps the `onState(Bundle)` ABI but carries a versioned scalar envelope; full snapshots use one encoded body bounded to 48 KiB aggregate UTF-8 text and 64 KiB encoded bytes. Hidden and keepalive messages remain scalar-only.
- Snapshot body v11 carries the validated source row ordinals for both lyric sections. The app derives
  them from document order so co-timed lines keep separate renderer identities without changing the
  producer document protocol. Older bodies retain their timing-based identities.
- The scalar envelope carries Spotify `playbackActive` explicitly. Power policy never infers pause
  from lyric visibility, media rows, another media player, or renderer state.
- A SystemUI user switch clears cached state, rejects old-user payloads, and rebinds the app service
  with the selected Android `UserHandle`; it does not keep targeting the owner-user app instance.
- Every SystemUI hook handle is owned by one generation in `HookRegistry` under a stable
  `feature + target` id and runs in protective exception mode. Hot reload rejects while a lyric
  session owns AOD lifetime, otherwise retires the old generation's handles and pending callbacks
  and reinstalls from the live host application; only the version code crosses the reload boundary.
  Automatic hot reload stays off and a SystemUI restart remains the supported path until manual
  reload passes repeatedly.
- Live lyric snapshots render only while the UID-validated Spotify projection explicitly reports
  playback active. A real Spotify pause may freeze the last valid snapshot at `speed=0` for one shared
  lockscreen/AOD timeout: 0, 5, 10, or 30 seconds, or indefinitely; the default is 5 seconds. A confirmed
  Spotify pause releases keepalive so Xiaomi may sleep normally. Loading edges and every other
  non-playing edge are first published as still-playing transport grace; a pause is confirmed only
  when the producer stays non-playing on the same session past the bounded confirmation window, which
  keeps a song change from releasing lifetime between two tracks. Other media players cannot start or
  extend either policy. Media-player removal, stale state, invalid data, Binder death, detach, or
  missing Xiaomi symbols clears output and restores stock AOD placement. State loss may keep the
  bounded document memory-only during transport grace; it cannot remain visible or assert power.
  SystemUI measures frozen transport presentation from one absolute hidden edge. Expiry clears the
  retained scene and managed placement together; hidden keepalive traffic cannot extend that edge.
  Detached AOD recovery is bounded to one retry per wake identity so OEM teardown cannot become an
  attach/position loop; a new content-phase identity re-arms one attempt.
- Lockscreen lyrics require explicit opt-in and hide for unsupported hosts, secondary
  displays, bouncer/auth entry, stale state, or insufficient safe geometry (custom lockscreen themes
  are allowed, bounded by clock/notification geometry and safe usable area).
- While visible playback is active, including loading/no-lyrics fallback, a 4-second bounded heartbeat
  refreshes snapshot freshness.
  On Xiaomi hosts with `AOD_LIFETIME_GUARD`, it pulses Xiaomi's AOD draw wake lock for 5.5 seconds
  only when AOD keepalive is enabled. On surface-only hosts without `mWakeLock` (Samsung), the AOD
  controller renews a bounded `PowerManager.DRAW_WAKE_LOCK` while playing lyrics render or animate
  and releases it on pause, idle, or detach so the display returns to `STATE_DOZE_SUSPEND`.
- Device-verified `MiuiShowStyleController.smartHide()` and `hideDoze()` policy calls are suppressed
  only during the independent Spotify-playing AOD power session or a bounded playing-state transport
  grace. Each playing song
  generation receives an 8-second presentation lease; actual timed lyrics or the explicit unsynced
  override upgrade that lease to keepalive subject to the configured session duration. A finite
  duration begins on the inactive-to-active keepalive edge and does not reset on song generations or
  heartbeat traffic. Pause/stop ends the session immediately; a later eligible playback session may
  start a new timer. A suppressed hide replays when power intent expires, the duration elapses, or
  bridge state becomes stale/cleared, and only when the captured controller generation and identity
  are still current.
- Keepalive sustains an attached AOD surface across Xiaomi smart-off and timing policy. It does not
  create an AOD surface when AOD is fully disabled in system settings.
- A generation-keyed wake signal is separately delivered through the exact Xiaomi
  `DozeHost.fireAodState(true, "reason_keycode_goto")` state-machine seam. This can restore a sleeping
  but enabled AOD for song-change presentation or later timed-lyric arrival; it does not bypass the
  system AOD master setting. The latest verified host is retained as one bounded SystemUI recovery
  reference across Xiaomi plugin teardown. While a persistent timed session is detached, bounded
  heartbeat retries reuse the current wake identity until an AOD surface returns.
- While lyrics are active, the experimental scene coordinator suppresses Xiaomi movement targets.
  The target is Xiaomi's native AOD content container, whether it currently shows a clock or custom
  image. The default static-bottom mode moves that container once to the verified bottom slot and
  holds it there while lyrics occupy the top free region. Static-top is the inverse fixed layout.
  Optional six-zone, four-corner, and vertical-swap schedules use bounded 30 s, 1 min, 2 min, or
  5 min intervals. The managed controller target is the movement/scheduling authority. Collision
  authority is ordered: the visible exact SystemUI morph clock, then the visible exact AOD
  position-controller `mTargetView`, then the managed requested target. This covers Xiaomi's
  bright-to-dim crossfade without assuming a requested translation has already rendered. Dynamic
  changes fade lyrics out, wait for Xiaomi's clock motion to settle, apply destination geometry once,
  then fade lyrics in. The full-width lyric canvas never traverses the clock's movement path.
- Xiaomi's latest natural target continues to be observed. It is restored immediately when lyrics
  clear/stale, the preference turns off, projection fails, or control becomes ineligible. Xiaomi
  then resumes natural scheduling without module timer activity.
- The lyric view lives in the AOD root overlay and never participates in `mTableModeContainer`
  measurement. Geometry reads and the dedicated verified translation hook are the only stock-clock
  interactions.

## Hook symbol resolution

SystemUI tries bundled reflection first, then a local DexKit query when a symbol lookup fails.
Ordered multi-shape candidates check bundled reflection across all candidates before falling back
to DexKit. Both paths enforce the same owner name, member name, and parameter or field-type
contract. Framework-owned symbols remain reflection-only. Framework and APEX JAR loaders never
open DexKit, and in the default `DEXKIT_FALLBACK` mode host/plugin mismatches (`com.miui.aod.*` on
SystemUI APKs, Samsung AOD hooks on non-Samsung hosts, and Xiaomi hooks on Samsung hosts) fail
closed via registered `SymbolFallbackFilter` gates before DexKit runs. The explicit diagnostic
`SymbolPolicy.DEXKIT_ONLY` mode (selectable via `debug.hyperglow.symbols=dexkit-only` and never
the default) intentionally bypasses reflection and OEM fallback filters to exercise DexKit
resolution directly. DexKit reads the owning
loader's eligible APK paths; it does not download symbols or infer renamed methods. An absent or
ambiguous symbol disables only its dependent hook. Unverified builds attempt the same resolution
policy.

Resolved members and permanent misses are cached in memory per loader without retaining retired
loaders, and DexKit outcomes (including Samsung's `PluginAOD` entry) persist in a version- and
APK-stamp-keyed disk cache under SystemUI's code cache directory. Package load attaches that cache
from `ApplicationInfo` before the first lookup (and `Application.onCreate()` confirms it), so warm
SystemUI restarts avoid DexKit scans. Native loading waits for application context when APK
extraction is needed, with three bounded extraction attempts. Missing native access leaves the
bundled hooks usable. Native bridges are deduplicated per APK path inside an install batch and
closed promptly when the outermost active scope exits; module retirement defers closing borrowed
bridges until active scopes finish and fences off stale cache writes via a monotonic generation.
Resolution runs during installation, not drawing.

## User-triggered diagnostic reporting

The app process owns a dedicated Compose diagnostic destination, bounded metadata collection,
temporary guided-capture state, payload preview, HTTPS upload, and GitHub issue drafting. SystemUI
never performs network or repository work. It contributes only the UID-validated capability report
and privacy-safe `HyperGlow` log events already governed by the logging contract.

Capability protocol v2 adds report time, effective profile state, raw exact-symbol probe results,
and the resolved capability set; legacy `verifiedRuntimeProfile` and `experimentalModeActive` wire
fields remain `false`, while the app still decodes v1 and retired v2 profile-state values during
app/SystemUI process update transitions. Raw probes include the AOD host container and lockscreen
controller/host/geometry seams. Capabilities resolve from those probes alone: protocol v2 emits
`available` whenever a usable AOD or lockscreen surface resolves and `unsupported_profile`
otherwise, reporting resolved capability coverage as a ratio (`available/total`) rather than gating
on build-version matching. Fail-closed applies per symbol, so a missing seam removes its own
capability and nothing else. Stored appearance preferences remain separate from compatibility state.

Guided capture temporarily enables existing diagnostic logging and publishes the normal compiled
configuration. Finish executes only fixed, bounded root commands with no user-controlled shell text.
Root denial degrades to metadata-only reporting. The app process filters/redacts output, previews the
exact allowlisted JSON, uploads manually through one bounded `HttpURLConnection` request, and deletes
the temporary draft after cancellation, timeout, or success. The APK contains no intake credential.
See `docs/DIAGNOSTIC_REPORTING_SPEC.md`.

One root `app_process` helper reads fixed, bounded Spicy EX setup evidence during guided capture.
It queries the live LSPosed database read-only for Spicy EX and the current user's Spotify scope,
and extracts only the HyperGlow publishing boolean from Spotify's preferences. It returns validated
status tokens and never serializes database rows, other settings, or exception output. The helper
disables SQLite's automatic corruption recovery. Unknown evidence stays unknown; stored configuration
does not establish runtime hook activation. SystemUI and the producer transport remain uninvolved.

## Customization Boundary

Customization is versioned, declarative data compiled in the app process and defensively validated
again in SystemUI. SystemUI renders only a fixed internal widget registry. Imported documents may
select known widgets, anchors, semantic palette tokens, typography, main-lyric line limits, static
secondary-text brightness, and bounded transitions. They cannot name classes, resources, methods,
paths, URLs, commands, or executable code.

Lockscreen profiles also accept a bounded `backgroundStyle`: `auto`/`card` resolves to the built-in
noninteractive notification-style scrim; `none` remains transparent. AOD always sanitizes it to
`none`.

Migration preserves current AOD preferences. The initial lockscreen profile derives from those
values but remains disabled for existing users. Old preferences remain readable for one rollback
cycle after a successful migration.

## Observed Animation Capability

Device test (`0.1.9`, HyperOS AOD) confirms custom injected `View` animation is viable while the
surface remains attached. A per-word canvas loop using Spicy scale, vertical-offset, and glow
curves rendered as independent moving elements; it did not collapse into text swaps.

This raises the practical ceiling above conservative state-only estimates:

- Per-element transforms, alpha, glow, and sprite-style loops are viable.
- A 100 ms animation tick is visibly useful on this device.
- Smoothness still depends on AOD attachment and wake policy; detach, deep doze, or policy replay
  can interrupt the loop.
- Frame-perfect 60 FPS remains unverified and is not a contract.

## License

Initial transport and AOD surface code extracted and adapted from HyperLyric. HyperLyric is GPL-3.0; this package remains GPL-3.0. See `NOTICE` and `LICENSE`.

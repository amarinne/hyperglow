# HyperGlow Diagnostic Reporting Spec

Status: implementation contract

HyperGlow can submit one user-triggered private report to the shared diagnostic intake. The app
never uploads in the background, creates a GitHub issue automatically, reads arbitrary files, or
accepts server-controlled hook configuration.

## User flow

1. The user opens `Report a problem`, selects a category, and enters a nonblank description bounded
   to 4,000 UTF-8 bytes. The multiline field is top-aligned, uses a disappearing task placeholder,
   and shows a live compact byte counter at its bottom end.
2. Every category, including Compatibility, runs the same guided capture: start, reproduce outside
   HyperGlow, reopen diagnostics, then finish. No category prepares an instant metadata-only report.
   Category selection is a description of the problem, not a signal that changes what gets collected
   — most reporters do not read the category list closely enough for that distinction to hold, and a
   metadata-only Compatibility report from an otherwise fully-working device has already cost one
   diagnosis (root-cause data that would have shown why lyrics did not render simply was not there).
3. The app shows a readable, pretty-printed view of the included JSON plus a concise link to the
   public diagnostic data policy before upload.
4. The user accepts retention and manually uploads once. A manual retry reuses the same random
   `R1-` Crockford Base32 report ID.
5. A successful receipt shows the report ID and data-policy link. The GitHub action opens a formatted
   public issue draft containing the description, report ID, app version, device model, and
   compatibility summary only. The receipt also explains that this report system does not support
   replies from the developer or maintainer; follow-up goes through GitHub or the Telegram group.
   The submitted JSON remains viewable and may be explicitly exported through Android's system file
   picker.

Pending local report data expires after 30 minutes. Cancellation, timeout, or successful upload
restores the diagnostic-logging value that existed before capture and deletes temporary report data.

## Intake contract

- URL comes from build-time `DIAGNOSTIC_INTAKE_URL`; official builds use
  `https://reports.eza.dpdns.org/v1/reports`.
- HTTPS `POST`, `application/json`, no redirects, credentials, embedded secret, automatic retry, or
  networking dependency. Request deadline: 15 seconds.
- Client report limit: 384 KiB UTF-8.
- Envelope versions are `envelopeVersion=1`, `product=hyperglow`, and
  `productReportVersion=2`. The intake accepts any positive product report version, validates known
  allowlisted fields, and drops unknown fields; envelope version remains the transport boundary.
- Success accepts `201` for a new report and `200` for an identical-ID retry. `400`, `409`, `413`,
  `429`, `503`, redirects, timeouts, and other 5xx responses remain distinct user-visible failures.
- The intake does not reject a report for failing schema validation. A payload the contract cannot
  map, and a report past the rolling global record cap, are stored verbatim as a quarantined row for
  later maintainer mapping or pruning, and still answer `201` with a normal receipt carrying the
  client's own report ID. Client behavior is unchanged; schema drift no longer loses a report.
- A request body over the size cap is still rejected, as are transport-level failures. Proxy limits
  remain authoritative for rate, concurrency, and body size.
- The public endpoint relies on proxy limits, the request size cap, and private maintainer triage. It
  does not authenticate an app installation.

## Collected data

All accepted report data is retained indefinitely until a maintainer manually deletes or redacts it:

- HyperGlow version/build type;
- manufacturer, brand, model, device, product, Android build/security/fingerprint, locales;
- fixed-allowlist Xiaomi properties;
- HyperGlow, SystemUI, Xiaomi AOD, Spicy EX, and Spotify package versions. Spicy EX is detected by
  the exact installed package `com.eza.spicyex`; the report records presence, `versionName`, and
  `versionCode`. Package presence proves installation only. Guided root capture also records
  separate Spicy EX module, Spotify scope, and HyperGlow publishing configuration statuses;
- capability protocol/age, effective profile state, raw symbol probes, resolved capabilities;
- hook install outcomes (`installed` or `failed`, one per fixed hook family) and which lyric surfaces
  attached and drew a first frame since SystemUI started, as fixed marker names;
- configured surface flags, callback presence, and privacy-safe Spotify producer status/age;
- capture outcome, root status, command failures, and truncation flags.
- bounded setup state and failure keys for root, SystemUI hook/report, profile support, Spotify
  producer bridge, and required package presence/version metadata. Missing Spicy EX is a hard setup
  failure because it is the only shipped lyric producer;
- Spicy EX configuration statuses are `enabled`, `disabled`, `not_registered`, or `unknown` for
  LSPosed registration; `selected`, `not_selected`, or `unknown` for the current user's Spotify
  scope; and `enabled`, `disabled`, `default_disabled`, or `unknown` for publishing. A missing key
  in a valid preference map records Spicy EX's disabled default. Unreadable or missing files,
  unsupported schemas, invalid XML, and failed probes remain unknown. These facts describe stored
  configuration, not whether an already running Spotify process loaded the module;
- current Spotify track URI, title, artist, album, lyric provider/source, detected language, timing
  type, current line index, and bounded original/transliterated/translated lyric lines when present;
- user description;
- filtered HyperGlow logs;
- fixed SystemUI/HyperGlow process snapshot (`USER`, `UID`, `PID`, and bounded process name),
  prepended to those logs;
- fixed `/data/adb` framework evidence: LSPosed directories, matching module `module.prop`
  identity/version fields, root-solution markers, and selected LSPosed/LSPatch manager package names;
- allowed-process crash excerpt;
- HyperGlow-only LSPosed lines;
- fixed allowlist of runtime-setting values.

Never serialize artwork identity, Spotify credentials, cookies, account identity, Android ID,
serial, IMEI, Wi-Fi SSID, a complete installed-app inventory, customization documents, arbitrary
files, screenshots, full logcat, or unfiltered LSPosed logs. The process/framework evidence above
is explicitly fixed and allowlisted.
Known URI, URL, credential, and throwable-message patterns are redacted from captured lines.
Screenshots may be attached manually to the separately opened public GitHub issue when useful.

## Guided capture

Capture stores wall and elapsed start times plus the previous diagnostic-logging state. It enables
the existing runtime logging flag and publishes configuration to SystemUI. The active-capture
instruction tells the user to restart SystemUI inside the capture window so boot markers are
included, but reproducing the problem is best-effort, not required: Finish is enabled the moment
capture starts and still produces a usable report immediately, since the logs section is the newest
tail of the current buffer rather than something that only exists after reproduction. This matters
because a capture nobody finishes is worse than a thin one — it expires after 30 minutes and submits
nothing at all. A non-exported alarm expires the capture after 30 minutes; process startup also
handles timeout or elapsed-clock reset.

Finish runs only fixed root commands. User text never enters a command. Each command has a five-second
timeout:

- the HyperGlow-tagged main/system logcat slice since capture started (`-T <capture-start>`),
  maximum 160 KiB;
- fixed SystemUI/HyperGlow process listing (`USER`, `UID`, `PID`, and bounded process name), merged
  into that bounded log section;
- crash-buffer blocks whose process is HyperGlow, SystemUI, or Spotify, maximum 64 KiB;
- lines from the newest LSPosed module log only, after a fixed 512 KiB tail bound, containing
  `HyperGlow` or `com.eza.hyperglow`, maximum 64 KiB.
- one five-second `app_process` setup probe from HyperGlow's installed APK. The APK path is
  validated, and the Android user comes from HyperGlow's own UID. The helper opens only
  `/data/adb/lspd/config/modules_config.db` read-only with automatic corruption recovery disabled.
  It queries only `com.eza.spicyex` registration/enabled state and `com.spotify.music` scope for
  that user. It supports the per-user `modules_state` schema and the legacy global enabled state
  with module-ID scope joins. A missing per-user state or an unsupported schema remains unknown.
  It reads only the publishing boolean from
  `/data/user/<user>/com.spotify.music/shared_prefs/SpotifyPlus.xml`, with the fixed
  `/data_mirror/data_ce/null/<user>/com.spotify.music/shared_prefs/SpotifyPlus.xml` fallback for
  app data isolation. Preference input is bounded to 512 KiB. External entities and document type
  declarations are rejected. A pending preference backup or a file that changes while being read
  remains unknown. Only three validated status tokens return to the app; database rows,
  other settings, and helper error output never enter the report. The helper never changes settings,
  copies a database, or repairs corruption. SQLite may create or rebuild its `-shm`/`-wal` side files.

The setup checklist shows each configuration status separately. Unknown status is not a failed
configuration check. Confirmed configuration failures add `spicy_ex_module_disabled`,
`spicy_ex_spotify_scope_missing`, or `spicy_ex_publishing_disabled` only when no current producer
state is present. A working producer remains authoritative for runtime health, including LSPatch
installations and configuration changes awaiting a Spotify restart. No producer state remains
`spotify_bridge`; it does not prove that a Binder connection failed. A failed helper command adds
`spicy_setup` to command failures and preserves all other collected evidence.

Root access is probed first, and that probe is the one command with a longer window: a root manager
asks the user to approve the app and the command waits for that tap, so a five-second window would
time out and destroy a grant the user was about to give. The probe also tries the known absolute
`su` locations after `PATH`, because a manager that installs its binary outside the app's `PATH`
otherwise fails to spawn, and a spawn failure is indistinguishable from a refusal in the report.
A `su` that runs and refuses reports `denied`; a `su` that cannot be spawned at any known location,
or a probe that outruns its window, reports `error`.

Root denial produces a metadata-only report. Oversized sections preserve the first 25% and newest
75% with an explicit truncation marker. Line-based sections discard partial boundary lines so a
retained LSPosed fragment cannot lose its module-identity prefix.

SystemUI bootstrap emits a small fixed-stage series whenever trace logging is compiled in. These
events do not depend on bridge-delivered runtime diagnostic configuration, since they diagnose the
case where that bridge never connects. The first event includes the APK build code and declared
Xposed minimum/target API. Events contain only fixed stage names plus bounded build,
probe-count/profile, user, attempt, and process-class scalars; they contain no lyric, media, or
payload data.

## Compatibility status

Capability protocol v2 carries report time, effective profile state, experimental state, raw symbol
probes, resolved capabilities, and the optional hook outcomes and presentation markers. A family that
reported `failed` removes its capability even when its symbols resolved. A later success replaces a
failure, never the reverse, because hooks install per class loader. The app accepts v1 while app and SystemUI processes transition.

Runtime status is one of:

- `No SystemUI report`;
- `<n>/<total> hooks available`, the resolved capability count, reported as `available`;
- `Unsupported profile`.

A build is described by how much of it resolved rather than by how its SystemUI/AOD version pair
compares against any reference device. `Verified profile`, `Verified profile missing symbols`,
`Experimental eligible`, and `Experimental active` were produced by that comparison, which is
retired. They remain decodable so a report written by an older build, or sent by a hook process that
has not restarted, still classifies, and they still count as runnable.

Unsupported surfaces preserve stored configuration but cannot present it as active. Runtime-dependent
controls are disabled; appearance editors remain available.

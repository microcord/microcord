# Microcord Development Plan

This document tracks architecture, compatibility decisions, feature status and
remaining work. [README.md](README.md) covers installation and building;
[AGENTS.md](AGENTS.md) contains the detailed development rules.

Update the relevant section when behavior or evidence changes. Do not append
session transcripts, tool output, repeated build summaries or agent journals.
Implementation history and older audit reports are available in Git history.

## Project Contract

| Area | Decision |
| --- | --- |
| Reference | Discord Android 126.21 Stable; use newer client/runtime evidence for intentional backports |
| Goal | Preserve the native Android experience and reconstruct complete feature behavior |
| Language and UI | Readable Kotlin, Android Views and XML, generated view bindings |
| Application ID | `dev.mantikafasi.manticord` |
| Namespace | `com.discord`; JNI-facing names remain exact |
| Current build | Minimum SDK 23, target SDK 36, compile SDK 37; see `app/build.gradle.kts` |
| State | Existing store/dispatcher/fragment architecture |
| Resources | Retain recovered assets, layouts and qualifiers |
| Dependencies | Install public libraries normally; versions live in `gradle/libs.versions.toml` |
| Native runtime | Preserve the packaged binaries' JNI contracts and documented WebRTC compatibility |
| Reference files | Read-only; never edit the decompiled reference to make the target build |

The original API 21 goal differs from the current API 23 minimum. API 21 support
must not be claimed without reconciling the build configuration and validating
that compatibility. This documentation cleanup does not change the SDK settings.

## Architecture

### Application and state

- `App` initializes the process; `AppActivity` hosts fragments and dedicated
  entry points provide call, share and Android task behavior.
- `StoreStream` owns the store graph. All `StoreV2` mutations run on its single
  registered dispatcher; `ObservationDeck` publishes post-dispatch snapshots.
- Stores include their complete semantic state: caches, indexes, persistence,
  loading/error state and update sources, not just fields required by one screen.
- Models preserve types, nullability, constructor order, JSON names, enum wire
  values and Kotlin value semantics. Secret-bearing string output is redacted.
- SharedPreferences and Kryo-backed `Persister` retain settings and store data.
  Account-specific state must not leak across logout or account switching.

### Networking and startup

- Discord REST endpoints use `RestAPI.api` and `ClientMetadataInterceptor`.
  Do not restore the former legacy/RN client split.
- The Gateway uses typed dispatch payloads, Gson streaming, `zstd-stream`,
  identify/resume, sequence tracking, heartbeats and reconnect/backoff.
- Fast Connect opens one early socket and buffers events until store listeners
  are ready. `CLIENT_STATE_V2` versions support full/partial READY hydration.
- Cached authenticated UI opens before READY; known required actions still take
  precedence. Network work must not block first-frame rendering.
- Captcha and MFA challenges use the shared transport/coordinator paths rather
  than separate implementations in every screen. Cancellation remains distinct
  from a transport failure.
- The public updater and Activity bearer-token authentication use separate
  transports where Discord account credentials must not be attached.

### UI and media

- Use existing Discord-themed components, generated bindings and lifecycle-aware
  subscriptions. Dynamic profile children consume the resolved profile palette.
- Preserve toolbar Up/Back behavior, touch targets, RTL, large fonts and recycled
  view state. Decorations should not alter existing geometry without a concrete
  requirement and recorded evidence.
- Images use the shared Vito/Fresco pipeline. APNG stickers use `ApngDrawable`,
  GIFs use the image pipeline, and Lottie stickers use the native renderer.
- Voice and streams share the owning media engine. Voice uses the `default`
  native context; streams use separate stream contexts to avoid replacing the
  voice/camera sender. Preserve exact JNI descriptors and callback lifetimes.
- Several Go Live streams can be watched at once, as on desktop and React Native
  (a deliberate divergence from 126.21's single stream). Stream state and RTC
  connections are keyed by stream key; single-stream callers read a primary
  stream (our broadcast, else the latest watch). Simultaneous playback of more
  than one stream has not been observed on a device yet.
- Native provenance and verification are documented under
  [third_party/webrtc-discord-333.5](third_party/webrtc-discord-333.5/README.md).
  The obsolete 126.21 bridge and extractor have been removed; their provenance
  remains in Git history.

### Plugins

Bundled and installed-APK plugins use the typed host API, deterministic dependency
and priority handling, lifecycle-scoped contributions and host-rendered settings.
Asynchronous plugins do not gate first UI; explicitly blocking dependency chains
have bounded startup waits. The master loading switch gates discovery and loading.
External plugins execute in-process and are not sandboxed.

See [docs/plugin-api.md](docs/plugin-api.md) for the current API, signer approval,
resource loading and contribution surfaces.

## Feature Status

These are delivery statuses, not percentage-complete estimates. Structural
coverage and passing builds do not establish complete behavioral parity.

| Phase | Area | Status | Remaining verification/work |
| --- | --- | --- | --- |
| 0 | Build and XML shell | DONE | Maintain build and launch regressions |
| 1 | Resources, themes and custom views | IN PROGRESS | Qualifiers, accessibility, animations and full view behavior |
| 2 | Original native media spike | DONE | Historical x86_64 lifecycle evidence; not a blanket voice-parity claim |
| 3 | Core runtime and stores | IN PROGRESS | Reconcile remaining graph/init/reset seams and full semantic state |
| 4 | REST and Gateway | IN PROGRESS | Destination-store behavior, malformed payloads and live compatibility |
| 5 | Authentication and navigation | IN PROGRESS | Provider flows, required actions and full route/device matrix |
| 6 | Guilds and channels | IN PROGRESS | Reorder, permissions, lazy members, persistence and large-guild behavior |
| 7 | Messages and uploads | IN PROGRESS | Offline/reconnect reconciliation, retry, uploads and media regressions |
| 8 | Users and social features | IN PROGRESS | Profile/presence consistency and provider/device behavior |
| 9 | Notifications and background work | IN PROGRESS | Cold-process delivery, suppression and notification-action matrix |
| 10 | Settings and accounts | IN PROGRESS | Nullable updates, account/session flows and persistence regressions |
| 11 | Voice, calls and video | IN PROGRESS | Join/move/reconnect, audio routes, backgrounding, overlays and teardown |
| 12 | Extended features | IN PROGRESS | Activities, moderation, integrations and remaining behavioral parity |
| 13 | Billing and external integrations | IN PROGRESS | Project-owned products, OAuth/App Links and provider configuration |
| 14 | Release hardening | IN PROGRESS | Device/layout matrix, shrinking/keep rules and full regression boundary |
| 15 | Generated view bindings | IN PROGRESS | Remaining static view lookups and justified dynamic-lookup exceptions |

### Recorded evidence

- Historical structural checkpoints recorded 1,228 retained layout variants,
  76/76 first-party custom-view classes and 83/83 typed reference Gateway events.
- The recorded REST ledger reached 264 effective historical routes; the modern
  generalized MFA route intentionally replaces the exact legacy TOTP template.
- Store, widget and DTO counts used different audit scopes and dates. No fresh
  whole-project behavioral coverage percentage is established here.
- A previous full verification boundary recorded 1,678 JVM tests and 59 connected
  tests, plus debug/release builds and lint. Those historical results are not a
  claim that the current worktree passes every check.
- Device observations have confirmed concurrent incoming/outgoing voice, camera,
  screen sharing and remote playback. The broader lifecycle/device matrix remains
  open, so Phase 11 remains in progress.
- Receive-only voice entry after denied microphone permission passed 11 focused
  JVM tests (join/unmute, service controller and call preview), `assembleDebug`,
  `:app:lintDebug` and `:plugin-api:lintDebug`. Listening, permission-grant/unmute,
  backgrounding and reconnecting remain unverified on Android hardware; no device
  was connected for this check.
- The September 13 updater changes passed 21 focused JVM tests and 32 worker tests.
  The user confirmed an automatic update banner after an explicitly approved
  in-place downgrade to build 191 and resetting only `next_check`.
- Component link-preview embeds (`type: components`) reuse the Components V2 renderer for
  containers, markdown, separators, sections, media and read-only link buttons; a focused
  deserialization-to-row fixture passed before the in-place device install.
- Server settings use React Native's grouped cards unless the legacy UI flag is on; Server Template
  and Server Insights rows stay hidden until those screens exist. AutoMod settings (a backport;
  126.21 has none) list, create, edit and delete rules over `auto-moderation/rules`, following the
  React Native client's types, limits and responses. A transport test covers the four routes. Rules
  reload when the list resumes; `AUTO_MODERATION_RULE_*` Gateway events are not stored yet.
- Forwarded text cards expose their snapshot text to message decorators using the destination
  message and channel IDs. Translate 1.2 uses the same snapshot for Translate Message and
  restores the formatted card on Show Original.
- Emoji, sticker and GIF grids reflow to the measured pane width when tablet members toggle.
  GIFs retain their aspect ratio. Focused JVM tests cover narrow panes and column spacing.
  A visual check of narrow tablet layouts remains open.
- The attachment grid shows the video duration or the localized video label. The badge sits
  3dp from the bottom-end corner, with a leading play icon and white text on translucent
  black. Both badges use the same 10sp text size. Tapping selects and holding previews.
- Emoji search keeps one result per emoji ID across recent and category rows. The picker
  JVM tests cover Unicode 17 orca alongside same-named guild uploads.
- Bot profiles show Add App beside Message in place of Call. The shared installer looks up
  the public application by its profile ID or bot user ID. The full-screen chooser shows
  the advertised native install targets and lets the server picker open independently.
  Custom install links still use the advertised URL. The Android bundle confirms that
  OAuth authorization sends the selected guild, permissions, and integration type in the
  POST body. A live grant remains unverified.
- Long-pressing a reaction tab opens its Unicode or custom emoji details in a child sheet.
  Closing emoji details returns to the reactions sheet with its current selection.
- Profile crops decode GIF and animated WebP through Fresco and encode animated GIF
  with `io.github.waynejo:androidndkgif:1.0.1` from Maven Central. Outputs use the
  existing `image_provider/` FileProvider root and retain `image/gif` upload MIME.
  Android runtime checks preserved all 96 distinct frames and 8,010 ms of the actual
  archived WebP avatar; GIF timing/transparency checks also passed. Crop chrome was
  visually checked, and archived-avatar downloads show the existing loading spinner.
  Debug build/in-place install passed; the user confirmed the corrected flow works.

## Compatibility Decisions

| Area | Retained decision |
| --- | --- |
| Modern features | Backport confirmed modern usernames, profile cosmetics, polls, forwarding, bot components, Apps/Activities and other explicitly requested features without replacing the native UI architecture |
| Display names | Use the shared guild nickname/global name/username resolution; do not invent precedence separately per screen |
| Gateway | Use zstd only, streaming Gson and CLIENT_STATE_V2; the Fastjson2 experiment and zlib fallback were removed |
| REST identity | One default Discord client-metadata transport; endpoint-specific parallel RN clients are retired |
| Captcha | Shared bounded challenge handling; hCaptcha is supported, unsupported challenge providers fail explicitly |
| Activity OAuth | Explicit user authorization; bearer authentication must not receive the Discord account token or cookies |
| Native binaries | Compiled bridge preservation was approved where public artifacts could not satisfy the exact JNI contract; keep provenance and lifecycle checks |
| Firebase | Reuse of Discord's client-side FCM configuration was explicitly approved on 2026-08-11; Admin/service-account credentials are excluded |
| Giphy | The embedded API key is a public client key, confirmed by the user; retain it |
| External services | Missing project-owned OAuth, products or signing relationships must degrade safely; Samsung OAuth is out of scope |
| Signing | Local and CI debug/release APKs use the same repository development identity for in-place updates; it is not a production trust identity |
| Releases | Pushes produce debug artifacts; manual workflow runs publish a signed APK and matching update manifest |
| Vendored dependency | `com.github.mmin18:RealtimeBlurView:82df3520b4` (v1.2.1, Apache 2.0) is checked in as an AAR under `third_party/maven` and resolved from there: JitPack stopped serving that version (404), so a machine without a warm Gradle cache could not build. The older `f54dc3c34d` that JitPack still serves lacks v1.2.1's fallback blur implementation, so it was not substituted |
| CI runner | The hoodnet runner's CPU is too limited (about 1 h per build; the release compile ran out of memory), so `continuous-release.yml` only dispatches the build (with `MIRROR_TOKEN`) to the public github.com mirror, whose `.github/workflows/build.yml` (the one `.github/` file the mirror keeps) runs on a Blacksmith 4 vCPU runner. The mirror lacks Discord's files, so the job clones the real source anonymously from hoodnet (public), builds with no cache or artifact on github.com, publishes the APKs as hoodnet releases and reports a `build` commit status. Needs the `HOODNET_TOKEN` secret and Blacksmith on the mirror, `MIRROR_TOKEN` with Workflows permission, and 1-day Actions log retention; job logs of the public mirror are public. Blacksmith's own hoodnet (GHES) support needs an email to their support, which the user declined. Not yet run end to end |
| Version identity | Source SHA and commit timestamp identify builds; versionCode is commit timestamp minus the 2020 epoch, not the CI build number |
| Bookmarks | Synced viewing, jumping and removal are retained; local bookmark creation was withdrawn by user request |
| Nearby friends | Removed by user request; the retired Google Nearby Messages backend has no supported transport |
| Microphone permission | By user request (2026-11-25): denied `RECORD_AUDIO` no longer blocks voice entry or disconnects the call. Join muted without changing deafen; native microphone input stays disabled and unmute is refused until permission is granted. Recording, video-call and stage-speaking permission requirements are unchanged |
| Diagnostics | Redact tokens, cookies, passwords, MFA/captcha values and message content, including exception text |
| Resource compatibility | Restore first-party attributes; let dependencies own their attributes. Retain decoded-layout compatibility repairs and the inherited lint baseline |
| Observer errors | Preserve the DEX-proven `ObservationDeck` exception/log-level behavior; do not remove it based on incomplete JADX output |
| Minimum API safety | `NewApi` lint is fatal for `:app` and `:plugin-api` (CI step before the debug build), because one call newer than minSdk 23 crashed Android 6 at launch. Desugaring does not rewrite `CompletableFuture`, so plugin startup uses the `streamsupport-cfuture` backport; `java.time` and streams are desugared and fine |
| Custom themes | Runtime `ResourcesLoader` overlay (API 30+, no hooks): a generated resource table replaces palette colors and a placeholder overlay style that every themed context applies. Format is Aliucord theme JSON plus `attrs`/`microcord`; Aliucord's by-value color swaps are replayed through a table generated from the reference. Icon tints, fonts and sounds are table entries served by the loader's `AssetsProvider`; the background image is baked once and shown per Themer's transparency modes. Android 6-10 keep the built-in themes. Discord's Nitro client themes (23 presets, and custom themes synced from other clients) are generated into the lowest layer; anyone can apply one, and it syncs only for Nitro; see [docs/theming.md](docs/theming.md) |
| Report flow | The modern report menu is parsed leniently: element types newer than 126.21 (free text, dropdowns, radio groups) are skipped, not rendered. The post-report Block button uses the standard fit button size instead of the reference's 32dp, by user request |
| Guild header | RN's guild actions row (search, invite, events) replaces the reference events row, and every community server gets RN's Browse Channels row (Channels & Roles once onboarding has prompts), by user request |
| Startup caches | The channels, guilds and roles Persister caches (the startup-critical, largest ones) bypass Kryo's reflective field serializer: `@CachedFormat` models get a field-by-field codec generated at compile time by the `:cache-codegen` KSP processor, approved by the user on 2026-11-13. Each file's header carries a generated layout hash, so a model change discards the cache and the gateway refills it at READY (the restore drops guild versions whose data was lost). Measured on a 10.5k-channel account: cache restore 175 ms → ~50 ms. kotlinx.serialization was prototyped and rejected, decoding channels about 2x slower than the hand-written equivalent |
| ConstraintLayout helpers | `DiscordViewInflater` swaps every inflated `<Barrier>`/`<Group>` for a subclass that resolves `constraint_referenced_ids` once per process; ConstraintLayout's own name lookup (reflection, then `getIdentifier`, repeated on every attach) cost ~30 ms of the first chat frame. Recovered layouts are unchanged |
| Network routing | By user request (2026-11-13): a proxy (`ClientProxy`, an app-wide `ProxySelector`; voice UDP, WebViews and DownloadManager are not covered) and alternative backends (`ClientBackend`: API, CDN, media, Gateway and web hosts, Spacebar discovery). The backend is fixed per process and can only be changed while signed out; each stored account records its backend, and switching to an account on another backend restarts onto it so a token never reaches another server. Endpoints must be https/wss |
| Tablet mode | By user request (2026-11-23): windows at least 720dp wide (tablets, WSA/desktop windows) dock the guild and channel list beside the chat like the desktop client, with a user panel (`HomeUserPanel`) at its foot in place of the bottom tab bar; Friends, Mentions and Settings open beside the list. The member list docks on the right, toggled by the members button and shown by default from 1100dp. Pushed screens, settings and mentions cap at 840dp and bottom sheets at 600dp, centred; chat media caps at 550dp and embed, file and app cards at 432dp, as on desktop. `OverlappingPanelsLayout.isDocked` gates it; narrower windows keep the reference's sliding panels. Checked on WSA |
| Mention search | `@name` autocomplete shows a loading row while its gateway member search is out, by user request; the reference shows nothing. The request's nonce is its guild id (126.21 and React Native send none), so only an autocomplete `GUILD_MEMBERS_CHUNK` clears the row; a 10 s timeout covers a lost reply |
| Reaction counts | `MESSAGE_UPDATE` never replaces a cached message's reactions (126.21 did): reaction events keep the live counts, and an update's snapshot can be older, which knocked a fast-rising count back. Matches RN `updateMessageRecord` and the web client: an update's list is used only when none is cached. Reaction taps, pins and edits from the message menu change the store's current copy, not the one last drawn |

Exact dependency versions belong in the version catalog, not in historical
installation logs. Reference-specific behavioral deviations remain documented
beside the implementation; investigate their evidence before changing them.

## Updater and Distribution

- Stable download: https://microcord.mantikafasi.dev/latest.apk.
- The worker resolves the latest published APK and returns an uncached redirect
  to its version-pinned URL. Latest-release metadata may be cached for 60 seconds.
- Each release manifest binds source identity, package/version, APK size and
  SHA-256. The app verifies downloaded bytes and package/signing identity before
  handing the APK to Android's installer.
- Changelogs compare the installed SHA with the release manifest SHA. Valid
  diverged histories are supported after rebases; patch-equivalent commits can
  reappear under new SHAs. Unknown bases remain unavailable rather than guessed.
- Automatic checks run on foreground entry, at most once every six hours for the
  same installed source build. Changing builds makes a fresh check eligible.
- Manual discoveries can queue an update banner without postponing automatic
  checks. Banners wait for Home/main Settings and are not cleared as ordinary
  message notifications. This is not background polling or an OS update alert.
- DownloadManager owns background downloads. Downloads and installation start
  only through the user's actions.
- Releases publish per-APK baseline profiles (`-api28`/`-api31.dm`). On API 28+
  the updater installs the matching SHA-256-verified `.dm` with the APK through a
  PackageInstaller session, so ART compiles at install (`reason=install-dm`,
  verified via adb on the A065); any profile failure falls back to ACTION_VIEW with
  the APK alone. The first update onto this build still uses the old APK-only path.
  `app/src/main/baseline-prof.txt` adds the warm-cache Kryo read path and other
  startup classes the fresh-login generator never records.

Endpoint contracts, deployment instructions and cache limits live in
[tools/update-worker/README.md](tools/update-worker/README.md).

## Open Work and Risks

1. **Runtime parity:** verify remaining store dependencies, screen actions and
   lifecycle behavior against the reference and controlled runtime observations.
   Do not carry obsolete missing-class lists forward as current facts.
2. **Messaging reliability:** exercise offline sends, reconnects, upload retries,
   optimistic replies, pagination and recycled media under poor connectivity.
3. **Voice and notifications:** complete background/cold-process, device-switch,
   reconnect and teardown checks on dedicated test hardware, including audible
   receive-only playback with denied microphone permission.
4. **Integrations:** project-owned OAuth/App Links and billing products remain
   separate from reconstructing the UI and transport. New Spotify account linking
   and unsupported captcha providers require their own confirmed integration work.
5. **UI coverage:** finish static view-binding migration and validate RTL, large
   fonts, tablet/landscape layouts, accessibility and dynamic profile palettes.
   Custom themes are checked on Android 16 only; icon tints, wallpapers, fonts
   and sounds still need a device pass, and Android 11-13 is unverified.
6. **Release checks:** reconcile the known channel-list MFA-row test expectation
   with the existing events separator before declaring that entire suite green.
   The broader voice batch also has eight `VoiceStoresTest` failures (store/cache
   initialization and ringing) and a fullscreen-menu expectation omitting the
   existing `ACTIVITIES` item; these checks are not green.
7. **Minimum Android version:** resolve the historical API 21 contract against the
   current API 23 build; do not silently claim support for devices the APK excludes.
8. **Backend drift:** use sanitized runtime traffic to resolve uncertain HTTP and
   Gateway behavior. Source presence alone is not proof that a route still works.

## Reference Evidence

| Source | Use |
| --- | --- |
| Controlled runtime observations | Actual client, backend and device behavior |
| DEX/smali, `javap`, Vineflower output | Exact signatures, instructions, declaration order and missing JADX bodies |
| Manifest, resources and payloads | UI structure, platform contracts and serialization |
| Kotlin metadata and callers | Nullability, names and corroboration |
| Decompiled JADX Java | Navigation aid; verify incomplete or suspicious bodies against stronger evidence |

The local reference locations and detailed interpretation rules are in
[AGENTS.md](AGENTS.md). A broken decompile is an unresolved evidence gap, not
permission to invent behavior. Enum ordinals come from bytecode, and apparent
constructor defaults must be checked against synthetic constructor masks.

## Reconstruction Campaign

Work in complete vertical slices: dependencies and state first, then UI and
verification. When contributors work concurrently:

- Assign exclusive file ownership and agree on cross-package API names.
- Use `scripts/build.sh` for every Gradle invocation and wait for its lock.
- Coordinate Git operations; never stage or overwrite another contributor's work.
- Defer cross-package cleanup to its owner and leave files self-consistent.

### Definition of done

A slice needs reference/runtime evidence, complete state and UI behavior, a
meaningful regression check and the relevant successful build checks. Loading,
empty, error, lifecycle and accessibility behavior are part of the feature.
List anything unverified explicitly; placeholders do not count as parity.

Handoffs should name the changed paths, behavior, checks and unresolved issues.
For remaining work, give the target path, reference source and next action.
Keep durable conclusions in the relevant section of this plan, not a session log.

## Verification

Run from the repository root; use Git Bash on Windows:

```bash
bash scripts/build.sh :app:assembleDebug
bash scripts/build.sh :app:testDebugUnitTest --tests 'com.discord.utilities.updates.AppUpdateTest'
bash scripts/build.sh :app:lintDebug
bash scripts/build.sh :app:assembleRelease :app:generateReleaseUpdateManifest
node --test tools/update-worker/worker.test.mjs
```

Use `--offline` only when the required dependencies are cached. Broader tests
and release checks are required before closing their corresponding phases, not
after every small edit.

Preserve the user's installed app and login. Never uninstall, clear app data or
run connected/Orchestrator tests on the daily-use A065 (`188b1209`). Use a
dedicated emulator/device for instrumentation. Device updates are in-place;
an explicitly approved downgrade must also retain data. Stop on signing/version
conflicts rather than falling back to uninstalling.

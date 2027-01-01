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
- `StoreChannels` shares one lazily combined channel/thread map per snapshot.
  Single-channel and message-thread observers use the indexes directly.
  `StoreGuildsChannelsTest` verifies reuse, thread updates and preview-guild
  cache exclusion. On A065, installed vs updated ARM64 release (five cold
  starts each, six chat swipes each), median Android launch time was 418 vs
  414 ms and janky frames were 13/569 vs 13/565. Median `channels.init`
  including cache waits was 2.6 vs 7.6 ms. No clear end-to-end gain in this
  sample. Both used `speed-profile` with different profile sources
  (`bg-dexopt` vs `install-dm`).
- Stores include their complete semantic state: caches, indexes, persistence,
  loading/error state and update sources, not just fields required by one screen.
- Models preserve types, nullability, constructor order, JSON names, enum wire
  values and Kotlin value semantics. Secret-bearing string output is redacted.
- SharedPreferences and Kryo-backed `Persister` retain settings and store data.
  Account-specific state must not leak across logout or account switching.
  A switch moves the leaving account's Persister files and account-owned preferences
  to `filesDir/accounts/<id>` and `account_<id>` prefs. Its READY restores the local-only
  keys (`StoreStream.ACCOUNT_LOCAL_KEYS`) and their stores' `restore()`. A cross-backend
  switch restores everything before the restart. Removing the account deletes both.
  `ClientSettings` default-scope keys (layouts, customisations) are device-wide, apart from
  muted users, per-user volumes, trusted domains and forum choices.

### Networking and startup

- Discord REST endpoints use `RestAPI.api` and `ClientMetadataInterceptor`.
  Do not restore the former legacy/RN client split.
- The Gateway uses typed dispatch payloads, Gson streaming, `zstd-stream`,
  identify/resume, sequence tracking, heartbeats and reconnect/backoff.
- Fast Connect opens one early socket and buffers events until store listeners
  are ready. `CLIENT_STATE_V2` versions support full/partial READY hydration.
- Cached authenticated UI opens before READY; known required actions still take
  precedence. Network work must not block first-frame rendering.
- A065 ARM64 release Perfetto traces put the in-app boot clock about 100–116 ms
  after Android launch. Across four comparable cold starts with eight holders
  and two attachment views, median route-to-first-display was 205 ms. Main
  thread inflation took 85 ms including 38 ms inside chat layout. Chat layout
  took 73–75 ms including 24 ms creating and 37 ms binding holders. A separate
  308 ms launch drew no rows in its first frame. Compare populated frames when
  testing deferred attachment controls, since initial display can precede chat.
- Captcha and MFA challenges use the shared transport/coordinator paths rather
  than separate implementations in every screen. Cancellation remains distinct
  from a transport failure.
- The public updater and Activity bearer-token authentication use separate
  transports where Discord account credentials must not be attached.

### UI and media

- Home reserves navigation bar padding and forwards the separate keyboard and
  navigation insets to the composer before consuming them. The default mode
  adds only the keyboard height above the bar. A focused composer closes the
  expression tray when the keyboard appears, including when the first tap only
  gives the field focus. A065 verified the first tap and button swaps in default
  mode (805 px for either surface) and zero spacer after Back. On Android 11+,
  smooth mode follows the Home tab and reconciles root insets between animations
  and on focus return. Recheck smooth mode, switching modes from Settings and
  automatic keyboard opening after a reaction.
- Modal fields are optional unless `required` is true. Nonempty fields enforce their
  minimums. A065 verified required-only submission, picking and clearing choices,
  attachment removal and readable checked/unchecked controls on a dark theme.
  Dynamic fields restore by custom ID because repeated layouts share Android IDs.
  A065 retained two distinct inputs and a checked box across landscape and portrait.
- The ordinary composer skips token scans and styling above 6,000 characters and
  restores text from drafts outside saved instance state. A065 restored a 20,224-character
  draft after backgrounding and relaunch without a crash.
- Home and forums share `StoreGuildsNsfw` consent. A065 verified the gate covers
  chat and declining returns to navigation. Loading after consent and the blocked
  account variant still need device coverage.
- Guild and thread member lists show role icons only before role headings, including
  sticky headings. Verify live role icons on device.
- Settings extends the profile header's surface behind the active presence card and
  uses the profile palette for its contents. A065 verified the themed YouTube Music
  card and action.
- Profile bubbles and status lines use bundled Twemoji.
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
| 13 | Billing and external integrations | IN PROGRESS | OAuth/App Links and remaining non-Play billing/provider surfaces (Google Play Billing removed) |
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
  and Server Insights rows stay hidden until those screens exist. Overview follows React Native's
  `GuildSettingsModalOverview`: grouped cards, a toolbar Save, and a Delete Server row for an owner
  with the required MFA level. Banner and splash rows require the `BANNER` and `INVITE_SPLASH` features.
  The PATCH carries only changed fields because echoing the guild is rejected. Unlike React Native,
  the screen keeps the icon editor for the welcome-card entry and asks before discarding edits.
  It omits the experiment-gated Summaries toggle. Members, member edit, Bans and Audit Log use
  React Native-styled layouts (round search, rounded card rows, danger cards, a role Filter sheet)
  that share ids with the legacy ones; behaviour, endpoints and confirmations are unchanged. Not yet
  ported: RN's batch role editing, unban action sheet, and per-action audit log rendering. AutoMod settings (a backport;
  126.21 has none) list, create, edit and delete rules over `auto-moderation/rules`, following the
  React Native client's types, limits and responses. A transport test covers the four routes. Rules
  reload when the list resumes; `AUTO_MODERATION_RULE_*` Gateway events are not stored yet.
  Roles (unless legacy UI) follow React Native's `modules/guild_settings/roles/native` in
  `widgets/servers/roles/`: the list (search from 10 roles, @everyone Default Permissions, Reorder
  mode with drag, accessibility moves, delete, and a Save that PATCHes only moved positions), the
  Display editor (name, colour or existing gradient, icon preview, hoist, mentionable; toolbar Save,
  save-or-discard on leave), grouped searchable permissions with RN's gating, and members with
  remove plus RN's bulk Add Members (`PATCH roles/{id}/members`, 30 max). `RolesSettingsTest` and
  `RolesTransportTest` cover it. Not ported: RN's create-role template modal (a blank role is
  created instead), Role Style/holographic picker, Links (role connections), permission templates
  and the onboarding-prompt notice.
  Moderation follows React Native's `GuildSettingsModalModeration` (draft, header Save, silent
  discard on leave, Community-disabled rows explained in place); Security takes its label,
  brand/destructive button and owner-2FA gate. The legacy UI flag keeps both 126.21 screens. Community,
  Server Tag, Official Messages, boosts and notifications are not restyled yet; RN mobile has no
  native onboarding/member-verification settings. AutoMod rule and response icons follow RN's;
  the quarantine and timeout glyphs are project-drawn equivalents, not RN's path data.
- Expression, invite and integration settings (unless legacy UI) follow React Native's
  `guild_settings` screens. Emoji rows sit in cards, one per pool. Static and animated emoji count
  slots separately. A tap renames inline, sanitized like RN. A long press or the overflow button
  opens Delete, Edit and Edit Roles. Upload errors appear in the header. Stickers fill slots by boost
  level (5/10/15/30, oldest first). A `MORE_STICKERS` server counts as level 3, with up to 120 slots.
  Tapping a sticker opens Update or Delete. Invites show as RN cards, with Share, Copy and Revoke in a
  sheet. Vanity URL and the Integrations landing page use RN-styled layouts that share ids with the
  legacy layouts. The modern Integrations page also has a "Bots and Apps" card. It lists `discord`
  integrations that have an `application` (JVM-tested). This follows the desktop client, because the
  RN bundles on hand have no such list. A tap opens the app's page (`widgets/servers/integrations`, after RN's
  screenshot and desktop's Manage page): added on/by, app-wide command permissions (@everyone, All
  Channels, roles, members and channels as allow/deny, saved on each change, with desktop's lockout
  check and 100 cap, plus an add sheet), the command list, the bot's managed role with its Permissions
  screen, the app's webhooks, and Remove App (`AppIntegrationRulesTest`, `AppIntegrationTransportTest`).
  Not ported: per-command permission screens (commands list without tap), the commands search, and
  webhook editing beyond the existing edit screen; save-on-change replaces desktop's save bar. Open: `premium_features.additional_emoji_slots` is not in the guild model (the boost
  tier stands in), and stickers have no `user` field, so only Manage Expressions can edit stickers.
  Not ported: RN's Linked Channels row, the Pause Invites incident sheet, and RN-styled webhook screens
  (`widgets/integrations`).
- Create Channel follows React Native's `CreateChannelModal` unless the legacy UI flag is on
  (`widget_create_channel_modern.xml`, rules in `CreateChannelRules`, JVM-tested): type rows in RN
  order with their gating (media: monetizable community; announcement: community; stage: community
  owner or Manage Channels+Roles, hidden while private), text-like names sanitized as typed, the
  private switch with its View/Connect hint, and an "Add members or roles" step whose overwrites deny
  @everyone View (+Connect for voice/category) and allow each pick plus a non-admin creator. Both UIs
  share the overwrite rules. Not ported: Duplicate Channel (the channel-actions caller passes no
  source id), the announcement profile-visibility note, media's help link, the employee-only media
  gate, and RN's stage-moderators step before creation (moderators are still added after it).
- Voice activity cards in the fullscreen grid, preview and participant sheet use the
  channel launch route. When an instance ID is available, the join checks it before and
  after the request. `READY` and `GUILD_CREATE` `activity_instances` hydrate into
  `StoreEmbeddedActivities`, and call surfaces render running activities immediately
  before application metadata arrives. Mock HTTP and store/VM tests cover successful,
  denied, replaced and already-running sessions. Verified on A065.
- `OverlayVoiceBubble` uses `OverlayVoiceBubbleBinding` and primes
  `asset_default_avatar_64dp` on creation so the floating voice bubble is visible
  immediately before anyone speaks while keeping `overlay_voice_bubble.xml`'s oval
  background for elevation and transparent avatars. Verified on A065.
- `VoiceEngineServiceController` closes the overlay on deselection independently of RTC
  timing and keeps it across channel switches. Overlay starts and stops run on the main
  thread. Queued starts promote before teardown, even on rapid leave/rejoin. Verify
  cross-device takeover and rapid rejoin on hardware.
- `UserProfileHeaderView` places the status beside the avatar per the requested Settings
  screenshot. Padding clears the bubble outline and the avatar barrier includes the status
  so long text wraps above the name. Settings opens the status sheet on tap. Local edits
  and PATCH replies refresh the profile and status sheet without a Gateway echo
  (`StoreStreamTest`). READY loads guild emoji before resolving the saved status
  (`StoreStreamWiringTest`, A065 cold start). Account settings own the current
  user's custom status, including clears. Older session and presence activities
  cannot restore a removed status or replace a newer one (`ReadyUserSocialStoresTest`).
  A065 verified that the profile bubble and status sheet both show the empty prompt
  after a clear.
- `StoreGuilds` persists emoji and sticker updates across partial READY. Omitted lists
  preserve the cache, explicit empty lists clear it. Memberless guilds retain emoji lookup
  and unrestricted picker entries until roles arrive. `STORE_CLIENT_DATA_STATE_V4`
  requests one full refresh to repair older caches.
- `WidgetTabsHost` makes the status bar transparent for the global banner. Each host
  forwards insets once and consumes them to prevent a second pass clearing Home padding.
  The banner reserves the top inset within its own wrapping layout. Docked tabs reserve
  the navigation inset because they have no bottom bar. Verify both on dedicated hardware.
- Withdrawing an application before joining uses DELETE and clears the request on success.
  Pending and rejected applications stay accessible in the sidebar. Drafts, joined guilds
  and stale guild metadata stay out. `JoinRequestWithdrawalTest` and `GuildListItemBuilderTest`
  cover retries, empty responses, late arrivals, reconnects and mixed folder contents.
  The live withdrawal sequence remains unverified.
- Oldest-first guild and channel searches advance `min_id` from the last server hit and
  retain the upper date bound. Both search stores stop when the page boundary repeats.
  `SearchPaginationTest` covers both time directions and cross-DM cursor exhaustion.
  The user confirmed that scrolling through oldest-first results works on A065.
- Guild Space messages (type 69) render weekly leaderboard starts, lead changes and winners,
  music and whiteboard notices in chat and reply previews. Participant IDs feed the existing
  guild member requester. Leaderboard subjects respect blocks and ignores. All nine English
  leaderboard templates match the cached Canary client for singular and plural scores.
  Guild Space opens on Discord web. Nitro referrals and group invites link to the original
  message for redemption. Local promotion rows use existing settings and boost screens.
  Chat also handles moderation outcomes, HD streaming, wallpaper, emoji, guild stream and
  legacy poll notices. Focused JVM tests cover Gateway parsing, the message cache, member
  requests, row selection, blocking and score formatting. The user confirmed the Guild Space
  notice renders on A065. Verify profile links, stream joins and web destinations on device.
- Forwarded text cards expose their snapshot text to message decorators using the destination
  message and channel IDs. Translate 1.2 uses the same snapshot for Translate Message and
  restores the formatted card on Show Original.
- Tap to Copy Code keeps the existing opt-in `feature_copy_inline_code` setting.
  Inline snippets copy the selected run. Fenced blocks copy the entire parsed
  source from any line in the box, without language labels or renderer padding.
  The user confirmed code-block copying on A065. Inline taps and unrevealed
  spoiler handling still need device verification.
- Emoji, sticker and GIF grids reflow to the measured pane width when tablet members toggle.
  GIFs retain their aspect ratio. Focused JVM tests cover narrow panes and column spacing.
  A visual check of narrow tablet layouts remains open.
- The attachment grid shows the video duration or the localized video label. The badge sits
  3dp from the bottom-end corner, with a leading play icon and white text on translucent
  black. Both badges use the same 10sp text size. Tapping selects and holding previews.
- Queued image previews offer Crop Image below Edit Image. Apply saves a separate
  static PNG in the same draft slot with the current spoiler setting. JVM tests
  cover source pixel bounds. Verify Apply, Cancel and draft restoration on device.
- Emoji search keeps one result per emoji ID across recent and category rows. The picker
  JVM tests cover Unicode 17 orca alongside same-named guild uploads.
- Bot profiles show Add App beside Message in place of Call. The shared installer looks up
  the public application by its profile ID or bot user ID. The full-screen chooser shows
  the advertised native install targets and lets the server picker open independently.
  Custom install links still use the advertised URL. The Android bundle confirms that
  OAuth authorization sends the selected guild, permissions, and integration type in the
  POST body. A live grant remains unverified.
- The Favorites server (a backport from React Native `modules/favorites`) stores its data in
  the preloaded settings proto's `favorites` field and reuses the proto store and writer. A star
  sits under Direct Messages in the guild rail while the server is enabled or open. Selecting it
  selects the pseudo-guild `373`, so a favorite opens without leaving Favorites. Its list puts
  uncategorized favorites first, then categories in their stored order, using nicknames. Channel
  and DM long-press menus add a favorite, and inside Favorites remove it (red, RN
  `isDestructive`) or set its nickname. Thread menus do the same. Threads are offered to
  everyone; RN shows them only to higher-privilege users. The header sheet offers Reorder Channels,
  Reorder Categories and Hide. The "+" sheet offers Add Channels (RN `AddFavoriteChannelModal`:
  pick up to 20, filtered like RN `useFavoritesChannelFilter`) and Create Category. A category's
  sheet offers Edit and Delete. RN mobile cannot reorder favorites; `WidgetFavoritesReorder`
  follows the web drag instead, writing `position` (from 1 within each section) and `parent_id`
  through the proto writer. Voice rows list occupants from every owning guild (RN
  `useVoiceStatesForChannelList`). With nothing selected, Favorites opens the first non-voice
  favorite (RN `getDefaultChannel`). The Feature Flags switch "Favorites Server" (default on) gates
  the pseudo-guild in the stores: off removes the rail entry, never keeps `373` selected, hides
  every entry point and blocks proto writes. Turning it on writes `guild_visible = true`, so it
  also undoes Hide. The `2026-01-favorites-server` experiment and the Nitro/freemium limit are not
  evaluated, so the only cap is RN's 200. The 126.21 `FAVORITED` override flag stays as "pin to
  top", because React Native never reads it. `FavoritesTest` covers parsing, ordering, pruning,
  parent reset, limits and the reorder math; `FavoritesGatingTest` covers the flag. Known gaps:
  - Like RN, voice channels always sort below text channels in their section, so dragging one
    above a text channel does not stick.
  - Stage speakers are not listed under favorited stages.
  - RN `subscribe` subscribes to a favorite's real guild; `StoreGuildSubscriptions` skips `373`
    entirely.
  - Adding a favorite re-enables a hidden server, as on web.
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
| Wire identity | Where 126.21 and RN differ on the wire, RN wins: reconnects close 4000 and reuse READY's `resume_gateway_url`, IDENTIFY sends `compress: false`, `client_app_state` active/background and `COLD_START`, nonces carry the current time (126.21's ~17-day offset dropped), the fingerprint comes from `GET /experiments`, `X-Installation-ID` is not consent-gated, the gateway sends `Origin: https://discord.com`, op 8 never mixes a query with user ids and sends an empty query only with limit 0, and the default locale follows RN's `getNormalizedLocale`. Op 9 still re-identifies immediately and 4010-4014 still reconnect, as RN does |
| REST identity | One default Discord client-metadata transport; endpoint-specific parallel RN clients are retired |
| Captcha | Shared bounded challenge handling; hCaptcha is supported, unsupported challenge providers fail explicitly |
| Activity OAuth | Explicit user authorization; bearer authentication must not receive the Discord account token or cookies |
| Native binaries | Compiled bridge preservation was approved where public artifacts could not satisfy the exact JNI contract; keep provenance and lifecycle checks |
| Firebase | Reuse of Discord's client-side FCM configuration was explicitly approved on 2026-08-11; Admin/service-account credentials are excluded |
| Giphy | The embedded API key is a public client key, confirmed by the user; retain it |
| External services | Missing project-owned OAuth or signing relationships must degrade safely; Samsung OAuth is out of scope; Google Play Billing (`com.android.billingclient`, `GooglePlayBillingManager`, `StoreGooglePlayPurchases`, `StoreGooglePlaySkuDetails`, `WidgetChoosePlan`) was completely removed by explicit user request (2026-12-08) since Manticord is not distributed via Google Play |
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
| Server sheet | The modern (non-legacy-UI) guild sheet follows RN `GuildActionSheet` groups and conditions (`widget_guild_profile_actions_modern.xml`, `WidgetGuildProfileSheetViewModel.modernRows`), but omits RN's round Boost/Invite/Notifications/Settings buttons by user request; to keep a notification entry, the Mute row follows RN's new-notification-system variant (mute opens the duration sheet). Not ported for lack of a project flow: Report Server, Linked Roles, Use Server Theme, Server Tag and the guild progress card |
| Startup caches | Startup-critical Persister caches bypass Kryo's reflective field serializer: `@CachedFormat` models (including nested `User`, `GuildRoleTags`/`GuildRoleColors`, `ThreadMetadata`/`ThreadMember`, `ForumTag`, `GuildWelcomeScreen`, `GuildIncidentsData`, `GuildTagProfile`, `NullSerializable<T>`, and message models `Message`/`MessageAttachment`/`MessageReaction`/`MessageEmbed`/`StickerPartial` — excluding `api.guildmember.GuildMember`, whose `user` Gson leaves null in `MESSAGE_CREATE`) use presence-bitmask compile-time codecs with raw 8-byte `Long`s generated by `:cache-codegen` (approved 2026-11-13), and large/hot map and set caches (`MOST_RECENT_ACKS_V3`, `MOST_RECENT_MESSAGE_IDS`, `STORE_CHANNEL_PERMISSIONS_BY_GUILD_V5`, `STORE_GUILD_PERMISSIONS_V5`, `STORE_GUILD_JOINED_AT_V6`, `STORE_USER_RELATIONSHIPS_V9`, `STORE_USER_RELATIONSHIP_SINCE_V1`, `STORE_SETTINGS_USER_GUILD_V6`, `STORE_MESSAGES_CACHE_V38`, `CACHE_KEY_OPEN_FOLDERS`, `STORE_GUILD_SELECTED_V5`, `STORE_EMOJI_AVAILABLE_V5`) use custom binary `@DefaultSerializer` codecs in `CachedMaps.kt`. Each file's header carries a layout hash/version so model changes cleanly discard and refill at READY, and `StoreClientDataState` binds `FAST_CONNECT_CACHE_KEY` to the current `@CachedFormat` layout signature so upgrades automatically request a full READY. `Guild.shortName` / `GeoRestrictedGuild.shortName` compute lazily instead of running 3 ICU regexes per guild during decode; `RestAPIBuilder` caches `Gson` and shares a base `OkHttpClient`, while `RestAPI.install` builds secondary clients lazily on first use. `Persister` schedules preloads on 2 weighted LPT threads (`PriorityBlockingQueue`) with single-read byte buffers, prioritizing `STORE_CHANNELS_V26`, `STORE_GUILDS_V35`, and `STORE_GUILD_ROLES_V7`; non-boot caches use `preload = false`; `StoreMessageAck` guards pre-restore `handleChannelSelected` from clobbering persisted acks; `StoreStream.handleAuthStateInternal` skips `WorkManager` logout cleanup on cold-start token restore; `experiments.init` runs after core caches so it has `0 ms` wait, and secondary stores run `250 ms` after `channelsSelected` resolves; `FastConnectBootstrap` retains bootstrap credentials and `CLIENT_STATE_V2` until `attach()`. Apples-to-apples on A065 (181-guild account, `speed-profile` / `install-dm` release APK): `Store graph created` `27–50 ms` → `16–25 ms`, `API transport configured` `24 ms` → `9–15 ms`, `STORE_CHANNELS_V26` `67–131 ms` (`1.53 MB`) → `12–39 ms` (`1.34 MB`), `STORE_GUILDS_V35` `82.6 ms` → `10.4–43.5 ms` (`382 KB`), `STORE_GUILD_ROLES_V7` `25–85 ms` (`438 KB`) → `2.8–12.2 ms` (`337 KB`), `MOST_RECENT_ACKS_V3` `2.8–3.0 ms` (main thread) → `0.65–2.4 ms` (bg), `experiments.init` wait `16.2 ms` → `0.000 ms`, `Local caches restored` `139–201 ms` → `66–103 ms`, `Opening application interface` `181–208 ms` (median `205 ms`) → `85–113 ms` |
| ConstraintLayout helpers | `DiscordViewInflater` swaps every inflated `<Barrier>`/`<Group>` for a subclass that resolves `constraint_referenced_ids` once per process; ConstraintLayout's own name lookup (reflection, then `getIdentifier`, repeated on every attach) cost ~30 ms of the first chat frame. Recovered layouts are unchanged |
| Network routing | By user request (2026-11-13): a proxy (`ClientProxy`, an app-wide `ProxySelector`; voice UDP, WebViews and DownloadManager are not covered) and alternative backends (`ClientBackend`: API, CDN, media, Gateway and web hosts, Spacebar discovery). The backend is fixed per process and can only be changed while signed out; each stored account records its backend, and switching to an account on another backend restarts onto it so a token never reaches another server. Endpoints must be https/wss |
| Tablet mode | By user request (2026-11-23): windows at least 720dp wide (tablets, WSA/desktop windows) dock the guild and channel list beside the chat like the desktop client, with a user panel (`HomeUserPanel`) at its foot in place of the bottom tab bar; Friends, Mentions and Settings open beside the list. The member list docks on the right, toggled by the members button and shown by default from 1100dp. Pushed screens, settings and mentions cap at 840dp and bottom sheets at 600dp, centred; chat media caps at 550dp and embed, file and app cards at 432dp, as on desktop. `OverlappingPanelsLayout.isDocked` gates it; narrower windows keep the reference's sliding panels. Checked on WSA |
| Mention search | `@name` autocomplete shows a loading row while its gateway member search is out, by user request; the reference shows nothing. The request's nonce is its guild id (126.21 and React Native send none), so only an autocomplete `GUILD_MEMBERS_CHUNK` clears the row; a 10 s timeout covers a lost reply |
| Reaction counts | `MESSAGE_UPDATE` never replaces a cached message's reactions (126.21 did): reaction events keep the live counts, and an update's snapshot can be older, which knocked a fast-rising count back. Matches RN `updateMessageRecord` and the web client: an update's list is used only when none is cached. Reaction taps, pins and edits from the message menu change the store's current copy, not the one last drawn |
| Unread landing | By user request (2026-12-10), as current Discord does: when the unread divider is older than the newest loaded page, the chat lands with that page's oldest message at the top, one row below the older-page loader, so the landing neither fetches history nor reaches the bottom (which would ack the channel and dismiss the new-messages bar). Until the list is touched, later updates keep that landing instead of sticking to the bottom; 126.21 landed about 30 rows above the newest message |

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
   receive-only playback with denied microphone permission. Pushes render in the
   `:fcm` process unless the main process is foreground (a backgrounded main
   process is frozen by Android's cached-app freezer while still "running"); both
   processes dedupe and reset their caches through the tray's latest message id.
   Real killed/frozen-process MESSAGE_CREATE delivery is still unverified on device.
   Channels created before the reference HIGH importance keep DEFAULT (no heads-up)
   until their ids change or the user raises them.
4. **Integrations:** project-owned OAuth/App Links remain separate from
   reconstructing the UI and transport (Google Play Billing was removed by user
   request). New Spotify account linking and unsupported captcha providers
   require their own confirmed integration work.
5. **UI coverage:** finish static view-binding migration and validate RTL, large
   fonts, tablet/landscape layouts, accessibility and dynamic profile palettes.
   Custom themes are checked on Android 16 only; icon tints, wallpapers, fonts
   and sounds still need a device pass, and Android 11-13 is unverified.
6. **Release checks:** reconcile the known channel-list MFA-row test expectation
   with the existing events separator before declaring that entire suite green.
   The broader voice batch still has eight known `VoiceStoresTest` failures
   (store/cache initialization and ringing). Fullscreen activity menu tests pass.
   Android test compilation is blocked by stale APIs in `EmbeddedActivityWebViewSmokeTest`,
   `NativeEngineLifecycleTest`, `SendUtilsCommandAttachmentTest`,
   `PrivateChannelNameplateViewTest` and `ProfileThemeLayoutTest`.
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

# src/mobile — the veyq app

One app for every application ([ADR 0122](../../docs/decisions/0122-one-app-holds-every-application-the-drawer-chooses-the-bar-belongs-to-it.md)),
a Kotlin Multiplatform base under each platform's own UI ([ADR 0123](../../docs/decisions/0123-the-apps-share-a-kotlin-multiplatform-core-under-native-ui.md)).
A Gradle build of its own, run through its own wrapper.

- **The core's modules** ([ADR 0156](../../docs/decisions/0156-the-kotlin-core-is-split-into-a-platform-module-and-one-module-per-application.md)):
  `core/` the platform, `apps/<application>/` (`:apps:memories`, `:apps:depot`, `:apps:expenses`) each application's
  packages below, `composition/` the one module that names every application — it installs each one's part
  (`<Application>Kinds`, its kept reads, its `Notices`, `AppleSessions`, `AppleAudio` and `GuestAccess` extensions) into
  the platform's registry `AppKinds` (`AppComposition.install()`, called by every client's start path: Android's
  `VeyqApplication`, Apple's `AppModel`, the bridge's `Bridge`) — `AppComposition.kt` its one main file
  (`validate_mobile_module_graph.py` rule (f)) — and is what the Apple framework (`VeyqCore`), the bridge, Android and
  `@veyq/core-js` are built from — and `testing/` the shared test support. The shell's model is the platform's
  (`navigation/ShellModel`); an application's pages over it (a gallery, a file page, the uploads) are extensions in its
  module (`memories/ShellPages.kt`, `depot/ShellPages.kt`), which Swift calls as a category's methods and Kotlin imports
  (`import me.raddatz.veyq.mobile.memories.galleryModel`); what they read of the shell is `@PlatformApi`. The drop and
  *Add here* reach a page through `navigation/PageIntake` (Memories' gallery and bucket) and a level through
  `blob/LevelUploads` (Depot's uploads); a kind copied by its open model through `navigation/OpenCopy` (the Pot). The targets, hierarchy, opt-ins,
  shared dependencies and the generated client are one convention in `build.gradle.kts`. An application reaches what the
  platform keeps `internal` from the clients only behind `@PlatformApi`, opted into by the core's modules alone and hidden
  from Objective-C; `scripts/validate_mobile_module_graph.py` holds the direction. A test of one application runs in its
  module over `TestApplications.install(<its part>)` and the played server's platform half (`:testing`'s `PlayedTenant`,
  `PlayedUploads`), one across applications or of the composition in `composition/`; a composition test naming one
  application alone is red in the guard's rule (g) unless listed with why it stays.
- `core/` — the shared base: the v1 suite (`crypto/`), the generated API client (`build/generated/openapi`, from
  `contracts/api`, never edited), the session (`session/`), the navigation model (`navigation/`), the search (`search/`: ported rule by rule from the web's `core/search`, which draws it from the core since ADR 0155, and held to `contracts/platform/search/v1-vectors.json`, [ADR 0146](../../docs/decisions/0146-the-apps-search-with-the-cores-port-of-the-webs-search-both-answer-to-one-set-of-vectors.md); it names no application — `scripts/validate_mobile_search_names_no_application.py` —, each application's part reaches it through `AppKinds.search`), the music player (`audio/`, ADR 0142 decisions 1–3 and 13: the order, the fades, `MusicPlayer` with its interruption, and the two ports each platform implements — `Deck` and `SystemControls`: Android's `MusicPlayback.kt` — `MediaDeck`, `AndroidMusicControls` with its `MusicService` —, Apple's through `appleMain`'s `AppleAudio` — `MusicPlayback.swift`; carried over the bridge as host requests for Linux's `music_host` and Windows' decks with SMTC), a photo's and a video's metadata read from their bytes (`media/`),
  the uploads under way that a phone holds its process for, `blob/UploadsUnderway` (Android's `UploadWork.kt`, Apple's
  `ContinuedWork.swift` beside the pins' `OfflineFetching`; ADR 0145 decision 1),
  what another app shares or a drop hands in, `navigation/ShareInbox` (the files as `UploadSource`s waiting in the pick
  mode, taken into a kind's editor or queued, each handed back through its `release` once nothing reads it) under each
  kind's `navigation/ShareAnswer`, which core asks `AppKinds.share` for and never writes (Expenses' `PotShare.answer`,
  Memories' `memories/MemoryShare`, Depot's `depot/FolderShare` for a folder and a space's top; ADR 0138 decision 2), and
  where *Add here* and a drop onto a level go, `navigation/AddHere` (the open page that takes files, `PageIntake`, or the level shown, asked through
  `ShellModel.addHere` and `dropLevel`, so no app branches on kinds); the platforms read the files — Android's
  `ShareIn.kt` and `ShareDrop.kt`, Apple's `IncomingFiles.swift` and the extension's handoff `ShareHandoff.swift` —,
  files on the device by the path a platform's dialog gave (`blob/FileSink`, `blob/FileSource`, `nativeMain`: the
  core opens, writes and reads them, and removes a download that did not finish; the one call that differs is
  `blob/Files.kt`'s, `posixMain` for Apple and Linux, `mingwMain` for Windows; [ADR 0137](../../docs/decisions/0137-the-bridge-carries-shown-bytes-beside-the-json-ranges-through-a-reader-and-files-by-path.md) decision 3), when the members'
  pictures are read (`session/AvatarsModel`, held as `TenantSession.pictures`: synced when the tenant opens and when
  `peopleRead` gets a different set — a person's refresh, `ShellModel.refresh(people = true)`, reads the members anew —, its
  `held` round moving with each sync that changed them; every app watches it), and each
  application's own package (`expenses/`: the web's Expenses domain, a Pot's session and what its views show; `depot/`: Depot's files, each one
  core attachment, and a file's page as a screen model, `FileModel`: what it shows decided by the bytes, an image, a text
  and a PDF held in memory, a medium read through a `RangeReader`, never a decrypted file written to show one; its "Save a
  copy", `FileSave` (written a frame at a time where the person chose, its progress, cancelled with nothing left); the header's
  file actions and the opened file's rights, `FileRights`; the uploads as the shell shows them, `DepotUploads` (files and a
  folder into a level, a replace expected over the content shown when it was chosen, each item's settle and its replace
  offer said once, the tray's acknowledge on the model's clock), a walk's rule `FolderUpload.keeps`, a drop box's page
  `DropBoxPage` (read anew on each revision of the shell's lists, a folder's delete only after asking) and the top level's
  "Add files only" `ShareSheet.topLevel`; `memories/`: a Memory's gallery, each medium under the key its origin
  fixes; a Memory's or a chapter's page as a screen model, `GalleryModel`: its rows, chapters and rights, when it reads
  anew — the lists' revision, an own upload into this node, the live poll's moved revision —, the trash with its Undo
  (which waits for its trash) and a guest's purge, and the justified grid's frames, `MediaGridLayout`; a Memory's
  media trash, `MediaTrash` (ADR 0163: the trashed listing newest deleted first, the selection, Restore and a confirmed
  Delete forever, every refusal named and the trash read anew; a Pot's is Expenses' `PotTrash` over
  `PotView.deletedEntries`; both opened by the header's `HeaderAction.TRASH` and drawn by Android's `MediaTrashSheet.kt`
  and `PotTrashSheet.kt`, Apple's `MediaTrashSheet.swift` and `PotTrashSheet.swift`, Linux's `media_trash.rs` and
  `pot_trash.rs`, Windows' `MediaTrashDialog` and `PotTrashDialog`); its `Lightbox`: the
  page by medium id, a video's `RangeReader` closed by the model when the page goes, the details, the save, the
  slideshow on the model's clock; the web's rights ported fail-closed, `MemoryRights`; New Memory and Add chapter,
  `MemoryCreate` (*Determine location automatically* arming a pending `auto` place at birth, uc.memory.place A1); the uploads' settle and
  each picked file handed back once the queue is done with it, `MediaUploads`, and what it sends into a node as the grid's
  placeholder tiles, `MediaUploads.tiles` → `UploadTile` → `GalleryModel.State.uploading`, laid out first by
  `GalleryModel.layout(rows, uploading, width)` (ADR 0145 decision 3);
  the tier spec, `MediaUpload`'s; ADR 0161's Consequences; its music, `memories/music/` (ADR 0142 decisions 4–12): a node's tracks listed and numbered once and its queue, `MusicQueue`; their facts, `AudioFacts` (a WAV's trim from its PCM, `Wav`; a decoded format's from its two ends as the platform decodes them, `MusicUpload.Measure.ends`, each a WAV `PcmWav` wraps; an ADTS file's length counted, `Frames`); a picked file checked and uploaded, `MusicUpload`; a rename of the raw listed tier, `TrackLabel`; the Music view, `MusicModel` over the gallery, whose header plays and stops the music and whose lightbox's video interrupts it; a medium's ITEM report, `MediumReport` — drawn for a track by every app's Music view; a photo's or a video's offered by the gallery and its lightbox, `GalleryModel.reportSheet`, ADR 0149 decision 6); a Memory's and a chapter's part of a node's re-key, `MemoryRekey` (ADR 0149 decision 2: the banner's wraps moved in the meta core's `NodeRekey.RekeyContext.meta` hands it before sealing, every medium's sealed tiers live and trashed, the bucket names but a contributor's primary); its part in a download and a copy, `MemoryExport` (the web's content of `contracts/export/memories/content.schema.json`, names only for a member) and `MemoryCopy` (each original and tier read by frame and uploaded as it is, the listed tier verbatim, nothing decoded; the cover and the banner as their own blobs; ADR 0149 decision 3); its item marks, `ItemMarks` (every member's sealed set, the count and the caller's own by its self-tag, a toggle refused before the own set was read; the open and seal `ItemMarksRotation` shares), the gallery's filter, `GalleryFilter` (the marks' mode, a day chip and core search's year, place and kind chips, the name's text; one predicate, `GalleryModel.State.shown`, the grid's and the lightbox's; the viewer's day from the platform's `GalleryFilter.Calendar`), the contributions, `Buckets` and the Contributions view `Contributions` (a guest named from its bucket's seal, `MediaDetails.uploaders`; whether the view is offered: `Contributions.OFFERED`, pending the owner) — the marks and the buckets kept reads (`KeptRead.ITEM_FAVORITES`, `NODE_BUCKETS`; ADR 0149 decisions 4–6), which
  uses core's session and is never used by it; an application's spec is generated into `api.<application>`. **Built**
  ([ADR 0143](../../docs/decisions/0143-the-apps-draw-a-memorys-places-and-maps-mapkit-on-apple-the-cores-raster-map-elsewhere-one-consent-per-device.md)): the map services in core's `map/` (the consent per device, the tile
  fetch, its memory cache and its sealed shelf in the offline store's automatic tier (`TileShelf`, inbox #939), the geocoder, the viewport, clustering), a Memory's date and place in `memories/place/`
  and its GPX tracks in `memories/tracks/`. Apple draws them with MapKit (decision 1): `MapViews.swift` (the gate that
  mounts a `Map` only while `MapServices.state` is `Shown`, the consent's offer naming Apple Maps, Settings' Map
  services), `MemoryPlaces.swift` (the facts line and the two editors, the bar's Map tab, a photo's map) and
  `MemoryMapView.swift` (the Map view's tracks), over `AppModel`'s map services; `AppleMemories.saveTrack` and `watchPlace` adapt what Swift cannot call. Android draws
  the core's raster map in Compose (decision 1, no map library): `MapView.kt` (`RasterMap` — the tiles the core's tile view
  hands, drawn from the floor level scaled, a pan, a pinch and a double tap reported back as a `Viewport`; `MapPlace`, the
  consent's offer or the reason no map stands; the attribution and *Turn map services off* along every map's edge),
  `MemoriesMapTab.kt` (the bar's Map tab), `MemoryPlaces.kt` (the facts line, the date and place editors, a photo's map)
  and `MemoryMapView.kt` (the Map view's tracks), over `AppModel.maps`; Settings' Map services in `SettingsScreen.kt`.
  A tile is decoded in memory only (at most 96 kept for drawing) and the core's tile view decides which may be asked. A
  debug build logs every request to an outside host to logcat `veyq-net` (`src/debug/…/DevNetLog.kt`: the `User-Agent` sent,
  and whether a `Referer`, a cookie or an `Authorization` went), the request log of a map pass; a release build has none.
  Linux's and Windows' debug builds log the same line through the bridge (`Config.netLog`, `NetLog.kt`'s Ktor plugin on
  every client, `Net.Log` told to the host): Linux's stderr and Windows' `log.txt`, as `veyq-net …` (inbox #947).
  **Built** ([ADR 0144](../../docs/decisions/0144-the-apps-curate-a-memorys-participants-a-persons-profile-a-mediums-capture-time-and-the-banner-the-webs-rules-in-the-core.md)): a Memory's participants in
  `memories/Participants.kt` (the web's normalizing, cap and merge, written through `NodeMetaWrite` with the merge as its
  edit; *I was there* sealed at birth by `MemoryCreate`), a medium's corrected capture time in `memories/CaptureTime.kt`
  over `memories/ListedTierWrite.kt` (the raw listed-tier read-modify-write `TrackLabel`, `PhotoPlace` and `CaptureTime`
  share), the banner in `memories/banner/` — `Banner.kt` (its shape, read and sealed as the web's; `BannerFrame`: 16:9
  above a 720-unit column, 1:1 at or below, at most 60 % of the viewport, the 32 px surround), `BannerWrite.kt` (the pick
  refused before a byte is read where it must be, the write through the generated `MemoryBannerApi`, a stale revision
  re-sent with the same uploads), `StoredMatch.kt` (the equal-file match: an image banner shares a medium's PREVIEW, a
  video banner its ORIGINAL and PREVIEW, a gallery upload the video banner's object) over core's first shared row
  `blob/SharedBlob.kt`, `BannerEditor.kt` (the dialog's model); a pin keeps a banner's blobs through `PinKinds.named`
  (the pin's record names them, `Pin.named`) — and a person's profile: core's frame `navigation/PersonProfile.kt` on
  `Shell.person` (opened over what was on screen, back returning there; `personSections` from the registry's
  `personSection`), Memories' section in `memories/people/` — `ParticipantIndex.kt` (over `TenantSession.trees()`, never
  the personal scope, held in memory only through `TenantSession.fromTree`, dropped by `forgetTree()` and `close()`) and
  `PersonMemories.kt` (the rows newest first, List | Tiles | Map, the account's one view choice). The view mode and the tiles (ADR 0149 decision 8): core's `navigation/ViewMode.kt` — `ViewMode` (`FIRST`, pending the owner), `ViewModes` (one choice per account on the device, `view-mode:<accountId>`; `ShellModel.levelView`/`chooseView`), `TileGrid` (at least `MIN_COLUMNS` square covers, `MIN_TILE` and `GAP`), held by `ViewModeTest`; drawn by Android's `LevelTiles.kt`, Apple's `LevelTiles.swift`, Linux's `tiles.rs` and Windows' `LevelTiles.cs`. The rest of Memories (ADR 0149, built 2026-11-19): a Memory's and a chapter's re-key, `memories/MemoryRekey.kt` (handed the opened node meta by `RekeyContext` before `NodeRekey` seals it); their download and copy, `MemoryExport.kt` and `MemoryCopy.kt` (registered in `AppKinds.exports`/`copies`; the copy's banner through `BannerWrite`); the item marks, `ItemMarks.kt` (the open and seal `ItemMarksRotation` now uses); the filter, `GalleryFilter.kt` over `search/Query.kt`'s chips, its day in the platform's `GalleryFilter.Calendar`; the buckets, `Buckets.kt` (the caller's own root by `user:<self>`, inbox #991), and the Contributions view, `Contributions.kt` (offering only what the server takes: `createsSub`, `renames`, `moveTargets`; its lightbox over the bucket's media, `GalleryModel.lightboxOver`); a medium's report, `MediumReport` for every medium; the marks and buckets kept reads (`KeptRead`). The owner's answers (2026-11-19: behaviour the web's, the look the platform's) sit in `TileGrid.MIN_COLUMNS` (2, the platform's album grid), `ViewMode.FIRST` (Tiles, the web's default), `Contributions.OFFERED` (true, as the web) and the word `node_view_tiles`. Android draws them in `GalleryFilterBar.kt`, `MemoryContributions.kt` and `LevelTiles.kt`; Apple in `GalleryFilterViews.swift`, `ContributionsView.swift` and `LevelTiles.swift`. Android draws them in `MemoryCuration.kt` (the people line, its
  list and bottom-sheet picker, the banner with its surround and `ReaderPlayer`, its full-screen dialog, the trash's
  question, the capture-time editor; a banner's decoding `MediaDerive.bannerImage`/`bannerPoster`) and `PersonScreen.kt`;
  Apple in `MemoryCuration.swift` and `PersonScreen.swift`, `appleMain`'s `AppleMemories` adapting what Swift cannot call
  (`watch`, `bannerPictures`, `bannerPick`/`bannerSave`, `loadPerson`). A host calls `TenantSession.close()` where its
  tenant closes: the bridge's `closeTenant`, the phones' tenant switch, any gate but Signed, and a sign-out.
- **The account's own flows** ([ADR 0148](../../docs/decisions/0148-the-apps-account-the-webs-flows-ported-into-the-core-the-kit-written-by-the-core-into-the-file-the-person-chose.md), built 2026-11-19): each a port of the web's, every byte it signs, seals or
  derives held to the vectors before a flow uses it (`crypto/AccountProofs`: the Secret-Key proof key, its four
  statements, the attestations, the stage digest; `crypto/Verifications`). The rename of any named device,
  `AccountSettings.renameFamily`. One's profile, `session/ProfileModel` (over `TenantProfileDoor`; a `409 stale_epoch`
  re-opens the scope by `VeyqAccount.reopenScope` and seals once more; the tenant key zeroed at close), its picture
  encoded behind `media/WebpEncoder` (`LibwebpEncoder` on every native target from `core/webp/build_libwebp.py`;
  Android's host `AndroidWebpEncoder`). The safety number, `trust/SafetyNumbers` (digits, chain code, `veyqid:2`),
  and a person's state and `verify`, `session/PersonTrust` with `VerificationCount`. The credential flows over one
  `CredentialDoor` (`AccountCredentialDoor`; `VeyqAccount.passwordChange()`, `addressChange()`, `erasure()`):
  `session/ColdCredential` (the floor proof), `PasswordChange` (the saved key's record forgotten after, the store kept:
  `forgetSavedKeyKeepStore`), `AddressChange` (sent through the tenant's origin; a sign-in with a new address
  re-addresses the record, `readdress`), `AccountErasure` (the device forgets an erased account, `forgetErased`); a recovery's finish, `RecoveryFinish` (the mailed link pasted into *Open a link* or shared as text, `ReceivedLink.recoveryOf`; the bridge's `Recovery.*`, `Watched.Recovery`; Android `RecoveryScreen.kt`, Apple `RecoveryView.swift`, Linux `account_flows::recovery`, Windows `RecoveryView.cs`; `RecoveryFinishTest`, live `LiveRecoveryTest`). *Start a list over* (ADR 0028 decision 7): `session/TrustReset` over `PinStore.startOver` and `DeviceRegisterStore.startOver` (`TrustMarks.setPins`/`setRegister`, the one door that lowers a mark), Settings' `TRUST_RESET` section while `VeyqAccount.trustRefused`; the bridge's `TrustReset.*`; Android `TrustResetScreen.kt`, Apple `TrustResetView.swift`, Linux `trust_reset.rs`, Windows `TrustResetDialog.cs`; `TrustResetTest`, `GrantTrustTest`. *Finish your profile* (ADR 0084 decision 7): `ShellModel.finishProfile` over `ProfileModel.unfinished` (`ShellShown.finishProfile`, `Shell.FinishProfileDismiss`), beside the kit notice; live `LiveFinishProfileTest`. The
  Emergency Kit: `account/KitWriter` (one A4 page, the standard 14 fonts, no date in the Info dictionary, so the bytes
  are deterministic; its words `KitWords` over the generated `CoreText`, the keys words.json marks `"core_text": true`)
  and `account/KitStep` (written straight into the path the platform's save dialog gave, `KitFile`; "saved" only after a
  write; Android writes into `CreateDocument`'s stream by `KitStep.saveInto`; Apple's `appleMain` `AppleAccount`). The
  rotation, `session/rotation/`: `AccountRotation` (`rotateKeys` ported, `resumeCommitted`), `KeyRotation` (the web's
  order as one model; a holder of the moderation key stages it re-sealed, `session/ModerationKeyStage`, and the last
  holder's erasure hands it to the Server Owner, `ModerationGrants.sealForServerOwner`, #965), `ScopeRotation` and `FinishRotation` (`commitRotation`, run at
  every unlock and every 45 s by `RotationFinisher`), the task queue's jobs (`session/tasks/TaskQueue`: the web's
  grant-delivery and scope-rotation workers, run while a tenant is open — started by `AccountDoor.opened`, stopped by
  `TenantSession.close()` —, never in an OS-scheduled run; `TaskPassTest`, `TaskTagsTest`, live `LiveTaskQueueTest` in
  `:composition`), `VeyqAccount.swapKeys` (the keys replaced in place, the offline
  store wiped and opened anew), Memories' item marks through `AppKinds.masterKeyRotated`
  (`memories/ItemMarksRotation`). The bridge carries each as a model with an id, typed secrets inbound only
  (`SecretFreeSchemaTest`'s `typedIn`), the kit's save as `Kit.Save` by path; `closeTenant` drops every flow. The
  platforms: Android `AccountFlows.kt`, `AccountSecretFlows.kt`, `SafetyNumber.kt`; Apple `AccountFlows.swift`; Linux
  `account_flows.rs`, `profile_edit.rs`, `safety.rs`; Windows `AccountFlows.cs`, `ProfileFlow.cs`, `ProfilePicture.cs`,
  `SafetyNumber.cs`.
- **The flows' Secret Key and the breached-password check** ([ADR 0151](../../docs/decisions/0151-the-apps-account-rest-the-sign-ins-secret-key-control-in-every-flow-that-asks-for-the-key-and-the-breached-password-check-straight-from-the-device.md), built 2026-11-19):
  `account/KeyIntake` is the sign-in's key control as a model — `typed(text)` (a `veyqkit:` token first, then a bare
  key: the web's paste swap), `problem(text)` (the field's typo line as typed, `SecretKeyProblem`; the bridge's
  `SecretKey.Check`, inbox #1058), `read` (a kit file, `KitImport`), `scan`, `take`, `clear`, `spent`; the screen sees only
  `IntakeState`/`HeldKit` (the kit's address and server, the other-account and other-server notices), never the key.
  `SessionModel` holds one, and so does each of `PasswordChange`, `AddressChange` (request and kit step share it) and
  `KeyRotation`'s gate: their actions take the field's text (empty while a kit is held), the key a copy the call zeroes,
  the held key zeroed after a successful call, at `clear` and at the flow's close. `account/BreachCheck` is the web's
  `useBreachCheck` + `pwned.ts` (`BreachState`/`BreachKind`; `check` on leaving the field, `edited` on every edit,
  `useAnyway`; `proceed()` decides, and the core refuses a submit it does not pass), over `account/Sha1` (no
  dependency, no suite primitive) and `session/OutsideHttp` — the core's one door to a third party (the map's former
  `MapHttp`): https only, no bearer, no cookie, no `Referer`, the app's `User-Agent` naming the instance. The address is
  `getSetupStatus`' `core.breached-password` `serviceUrl`, read when a flow opens; none, no check. The bridge: `Kit.Read(flow,
  path)`, `Kit.Clear(flow)`, `ScanKind.FLOW_KIT` (`Scan.Open`'s `link` the flow), `PasswordChange.`/`KeyRotation.Check`,
  `.Edited`, `.UseAnyway`; the updates carry `kit` and `breach`. The platforms: Android `AccountSecretFlows.kt`
  (`FlowKeyField`, `NewPasswordField`); Apple `AccountFlows.swift` (`FlowKeySection`, `NewPasswordRows`; the scan over
  appleMain's `AppleKit.scan(intake:timing:)`); Linux `account_flows.rs` (`KeyControl`, `NewPassword`); Windows
  `AccountFlows.cs` (`FlowKeyControl`, `NewPasswordField`).
- **A received link** ([ADR 0150](../../docs/decisions/0150-a-received-link-opens-in-the-app-as-its-guest-the-share-pages-rules-in-the-core-a-kept-link-a-bookmark-the-app-opened-by-a-veyq-link-that-carries-nothing.md), built 2026-11-19): the web's share page in core's `sharing/` —
  `ReceivedLink` (the web's parse — the web draws it, ADR 0155 § The share links' slice —, held to
  `contracts/platform/share-links/cases.v1.json` by `ShareLinkVectorsTest`, the package's `sharing.test.ts` and the web's
  `bookmarkLink.test.ts`), `LinkDays` (a link's last end day, counted from its creation, for `LinkForm` and the web's
  pickers), `ShareInstance` (the link instance's `/api/setup`; `embedding` is the web page's answer over the same reading), `ShareGates` (password, terms, note,
  content, the naming), `GuestTree`, `GuestView` and `GuestAccess` (the link's reads, writes and own upload queue),
  `GuestMove` (a READ_WRITE guest's move within the link's folders through the member's `MoveSheet`, its top the link's
  root; a guest level's row menu, Select and selection, `GuestLevel.move`),
  `GuestReport`, the `GuestSessions` port; *Open a link* and the screen above the shell, `OpenLink` and `GuestScreen` (a member's own web link handed to the shell, `OpenLink.openPlace`); a place from outside and the reopen, `navigation/Place.kt` (`PlaceLink`'s allow-list, `RoutePath`'s port of the web's slug paths, `KeptPlace` sealed in the account's store as kind `place` — the drawer's Recent beside it as kind `recent`, the account's own (`VeyqAccount.recentUses`, ADR 0122 decision 6; `RecentTest`) —, `ShellModel.arrive`; ADR 0150 § O5–O6; `PlaceLinkTest`, `ReopenTest`)
  (*Keep* where a tenant is open, *Back* that asks at the root); a kept link's meta, dialog and page, `BookmarkMeta`,
  `BookmarkCreate`, `BookmarkPage` (listed and opened through `Shell.bookmark`). Each kind's guest door is its
  application's, through `AppKinds.guestDoor`: core's `GuestLevel`, Depot's `DepotGuest`, Memories' `MemoriesGuest`,
  Expenses' `PotGuest` over `PotDoor` (the Pot's session reads and writes through a door, the member's
  `TenantPotDoor`). The bridge: `Received.*`, `Bookmark.*`, `Shell.OpenBookmark` (`ReceivedBridgeTest`: no update holds
  the link or its key). The platforms: Android `GuestLinks.kt`, `GuestScreens.kt`, `BookmarkScreen.kt`; Apple
  `GuestLinks.swift`, `BookmarkScreen.swift`, `appleMain`'s `sharing/AppleSharing.kt`; Linux `received.rs`,
  `bookmark_page.rs`, `bookmark_create.rs`; Windows `ReceivedView.cs`, `ReceivedText.cs`, `BookmarkPage.cs`,
  `BookmarkCreateDialog.cs`. The guest's session stores: § Nothing on disk the app did not choose.
- **The device trust** ([ADR 0123](../../docs/decisions/0123-the-apps-share-a-kotlin-multiplatform-core-under-native-ui.md)
  decision 8; what each store guarantees is security-model § What a trusted device rests on): the flows are core's
  (`session/Account.kt`, `SessionModel.kt`: every sign-in enrols the password trust, `Gate.Signed.offer` offers staying
  signed in at each level the store has, `stay(level)`, `notNow()`, Manage's `stay(account, level)` and
  `trustWithPassword`), over the `DeviceKeys` interface (`session/DeviceTrust.kt`; `StaySignedIn` is a level, `PRESENCE`
  or `LOGIN`, and `DeviceKeys.staySignedIn` the set a store offers; a TV's store offers `LOGIN` alone, bound to nothing
  but the device — staying signed in without a PIN, offered beside the PIN (`Offer.levels`) after a warning, its record
  opened at the picker's `pick` without a PIN, ADR 0160 § Staying signed in without a PIN). The stores: Android `KeystoreDeviceKeys`, Apple
  `AppleDeviceKeys` (`appleMain`) over `KeychainStore.swift`, Windows `WindowsDeviceKeys` (`mingwMain`, the cinterop
  `core/wincred/`: DPAPI and the Passport key storage provider), Linux `LinuxDeviceKeys` (`linuxMain`, the cinterop
  `core/secret/`: libsecret `dlopen`ed, never linked). `DeviceKeysContract` (`:testing`) is what every store meets,
  read only through the interface: a new store gets a subclass of it, run on its platform. `SoftwareDeviceKeys`
  (`:testing`, `testing/src/commonMain`, a dependency of every core module's tests and `:bridge`'s `jvmTest`) is the test store; its
  `prompts`/`authenticates` counters are the flows' tests' extras, not the contract.
- **Device linking** (ADR 0059): `session/DeviceLink` is one ceremony in one of its four roles (trusted or new, showing
  or scanning), over `crypto/Pairing`; its code reaches a UI only as a picture (`matrix`, `png`) and its scan is its
  own `QrScan`. The new device's tail is the sign-in's (`SessionModel.scanFromTrusted`/`showForSignIn`,
  `VeyqAccount.linked`): the handed token spent once at `/api/token/refresh` in the body, never adoption, and no trust
  enrolled but the offer's DEVICE_KEY levels (`Offer.linked`). `DeviceLinkTest` plays the relay (`PlayedServer`, in
  `:testing`, so `:bridge`'s `LinkDispatchTest` plays the same one).
- `android/` — the Android app (Compose). `devlogin.py` signs a debug build on a running emulator in as the seeded dev
  principal (`.run/.env`). `package.py` is the release APK (ADR 0164): `build` (the unsigned release variant, its
  versionName and versionCode the family's, `app_family.py version` and `build-number`; a debug build says `dev`),
  `sign-copy` (a throwaway key through `scripts/apk_sign.py`, the release's own signing path) and `smoke [--emulator |
  --avd <name>]` (installed and started to its sign-in on an emulator of its own port, read-only); Checks' `apk` job
  runs `all --smoke`.
- `apple/` — the Apple app (SwiftUI, iOS and macOS). `xcodegen` in that directory writes `Veyq.xcodeproj` from
  `project.yml`; the project builds `VeyqCore.xcframework` itself before it compiles. `devlogin.py <device>`
  relaunches the installed debug app in a booted simulator, signed in as the seeded dev principal. `VeyqShare/` is the
  iOS share extension (ADR 0138), embedded in the app: it compiles every file of `Veyq/` but `VeyqApp.swift` (the
  entry point) and `DevLogin.swift`, under its own `ShareViewController`.
  `run.py` is the Mac's release file (ADR 0164): `version-config` writes the project's version settings from the Apple
  family's count (xcodegen's pre-generation runs it, so a fresh project carries the tree's version), `dmg [--smoke]`
  builds the macOS Release unsigned into `build/apple/dmg/veyq-<version>.dmg`, and `--smoke` signs a copy with a
  throwaway certificate (`scripts/dmg_sign.py`, the payload rule) and opens it until it shows its sign-in — through
  LaunchServices: started from a shell, the app stays in the background, opens no window and never leaves `gate
  Starting` (measured 2026-12-17). Its defaults are the `app.veyq` domain whatever `CFFIXED_USER_HOME` says.
  `ipa [--smoke]` builds the iPhone and iPad app unsigned into `build/apple/ipa/`, which `testflight.yml` signs and uploads
  (`scripts/ipa_sign.py`). A new use of an API Apple asks a reason for goes into `Veyq/PrivacyInfo.xcprivacy`.
  `generate_plans.py` (a pre-build step of both targets) writes `build/generated/<target>/Plans.swift`: each core `@Plan`
  enum's exhaustive Swift mirror (`HeaderAction.Entry`, read as `action.entry`), its entries and order from the core's
  sources and their Swift names from the framework's `VeyqCore.h`, checked equal or the build stops. A Swift `switch`
  over the Kotlin class needs a `default:` the structure guard refuses; over `.entry` it takes none, and an entry the
  core adds fails every drawing that forgot it (ADR 0154 decision 2, inbox #1050).
- `bridge/` — the core as one shared library, `libveyq.so` on Linux and `veyq.dll` on Windows (ADR 0161 decision 5;
  what was built and measured is ADR 0123's Consequences, the bridge). `bridge.h` is its whole C surface, six functions written
  by hand and held to Kotlin/Native's own header by `BridgeHeaderTest`. `commonMain` holds the wire (`Wire.kt`: the
  `Call`s, the `HostRequest`s, what the core sends), the dispatch onto the core's models (`Bridge.kt`) and the host's
  device store (`Host.kt`). `bridgedMain/Exports.kt` holds the six `@CName` functions (`bridgedMain` is what Linux and Windows
  share, in `core` as here; each target's own set brings only its Ktor engine). `jvmMain/Bindings.kt` writes
  `bridge.rs` and `Bridge.g.cs` (`:bridge:generateBindings`, into `build/generated/bridge`, never committed). `smoke/smoke.c` is a C
  host built against `bridge.h` alone. A rule found in the dispatch is a defect to move into the core; a field the UI
  does not draw, and any key, seal or token, is never part of a state the bridge sends (`SecretFreeSchemaTest`).
  Beside the JSON go three channels ([ADR 0137](../../docs/decisions/0137-the-bridge-carries-shown-bytes-beside-the-json-ranges-through-a-reader-and-files-by-path.md)): bytes a UI shows as `Answer.Bytes`' payload (`Avatar.Picture`; and a list row's cover as `Answer.RowCover`'s, sent only where the host does not hold its frame, `Shell.RowCover`; the
  state names the ids to ask for, an update never carries bytes), a blob's ranges through a reader held by id
  (`Answer.Reader`, `Reader.Read`, `Reader.Close`, closed with the tenant; `Bridge.openReader` the door), and files by
  the path the host's dialog gave, which the core opens (`Pot.Download` and `Receipt.Save` through `DeviceFiles`, core's
  `FileSink`; `Editor.AddReceipts` reads each picked path, never more than `Receipts.MAX_BYTES`, through `FileSource`).
  A receipt shown is `Receipt.Open`'s payload, decoded in memory and never written to disk. A file's page is `File.Open`
  (`Watched.File`: `FileShown`; an image's or a PDF's bytes `File.Bytes`, asked again when its `revision` turns), and its Save a
  copy `File.Save(file, path)` → `Saving(save)`, followed by `Watched.Save` and stopped by `Save.Cancel`, which answers once
  the partial file is gone; a save outlives its page and stops with its tenant. A medium the page shows is opened with
  `File.Reader` (`Answer.Reader`: its size and sniffed type; refused `NO_MEDIUM` elsewhere) and read through `Reader.Read`
  from the player's own thread; the reader closes with `Reader.Close`, with its page (`File.Close`) and with its tenant.
  Uploads go by path too: `Upload.Files(scopeId, parentId, label, paths)` and `Upload.Folder(scopeId, parentId, path)` hand
  the core paths a host's dialog gave, which it opens and reads at offsets a frame at a time (core's `PickedPaths`: a file's
  size, modified time and type claimed by its name, `MediaTypes`; a directory walked by the platform's own listing, a link
  reported and never followed), answered `Queued(count)` once queued; a file's Replace is `File.ChooseReplace` before the
  dialog, then `Upload.Replace(file, path)`; the queue is `Watched.Uploads` (`UploadsShown`: the tray's line, each batch and
  item with its line, Cancel and Retry, what is said once with its action) and `Upload.Cancel/Retry/CancelAll/Acknowledge/
  TakeOffer/Seen`. A file page's own header actions join its header through `Header.Facts`' `file`. A drop box's page is
  `DropBox.Open` (`Watched.DropBox`: `DropBoxShown`, its guests' folders read anew on each revision of the shell's lists — a
  `Shell.Refresh` reads a guest's new folder; `Watched.DropBoxLive`, the page's poll while it shows, reads it when the scope's
  tree moved), a folder moved out by `DropBox.MoveOut` (answered with the move sheet it opened) and
  deleted only after `DropBox.AskDelete` (`DropBox.Delete`: trashed through a header with a guest folder's facts, `DropBox.Undo`);
  a space's top level's "Add files only" is `Share.OpenTopLevel(scopeId)` onto the `Share.*` calls, offered where
  `ShellShown.topLevelShare` says.
  A Memory's or a chapter's page is `Gallery.Open` (`Watched.Gallery`: `GalleryShown`, rows naming blob ids, never bytes;
  `Watched.GalleryLive` is the poll, a watch with no update of its own), its grid `Gallery.Layout` (the core lays out, the
  host places the window's frames), a tile `Gallery.Tile` and a chapter's cover `Gallery.ChapterCover` (`Answer.Bytes`),
  `Gallery.Trash/Undo/Purge/CancelAsk/Seen/Reload/CreateChapter/Close`; its trash `MediaTrash.Open(gallery)` (`Watched.MediaTrash`:
  `MediaTrashShown`) with `MediaTrash.Toggle|ToggleAll|Restore|AskPurge|CancelPurge|Purge|Seen|Reload|Tile|Close`, a Pot's
  `PotTrash.Open(pot)` (`Watched.PotTrash`: `PotTrashShown`) with `PotTrash.Restore|Close`; its lightbox `Lightbox.Open` (`Watched.Lightbox`)
  with `Lightbox.Go/Picture/Slideshow/Details/Trash/Stop/Close`, `Medium.Reader` (refused once the lightbox no longer
  holds it) and `Medium.Save` onto Depot's save calls; `Memory.Upload(gallery, paths)` reads each path at offsets and asks
  the host for the tiers (`HostRequest.MediaTiers`, the spec in the request, `preview ‖ thumbnail` as the reply's
  payload; `MediaDuration` for a poster's time), never on the deriving or the UI thread; `Shell.CreateMemory` and
  `Gallery.CreateChapter` answer `Created(node, notice)`; a list row's cover is `Shell.RowCover` (ADR 0137's
  Consequences).
  Memories' rest (ADR 0149 decision 10): a gallery row's badge (`GalleryRow.marks`, `mine`), the filter on `GalleryShown.filter`
  (`FilterShown`: chips by identity, each marks' mode's number as text, null while the marks are not read, `GalleryShown.rows` the rows it shows) with `Filter.Text|Chip|Remove|Mode|Clear`, a
  tile's mark `Marks.Toggle`, the lightbox's `Lightbox.Mark` and `Lightbox.Report` (`LightboxShown.canMark`, `marked`,
  `canReport`), the Contributions view `Buckets.Open|Pick|Create|Rename|Delete|Move|Seen|Close` (`Watched.Buckets`:
  `BucketsShown`, closed with its gallery and its tenant), the view choice `View.Set` (`ShellShown.view`, `views`; a person's
  `MemoriesView` List | Tiles | Map) and the tiles' frames `View.Tiles` (`Answer.Tiles`, no tenant). No mark set, wrap or tag
  crosses (`SecretFreeSchemaTest.theMarksTheFilterAndTheContributionsCrossAsIdsCountsAndLabelsAlone`).
  A node's music (ADR 0142): the account's one player is made when a tenant opens and stopped when it closes (its readers
  released, its decks cleared); `Watched.Player` → `PlayerShown` (the bar), its commands — the bar's, the lightbox's compact
  controls' and the system's — `Player.Pause|Resume|Next|Previous|Seek|Stop|OpenNode`; the header's play or stop
  `Gallery.Music`, a lightbox video's `Lightbox.Video(playing)`; a page's Music view `Music.Open` (`Watched.Music`:
  `MusicShown`) with `Music.Play|Rename|Remove|Download|Report|Add(paths)|Seen|Close`. The two decks are the host's
  (`HostDeck`): `Audio.Load` hands a reader by id (read through `Reader.Read`, dropped at `Audio.Clear`), `Audio.Play` and
  `Audio.Position` are asked without blocking the player's lane (`Host.asking`), `Audio.Pause|Seek|Ramp|Clear` told
  (`Host.tell`), and the host reports `Audio.Ended|Failed(deck, load)` as calls — one of a load no longer held is dropped.
  The system's controls are told `Controls.Bind|Show|Clear`; a picked track's length is `Media.Duration`, an untitled
  track's title the host's `Words.Say`. A host answers the deck and control requests from its UI thread, in the order
  sent (Linux `music_host` through `bridge::reply`, Windows `MusicHost` through `Core.Player`), never inside the host
  function; a track's report is `ReportShown.offersName` false (no "only its name"), as a kept link's is (the name alone, no whole).
  A Memory's date, place and maps (ADR 0143 decision 11): the tenant's map services are made when it opens and closed when
  it closes (`Composition.language`, from `Config.language`, is the geocoder's); a map is opened by its owner's call —
  `Map.OpenMemories` (the bar's Map tab), `Lightbox.Map` (a photo's), `Place.Open` and `Tracks.Open` (answered with the
  map's id beside the editor's or the view's) — and drawn from `Watched.Map` (`MapShown`: the state `MapState.NotOffered|
  Consent(tileHost, geocoderHost, renewal)|Shown|Offline`, the view the core holds with its `moved` count, the tiles in
  view as `{tile, x, y, size}` in normalised Mercator space, the attribution, track lines, dots, clusters, a photo's
  point (`photo`), the place's centre pin), sized and panned by `Map.View(map, x?, y?, zoom?, width, height, scale)` (applied in the
  host's order; no centre: the core's opening view for that size), its tiles `Map.Tile(map, tile)` → `Answer.Bytes`, a
  cluster `Map.Tap`, closed by `Map.Close`, its page (a gallery, a lightbox) or the tenant; the consent `Map.TurnOn|TurnOff`
  and `Watched.MapServices` (Settings). The facts line rides `GalleryShown` (`date`, `place`, `editsFacts`, `tracks`); a
  row's date `Memories.Dates` (its other facts, a Pot's currency or a file's size, ride `ShellShown.rowDetails`, core's
  `ShellModel.rowDetails`: read anew after every read of the lists, `ShellRowDetailsTest`); the editors `Date.Open|Mode|From|To|Save|Close` (`Watched.Date`) and
  `Place.Open|Name|Level|ToggleName|Follow|Save|Remove|Close` (`Watched.Place`; a centre the host moved on the place's map
  is the member's pan); a photo's name `Lightbox.Place`; the Map view `Tracks.Open|Show|Select|Add(paths)|Confirm|Cancel|
  Edit|Remove|Download|Report|Seen|Close` (`Watched.Tracks`). No address crosses: a tile is asked by its id, the hosts are
  names in their own fields (`SecretFreeSchemaTest.aMapCrossesAsItsPictureAlone`).
  A Memory's curation and a person's page (ADR 0144 decision 8): the people line and the banner ride `GalleryShown` beside
  the facts line (`people`: `PeopleShown` of ids, names, `former`, `opensProfile`; `banner`: medium, the picture's cache key,
  a video's type; `editsBanner`; `bannerQuestion`, A2's medium, answered by `Gallery.TrashBannerPicture` or
  `Gallery.CancelAsk`); the picker `Participants.Open|Load|Search|Toggle|Save|Close` (`Watched.Participants`; search and
  ticks applied in the host's order); a medium's time `CaptureTime.Open(lightbox, mediaId)|Set(epochMs)|Reset|Close`
  (`Watched.CaptureTime`; the host converts its pickers' local time); the banner's picture `Banner.Picture`
  (`Answer.Bytes`), its video `Banner.Play` (`Answer.Reader`, closed with its page), its frame and 32 px surround
  `Banner.Frame` (no tenant); its dialog `Banner.Open|Pick(path)|Preview|Save|Cancel|Remove|Close` (`Watched.Banner`; a pick
  decoded by the host's `Media.Tiers` with the cover's spec, `HostBannerPictures`; a save is the dialog's one job, which
  `Banner.Cancel` stops — answered `BannerSaved(CANCELLED)`); New Memory's `Shell.OffersWasThere` and
  `Shell.CreateMemory`'s `wasThere`. A person's page is opened on the shell with `Shell.OpenPerson` (from
  `ParticipantShown.opensProfile` or `MediumDetails.profile`) and drawn from `Person.Open` (`Watched.Person`: the frame and
  Memories' section, a row opened with `Shell.Open`), `Person.View|Retry|Map|Close` — its map the Memories map over the
  person's located Memories, closed with the page. Every dialog and page closes with its page and its tenant; no ref, wrap,
  digest or picked path crosses (`SecretFreeSchemaTest.aMemorysCurationAndAPersonsPageCrossAsIdsNamesAndStatesAlone`).
  A device link (ADR 0059) is opened by its role's call — the trusted device's `Link.ShowForNewDevice`/`ScanSignInCode`
  over a connection (a tenant open; they close with it), the new device's `Link.ScanFromTrusted`/`ShowForSignIn` over the
  sign-in form's server — answered `LinkOpened(link)` for `Watched.Link` (`LinkShown`: the core's `DeviceLink.Shown`).
  Its code crosses only as `Link.Code`'s PNG (`drawnCode`), a scanning role's camera goes through `Scan.*` of kind `LINK`
  (the link's own scan), and `Link.Confirm`, `Link.EnterCode` and `Link.Close` are the core's own moves; once a new
  device's link is done, the account it signed in is the open tenant, as after a sign-in call (a close while its grant is
  spent ends the screen, never that sign-in).
  The generated layer copies a payload once (Rust `Option<Vec<u8>>`, C# `byte[]?`); no screen touches a pointer.
- `linux/` — the Linux app (ADR 0161 decision 4): a Cargo package in Rust (gtk4-rs, libadwaita-rs), with `Cargo.lock`
  committed and every cargo run `--locked`. `src/lib.rs` is the library: `bridge` (the safe wrapper over the six
  functions, the host function), `words`, `said` (money, days and sizes the desktop's way), `theme`, `appearance` (this
  install's appearance and language, ADR 0162), `create_action`
  and one module per screen (`sign_in` with the unlock, `shell` with Search, `home` (every row with its cover, `Shell.RowCover`, a folder's level with its head), `pot` with its download,
  `pot_settings` (a Pot's Settings place, editable in place) and `pot_create` (New pot),
  `entry_editor` (an entry's editor; `typed`: when a text field is set from the state), `receipt_viewer` (a receipt
  shown from memory: a picture through GTK, a PDF through poppler-rs, its pages drawn by the core UI's `pdf_render`, their
  text selected and copied by the core UI's `pdf_text` and read by a screen reader through `pdf_reading`'s `PageText`, as a
  Depot file's, inbox #1220) and `entry_history`, `pot_trash` (a Pot's trash, an `AdwDialog`), `file_page` (a Depot file's page
  and its Save a copy with its toast; a medium played by `player` — `gtk::Video` over a `gtk::MediaFile` reading `reader_stream`, a
  seekable `gio::InputStream` whose reads are `Reader.Read` ranges, `bridge::call_blocking` on GStreamer's thread),
  `memory_page` (a Memory's or a chapter's page: its chapters with their covers, the justified grid the core lays out and
  windows — `Gallery.Layout`, only the rows near the view mounted —, a drop of photos and videos, the trash's Undo, its
  trash `media_trash` (an `AdwDialog` of square tiles on the core's `TileGrid` through `tiles::framed`); an
  `AdwToggleGroup` Photos | Music where the page offers music, its Music view `music_view`: a clamped boxed list, each
  row's menu Rename, Download, Remove, Report, "Add music" through GTK's `FileDialog`; and Map always, its Map view
  `memory_map_view`: the map, "Add GPX track" with each file's label asked first, the tracks' boxed list with its show
  switch, dashed swatch and menu Edit, Download GPX, Remove, Report), the facts line and the date and place editors under
  its head (`memory_facts`, `AdwDialog`s), the banner above the head and its dialog (`banner`: the picture contained over its
  surround scaled to the core's size and stretched back by cairo's bilinear filter, ADR 0144 decision 4), the people line,
  the participants picker and the capture time's editor on the details' *Taken* row (`curation`), a person's profile as a
  page of the shell (`person_page`, List | Map), the core's raster map they all draw (`raster_map`, ADR 0143 decision 1: a
  `gtk::Widget` of its own whose `snapshot` appends the tiles' textures by the viewport's one formula and strokes each
  track as a `gsk::Path` with its activity's dash; the pins hit-tested, no widget; the consent's offer in its place; the
  attribution always at its foot), the Memories bar's Map tab `memories_map` (the bar's places above the list, as a Pot's),
  a row's date (Memories' `dates::ask` over `Memories.Dates`, its lines handed to `home::lines_arrived`), Settings → Map services `map_services`) with
  `lightbox` (an `AdwNavigationPage` pushed over the content: zoom, the slideshow, a video through `player`, the details (a photo's small map and its place's name, `Lightbox.Map`, `Lightbox.Place`),
  Save, the music's compact controls, `Lightbox.Video` from its player) and `media_tiers` (the host's answer to
  `Media.Tiers`/`Media.Duration`: gdk-pixbuf over glycin for a photo, turned by its EXIF; a GStreamer `playbin` frame for
  a video's poster; a length from `playbin` with its video only, else its sound only; both JPEGs encoded in memory), the
  account's music bar `music_bar` (a `GtkActionBar` along the window's bottom under the split view, `Shell.root`) and
  `music_host` (the two decks, `gtk::MediaFile`s over `reader_stream`, ramps stepped every 40 ms; MPRIS over gio's D-Bus
  while a queue is loaded; `Words.Say`), `uploads`
  (New's Upload files and Upload folder through GTK's `FileDialog`, a file's Replace, the queue's header bar button and
  popover, what it says as a toast), `drop_box` (a drop box's page: each guest's folder with its menu and files, the delete
  asked), `manage`
  for "Manage servers"; `header` with `trash`, `move_sheet`, `share_sheet`, `report` and `cover` for a node's header and
  its sheets; Memories' rest (ADR 0149): `gallery_filter` (a gallery's filter as a `gtk::SearchBar`), `contributions` (the
  Contributions view) and `tiles` (a level's and a profile's tiles, a `FlowBox` framed by the core's `TileGrid`), with the
  app's own symbolic icons in `linux/icons/` (an item mark's heart: Adwaita draws none; build.rs adds them to the GResource);
  `dev_login` in a debug build only), and `avatars` (`Held`, no widget and tested: the open
  tenant's pictures, asked for again only when the shell's id set or `picturesRound` changes; drawn as `adw::Avatar`).
  `src/main.rs` is the app. `build.rs` reads the generated bridge, words and theme from `VEYQ_GENERATED` and the
  library from `VEYQ_LIB_DIR`, both set by `run.py`. `Containerfile` (Fedora 44 by digest) is its build and run
  environment, pulled from our registry where readable (`run.py images`, `linux-images.yml`, keyed by the Containerfile's
  hash; ADR 0139 decision 11, amended 2026-12-18), else built here. `run.py` is its one entry point (§ Prove your work); `run.py lock` is the one writer of `Cargo.lock`.
  Crates are held to the no-deprecated rule by reading each one's repository: cargo has no deprecation gate.
- `windows/` — the Windows app (ADR 0161 decision 5; ADR 0123's Consequences, the Windows app): .NET 10 projects in C#.
  `Veyq.Bridge` (net10.0, no Windows API) is the safe wrapper over the six functions, the host's device store in the
  app's data folder (`DataFolder`: the package's own `LocalState` when packaged, `%LOCALAPPDATA%\veyq\` unpackaged, or
  a debug build's `VEYQ_DATA_DIR`, which `run.py run` sets to `<VEYQ_WINDOWS_DIR>\data`; the app's `AppData` asks for
  package identity), and the hand-off to the UI thread; `Veyq.Bridge.Tests` its round trip,
  `DataFolderTest` and the real DLL.
  `Veyq` is the app (WinUI 3, unpackaged, self-contained, `win-x64`; its assembly `Veyq.App`): `Program.cs` (the entry in
  place of WinUI's generated one: with package identity one instance, a second activation handed to the running one by
  `AppInstance`), `App.xaml.cs`, `DeepLinks` (a `veyq:` link the MSIX's `windows.protocol` hands in, through
  `Call.DeepLink`: *Open a link*, a place the web named (the shell moved in the core, Settings opened here) or the window in front, ADR 0150 § O), `MainWindow`, one class per screen (`SignInView`, `ShellView` with Search, `HomeView`, `PotPage` with its download and its trash `PotTrashDialog` (`PotTrashText`);
  a node's header `NodeHeader` with `HeaderPlan` (every entry of the core's plan, a `switch` expression over
  `HeaderAction` without a discard — `CS8509` an error, `CS8524` off, `Directory.Build.props`), a level row's menu
  `RowMenu` (`Row.Plan`, run through a header of the row's node), and its sheets `TrashDialog`, `MoveDialog`, `ShareDialog` with
  `ShareDays`, `ReportDialog`, `CoverDialog`, every `ContentDialog` shown through `Dialogs.Show`),
  `AvatarsHeld` (`Held<T>`, no control, Linux's `avatars::Held` rule for rule; `AvatarsTest`) and `Avatars` (decodes
  each picture through `BitmapImage` by `PictureDecode`, a WebP WIC refuses by the core; sets it on every `PersonPicture` of that id), `Act` (sends a
  call, logs its answer), `ScreenSecrets` (the window out of capture while a secret shows, § Secrets on screen), `PotSettingsView` (a Pot's Settings place, editable in place), `PotCreateDialog` (New pot),
  `FilePage` (a Depot file's page; a PDF in WebView2's own viewer through `PdfWeb` and `PdfWebView` — its text selected,
  copied and read by Narrator, a protected one's password asked by the viewer —, one on a device without WebView2's
  runtime through `PdfPages`; `PdfWeb.Route` decides, `PdfRouteTest`; `PdfWebTest`; its Save a copy's `InfoBar` is `ShellView.Saving`; a medium in `MediumPlayer`: a
  `MediaPlayerElement` over `MediaSource.CreateFromStream` of `ReaderStream`, a seekable .NET `Stream` whose reads are
  `Reader.Read` ranges, through `AsRandomAccessStream`; `ReaderStreamTest`), `MemoryPage` (a Memory's or a chapter's page:
  its chapters with their covers, the justified grid the core lays out and windows — `Gallery.Layout`, only the rows near
  the view placed on a `Canvas` —, tiles held in `Recent` (`RecentTest`), a drop of photos and videos, the trash's Undo in
  the shell's `InfoBar`, its trash `MediaTrashDialog` (tiles on a `Canvas` at the core's `View.Tiles` frames; its words
  without a widget `MediaTrashText`, `ObjectTrashTextTest`); a `SelectorBar` Photos | Music | Map, Music where the page offers it, its `MusicView` and its
  `MemoryMapView` (ADR 0143 decision 8: the map, Add GPX track with each file's label asked first, the tracks with their
  show switch, dashed swatch and menu); the facts line and the date and place editors `MemoryFacts`; the banner and its
  dialog `Banner`, the people line with its `Flyout`, the picker `Participants`, the capture time's editor
  `CaptureTimeEdit`, their pure rules `CurationText`, a person's profile `PersonPage` (ADR 0144); the core's raster map
  `RasterMap`, ADR 0143 decision 1: a `Canvas` of tile `Image`s by the viewport's one formula, each track a dashed
  `Polyline`, the pins hit-tested and no `Button`, the consent's offer in its place, the attribution always at its foot;
  the Memories bar's Map tab in `ShellView`, a row's date (core's `RowLines` over Memories' `MemoryDates.Lines`, `ApplicationUi.RowLines`), Settings → Map services `MapServicesSection`) with `LightboxView` (in
  the page's place over black: zoom, the slideshow, a video through `MediumPlayer`, the details (a photo's small map and its place's name), Save, the music's compact
  controls, `Lightbox.Video` from its player, the mark's heart and Report), the page's filter `GalleryFilterBar` (an `AutoSuggestBox`
  with the core's chips, the marks' mode as a `DropDownButton`), its Contributions view `ContributionsView` (the
  `SelectorBar`'s fourth item), their words without a widget `GalleryText` (`GalleryTextTest`), and a level's, an
  application list's and a person's Memories as tiles `LevelTiles` (core's `View.Tiles` frames on a `Canvas`, the
  `CommandBar`'s View) and `MediaTiers` (the host's answer to `Media.Tiers`/`Media.Duration`: WIC
  for a photo, turned by its EXIF; `Windows.Media.Editing` for a video's poster and length, `MediaSource.OpenAsync` where
  a clip refuses the file (an Ogg track); both JPEGs encoded in memory; `MediaTiersTest`), `MusicBar` (the account's
  music bar along the shell's bottom), `MusicHost` (the two decks, `MediaPlayer`s over `ReaderStream`, ramps in
  `MusicRamp`'s steps; one SMTC for the window through `GetForWindow`; `MusicTest`), `RowCovers` (every list row's cover through `Shell.RowCover`), `Uploads` (New's Upload files and Upload folder through `FileOpenPicker`
  and `FolderPicker`, a file's Replace, the queue's `AppBarButton` with its `Flyout`, what it says in an `InfoBar`; every pick and
  drop screened by `Import.Screen`/`Import.ScreenFolder` first, ADR 0152), `ImportDialog` (a veyq download offered as an import:
  one `ContentDialog` through reading, the summary, running and done — Import, Upload as a file, Cancel rolling back — its
  face without a widget in `ImportText`, `ImportTextTest`),
  `DropBoxPage` (a drop box's page), `ReceivedView` (a received link opened as its guest, ADR 0150: *Open a link* under the
  sign-in and the unlock (not in the account menu, owner 2026-11-19); the screen above every face with its gates, the member's pages over the
  guest's models, a WRITE_ONLY guest's page, the guest-write record's `InfoBar`, Keep, the reports, Back with its question;
  its rules without a widget in `ReceivedText`, `ReceivedTextTest`), `BookmarkPage` (a kept link's page, in place or on its
  own, while the shell's state names it) and `BookmarkCreateDialog` (New → Bookmark), `ListScrolls` (where each list was
  scrolled to; `ListScrollsTest`), `EntryEditorPage` (an entry's editor, a page in place of the Pot's places) with
  `ReceiptViewerDialog` (a receipt's PDF in `PdfWebView` as a file's, inbox #964, a protected one only offered for saving;
  without WebView2's runtime through `PdfPages`' `Windows.Data.Pdf`, from memory; `PdfPagesTest`), `TypedText`
  (when a text box is set from the state; `TypedTextTest`), `Words`/`MrtWords` and `SaidNotice` (the words), `Said` (money, days and sizes the system's
  way), `CreateAction`, `Appearance` over `AppearanceKept` (this install's appearance and language, read at the start, ADR
  0162; `AppearanceKeptTest`), `Log` (`log.txt` in the data folder), and in a debug build `DevLogin` and `DebugEnv`
  (`VEYQ_THEME`, `VEYQ_LANGUAGE`). `Veyq.Tests` holds the words and formats against the app's `.pri`. `Veyq.Drive` is the
  pass's driver on the Windows host (UI Automation; its steps in `Program.cs`). Packages are central and exact
  (`Directory.Packages.props`), each project's `packages.lock.json` committed and every restore `--locked-mode`,
  nuget.org the only source (`nuget.config`), the SDK in `global.json`. A project must set no property that implies an
  SDK-versioned package (trimming, AOT, `IsAotCompatible`). `run.py` is its one entry point (§ Prove your work).

- **Each app's layout: a core UI and one directory per application** ([ADR 0154](../../docs/decisions/0154-every-app-draws-the-cores-plans-through-a-core-ui-its-applications-plug-into-as-the-webs-do.md)
  decision 3, the web's `core/` and `features/<owner>`; its Consequences hold the table). Every platform splits the same
  way: the core UI — the shell and drawer, the frame and node header, the level with its rows and tiles, the sheets
  every kind shares, the notice host, New, the upload, drop and import flow, the tray — in Android's `…android.core`
  (`core/`), Apple's `Veyq/Core/`, Linux's `src/core_ui/` and Windows' `Core/` (`Veyq.Core`); each application in
  `apps/<id>/` (`…android.apps.<id>`, `Veyq/Apps/<Id>/`, `src/apps/<id>/`, `Apps/<Id>/` with `Veyq.Apps.<Id>`), the ids
  `ApplicationId`'s; at the root only the composition root (`Applications.kt`, `.swift`, `applications.rs`, `.cs`) and
  what the system names by class or path (an activity, a service, a worker, the Apple targets' entry files, `App`,
  `MainWindow`, `Program`, `lib.rs`, `main.rs`). An application exposes one `register(registry)` — per kind a
  `KindPage` (the body the frame draws, the `guest` page of a received link) and one `ApplicationUi(id, list, creates,
  personSection)` —; the root registers the core's kinds (folder, bookmark), each application, then `seal()`s, before
  anything is drawn. A new kind's page goes into its application's `register`, never a `when`/`switch` in the shell; a
  file two applications or the core use is core UI and names no application. On Android what the app's one model holds
  of an application (its pages' models, its dialogs, its uploads) is that application's `Holding`, registered as
  `ApplicationUi.holding` and reached as `model.<application>`; the core UI asks every holding at the tenant's moments and
  in the flows an application answers (`core/Holding.kt` lists them), never by its type. `scripts/validate_mobile_ui_direction.py`
  holds it: no core UI file names an application but the root, no application another's, and Android's core UI no core
  application's package (`…mobile.<application>`, `…mobile.api.<application>`, inbox #1056; the Kotlin core's own
  direction is `validate_mobile_module_graph.py`'s).
- `words/` — every word the apps show (ADR 0161 decision 3): `words.json` (English and German, `{n}` / `{n:int}`
  placeholders, plurals by CLDR category) is the one source; `generate_words.py` writes the core's `Msg` keys
  (`:core:generateWords`), Android's resources and `Context.words` (`:android:generateWords`; the app has no
  `strings.xml` of its own) and the Apple String Catalog `Words` with `Msg+Words.swift` (the project's `preGenCommand`
  and pre-build step; `say(msg, …)`, `say(notice)`; `Msg` is a class of one getter per word, never an enum, so the web
  loads only the words it reads — the Swift file gives each its enum-era name, `Msg.trashMoved`: ADR 0161 § The words'
  form for JavaScript), the Linux app's gettext catalogs with `words.rs` (`--gettext`, which `run.py build`
  runs; `build.rs` compiles each `.po` with `msgfmt --check`) and the Windows app's `.resw` catalogs with `Words.g.cs`
  (`--resw`, which `windows/run.py build` runs; a plural is one entry per CLDR category, `key#one`, and each catalog
  names its `_language`). The two manifests that show text are generated too: `--apple-infoplist` writes the usage
  descriptions' `InfoPlist.xcstrings` and the `InfoPlist.xcconfig` their English stands in (the project's
  `preGenCommand`; a key's `"apple_infoplist"` names its Info.plist key), `--metainfo` fills the Flatpak's metainfo
  template's summary and description in English and German (`run.py`'s `write_manifest`; a key's `"metainfo"`). The
  generator's own test is `words/generate_words_selftest.py` (checks.yml `guards`). A word is added there, never in a
  platform, and says nothing the label or the action already says (`docs/crosscutting/ui-web-styleguide.md` § Words
  don't explain the obvious); what the core raises is a `Notice` (`words/Notices.kt`). `apple_en` / `apple_de` give a key Apple's own form
  (Title Case on a button or menu entry). `scripts/validate_mobile_words.py` holds it; its docstring is the rule list
  (every source a platform shows text from, and the manifests) and its limits. The web's catalog is held to this one
  (ADR 0161 § The web's words): `words/web.json` pairs each meaning both say (`twins`, held equal; `apart` / `open` with
  why) and names the notices' words the web reads (`read`), which `--web` writes to
  `src/web/src/i18n/words.generated.json` (committed); `scripts/validate_web_words.py` holds both, and goes red on a new
  sentence of three words or more both catalogs say until it is paired. A rewording of a twin changes both catalogs, the
  web's wording winning (ADR 0154). A test of the
  words asserts a language whose words differ from the fallback: English is gettext's `msgid`, so an English-only run
  passes over a catalog that never loaded.
  A shown value is the core's too (ADR 0154 decision 5): a size, day, moment, Memory date, amount, list, length,
  distance or `" · "` line is `words/Shown` (a desktop reads the wire's `…Text` field), and a notice lives by its
  `NoticeKind` through the platform's one notice host (decision 4), never a duration of the platform's own.
  `format-vectors.json` beside `words.json` is the web's output: written by `src/web/scripts/format-vectors.mts` under
  the ICU of the Node lines `engines` names (78.3 for 22, 24 and 26 on 2026-11-21; ICU 77 moves five currencies'
  digits), never by hand; `ShownVectorsTest` holds `Shown` and `expenses/Currencies` to it. Money and numbers moved with
  Expenses (ADR 0155 decision 7.3): `money-vectors.json` is the core's output, written by `ShownVectorsTest`
  (`VEYQ_WRITE_VECTORS=1`), byte for byte where nothing changed.
- `theme/generate_theme.py` — the web's colour roles and brand mark for every platform (ADR 0123 decision 7): the
  builds run it (`:core:generateTheme`, `:android:generateThemeRes`, the Apple project's pre-build step, and `--gtk`,
  libadwaita's `style.css`, the icon and the desktop entry, in `run.py build`; `--winui`, WinUI's `Theme.xaml` and
  `veyq.ico`, in `windows/run.py build`); its output is never committed. The icons render on the Mac (Quick Look), so
  the `.ico` travels to the Windows host with the tree. The Linux icon resolves through the GResource's `icons/`, which
  GtkApplication adds to the icon theme (`theme::use_app_icon` says so on stderr); the Windows exe carries the `.ico`
  as `ApplicationIcon` and the window sets it with `AppWindow.SetIcon`. A colour or the logo changes in `src/web/`,
  never here.

## Prove your work

- **No core task while `web:run` watches the core in the same checkout**: its dev server keeps a continuous Gradle build of the
  core (`pnpm run core`), which regenerates `build/generated` under a second build — measured 2026-12-02, 755 bogus
  `Unresolved reference` errors in the generated client; start it with `VEYQ_CORE_WATCH=0` for a session that runs core tasks.
- `./gradlew compileKotlinJs compileTestKotlinJs` (every core module) with the JVM tests, on every change to the core: its
  common code compiles for JavaScript as for every other target (ADR 0155 decision 3), so a JVM- or native-only API in
  `commonMain` is red here (a test that blocks a thread lives in `threadedTest`, the JVM's and native's). A change under
  `crypto/` or `jsMain` also runs `@veyq/core-js`'s check (`cd src/packages/core-js && pnpm run build && pnpm run
  check`): the suite's conformance over the web's `@noble/*` under Node, with its bite. No Kotlin/JS test task exists, and
  none of Kotlin's Node, Yarn or npm tasks may run (`src/mobile/build.gradle.kts` fails a build that reaches one).
  `:composition:jsPackage` writes byte-identical output (each module its file, Kotlin's per-module names: the platform's
  `kotlin_veyq_mobile_core.mjs`, one `.d.mts` for every module's exports) (ADR 0155 decision 2): Kotlin 2.5's link does on
  its own what a sort after it did for 2.4 (KT-68281), as long as the incremental JavaScript caches stay off
  (`gradle.properties`). A change to the JavaScript build proves it with three clean builds in
  fresh processes (`rm -rf ../packages/core-js/dist; ./gradlew --no-daemon --rerun-tasks :composition:jsPackage`, then
  `find dist -type f | sort | xargs shasum -a 256 | shasum -a 256` in `src/packages/core-js`), one digest.
- `./gradlew jvmTest macosArm64Test` — every core module's tests (`:core`, `:apps:*`, `:composition`; a module's own:
  `:apps:memories:jvmTest`; the JVM half is Checks' `kotlin-core` job on every commit, a JDK only,
  `./gradlew --no-daemon --continue jvmTest -x :bridge:jvmTest`, and `:bridge:jvmTest`, which links the bridge's native
  libraries, runs in `core-test-binaries` — inbox #1085; the native half: `core-apple` runs `--continue
  macosArm64Test`, `core-test-binaries` links the Linux and Windows test binaries, `linux/run.py test-inputs` and `windows/run.py
  test-inputs`, which `kotlin-core-linux` (x86-64 and arm64, each natively) and `kotlin-core-windows` (x64) run with
  `run.py test --prebuilt`, inbox #1102; `core-apple` runs `iosSimulatorArm64Test` too, `tvosSimulatorArm64Test` runs on a developer's Mac, #1130 — a simulator's process gets a test variable only as `SIMCTL_CHILD_<name>`, which the build sends beside each), among them the suite against `contracts/crypto/vectors/v1.json` (with its
  bite) over BouncyCastle and over libsodium, the navigation model, and the grant check (`GrantTrustTest`: the web's
  `openOwnGrant`/`verifyOwnGrant` rules against a server the test plays). Any change under
  `core/src/commonMain/kotlin/me/raddatz/veyq/mobile/crypto` runs both. The first Apple build compiles libsodium
  (`buildLibsodium`, a few minutes, once). The music player's rules (`audio/`) are held by `OrderTest`, `FadesTest` and `MusicPlayerTest`: the
  web's `order`, `fades` and `player` tests case for case and the interruption's cases (ADR 0142 decision 13), over decks
  and system controls the test plays (`PlayedAudio`, on virtual time); a rule there changes only with its case. The map services (`map/`, ADR 0143 D2–D4) are held by `MapConsentTest` (the consent per device and its hosts),
  `MapTilesTest` (only tiles in view, only while the consent holds, the memory cache dropped at a withdrawal and a
  close, the shelf read only behind the gate), `MapTileShelfTest` (a tile kept sealed across launches in the store's
  automatic tier, counted, swept with its tenant, dropped by Clear cache and a withdrawal), `GeocoderTest` (the web's `geocode` and `placeName` cases: the 3-decimal cache, the ≥ 1 s queue), `ViewportTest`,
  `ClustersTest` (the web's `spaceMap` cases) and `MapRequestIdentityTest` (D3's `User-Agent`, no `Referer` or token), every
  request counted by `PlayedMapServices` — no test calls a real tile server or Nominatim. A Memory's date and place
  (`memories/place/`, D5–D7) by `MemoryDateTest` and `MemoryLocationTest` (the web's `memoryDate` and `memoryLocation`
  cases over real seals: the `auto` range over trustworthy capture times, the medoid, the editor's write keeping its
  siblings and re-opening on a peer's same field, the self-heal never overwriting a manual date), `CrossSurfaceFixtureTest`
  (a meta and a track's tier as the web seals them: after a date write, a place write and a label edit every other field
  byte for byte), `PlaceEditorTest`, `PhotoPlaceTest` (the photo's name looked up under the web's gates, sealed once),
  `MemoriesMapTest` and `SettlePointsTest` (the page's opening and a trash settle; a track's original kept like a video's);
  its GPX tracks (`memories/tracks/`, D8) by `GpxTest` (the web's `gpx` cases over the core's own XML reader: a document
  type refused before a byte is read, 25 MiB, ≥ 2 points, 50 per node), `TrackFactsTest` (`trackFacts`, `trackLabel`) and
  `TrackListTest` (`useMemoryTracks`: one read at a time while the Map view shows, the label asked before an upload);
  live, `PlacesLiveTest` (`VEYQ_LIVE`: a date and a place set over a peer's cover, the settle after two geotagged photos, a
  track added with its label, edited, removed and restored, its frames kept by a pin). A change to a rule in `session/Grants.kt`, `session/IdentityPins.kt` or `session/Anchoring.kt` needs
  the case that refuses it: remove the rule and `GrantTrustTest` must go red. Expenses' arithmetic and format are held
  by `ExpensesVectorsTest` (`contracts/expenses/v1-vectors.json`, the crypto vectors' `expense-entry`) and
  `LedgerRulesTest`; `BigTest` holds `expenses/Big.kt` to `java.math.BigInteger`. A rule of `expenses/Ledger.kt` or
  `Money.kt` changes only with the case that pins it; so does one of `expenses/PotWrites.kt` and `LedgerCheck.kt`
  (`PotWritesTest`, over real seals), of `EntryForm.kt` (`EntryFormTest`, over the vectors), of `ExchangeRates.kt` (`ExchangeRatesTest`), of `Currencies.kt` (`CurrenciesTest`: the web's `Intl` codes and digits), of `Receipts.kt` and core's `blob/Sniff.kt` (`ReceiptsTest`), of `PotShare.kt` (`PotShareTest`), of the Pot's screen models over a Pot the test plays (`PotFixture`, `commonTest`) — `expenses/EntryEditor.kt` (`EntryEditorTest`), `PotModel.kt` with its record, restore, live poll and `PotSettings` (`PotModelTest`), `PotCreateSheet.kt` (`PotCreateSheetTest`), what a receipt is shown as (`ReceiptsShownTest`) and every amount said with its currency (`PotViewMoneyTest`) —, of core's `session/LivePoll.kt` (`LivePollTest`, on virtual time), of core's `session/MemberAvatars.kt` (`MemberAvatarsTest`) and `session/ShareNames.kt` (`ShareNamesTest`), of `PotView.kt`'s people, balances and entries, an entry row's line and badge among them (`PotViewPeopleTest`, `PotViewEntriesTest`), of core's `session/NodeEpochWrite.kt` and `session/NodeMetaWrite.kt` (`NodeEpochWriteTest`, `NodeMetaWriteTest`), of
  core's `session/NodeMove.kt` browser rules, a guest's folder's included (`NodeMoveTest`), of `navigation/NodeHeader.kt`'s plan and
  its narrowing in a guest's folder (`NodeHeaderTest`), of core's `session/CoverFrame.kt` (`CoverFrameTest`), of core's `export/NodeExport.kt` archive (`FolderExportTest`, `ZipTest`) and its streamed `export/Sha256.kt` (`Sha256Test`), of core's import of a download (ADR 0152) — `export/ZipReader.kt`, `ImportSource.kt`, `Manifest.kt` and `SubtreeImport.kt` against `contracts/export/import-cases/cases.v1.json` (`ImportCasesTest`, `SubtreeImportTest`, a case changed only through its `generate.py`; the web's `importCases.test.ts` reads the same file), the screen and the open never reading a payload (`ZipReaderTest`), the web's `web-download.zip` walked whole and each kind routed to its application's hook (`SubtreeImportTest`), `DepotUploads.screen` and `export/ImportDialog.kt` (`ImportScreenTest`), and live as a throwaway (`ImportLiveTest`), of Depot's `depot/FolderUpload.kt` plan (`FolderUploadTest`), of what Depot's rows and file page say (`DepotWordsTest`), of Memories' `memories/MemoryMedia.kt` listed tier and order (`MemoryMediaTest`) and `memories/MediaDetails.kt` (`MediaDetailsTest`, `MediaDetailsShownTest`), of core's `blob/RangeReader.kt` (`RangeReaderTest`), of core's `blob/FileSink.kt`, `FileSource.kt`, `Files.kt` and `PickedPaths.kt` (`FilesTest`, `nativeTest`: on macOS, Linux and Windows, through a non-ASCII name, the directory listed by the platform's own calls; a picked directory walked with its hidden file, a link reported and never followed, an unlistable directory said where the host can make one), of `blob/MediaTypes.kt` (`MediaTypesTest`), of core's `session/AvatarsModel.kt` (`AvatarsModelTest`), of core's `blob/UploadQueue.kt` (`UploadQueueTest`, the web's `queue.test.ts` rules on virtual time), of core's `blob/UploadsTray.kt` (`UploadsTrayTest`: the tray over the queue alone, the sign-in's and the unlock's — a guest's batch spared by a sign-out shown and acknowledged by itself once in, a failure kept until closed; ADR 0145 decision 7), of core's `sharing/GuestUploadHold.kt` (`GuestUploadHoldTest`: a left link's keys held while its upload runs, zeroed once it is in, cancelled or failed, its failed items then offering no retry, a guest's batch spared by `clear()`; ADR 0145 decisions 4–5), of core's `session/LinkForm.kt` (`LinkFormTest`: the new-link form's rules) and `session/LinkRow.kt` (`LinkRowTest`: a link's row and what a member may do with it), of core's `navigation/ShareInbox.kt` with each kind's answer (`ShareInboxTest`: shared files from arrival to their Pot, Memory, chapter, folder or space's top, `navigation/AddHere`'s *Add here* and a drop onto a level), of core's `navigation/Drop.kt` over `PageIntake` and `LevelUploads` (`PageIntakeTest`: a page's sort, its notices' order, a refusal that keeps nothing, a level's screen then each folder) and `blob/DirectoryWalk.rootName` (`DirectoryWalkTest`), of core's `navigation/ShellModel.kt` (`ShellModelTest`: the shell after a read and after a folder on Home's path changed), `navigation/TrashSheet.kt` (`TrashSheetTest`: a space's trash sheet), a level's selection — `navigation/LevelSelection.kt` (`PlanVectorsTest`'s `selection` cases, `ShellModelTest`: kept on what the level holds, cleared by another place), `SelectionTrash.kt` (`SelectionTrashTest`: one question, a refusal stopping nothing, one Undo), `MoveSheet.kt` over a list (`MoveSheetTest`) and `ReportSheet.kt`'s several nodes (`ReportSheetTest`) — and `navigation/ShellWords.kt` with `AppKinds`' words (`ShellWordsTest`), of core's `session/SessionModel.kt` (`SessionModelTest`: the start, sign-in, unlock, switcher and sign-out over a door the test plays), of core's `words/Notices.kt` (`NoticesTest`: every outcome's key with as many arguments as its words take), of core's `media/ExifReader.kt` and `media/VideoHeader.kt` and Memories' `memories/MediaMetadata.kt` (`MediaMetadataFixtureTest` over the web's own fixtures, held to what the web's `readExif.fixture.test.ts` expects; `MediaVectorsTest`, the writer of `contracts/platform/media/v1-vectors.json` the web's `@veyq/core-js/media` answers too; `MediaMetadataNativeTest` on the Apple path; `XmpValueTest`: its XMP reads across line breaks), of `memories/MediaUpload.kt`'s type and core's `crypto/BlobMeta.kt` digest (`MediaUploadTest`), of Depot's `depot/FileView.kt` and core's
  `blob/Sniff.kt` and `blob/DownloadName.kt` (`FileViewTest`), of Depot's `depot/FileModel.kt` with its `FileRights` and
  `ShellModel.downloadAs` (a file downloads as itself, any other node as its ZIP) (`FileModelTest`, over a file the test
  plays), of Depot's `depot/DepotUploads.kt` with `DepotFiles.offerFor` and `collision` (`DepotUploadsTest`, over a level the
  test plays, on virtual time; a retry fills the node a failed run made, as the web's job does) and `depot/DropBoxPage.kt` (`DropBoxPageTest`), and of core's `session/NodeRekey.kt` frontier and what it
  leaves to another device (`NodeRekeyRulesTest`) and Memories' part of it (`MemoryRekeyTest`: the web's `rekey.test.ts` twinned, and core's whole driver over a played server on the cross-surface fixture's meta — every plaintext and `K_blob` kept, the banner's wraps moved in the one meta core seals; live, `MemoryRekeyLiveTest` as a throwaway with a member, `VEYQ_LIVE_THROWAWAY_ENV`: a Memory left due by a link's close, pulled forward by the member's upload, every medium and the banner opening after), of a Memory's download and copy (`MemoryExportTest`, `MemoryCopyTest`: the web's `exportImport.test.ts` cases twinned; `MemoryDownloadFixtureTest`: the download the web's `exportImport.test.ts` imports, `src/web/src/features/memories/fixtures/app-memory-download.zip`, rewritten on a deliberate change with `VEYQ_WRITE_MEMORY_FIXTURE=1 ./gradlew :core:jvmTest --tests '*MemoryDownloadFixtureTest*' --rerun`; live, `MemoryExportLiveTest` as a throwaway: a folder downloaded with its Memory, the Memory copied and read back to the byte), of the marks, the filter and the contributions (`ItemMarksTest`, `GalleryFilterTest`, `BucketsTest`, `MarksAndBucketsOfflineTest`: the web's `itemFavorites`, `galleryFilter`, `media.buckets`, `MemoryBuckets` and `useUploaderNames` tests twinned, and a kept Memory's badges and guest offline; live, `MarksLiveTest` as a throwaway with a member: two marks counted, each mine only for itself, a member's sub-bucket named and filled), and of core's `offline/` store (ADR 0140 decisions 2, 3 and 11) with
  `blob/DeviceFiles.kt` (`OfflineStoreTest` over a real temporary directory: no plaintext, blob id or node id on disk, an
  entry moved under another name or into another account's store refused, a header under another Master Key starting
  the store empty, a torn shard write leaving the previous shard; `OfflineWipeWiredTest`: sign-out, Stop trusting and
  removing the device wipe it, an interrupted wipe finishes at the next start; `OfflineManifestLoadTest` prints the
  manifest's load at 100,000 entries as `veyq-measure:`, the bound D2 names, never asserted), and of the read path through
  it (ADR 0140 decisions 4–8): `OfflineReadPathTest` over a server the test plays with real seals (`PlayedTenant`, a switch
  that cuts the network) — a gallery opened from the store after an unlock with the server unreachable, a newer listing
  replacing the kept one (a trashed medium gone), the sweep after a `403` (a left scope's frames), a blocked node and a
  suspended tenant dropped, a wrap not served and a refused refresh wiping the store at resume and at reconnect, the shell
  read-only offline, a store closed before its wipe —, `OfflineLimitTest` (the least recently viewed evicted, a pin never,
  the limit lowered or `0`, a medium kept in batches) and the JVM's `KeptReadsTest` (no kept body names or describes a
  token or an address: derived from the generated models of `KeptRead` and the contracts' text); the pins and their sync
  (ADR 0140 decision 9): `OfflinePinsTest` over `PlayedTenant` — the size before the first byte, the fetch (tiles, a
  video's original, never a photo's), a medium added kept at the next sync, an interrupted fetch continued, a re-key that
  fetches no frame (counted), an unpin that keeps what another pin reaches, a trashed node's pin dropped with its notice, a
  blocked node's and a suspended tenant's kept without content, one store per account in the process; live,
  `LiveOfflineTest` (`VEYQ_LIVE`: a gallery viewed online, a medium trashed from another session, the account unlocked
  again with the network cut) and `LivePinsTest` (a Memory pinned through the session's door, a photo added from another
  session kept after the next online open, its folder's subtree re-keyed with no frame fetched again, opened offline);
  a Pot and a space's media (ADR 0153 decisions 6 and 7): `OfflinePotTest` (a Pot opened offline as of its read, its
  settings refused, a newer ledger replacing the kept one — an erased record gone —, an entry written after the open kept by the
  write's whole re-read, #1038, a download keeping no receipt), `OfflinePotPinsTest` (a pinned Pot surviving Clear cache,
  search offline over a never-opened Memory's kept `SCOPE_MEDIA`) and `OfflineBannerTest` (the banner's time the open
  page's own); the writes made offline (ADR 0153 decisions 1–5): `OutboxTest` (an intent sealed, the directory grepped for a
  queued note and a blob's marker, kept by eviction and Clear cache, wiped by a refused refresh, carried across a
  rotation), `QueuedTest` (each outcome over a played server — sent, re-sealed under a new node key, held, refused,
  waiting after a transport failure, `id_taken` — and the closed list derived from the senders' operations, none of the
  never-queue column), `QueuedMemoriesTest` and `QueuedDepotExpensesTest` (media waiting for a chapter made offline, a
  `K_blob` wrapped at the send, a Pot entry's heads as the person saw them, the held editor), `QueuedOverlayTest` (each
  model's queued rows, the tray, the banner, the reconnect's notice, the loss's ask, the unlock's forget always asked, New offline) and `AppleQueuedTest`
  (the Swift app's states by value, *Save a copy* into a path); live, `LiveQueuedTest` (a chapter, two photos and an
  entry with a receipt queued offline and sent). The sync in the background (ADR 0153 decision 8): `BackgroundRunTest`
  (a login-level account resumed with one refresh, its queue sent, then its pins, closed with its keys zeroed; a
  presence-level and a password-trusted one never run and nobody asked; a refused refresh ends the record; no server,
  nothing opened; the deadline between writes; an account open in the process used, never opened twice; the switch),
  `BackgroundSyncWireTest` (the bridge: no switch on a desktop) and, on Apple, `AppleBackgroundTest` (the app-refresh
  task's cancel stops the run between writes, the keys zeroed; a locked Keychain is a closed key, never a missing one).
  The gates (ADR 0154 decision 1): `GatesInTheCoreTest` (the one drop, a
  row's target, a name dialog's typed answer), `SessionModelTest`'s follow after a reach ended, `GuestDoorsTest` (a guest
  named at the write); the bridge's re-judgement of every upload call in `DispatchTest`.
  The QR reader (`qr/`, a port of ZXing's QR path; its `NOTICE` beside it) changes only with ZXing's corpus still at
  upstream's thresholds: `QrCorpusTest` (JVM; `:core:fetchQrCorpus` fetches the images into `build/qr-corpus`, each held to
  its SHA-256 in `core/qr/zxing-corpus.sha256`, so the first run needs the network) and `QrDecoderTest` (every target, over
  the web's own codes in `commonTest/resources/qr`, written once by `core/qr/make_fixtures.py`). The writer (`QrEncoder`,
  `QrPng`) is held by `QrEncoderTest` (every text read back by the reader, level M, the quiet zone, version 40's 2331 bytes
  and one more refused), `QrPngTest` and the JVM's `QrPngImageTest` (`javax.imageio` reads the same modules), which also
  holds the web's interop fixture (`src/web/.../pairing/__fixtures__/core-pairing-code.png`, read by the web's `jsqr` in
  `coreQrCode.test.ts`) to what `QrPng` writes: a deliberate change to the writer rewrites it with
  `VEYQ_WRITE_QR_FIXTURE=1 ./gradlew :core:jvmTest --tests '*QrPngImageTest*'`. The scan model `qr/QrScan.kt` is held by
  `QrScanTest` over a decoder the test plays (one decode in flight, a foreign code skipped, the first accepted one
  settling, `close` winning over a decode that does not stop, an oversized frame refused, `ready`), and what a camera
  hands it by `QrFramesTest` (a plane fitted to the 1280 px edge at its stride, the timed decode never saying the text)
  and Apple's `AppleQrTest` (a plane through `NSData`).
  The Emergency Kit's read (`en.account.key-model` § The Emergency Kit) changes only with the case that pins it: the token
  by `EmergencyKitTest` and the conformance runner's reader half of `emergency_kit_token` (each case read back, each refused
  token refused; the writer half is the web's, the apps write no kit); the read order and the tolerant PDF reader by
  `KitImportTest` (synthetic PDFs, pages drawn with real codes by `QrEncoder`) and `InflateTest`; the web's three kit PDFs
  by `KitFixtureTest` (JVM, the pages drawn by Apache PDFBox, test-only) and `KitFixtureNativeTest` (Apple, steps 1, 2 and 4);
  the held key's lifetime (one rule: the key lives exactly as long as the gate shows a kit) and the scan's `accepts` by
  `SessionModelTest`. The account's Settings page by `AccountSettingsTest` (the web's `SessionsPanel` orderings,
  `uc.account.sessions` E1–E5, over a played door).
  The search (`search/`, ADR 0146) changes only with the vectors that pin it, and is the web's too (ADR 0155: the web
  draws it through `@veyq/core-js/search`, `jsMain/…/search/web/`): a rule of the fold, the query or the order by
  `SearchVectorsTest` (`contracts/platform/search/v1-vectors.json`; a changed rule rewrites the file from the core's own
  answers, `VEYQ_WRITE_VECTORS=1 ./gradlew :apps:memories:jvmTest --tests '*SearchVectorsTest*'`, byte for byte where nothing
  changed) and `SearchRulesTest` (the web's former unit cases: chip edges, ranks, the matcher's memory by identity,
  `firstRanked`), then `@veyq/core-js`'s check (the façade over the same vectors, the web's collator crossing, the slice
  check) and the web's `vectors.test.ts`; the field's model by
  `SearchModelTest` (the visible spaces only, the open Memory's own photo winning, a result opened where it lives, chips,
  people and settings, a failing listing named), Memories' space walk by `MemoriesSearchWalkTest` (every `K_blob`, drop
  seed and `K_up` it unwraps zeroed, a thrown walk too) and the gallery's request and contribution by `GalleryModelTest`;
  `scripts/validate_mobile_search_names_no_application.py` keeps the package free of an application. The node tree's rules
  (`tree/`: a level's order, equal names numbered, a name's sibling collision, the move's plan; the web's through
  `@veyq/core-js/tree`, `jsMain/…/tree/web/`) change only with `contracts/platform/tree/v1-vectors.json`: `TreeVectorsTest`
  (`:composition`, the apps' kind table held to the file's; `VEYQ_WRITE_VECTORS=1 ./gradlew :composition:jvmTest --tests
  '*TreeVectorsTest*'` rewrites it byte for byte where nothing changed) and `TreeRulesTest`, then `@veyq/core-js`'s check and
  the web's `tree.vectors.test.ts`. Its code reached from the façade carries no `Long` and no enum (the web's bytes, ADR 0155
  § The node tree's slice). Expenses' rules (`apps/expenses`: the format, the codec, the ledger and its check, money as text and as
  typed, the day's rates; the web's through `@veyq/core-js/expenses`, `apps/expenses/src/jsMain/…/expenses/web/`) change
  only with `contracts/expenses/v1-vectors.json`: `ExpensesVectorsTest` (`commonTest`; `VEYQ_WRITE_VECTORS=1 ./gradlew
  :apps:expenses:jvmTest --tests '*ExpensesVectorsTest*'` rewrites it byte for byte where nothing changed),
  `ExpensesRulesTest`, `LedgerRulesTest`, `BigTest`, then `@veyq/core-js`'s check (its `expenses.test.ts`, the decode cases
  through Expenses' own conformance binary, `DecodeRun.kt`) and the web's `features/expenses/vectors.test.ts`. Code a
  façade reaches matches a pattern through `text/Pattern` (the engine's `RegExp` on JavaScript), never Kotlin's `Regex`, and
  writes base64 through `crypto/b64`, never `kotlin.io.encoding.Base64`: either, once reached, ships in the standard
  library's file with every entry (ADR 0155 § Expenses' move); a `Long` on its hot path is emulated (`Big` is the engine's
  `BigInt` there). Depot's rules the web draws (`apps/depot`: `FileView.decided`, what an opened file is; `FolderUpload`'s
  plan over any entry; `SvgView`'s raster and zoom steps; the web's through `@veyq/core-js/depot`,
  `apps/depot/src/jsMain/…/depot/web/`) change only with `contracts/depot/v1-vectors.json`: `DepotVectorsTest` (`commonTest`;
  `VEYQ_WRITE_VECTORS=1 ./gradlew :apps:depot:jvmTest --tests '*DepotVectorsTest*'` rewrites it, a plan's `tokens` from the
  apps' real foldings), `FileViewTest`, `FolderUploadTest`, `SvgViewTest`, then `@veyq/core-js`'s `depot.test.ts` and the
  web's `features/depot/vectors.test.ts`; a stdlib collection member the plan reaches first ships with every platform entry
  (ADR 0155 § Depot's move: +131 B gz). Memories' rules the web draws (`apps/memories`: `MediaGridLayout`'s geometry and display
  aspect, `MemoryLocation.medoid`, `Participants.merge`, `music/Frames`' headers, chain and ADTS count, `music/Wav`'s header,
  samples and ends; the web's through `@veyq/core-js/memories`, `apps/memories/src/jsMain/…/memories/web/`) change only with
  `contracts/memories/v1-vectors.json`: `MemoriesVectorsTest` (`commonTest`; `VEYQ_WRITE_VECTORS=1 ./gradlew
  :apps:memories:jvmTest --tests '*MemoriesVectorsTest*'` rewrites it byte for byte where nothing changed),
  `MediaGridLayoutTest`, `WavTest`, `FramesTest`, `ParticipantsTest`, then `@veyq/core-js`'s `memories.test.ts` and the web's
  `features/memories/vectors.test.ts`. What the façade reaches is `internal` beside the public rule (`justifyInto`,
  `medoidAt`, `adtsCount`, `endBytes`): a `Layout` or a companion holding a platform class, once reached, ships with every
  platform entry (ADR 0155 § Memories' move D6: +462 → +106 B gz). Live,
  `SearchLiveTest` (`VEYQ_LIVE`: a Memory with a date, a place, a participant and a photo searched from another space,
  the photo opened through its gallery's request, a rename seen after a focus, an idle focus one `304` per tree and
  listing; the Memory purged). Its bounds are `SearchVolumeMeasure`'s, opt-in: `VEYQ_MEASURE=1 ./gradlew :apps:memories:jvmTest
  --tests '*SearchVolumeMeasure*' --rerun` (and `:apps:memories:macosArm64Test`), printed as `veyq-measure:`.
- `./gradlew :bridge:jvmTest` — the bridge (ADR 0123's Consequences, the bridge):
  - `DispatchTest` covers the way in, over a door the test plays: the host reached by a reply that arrives before the
    start returned (`Started`, `veyq_init`'s order) and a silent host's ask failed (`Host.Silent`, a call answered
    `Failed`, never left unanswered), a reader read backwards in uneven ranges and closed
    with the tenant, a picture's bytes and its refusal, a file's page and its Save a copy (`File.*`, `Watched.File`/`Save`,
    `Save.Cancel` over a played file: the bytes and type the core's, a save watched as soon as it is answered, a cancelled
    one leaving nothing, a FILE's header download the file itself; `File.Reader` over a played medium: its ranges the
    file's across a frame's edge and at the end, refused where no medium shows, closed with its page and its tenant), the
    uploads by path (`Upload.*`, `File.ChooseReplace`, `Watched.Uploads` over a played level: each path read at offsets a
    frame at a time, never whole, answered once queued, the core's offer said and taken, a folder walked with its link said,
    a replace chosen first and answered stale, a cancel, a retry, Cancel all, a batch closed; a file page's Replace in its
    header's plan), a drop box's page (`DropBox.*`, `Watched.DropBox` over a played page: read anew on each revision, a delete
    refused until asked and trashed with a guest folder's facts, a move out's sheet) and the top level's share
    (`Share.OpenTopLevel`), and every call of a node's header and its sheets (`Header.*`,
    `Trash.*`, `Move.*`, `Share.*`, `Report.*`, `Cover.*`), and a Pot's (`Pot.*`, `Watched.PotLive`) and its entry editor's
    (`Editor.*`, `Watched.Editor`, over a played Pot: edits applied in the order sent, a save answered once its write
    ended) with its receipts (`Editor.AddReceipts`/`DropReceipt`, `Receipt.Open`/`Pages`/`Save`: a path that does not
    open, a file past the cap read no further, the 101st refused, nothing left at a path on a failure), its settings
    (`PotSettings.*`, `Watched.PotSettings`: each change answered `Stored` once its write ended, an erase only once asked,
    a closed Pot closing them) and New pot (`PotCreate.*`, `Watched.PotCreate` over a played sheet: the name applied in the
    order sent, the members of the space chosen, the refusal in the answer), each bitten by making it a no-op.
  - `LinkDispatchTest` links two bridges with each other over a played relay (core's `PlayedServer`), as two hosts drive
    them: both directions through `Link.*` and a link's `Scan.*`, the code read back from `Link.Code`'s PNG as a camera
    would, the new bridge's account open after; a blank name, a second or a racing confirmation (32 at once delegate once),
    a short or second code refused `NOT_TAKEN`; a close while the grant is spent still opening the account; a tenant switch
    closing the trusted link and stopping its polls; nothing sent outward carrying the code's text, a handle or a token.
    With `VEYQ_LIVE`, `LiveLinkBridgeTest` links two bridges over the real core both ways (the trusted Settings listing the
    linked family by its name), every device taken off after (`LiveRun`); without it both report skipped.
  - `KitDispatchTest` reads a kit by path over a played host through a real `Host` and the web's fixtures: a token in the
    bytes with no host request, the printed kit drawn page by page by the host (`Pdf.*`, `Picture.Luma`, the pixels as
    the reply's payload), a path that does not open or a file past the cap with nothing asked, a `KIT` scan skipping
    foreign codes, no update carrying `veyqkit:` or the key. `DispatchTest`'s `anAccountsSettings…` and
    `signOutOnASettingsPage…` drive the Settings page's calls.
  - `WireTest` writes and reads back a sample of every variant of every sealed type the wire reaches. The samples go
    to `build/generated/bridge/samples`, which the Rust test reads.
  - `SearchDispatchTest` drives the search (`Search.*`, `Watched.Search`) over a played tenant under the real
    `SearchModel`: the text in the host's order, a chip chosen and taken back, a photo opened with its gallery's request,
    a settings result naming its section, and the search disposed with its tenant (its watch delivering null).
  - `SecretFreeSchemaTest` checks that nothing the core sends has a field named like a key, seal, token, secret or
    password, and that no byte array travels in JSON (a field, a list's element, a map's value). An address crosses
    outward only in a field it names: a share link's, a key by its `#k=` (`linkAddresses`), and a public page's
    (`publicAddresses`); a new one is added there by name, never as a blanket rule. No field anywhere is named like a
    pairing secret (a handle, payload, grant, envelope, channel, transport or marker), and a device link's outward shapes
    carry exactly the fields it names.
  - `BridgeHeaderTest` holds `bridge.h` against Kotlin/Native's headers, Linux's and mingw's.
  - `NetLogTest` holds a debug build's request log (inbox #947): one line per outside request, none for `*.localhost`, no
    header's value and no presigned query written.

  A root or sealed variant added to the wire is in the samples by derivation. With `VEYQ_LIVE` set,
  `--tests '*LiveBridgeTest*'` signs in through a `Call` and reads the shell, Home's groups, Search and every seeded
  Pot over the real core, the principal's picture through `Avatar.Picture` (its SHA-256 the core's own read's), and
  downloads Amsterdam through `Pot.Download`, every payload to the manifest. It is the only proof of the shell's, Search's and the Pot's dispatch, so a change there
  runs it live. Its header cases (`aFolderIs*`, `aPotIsCopied*`, `aLinkIs*`, `aCover*`) run with `VEYQ_LIVE` alone and
  clean up what they made (`aPotIsPolled*` too: an `App pot <n>` copy polled, settled and restored, then purged; `anEntryIsWritten*`: an `App pot
  <n>` copy written through the editor's calls — every kind, the split's modes, a rate filled, a refusal, a stale save, a
  delete — each read back from a fresh open, then purged; `aReceiptIs*`: an `App pot <n>` copy with a JPEG and a PDF
  attached by path, opened and saved to their SHA-256, one taken off, and with `VEYQ_LIVE_RECEIPT_NO_ROOM=1` the tenant's
  quota set to one byte for a save that names its receipt left out, put back however the run ends; `aPotIsCreated*`: an
  `App pot <n>` made by New pot in a folder of its own with a member and a typed person, set up through the settings'
  calls — currency, a category, a person to its erase, another member, the currency refused after an entry — and copied,
  the copy read back as the original, the folder with both purged); `aReport*` needs `VEYQ_LIVE_REPORT_BRIDGE=1` (it leaves one report: run it once),
  `aCopyWithoutRoom*` `VEYQ_LIVE_NO_ROOM=1` while `DepotLiveTest` holds the one-byte quota, `aFileIsShownAndSaved*` (an `App
  depot <n>` filled by the core's upload in a second session, its JPEG, text and PDF shown by call at their SHA-256, a 300 MiB
  file saved and a second save cancelled, then purged), `aMediumIsRead*` with `VEYQ_LIVE_MEDIUM=<a video file>` (made by
  `ffmpeg` here; uploaded by path into an `App depot <n>`, its reader's ranges by call at the start, across a frame's edge,
  in the middle and at the end held to the file's, then purged), `aDesktopPassFolder*` with `VEYQ_LIVE_DEPOT_PASS=<name>`
  (not a check: a desktop pass's Depot folder at the personal top level, filled, with `VEYQ_LIVE_DEPOT_PASS_MEDIA=<file>,…`
  media by path beside; `VEYQ_LIVE_DEPOT_PASS_PURGE=1` purges it), and
  `filesAndAFolderAreUploadedByPath*` with `VEYQ_LIVE_UPLOAD=1` (it moves more than 2 GiB: files and a nested folder by path
  read back at their SHA-256, a replace offered and taken, one raced by a second session answered stale, a cancel and a retry,
  a 2 GiB + 1 byte file uploaded and saved back, a folder upload said not to fit under the one-byte quota, put back however it
  ends; the folder purged), `aDropBoxIs*` with `VEYQ_LIVE_DROPBOX_GUESTS=<file>` (a drop box made by `Share.OpenTopLevel`, its link
  written to that file for guests a script drops through the web's guest page meanwhile — two, "App guest A" and "App guest B",
  `VEYQ_LIVE_DROPBOX_WAIT_S`, default 300 —, shown only through `Shell.Refresh`, one moved out, one deleted after asking, a READ
  link on a file; everything purged), and
  `theLinksOfAFolder*`
  writes a desktop pass's links out for the web's guest page — each case's doc says what it reads.
- `python3 linux/run.py <verb>` — everything Linux. From the repository root the launcher runs the same verbs as
  `./gradlew linux:coreTest`, `linux:bridge`, `linux:build` and `linux:run`. The Kotlin is cross-compiled here by this
  build's Gradle, and the rest runs in the Fedora 44 image or, for `build` and `flatpak`, the GNOME SDK (Docker). Each verb is in `run.py`'s docstring:
  - `test [--tests <pattern>]` runs the core's Linux test binary. That is the whole common suite, the conformance over
    libsodium, `NormalizationTest` and `WallClockTest`; any change to the suite, to `nfc`/`nfd`/`nfkd` or to the wall clock
    runs it. It runs inside a session bus of its own with gnome-keyring-daemon, whose login collection a password drawn
    in the container unlocks, so `LinuxDeviceKeys`' contract runs over a real Secret Service; without `--tests` the
    Secret Service probe runs twice more, without a session bus and with `libsecret-1.so.0` moved away.
  - `bridge` checks `libveyq.so`'s exports and runs the C smoke.
  - `build` generates the bridge's Rust, the words and the theme, then runs `cargo clippy -- -D warnings`,
    `cargo test` and `cargo build` in the GNOME 51 SDK the Flatpak ships on (ADR 0139 decision 4): flatpak-builder builds
    the Flatpak's modules before the app (`--stop-at`, from its cache) and cargo runs in that build directory (`flatpak
    build`), so the app links against the runtime's GTK and libadwaita and the manifest's poppler. One test is skipped
    there (`SANDBOX_SKIPS` in `run.py`: glycin needs a portal a build's sandbox lacks); `run` still builds and draws in
    the Fedora 44 container, a pass's environment.
    Its rustc of the library's tests can be SIGKILLed by the Docker VM's memory (7.7 GiB): five times across one day's phases
    (2026-12-07), each green on a rerun with nothing changed. A red build that ends in a killed rustc is run once more
    before it is read as the change's.
  - `run [--port N] [--devlogin [--fill|--unlock]] [--no-secret-service | --home VOLUME]` serves the app under `gtk4-broadwayd` at
    `http://127.0.0.1:8095`, for the browser pane. `LANGUAGE=de VEYQ_LOCALE=de_DE.UTF-8` gives German, and
    `ADW_DEBUG_COLOR_SCHEME=prefer-dark` gives dark. It runs under a session bus with gnome-keyring-daemon, its home's
    data (the device store, the keyring and the password it opens with) on the volume `veyq-linux-home`, so a second
    start resumes what the first trusted; `docker volume rm veyq-linux-home` starts from nothing. `--home` names another
    volume, so a pass that keeps a trust keeps it in a home of its own and removes that after. `--no-secret-service`
    runs without both (nothing offered after the sign-in, every start signs in). `--fill` only fills the sign-in, for
    a pass to press it; `--unlock` hands the password alone to a password-trusted account's unlock and fills Manage's
    way back to the password once (the pass presses its button). The app's stderr says `session <gate>, offer: […]`,
    `offer answered: …` and `manage …: Done`/`Refused …`: read it before each shot.
  - `lock` writes `Cargo.lock` anew.
  - `flatpak [--arch aarch64|x86_64]` builds the Flatpak bundle (ADR 0139) into `build/linux/flatpak/`: the release
    library and the generated sources here, then flatpak-builder in `linux/flatpak/Containerfile`'s image (privileged)
    against the runtime `linux/flatpak/runtime.pins` names, `appstreamcli validate` and `flatpak-builder-lint` (red on
    anything `lint-exceptions.json` does not name). The runtime, SDK and Rust extension live in the volume
    `veyq-flatpak-<arch>` (about 6 GB), each brought to its pin from our private copy or from Flathub, which keeps a
    commit for about ten days (`runtime-copy`; a `docker login ghcr.io` that may read the package, for an older pin;
    `runtime-heads` reads Flathub's current commit of each pinned ref, which `scripts/flatpak_pin_follow.py` moves the
    pins to every Saturday, ADR 0139 decision 2), flatpak-builder's cache in `veyq-flatpak-state-<arch>-<checkout>` (state and cargo target one per checkout: two worktrees building at once mixed their crates, 2026-11-18); the first run downloads
    them. The app id is `desktop-identity.json`'s, never spelled elsewhere. `--smoke` installs the bundle in that
    container, starts it headless in its sandbox (the runtime's `dbus-run-session` and `gtk4-broadwayd`) until it logs
    `session SignIn`, and uninstalls it with its data; `--prebuilt` takes what `inputs` left in the tree instead of
    running Gradle and the generators.
  - `inputs [--arch …]` is `flatpak`'s half outside the sandbox alone: the release libraries (both architectures by
    default), the bridge's Rust, the words and the theme. CI's `app-inputs` job runs it on x86-64 Linux and the `flatpak` job
    runs `flatpak --prebuilt --smoke` on each architecture's runner (ADR 0139 decision 10).

  With `VEYQ_LIVE=http://veyq.localhost:8080`, `test --tests '*LiveSignInTest*'` and `bridge` sign in as the seeded
  principal, and `run --devlogin` signs the debug build in through its own sign-in. The backend picks the tenant from
  the Host, so the container keeps the origin's name: socat forwards it to the host. The principal comes from
  `.run/.env`, which a worktree does not have: give `VEYQ_ENV_FILE=<main checkout>/.run/.env`. A pass that moves a
  blob (a cover, a receipt) sets `VEYQ_LIVE_STORE` to the object store's public endpoint, a dev instance's Vite origin
  (`http://veyq.localhost:8081`), whose port is forwarded too; without it no blob goes up from the container.
- `python3 windows/run.py <verb>` — everything Windows; from the repository root `./gradlew windows:coreTest`,
  `windows:bridge`, `windows:build` and `windows:run`. The Kotlin is cross-compiled here; what needs Windows runs on the
  Windows host over ssh (`VEYQ_WINDOWS_SSH`, which has no default: an ssh `Host` of the developer's own `~/.ssh/config`, e.g.
  the test VM of native-apps § Open, or `user@host`; `VEYQ_WINDOWS_KEY` only if ssh does not find the key itself), into `F:\veyq\` there,
  where the tree goes as a tar of this working tree. Each verb is in `run.py`'s docstring:
  - `test [--tests <pattern>]` runs the core's Windows test binary there: the common suite, the conformance over
    libsodium, `NormalizationTest`, `WallClockTest` (the host's zone must be W. Europe Standard Time). Any change to the
    suite, to `bridgedMain` or to a C library's build runs it.
  - `bridge` links `veyq.dll`, holds its export table to `bridge.h`'s six and `veyq_symbols` (`objdump -p`, here) and
    runs the C smoke there.
  - `build` generates the C#, the words and the theme, gates every NuGet package (`dotnet package list --deprecated`
    and `--vulnerable`, here), runs `Veyq.Bridge.Tests` here, and there builds the app and `Veyq.Drive` and runs
    `Veyq.Bridge.Tests` and `Veyq.Tests` as x64 processes.
  - `run [--width W --height H] [--devlogin [--fill|--unlock]]` builds the app, starts it in the host's logged-on
    session and holds the tunnel to the backend until Ctrl+C (run it in the background). `VEYQ_LANGUAGE` (`en-US`,
    `de-DE`) and `VEYQ_THEME` (`light`, `dark`) set a debug build's. `--fill` and `--unlock` are Linux's. The log says
    `session <gate>, offer: …`, `offer answered: …`, `level: …` beside an unlock and `manage servers: <method per
    server>`.
  - `hello-probe [--check] [--timeout S]` runs `WindowsDeviceKeys`' Hello half (`mingwTest`'s `HelloProbe`) in the
    logged-on session: a seal and an open each ask for the PIN, which **the person at the host's console enters — an
    agent never types one**; then an open within the 15 s window (not asked), one after it (press Cancel: `cancelled =
    true`), and the key deleted. It waits for the probe's process, never a clock sized for a machine, and fetches the
    outcome last (`build/windows/hello-probe.txt`). `--check` stops before the first key: Hello's availability in that
    session, no prompt. Brief the person on every prompt the run may raise first, the uncertain ones marked.
  - `drive <step>...` prints the app's log, then runs `Veyq.Drive`'s steps (`tree`, `invoke <id>`, `select <id>`,
    `set <id> <text>`, `key`, `type <id> <text>` and `press <id> [keys]` (a system dialog's entry and button), `scroll <id>
    [percent]` (a ScrollViewer through UIA's ScrollPattern), `wheel <id> [notches]` (the mouse wheel over it, SendInput: a
    person's scroll; both print where the view stands then and 2 s later, and what holds the focus), `range <id> <percent>` (a slider's RangeValue, one move) and
    `slide <id> <from> <to>` (a mouse drag across an element, percents of its width: the device link's slide), `explorer <x> <y> <w> <h> <path>` and `drag <id|@x,y>
    <name>|<name>…` (an Explorer window placed beside the app, its items dragged with SendInput's mouse onto an element),
    `hovershot <file>` (the screen while the next drag is held), `click <x> <y>`, `screen <file>`, `droptargets`, `size`,
    `maximize`, `wait`, `sleep`, `shot <name>.png`, `sweep <x1> <y1> <x2> <y2>` (a press moved and released on the screen: a text selected by hand), `listen` and `heard` (UIA's notification events, what Narrator reads)) and prints what each saw. Read the log and the tree first; a `shot`
    (to `build/windows/shots/`, as `screen` and `hovershot` land) is the proof, not the probe. `droptargets` proves
    nothing for WinUI: it listed no OLE drop target while Explorer's drops landed (2026-11-13). Each step is one
    argument, quoted whole (`drive "select home" "sleep 1500"`): unquoted, `drive select x sleep 1500` ran nothing and
    printed nothing (2026-12-07). A pass runs at the harness's default window first (720 px high): a dialog sized for a
    big window pushed its buttons below that one's edge, so a dialog's content is sized from the window it opens in.
    `Veyq.Tests` compiles only the app's files it links, so a rule a test holds lives in a file of its own beside its
    page (`MediaTrashText`, `PotTrashText`), never inside the page's class.
  - `package [--sign [PFX]] [--smoke]` builds the MSIX (ADR 0139 decisions 6 and 7): the release DLL, the manifest
    filled from `Veyq/Package.appxmanifest.in` (identity from `desktop-identity.json`, version from the tree), the
    tests in Release there, the app in Release as an unsigned self-contained x64 MSIX through the Windows App SDK's
    MSBuild tooling, fetched to `build/windows/package/`. `--sign` signs a copy with the locked build tools' `signtool`
    (a PFX here with `VEYQ_MSIX_PFX_PASSWORD`, else a development certificate made on the host) and is red unless
    `AppxBlockMap.xml` stays byte-identical; `--smoke` installs it, starts it by its AUMID to its sign-in and uninstalls
    it. `drop-dev-cert` removes the development certificate from both stores there. `--prebuilt` takes what `inputs`
    (the release DLL, the generated C#, words and theme with the MSIX's images) left in the tree; CI's `msix` job runs
    `package --prebuilt --sign --smoke` with `VEYQ_WINDOWS_SSH=local`, the runner itself as the Windows host (no ssh, no
    scheduled task: the job's own session deploys, and the install says which session that is first).
  - `register` registers the scheduled tasks `veyq-app` and `veyq-drive` once per Windows host. It is the host owner's
    step: a persistent change on a machine. A pass beside another names its own directory (`VEYQ_WINDOWS_DIR`) and its
    own tasks (`VEYQ_WINDOWS_TASKS=<suffix>`: `veyq-app-<suffix>`, `veyq-drive-<suffix>`, run against that directory);
    the default tasks run `F:\veyq`'s drive and files only, so a pass in another directory cannot launch through them. It
    registers its two with `register` and unregisters them after (`Unregister-ScheduledTask -Confirm:$false`).

  With `VEYQ_LIVE=http://veyq.localhost:8080`, `test --tests '*LiveSignInTest*'` and `bridge` sign in over WinHTTP, and
  `run --devlogin` signs the debug build in through its own sign-in; the principal comes from `VEYQ_ENV_FILE` and a
  blob's way from `VEYQ_LIVE_STORE` (tunnelled beside the backend's port) as for Linux. A pass starts from a state it
  sets (`select home`), never the one the app reopened.
- `VEYQ_LIVE=http://veyq.localhost:8080 ./gradlew :core:jvmTest :core:macosArm64Test --tests '*LiveSignInTest*'` —
  signs in to a running dev instance as the seeded principal on both paths and reads its spaces, objects and
  favorites (`./gradlew backend:seed` at the repository root first). Every live case leaves the account as it found
  it: a JVM case (core's and `:bridge`'s) takes its devices from `LiveRun` (`testing/src/jvmMain`) and calls its
  `removeAll` in `@AfterTest`, which signs in once more as each device and runs `VeyqAccount.removeThisDevice` (its
  wraps, its families, its register entry); a native case calls `removeThisDevice` in a `finally`. A new live case does
  the same — a run that skipped it filled the principal's wraps to the server's limit and its register with test names.
  `--tests '*LiveRunTest*'` holds it (the families and wraps counted before, during and after, the register compared by its entries — at its cap the meter's and the case's sign-ins each evict the least recently seen one, as every sign-in there does; run alone). With `VEYQ_LIVE_MEMBER=1` as well,
  `--tests '*MemberLiveSignInTest*'` signs in as the seeded second member (`VEYQ_USER2_*`), whose TENANT grant the
  owner signed, so it opens only through the key check; the owner starts that run, since that password may be one a
  person chose. `--tests '*DeviceTrustLiveTest*'` walks the device trust (ADR 0123 decision 8) as the seeded principal:
  the password trust, the login level (nothing asked), a resume, the presence level (the login wrap gone), a resume
  asked once and a cancel, the way back to the password trust (a wrong password refused), the register's join,
  sign-out; it removes what it enrolled. The core's JVM tests read the principal from `VEYQ_ENV_FILE` (a worktree:
  `<main checkout>/.run/.env`); with a missing file they are red, which tells a live run from a skipped one. A
  store change runs it with `:bridge:jvmTest --tests '*LiveBridgeTest*'` (the same walk through the bridge's calls).
  `LiveSignInTest.aKitPdfSignsThePrincipalInWithAnEmptySecretKey` and `LiveBridgeTest.aKitSignsInByPathWithAnEmptySecretKey`
  sign in through a kit PDF built in memory (or under `build/`, removed in a `finally`) from the principal's values, never
  printed; `LiveAccountSettingsTest` and `LiveBridgeTest.anAccountsSettings…` read, rename and sign out a fresh login of
  the principal — "Sign out every other" only with `VEYQ_LIVE_OTHERS_ENV=<env file>` of a throwaway account, never the
  principal. **A live case skips by a JUnit `Assume` before `runTest`, never an early `return@runTest`**, which reported
  two live files as passed on every plain run: the test XML then says `skipped`.
  **A live case or a pass that changes the account — a password, an address, a key replacement, an erasure, a profile,
  a verification — runs as a throwaway, never as the seeded principal or member** ([ADR 0148](../../docs/decisions/0148-the-apps-account-the-webs-flows-ported-into-the-core-the-kit-written-by-the-core-into-the-file-the-person-chose.md) decision 12): `pnpm run
  throwaway:account -- --out <file> [--with-member]` in `src/web/` makes a fresh tenant `tw-<stamp>.localhost` with its
  owner (and a member through a link invite, so no mailbox is read), writes the credentials to `<file>` (mode 0600,
  outside the repository: the scratchpad), and `--erase <file>` erases them after (the sole-member tenant along; its
  pending erasure listed). `--moderator` also makes the owner a moderator through the Server Owner's own acts
  (appointed, its own acceptance, a fresh epoch minted to every accepted moderator — the principal's password alone used,
  none of its grants opened), and its `--erase` mints the next epoch for the moderators left: `LiveModerationKeyTest`
  (a moderator's key replacement) runs on such a file. `--last-holder` goes on to make it the LAST holder (the Server
  Owner's own client — `.run/.env`'s password and Secret Key, never printed — delivers it every older epoch, then the
  Server Owner is removed; refused on a roster with anyone else), so its erasure must hand every epoch to the Server
  Owner: `LiveLastHolderErasureTest` runs on such a file, and so does a device pass of the erasure's note
  (`--with-member --moderator-is-member` makes the member that holder, for a fixed `--tenant` name the owner must keep
  movable). Its `--erase` restores the Server Owner first where the throwaway still stands and is red unless the Server
  Owner's client opens every live epoch after; `--status` reads the same and changes nothing. The core's such cases read `VEYQ_LIVE_THROWAWAY_ENV=<file>` (`Throwaway`, `testing/src/jvmMain`)
  and **fail**, not skip, on a file naming `.run/.env`'s principal or member; an app pass points `VEYQ_ENV_FILE` at the
  file for `devlogin.py` / `run.py --devlogin`. A machine that resolves no `*.localhost` (the Windows VM) maps one
  fixed name instead, which `--tenant tw-<name>` gives the tenant (the VM's `hosts` maps `tw-win.localhost`, 2026-11-19).
  A deleted tenant keeps its domain until its purge (`409 domain_taken` on a second `--tenant` of the same name,
  measured 2026-11-19), so `--erase` first moves the still-active tenant to `tw-<stamp>-erased.localhost`, and the name
  is free at once (measured: create, erase, create again under `tw-probe2`). A pass that erases in the app erases the
  member there and leaves the owner to `--erase`: an owner erased in the app takes the tenant into its deletion, which no
  move can leave, and the name stays taken until its purge.
  **A pass that chooses a password never asks the real range service.** A dev instance serves Have I Been Pwned's
  address (`core.breached-password`), so a pass blocks it on its own platform and proves *could not be checked* going
  ahead; a hit is `BreachCheckTest`'s (no played range service reaches an app). Android: start the throwaway emulator
  with `-dns-server 192.0.2.1` (a dead resolver) and reach the instance at `10.0.2.2` by address (`ping
  api.pwnedpasswords.com` → unknown host). Linux: `VEYQ_UNREACHABLE=api.pwnedpasswords.com python3 linux/run.py run`
  maps each named host to the container's loopback. Windows: WinHTTP takes no per-process proxy, so the app reaches
  the backend through a port of its own (`ssh -R`) behind a pass-only proxy on the Mac that rewrites the setup answer's
  range address to one under `.invalid` — nothing changed on the VM or the instance (ADR 0151's Consequences,
  2026-11-19). Afterwards grep the app's files and logs for the passwords, the key, the token, the full SHA-1 (upper,
  lower) and its suffix.
  Dev helpers for a device pass (not checks): `VEYQ_DEV_KIT_OUT=<dir> --tests '*DevKitTest*'` writes `dev-kit.pdf` (the
  principal's token in its `Keywords`) and `dev-kit-qr.png`, for a pass to pick or show a camera — kept outside an
  indexed folder (GNOME's Tracker indexes all of `~`; `/tmp` is reached by the chooser's path) and removed after;
  `VEYQ_DEV_SECOND_SESSION=<label> --tests '*DevSecondSessionTest*'` signs in a second session of the principal named
  `<label>` and waits until another device signs it out (a Settings pass's "sign this device out"); with
  `VEYQ_DEV_SIGN_OUT_LABEL`/`VEYQ_DEV_SIGN_OUT_SINCE` it signs out exactly one left-over family of that name.
  `--tests '*PotLiveTest*'` opens every seeded Pot and checks its revisions open, its ledger check passes, its balances
  sum to zero and its space's members read by name; with `VEYQ_LIVE_POT_WRITE=<pot name>` it adds one expense there
  ("App check"), which the web's Pot page then shows — the check that both clients read and write one format. It leaves
  that entry behind in the dev instance. `VEYQ_LIVE_POT_PEOPLE=<pot name>` adds a person there, renames, deactivates and
  removes them (only the erasure record stays); `VEYQ_LIVE_POT_SETTINGS=<pot name>` (a Pot without money entries) switches its
  currency and back and adds an own category ("App category renamed", which stays: categories are never removed).
  `VEYQ_LIVE_POT_THIRD=<pot name>` adds a person "Cleo" who pays 30.00 for everyone, so that Pot settles in more than
  one payment (a desktop pass's Record all); both stay. `VEYQ_LIVE_POT_EDIT="<pot name>|<entry title>"` retitles that entry
  "<entry title> (elsewhere)" from this second session, so a desktop pass's open editor saves stale.
  `VEYQ_LIVE_POT_SEED=<pot name>` (dev seeding) makes that Pot with Anna and Ben at the tenant space's top where none is,
  for a tenant the web cannot fill (LAN mode's); `_WRITE` and `_THIRD` of the same name then fill it.
  `VEYQ_LIVE_POT_CREATE=1` creates a Pot ("App pot <time>") with a name and a member, checks its name is taken then, and
  that a Pot the web created collides with the app's of its name (the slug token is the web's), and moves it to the trash.
  `VEYQ_LIVE_RATES=1` asks the tenant's exchange-rate service (a third party: Frankfurter on a dev instance) for today's table once.
  `VEYQ_LIVE_RECEIPT=<pot name>` adds an entry with a two-frame receipt there through the object store, reads it back
  to the byte and saves the entry without it, so the receipt is dropped (the entry stays). The dev backend's store
  endpoint must be one this machine reaches (`VEYQ_BUNDLED_STORE_PUBLIC_ENDPOINT`). `VEYQ_LIVE_POLL=<pot name>` opens
  the Pot twice, writes an entry ("Poll check") on one and deletes it, and checks the other's live poll sees both (the
  deleted entry stays in the Pot's deleted entries). `VEYQ_LIVE_SWITCH=<pot name>` switches Expenses off for the tenant
  (its owner's switch), checks the Pot reads read only and a write is refused, and switches it back on — with
  `VEYQ_LIVE_SWITCH_HOLD_S=<s>` it stays off that long first, for a UI pass (re-open each app: a tenant's set is read
  when it opens). `VEYQ_LIVE_AVATARS=1` syncs the tenant's profile pictures and checks a second sync asks nothing; a
  picture to open is set on the web's Settings > Your profile. `VEYQ_LIVE_NODE_ACTIONS=<pot name>` pins and unpins the
  Pot (each read back by a fresh session), and creates a Pot ("App trash <n>") that it trashes, restores under its name
  and trashes again — it stays in the space's trash. `VEYQ_LIVE_TRASH=<pot name>` trashes a fresh Pot ("App trash view
  <n>"), reads it in the trash by name, restores it past a Pot of its name under "… restored" and purges it (the Pot
  of the old name stays trashed). `VEYQ_LIVE_MOVE=<root folder name>` moves a fresh Pot ("App move <n>") into that
  folder and back, a fresh session opening it there each time, and checks a move to its place and onto a Pot of its name
  are refused; both Pots stay trashed. `VEYQ_LIVE_LINKS=<pot name>` mints a READ link with a label and a READ_WRITE link
  with a password and an end on that Pot and reads both back listed (they stay); `VEYQ_LIVE_LINKS_OUT=<file>` writes the
  first one's address there, for the web's guest page (a dev link names the backend's port, 8080: open it on Vite's). `VEYQ_LIVE_LINK_OFF=<root folder name>` creates a Pot there with an entry, a receipt and links A and B, switches A off
  — the Pot re-keyed on this device — and checks a fresh session reads the entry and the receipt and writes there at
  once; with `VEYQ_LIVE_LINKS_OUT` both addresses go to that file, for the web's guest page (A opens nothing, B the Pot). `VEYQ_LIVE_LINK_CHANGES=<root folder name>` creates a Pot there with an entry, edits a link in place,
  renews it (the Pot re-keyed, a fresh session still reads the entry) and renews, switches off and deletes a second;
  `VEYQ_LIVE_LINKS_OUT` gets the first one's old and new address (old opens nothing, new the Pot).
  `VEYQ_LIVE_SUBTREE=<root folder name>` (`--tests '*SubtreeRekeyLiveTest*'`) builds a folder there ("App subtree <n>")
  holding a Pot with an entry and a receipt and a folder with a Pot, switches a link on it off — the whole subtree
  re-keyed — then interrupts a second close after its root and resumes it as a member's device does, and reads both Pots
  back each time; everything stays. With `VEYQ_LIVE_SUBTREE_LEAVE=1` it stops at the interruption, for an app to finish:
  start one (the devlogin), then `VEYQ_LIVE_SUBTREE_DUE=<root folder name>` checks nothing of that space is due and
  every Pot of it opens. `VEYQ_LIVE_EXPORT=<pot name>` downloads that Pot as the web's ZIP and reads it back (every payload's SHA-256 against
  the manifest, an entry each, a CSV line each); `VEYQ_LIVE_EXPORT_OUT=<file>` keeps it there, for the web's import (at a
  level: New, Upload files, the archive — the web offers its import). `VEYQ_LIVE_COPY=<pot name>` copies that Pot beside itself (the next free name), checks a fresh session reads the same
  live entries, the same balances person by person and every receipt to the byte, and trashes the copy.
  `VEYQ_LIVE_COVER=<pot name>` sets a drawn JPEG as that Pot's cover, checks a fresh session opens it to the byte, and
  removes it again; with `VEYQ_LIVE_COVER_KEEP=1` it stays, for the web's rows and header. `VEYQ_LIVE_COVER_CROP=<pot name>`
  (`--tests '*CoverCropLiveTest*'`) sets a drawn cover framed on its left half, reads the crop back, frames it on its right
  half by a crop-only write (the blob kept) and removes it — kept with `VEYQ_LIVE_COVER_KEEP=1`: the web's header then shows
  the blue half with the white disc. `VEYQ_LIVE_FOLDER="<root folder>/<folder>"` (`--tests '*FolderLiveTest*'`) downloads that folder whole and
  reads the archive back (every folder a directory without content, a file its payload at its own path, every payload to its
  SHA-256; `VEYQ_LIVE_EXPORT_OUT=<file>` keeps it, for the web's import: New, Upload files, the archive), then copies it
  beside itself and checks a fresh session reads every Pot of the copy as the original's and every file at its place to the
  original's SHA-256, a drop box there a plain folder; the copy is trashed unless `VEYQ_LIVE_COPY_KEEP=1`.
  `VEYQ_LIVE_DEPOT=<root folder>` (`--tests '*DepotLiveTest*'`) uploads a text file of three frames ("App file <n>.txt")
  there, reads it back in a fresh session to the byte with its sealed type, name and modified time, replaces it and reads
  that back (a new blob; a replace over the old one refused as stale); it is trashed unless `VEYQ_LIVE_DEPOT_KEEP=1`, for
  the web's file page. `VEYQ_LIVE_DEPOT_READ="<root folder>/<file>"` reads a file the web uploaded and prints its size and
  SHA-256. `VEYQ_LIVE_FOLDER_UPLOAD=<root folder>` (`--tests "*DepotLiveTest.aDirectoryIs*"`) uploads a nested directory made
  in the test there twice (the second beside the first, "App up (n)"), its files sent by core's upload queue, and reads every file back to the byte; both stay. `VEYQ_LIVE_STORAGE_FIT="<root folder>/<folder>"`
  (`--tests "*DepotLiveTest.aCopyOrAFolder*"`) sets the tenant's quota to one byte on the admin listener (`VEYQ_ADMIN_BASE`,
  default `http://127.0.0.1:8090`; the seeded principal is the Server Owner), checks that folder's copy and a folder upload
  are said not to fit, and puts the tenant's quota as it was back however it ends — `VEYQ_LIVE_STORAGE_FIT_HOLD_S=<s>` (at
  most 600) holds it first, for an app's copy dialog. A run stopped by force leaves the one byte set: the next run takes a
  quota of exactly one byte for its own leftover and clears it.
  `VEYQ_LIVE_MEMORY=<memory name>` (`--tests '*MemoryLiveTest*'`) reads that Memory's gallery the web filled — every row's
  listed tier and original meta, each tile and preview (a JPEG where the web derived one) with its size and SHA-256, its
  details with the EXIF tier, and its original read whole and through the range reader backwards in uneven pieces, the
  same bytes (a video longer than one frame proves the reader: `ffmpeg` makes one, the web's gallery uploads it) —;
  `*` lists every Memory and chapter with its count instead.
  `VEYQ_LIVE_MEMORY_UPLOAD=<memory name>` (`--tests '*MemoryUploadLiveTest*'`) uploads the web's EXIF fixture photo and its
  dated video fixture there with tiers drawn in the test, and reads both back in a fresh session — capture time and its
  source, position, camera, size, each original to the byte, each tier a JPEG; both stay, for the web's gallery and
  lightbox (its details then name the camera the fixture carries).
  `VEYQ_LIVE_DROPBOX="<root folder>/<drop box>"` (`--tests '*DropBoxLiveTest*'`) opens a drop box the web made
  and its guests filled (the web's folder share dialog, "Add files only", then its link in a private window), lists each
  guest's folder under the web's label and prints each file's SHA-256, to hold against what was dropped. `VEYQ_LIVE_DROPBOX_CREATE=<root folder>`
  (`--tests "*DropBoxLiveTest.theAppMakes*"`) makes a drop box there ("App drop <n>") with its link, mints a second on its
  drop key and switches it off; `VEYQ_LIVE_LINKS_OUT` gets the first link, for a web guest to drop through. `VEYQ_LIVE_DROPBOX_REKEY_SETUP=<root
  folder>` (`--tests "*DropBoxLiveTest.aDropBoxIsReKeyed*"`) makes a folder there ("App dropre <n>") holding a drop box
  "Box" and writes its link to `VEYQ_LIVE_LINKS_OUT`; once a web guest dropped through it, `VEYQ_LIVE_DROPBOX_REKEY="<root
  folder>/App dropre <n>"` mints and switches off a READ link on the folder — the drop key replaced, every guest's `K_up`
  sealed anew — and checks nothing is due and a fresh session reads every guest's file (the same link takes files after). `VEYQ_LIVE_LINK_REACTIVATE=<root folder>`
  (`--tests "*DropBoxLiveTest.aSwitchedOff*"`) makes a folder there ("App reopen <n>") with a READ link and a drop box with
  its link, switches both off and on again at their old addresses; `VEYQ_LIVE_LINKS_OUT` gets both, for the web's guest page. `VEYQ_LIVE_REPORT=<pot name>` reports a fresh Pot beside it — its three keys open here, the server answers with a
  receipt — and trashes it; each run leaves an open report for the dev moderators, so run it once, not in a loop. `VEYQ_LIVE_RENAME=<pot name>` renames a fresh Pot twice, checks its
  names taken and a sibling's refused, and trashes it; `VEYQ_LIVE_RENAME_TARGET="<from>|<to>"` renames the root Pot
  `<from>` (created when there is none) and prints what the re-seal of its links did — with a link the web minted on it,
  that link's guest page then shows `<to>`. Gradle does not count an environment variable as an
  input: a run that changes only these needs `--rerun`, else the test is "up to date" and nothing runs. `--rerun` is a
  task option and binds to the one task before it: `./gradlew :core:jvmTest --rerun :core:macosArm64Test --rerun`
  (measured 2026-11-10: a single trailing `--rerun` re-ran only the last task and reported the first `UP-TO-DATE`).
- `VEYQ_LIVE=http://veyq.localhost:8080 VEYQ_SEED_TENANT="verein.localhost|Turnverein" ./gradlew :core:jvmTest --tests
  '*DevSecondTenantTest*'` — dev seeding, not a check: gives the seeded principal a second tenant (the seeder births only
  one), through the app's own suite, so the switcher has two to switch between. Skipped when it already exists; one an
  earlier run created but could not accept is taken up with a fresh invite. LAN mode's tenant is seeded at its door
  (`VEYQ_LIVE=http://<name>.local:18081`): a tenant's origin is its domain at the sign-in's port.
- `./gradlew :android:assembleDebug` — the Android app; on an emulator, `python3 android/devlogin.py` signs it in
  (`--remember` answers the offer after the sign-in with the presence level, as a person would — the emulator then asks
  for its screen lock; `--unlock` hands only the password, for the unlock screen of a password-trusted account, and
  fills Manage's way back to the password once; a fresh start, since Android hands a running task no new extras).
  Apple's `devlogin.py <device>` takes the same flags, and `VEYQ_DEV_SERVER` from its environment as the server (LAN mode's
  door, `http://<name>.local:18081`, infra/README.md § LAN mode). Both read the principal from `VEYQ_ENV_FILE` (a worktree:
  `<main checkout>/.run/.env`). The steps go to logcat (`veyq-trust`) and to Apple's unified log (`veyq-trust:`).
  Neither stops a running app (an install does): one still running keeps the tree it read, so what the web changed
  meanwhile is not there — `adb shell am force-stop app.veyq` first.
  A share to veyq (ADR 0138) is tried from a real sender — the Files app (`com.google.android.documentsui`): long-press,
  Share, veyq. On iOS from the Photos app: `xcrun simctl addmedia <udid> <image>`, the photo, Share, veyq; the extension
  resumes only an account the app left staying signed in (`devlogin.py <device> --remember`; answer its Face ID) or
  password-trusted, else it says to open veyq first. `adb shell am start -a android.intent.action.SEND --grant-read-uri-permission` with a MediaStore URI reaches
  the app but grants nothing (the shell may not), so the stream does not read (`veyq-share` in logcat).
  `devlogin.py --kit` hands only the password, for a sign-in that holds a kit the pass picks or scans, and signs in as
  the button does with an empty Secret Key. Debug-only harnesses (a release build has none): Android's extra
  `veyq.devOpenLink=<link>` (a received link written into *Open a link*'s field, the pass still taps Open: `adb shell
  input text` drops characters of a long link under load, 2026-11-19); the camera alone over a
  scan that takes any veyq code by its scheme — Android's extra `veyq.devScan=1`, `VEYQ_DEV_SCAN=1` on Apple and both
  desktops (`run.py run` passes it), the states and times to the log as `veyq-scan` —; a test camera
  `VEYQ_DEV_CAMERA=<image>` (Apple, Linux, Windows; the image offered ten times a second) and on Android the emulator's
  virtual scene (§ Traps); `VEYQ_DEV_KIT=<path>` (Apple: a kit read through the sign-in's own `readKit`) and
  `VEYQ_DEV_KIT_SCAN=1` (Apple: the kit scanner opened once the sign-in shows); the Settings page over a played state,
  no server — `veyq.devSettings=1|refused` (Android), `VEYQ_DEV_SETTINGS=1|refused` (Apple, Linux, Windows). An Apple
  debug build traces, always on and to the unified log only (`log stream --level debug --predicate 'subsystem ==
  "app.veyq" AND category == "drop"'`, or `"focus"`): each drop's item types, its target and its branch to the outcome
  (`AppModel.dropLog`), and on a Mac each click's hit view and first responder before and after it (`FocusTrace`) —
  types, class names and counts, never a name or a value.
- `xcodebuild -project apple/Veyq.xcodeproj -target Veyq -sdk macosx build CODE_SIGNING_ALLOWED=NO` (or
  `-sdk iphonesimulator`) — the Apple app compiles. On a fresh checkout run `./gradlew :composition:assembleVeyqCoreDebugXCFramework`
  once first: Xcode looks for the framework before the project's own pre-build step can make it.

## Secrets on screen

A screen that shows a secret of the person's own account **in clear** — the Secret Key, the password, the kit
scanner's camera (the kit's code is the Secret Key), the pairing code a trusted device shows (ADR 0059)
— stays out of what the system captures of the app **on its own and keeps on disk** (inbox #886, found 2026-11-13 by
the kit scanner's no-copy pass). A masked field shows dots and needs nothing — unless the platform reveals it on a
control (Windows' `PasswordBox` peek). Not covered, on purpose: a share link and its password, made to be handed on
through another app, whose copy leaves the device anyway. A screenshot or recording the person takes is theirs. One
mechanism per platform, never a per-screen copy:
- **Android:** the task snapshot of Recents (`/data/system_ce/0/snapshots/<task>.jpg`). Such a screen is a window of
  its own flagged secure — a `Dialog` (or a sheet) with `securePolicy = SecureFlagPolicy.SecureOn` (`KitScanner`,
  `DeviceLinkScreen`) —, so the rest of the app stays capturable (bitten 2026-11-13 for the linking screen: without the
  flag the snapshot held the shown pairing code, with it the snapshot is blank). A pass still shoots such a screen
  through the emulator's own framebuffer, `adb emu screenrecord screenshot`, which the flag does not reach (`adb
  screencap` is black). The sign-in's fields are masked by `PasswordVisualTransformation` with no
  reveal: measured 2026-11-13, a typed fixture key's snapshot shows dots, the email in clear beside them.
- **Apple:** iOS's scene snapshot (`Library/SplashBoard/Snapshots/sceneID:…/*.ktx`, written as the scene leaves the
  foreground). `.secretOnScreen()` (`SecretOnScreen.swift`) covers the view while the scene is not active (bitten
  2026-11-13: without it the snapshot of the scanner held the key's text the test camera showed). macOS keeps no
  snapshot of the app's windows: Mission Control and the switcher draw them live, and `~/Library/Saved Application
  State` holds no `me.raddatz.veyq` entry after every pass so far (the bundle id then, `app.veyq` since 2026-11-17;
  measured 2026-11-13 by listing it; phase 7 found no
  frame in the temp folder, the caches or `HTTPStorages`). The modifier is harmless there.
  A `SecureField` is masked; iOS echoes the last typed character for a moment, a residual not measured (the
  simulator took no typing in the sweep).
- **Windows:** Recall's snapshots (Windows 11, Copilot+ PCs) are written to disk on their own, and a `PasswordBox`'s
  peek shows its secret in clear. `ScreenSecrets.Guard(element)` excludes the window from capture
  (`SetWindowDisplayAffinity`, `WDA_EXCLUDEFROMCAPTURE`, Electron's `setContentProtection` and Signal's screen
  security) while the element is loaded: the sign-in (its scanner is a `ContentDialog` in the same window), the unlock,
  Manage's and Settings' password asks, and the device link's dialog (`DeviceLinkDialog`: the code it shows, its
  scanner). An element WinUI moves keeps the guard: a `ContentDialog`'s content was loaded, then unloaded 13 ms later
  while it stayed on screen, so `Guard` drops an element only once it is no longer `IsLoaded` (bitten 2026-11-15 on the
  VM: without that the `shot` of the shown pairing code held the code, with it the wallpaper). A capture through the compositor sees the desktop behind the window
  (bitten 2026-11-13 on the VM: `Veyq.Drive`'s BitBlt `shot` of the filled sign-in and of its scanner showed the
  wallpaper; the same build with `VEYQ_DEV_CAPTURABLE=1` showed the scanner holding the Secret Key the test camera
  read); that Recall honours it is remembered (Microsoft's and Signal's word), not measured — no Copilot+ PC here. A
  debug build started with `VEYQ_DEV_CAPTURABLE=1` (`run.py run` passes it on) keeps the window capturable, for a
  pass's shots of these screens.
- **Linux:** nothing to add. GNOME's overview and Alt+Tab draw live windows and keep no snapshot, and under Wayland no
  app captures another's window without the person's consent through the screenshot portal — nor is there a protocol
  for a window to refuse one (remembered: GNOME Shell 51 on the Fedora 45 VM, not measured). An X11 session captures
  anything, which no flag of the app's changes.

A new screen that shows such a secret names its snapshot in its no-copy check and is bitten as the sweep was: the
snapshot pulled and looked at, without the protection the secret in it, with it covered.

## Nothing on disk the app did not choose

The core's HTTP clients keep **nothing on disk** on any platform: no response cache, no cookie store, no credential
store. ADR 0047's rule (no plaintext at rest but where the person saves it) extends to what an HTTP stack keeps on its
own — ciphertext and metadata included, since the app never chose to keep them. The session token is the app's to keep
(in a header, ADR 0004; the device's wraps in the Keychain or its platform equivalent), never a stack's.

**The one thing the app chooses to keep is its offline store** ([ADR 0140](../../docs/decisions/0140-the-apps-keep-content-as-ciphertext-sealed-to-the-device-by-choice-or-within-a-limit-an-unlock-opens-it-offline.md),
the core's package `offline/`; each host names its directory, ADR 0140 decision 3 — Android's `no_backup/offline/`): content a person viewed (bounded by a limit they set) or made available
offline, as ciphertext exactly as the server sent it — blob frames and an allowlist of listing answers — each entry
sealed again under a key of this account on this device, in one directory per account whose file names are opaque. It
never holds a decrypted byte, a token or a presigned URL, and sign-out, "Stop trusting this device" and removing the
device wipe it. Beside it, the person's own writes made offline ([ADR 0153](../../docs/decisions/0153-the-apps-queue-a-persons-own-additions-made-offline-sealed-to-the-device-and-send-them-through-the-online-write-path-expenses-joins-the-store.md)
decision 2; `offline/Outbox`, kinds `OUTBOX`/`OUTBOX_FRAMES`): their intent sealed under the store's key, a picked file's
frames sealed at once under a fresh `K_blob` and the file let go — never evicted or swept, asked about before a wipe
the person starts, wiped unasked by a refused refresh or a wrap no longer served. A refused write's file becomes
plaintext only in the file the person chose for *Save a copy* (`QueuedTray.saveCopy`). Anything else the app writes still has to be named here or in ADR 0047's Consequences.

**A TV keeps one plaintext beside its records: each account's name on its picker** ([ADR 0159](../../docs/decisions/0159-the-veyq-app-runs-on-apple-tv-and-android-tv-as-a-viewing-form-of-the-one-app.md)
decision 4): `TrustedDevice.label`, by default null (the picker shows the address), set by the TV's settings
(`VeyqAccount.renameOnPicker`) — no avatar, no content. A TV keeps no offline store (its host names no `offlineRoot`).

**Each install keeps its appearance and language choice** ([ADR 0162](../../docs/decisions/0162-the-apps-choose-their-appearance-and-language-per-install-through-each-platforms-own-per-app-setting.md)):
two of core's ids (`ThemeChoice`, `LanguageChoice`: `system`, `light`, `dark`, `en`, `de`), no content — Android's
`shared_prefs/veyq.appearance.xml` (the theme; its night mode and locales the system's own), Apple's `veyq.appearance`
in the shared defaults (its language the system's per-app setting), Linux's `$XDG_DATA_HOME/veyq/appearance.ini`,
Windows' `appearance.json` in the data folder.

**The one plaintext secret the app writes is the Emergency Kit** ([ADR 0148](../../docs/decisions/0148-the-apps-account-the-webs-flows-ported-into-the-core-the-kit-written-by-the-core-into-the-file-the-person-chose.md) decision 5), and only into the file the person
chose in the system's save dialog: the core writes it straight there (Android `CreateDocument`'s stream, macOS
`NSSavePanel`, iOS `fileExporter` over an in-memory document, Linux `gtk::FileDialog`, Windows `FileSavePicker`), never a
temporary or app-owned copy, never a share sheet or a print; a failed write removes what it began. A pass that saves a
kit then greps every file of the app (data, cache, config, temp, runtime directories; Android `run-as app.veyq find .
-type f`) for the Secret Key's canaries — as typed, without dashes, and `veyqkit:` — and for a PDF, bitten by grepping
the folder that does hold the kit. The save dialogs' **recent-files records are accepted** (ADR 0148's Consequences, inbox #981 closed; GTK's
`recently-used.xbel`, Windows' `Recent` links): they name the path the person chose, never the kit's content; the Use
page on the kit says the file is where it was saved. Open: whether iOS's `fileExporter` stages the document in the
container (#975).

**A file shared into a Memory or a folder is read from disk, never held whole** ([ADR 0138](../../docs/decisions/0138-the-apps-take-what-the-system-shares-the-chosen-nodes-kind-decides-what-it-becomes.md)
decision 6): iOS's share extension copies each file inside `loadFileRepresentation`'s callback into the app group's
container, `share-in/<random>/`, with *Add here*'s target beside them, and closes; the app queues them the next time it
opens that tenant and removes each copy once the queue lets the file go (`MediaUploads`' `left`, a folder's
`DepotUploads`' `left`: its upload done, cancelled or abandoned, and a same-name file's replace offer answered). A cancel in the
extension removes them at once, a sign-out removes what still waits. The copies are the plaintext the person shared,
unencrypted until their upload (owner 2026-11-19: not uploaded yet, and already the person's own on the device). Android
reads a shared file where the system put it (the share's grant outlives the app being left, ADR 0138's Consequences);
its one copy is a shared HEIC re-encoded as a JPEG, `no_backup/share-in/<random>`, removed once nothing reads it and
swept at start.

**A received link's guest keeps its session in the credential store, and its key nowhere** ([ADR 0150](../../docs/decisions/0150-a-received-link-opens-in-the-app-as-its-guest-the-share-pages-rules-in-the-core-a-kept-link-a-bookmark-the-app-opened-by-a-veyq-link-that-carries-nothing.md)
decision 3): `K_share` lives only in the open link's model (`sharing/ShareGates`, `GuestTree`) — no `DeviceStore`, no
offline store, no recent use, no log, no bridge update. A write link's guest session (identity id, contributor token, an
uploader's `K_up`; the web's `localStorage` entry) goes through core's `sharing/GuestSessions` port into the platform's
credential store — the Keychain, the Keystore-wrapped store, the Secret Service (Linux's `sharing/LinuxGuestSessions`: an
item of the device keys' schema whose `alias` is `guest/<name>`, `secret-tool search alias guest/…`), the Credential Locker
(Windows' `sharing/WindowsGuestSessions`: a WinRT `PasswordVault` credential whose resource is the name, user `veyq`) — under
`GuestNames.of(origin, shareId)` (a truncated SHA-256, never the id); the terms' and the note's acceptances, no secret,
are `DeviceStore` entries under the same kind of name. *Not you?* removes the session.

Per engine:
- **Darwin (Apple, `appleHttpClient` in `Apple.kt`):** Ktor starts from `defaultSessionConfiguration`, whose shared
  `URLCache` wrote every answer to `Library/Caches/me.raddatz.veyq/Cache.db` (the bundle id then, `app.veyq` today) + `fsCachedData` — measured 2026-11-13 on
  an iOS 27 simulator after a sign-in, a Memory's gallery and a medium's details: 67 responses, among them
  `/api/login/verify` with its access and refresh token in clear, `key-material`, `members`, `exif`,
  `blob-downloads-batch`, 39 `files` and 9 blob frames (4.9 MB). `keepNothingOnDisk()` sets no `URLCache`,
  `reloadIgnoringLocalCacheData`, no `HTTPCookieStorage` (cookies never set nor accepted) and no
  `URLCredentialStorage`; the same pass after it left no `Cache.db` and no `fsCachedData` (`NoDiskSessionTest` pins the
  configuration). That still left CFNetwork's per-app storage session on disk,
  `Library/HTTPStorages/me.raddatz.veyq/httpstorages.sqlite`, whose `alt_services` table (HTTP/3 hints) would record
  every host answering with `Alt-Svc` (the dev backend sends none, so it held no row). So the core's sessions run on
  **`ephemeralSessionConfiguration`** (`ephemeralNoDiskConfiguration()`, with `keepNothingOnDisk()` on top), whose
  storage session — `Alt-Svc`, HSTS — lives in memory only. Ktor builds its own session from the default configuration
  and only lets that be mutated, so `appleHttpClient` makes the session and hands it over by `usePreconfiguredSession`
  with Ktor's own `KtorNSURLSessionDelegate` (which carries the engine's responses; closing the client invalidates the
  session, as it does Ktor's own). Measured 2026-11-13 on a throwaway iOS 27 simulator after a sign-in, a Memory's
  gallery and a medium's details: the container held no `Cache.db`, no `fsCachedData` and no `HTTPStorages` (before:
  `HTTPStorages` present); `NoDiskSessionTest` pins the configuration's ephemeral disposition, red on the default one.
- **OkHttp (Android, `Network.kt`):** no cache and `CookieJar.NO_COOKIES` are OkHttp's defaults, pinned explicitly.
  Measured 2026-11-13 on a throwaway API 36 emulator after the same pass: `run-as me.raddatz.veyq find . -type f` (the
  id then; the app is `app.veyq` since 2026-11-17, so today's command is `run-as app.veyq find . -type f`)
  listed only `shared_prefs/veyq.trust.xml`, `shared_prefs/veyq-recent.xml` and `files/profileInstalled` — no `cache/`.
  Since the pins' worker (ADR 0140 decision 9, `OfflineWork.kt`; the uploads' since ADR 0145, `UploadWork.kt`, the same
  shape under the unique name `veyq-uploads`), WorkManager keeps its own records under
  `no_backup/`, not `databases/`: `no_backup/androidx.work.workdb` (with its `-wal`/`-shm`) and Room's lock file
  `cache/data/user/0/me.raddatz.veyq/no_backup/androidx.work.workdb.lck` (`app.veyq` today) (empty) — so `cache/` is no longer empty; its
  preferences (`last_force_stop_ms`, `next_job_scheduler_id`) are a table of that database, no
  `shared_prefs/androidx.work.util.preferences.xml`. The background sync (ADR 0153 decision 8, `BackgroundWork.kt`) adds
  one row of the same kind: the periodic `SyncWorker` under the unique name `veyq-background-sync`, tagged `veyq-sync`,
  its constraints and an empty input — no account, no key (remembered from the work's request, which sets no input). Its
  switch is the core's off-list in `veyq.trust.xml` (`ThisDevice.backgroundSync`: the keys of the accounts turned off,
  nothing else). On iOS the app-refresh request (`app.veyq.background-sync`) is the system's, carrying only its name and
  earliest time. Measured 2026-11-15 on a throwaway API 36 emulator after a pin
  (ADR 0140's Android pass, `sqlite3` over the pulled database): one `workspec` row — `PinWorker`, its state, an empty
  input (`Data` of 8 bytes: no entries) —, its unique name `veyq-offline-pins` and its class as tag; no content, id or
  key. The pass's listing also showed `shared_prefs/veyq.memories.xml` (`mediaAccessAsked` only) and, by the pass's
  end (a second online unlock, then Stop trusting), `shared_prefs/veyq.device-secrets.xml` (`KeystoreDeviceKeys`). Measured
  2026-11-16 on a throwaway API 36 emulator after ADR 0143's Android map pass (the consent given, real tiles over a pan
  and a pinch, a place, a range, a track, a photo's map): the same listing (beside the offline store's opaque files) and
  nothing else — no tile, no geocoder answer, no viewport (since inbox #939 a viewed tile is kept, but only sealed inside
  the offline store under an opaque name); the consent is `maps-consent` in `shared_prefs/veyq.trust.xml`,
  the hosts it was given for (`{"tiles":"tile.openstreetmap.org","places":"nominatim.openstreetmap.org"}`) and no more.
- **Curl (Linux, `Engine.linux.kt`):** libcurl has no response cache, and its cookie engine starts only with
  `CURLOPT_COOKIEFILE`/`COOKIEJAR`, which Ktor's engine never sets (remembered from libcurl's docs; the engine's klib
  references no cookie option). Measured 2026-11-15 (ADR 0140's Linux pass, after a sign-in, a pin, a video played
  offline and a sign-out): the home held `veyq/device-store.json`, the empty `veyq/offline/`, gnome-keyring's files and
  GStreamer's plugin registry under `~/.cache/gstreamer-1.0/` — nothing an HTTP stack keeps.
- **WinHTTP (Windows, `Engine.mingw.kt`):** WinHTTP has no response cache (unlike WinINet), and the cookies it handles
  live in the session handle's memory, never on disk (remembered from Microsoft's docs). Measured 2026-11-15 (ADR 0140's
  Windows pass, the unpackaged debug build): the data folder held `device-store.json`, the empty `offline\` and
  `log.txt`, and the files the pass wrote under `%TEMP%` and `INetCache` held none of its content's names or bytes.
- **MapKit (Apple's map, ADR 0143 decision 1) — an Apple residual.** MapKit fetches through Apple's map daemon `geod`,
  not through the core's clients, so none of the pins above reach it. Measured 2026-11-16 on macOS 26.7 (an
  unsandboxed, ad-hoc-signed probe without entitlements, `MKMapSnapshotter` over two regions; ADR 0143's Consequences):
  the app's own places gained only Metal's compiled shaders (`$DARWIN_USER_CACHE_DIR/<bundle id>/com.apple.metal/`), but
  outside the app `~/Library/Caches/GeoServices/` (manifests, regional icon packs) and `com.apple.geoanalyticsd`'s
  `APDB.db` were written, and `geod`'s tile cache sits in `~/Library/Containers/com.apple.geod/`, which macOS's privacy
  protection kept from being listed. So the tiles of a region a member viewed may stay at rest in a system cache the
  app can neither list nor clear — what decision 4 keeps off disk elsewhere. The app mounts no `Map` without the
  consent (the core's `MapServices.state`), which is the only lever it has. iOS is unmeasured (no simulator boots here).
- **WebView2 (Windows' PDF viewer, `PdfWeb.cs`, inbox #955).** A Chromium of its own writes ~150 files into its user-data
  folder at every start (`Local State`, `History`, `Favicons`, `Login Data`, shader caches, `BrowserMetrics`, …). So the
  folder is one per PDF, `%TEMP%\veyq-pdf\<random>`, deleted once its browser has exited (a left one by the next
  viewer), the profile runs **InPrivate**, the bytes are served from memory by `WebResourceRequested` (`Cache-Control:
  no-store`) at `https://pdf.veyq.invalid/document.pdf`, and the browser starts with `--host-resolver-rules="MAP *
  ~NOTFOUND" --no-proxy-server --disable-background-networking` and the rest of `PdfWeb.Arguments`. Measured 2026-11-18
  on the Windows VM (WebView2 runtime 157.0.4341.60, `run.py build`'s `PdfWebTest` with `VEYQ_PDF_NETLOG`; the PDF's
  text, its title and a marker in its bytes each a random canary, its text selected and copied, the browser started once
  more on the folder): no canary (ASCII, UTF-16LE/BE) and no slice of the PDF in the folder's 145 files nor in any file
  written meanwhile under `%TEMP%`, `%LOCALAPPDATA%` and `%APPDATA%`; the net log showed no DNS query, no TCP connection
  and no UDP byte, and the host's `Get-NetTCPConnection`/`Get-NetUDPEndpoint` polled every 100 ms showed no endpoint of
  the viewer's processes. Without InPrivate and the arguments (`VEYQ_PDF_BARE=1`, the bite) the PDF's **title was in
  `Default\History`**, and the browser fetched Edge's configuration (`config.edge.skype.com`, a client id in the URL),
  asked the LAN for `wpad` and resolved the document's host through the network's DNS. Left: Chromium's IPv6 probe
  `connect()`s a UDP socket to a Microsoft address (no byte sent; a route lookup), and what the person copies is
  Windows' clipboard's, whose history and cloud sync are the device's settings.
A new engine, or a new client built outside these factories, states its cache and cookie store here and is measured
as the Darwin one was: the app's container listed after a pass.

## Each platform's guidelines

Apple's HIG and Material 3 win over a look shared with the web ([ADR 0123](../../docs/decisions/0123-the-apps-share-a-kotlin-multiplatform-core-under-native-ui.md)
decision 9): before building a control, ask what the platform's own apps do, and do that. **Behaviour is the web's
exactly; the look is the platform's** (owner 2026-11-19): what a view offers, to whom, what it shows first and what it
remembers follow the web; a control's shape, a tile's form and a grid's columns follow the platform (ADR 0149's
answers: Tiles first and the Contributions as the web's, two square columns on a phone as the platform's). A view's creating action is
`CreateAction(…)` (Android, `CreateAction.kt`; with `menu` where a level creates several kinds) and `.createAction(…)` /
`.createMenu(…)` (Apple, `CreateAction.swift`), never a
floating button built by hand; `scripts/validate_mobile_platform_guidelines.py` holds that. A row's actions (its plan, below):
a long press's menu on Android, a context menu on Apple, a right click or a touch long press on Linux, a flyout on Windows. On Linux the GNOME HIG's way, as libadwaita draws it: the creating action is `create_action(…)` /
`create_menu(…)` (`linux/src/core_ui/create_action.rs`) in a header bar or the sidebar, `list-add-symbolic`, never a button
overlaid on a view (GNOME has no floating action button); the same guard holds it. On Windows Fluent's way, as
Windows' own Settings and Explorer draw it: the creating action is New, the first command of the content's
`CommandBar`, built only in `windows/Veyq/Core/CreateAction.cs`, never a button laid over a view; the same guard holds it.
A tile WinUI places on a `Canvas` at the core's frame sits in a `Border` placed there, never a `Button` placed by
`Canvas.SetLeft`/`SetTop`: the guard reads the latter as a floating button (Memories' grid, 2026-11-15). The guard knows
no grid cell placed by its frame; an exception for one would be the cleaner answer (inbox #927).
A new grid of selectable tiles starts from how that platform already draws one, never from another platform's sheet:
Linux's media trash, drawn first from Android's, laid its check over the picture (refused by the guard as
`linux-floating-button`) and let a portrait picture's height stretch its row; `tiles.rs` already had the answers — the
tile itself the toggle, its check beside the line under it, the core's `TileGrid` frame (2026-12-07).
WinUI's own chrome (the pane's button, back, the scroll bar, a `ToggleSwitch`'s On/Off) speaks the system's language
whatever the app's words are, as on every Windows app, so a switch carries no words of its own: its header says what it
turns on; a built-in item that shows a word of its own (`NavigationView`'s Settings) is replaced
by one carrying the catalog's.

The drawer and the switcher, the owner's rules (2026-11-19), on every app: **a section with nothing in it is not shown**
— no heading, no "Nothing yet" — by core's `Lists.drawerSections` (`DrawerSection.shown`; the bridge's
`ShellShown.drawerSections`), never a platform's own emptiness test. **Every switcher row says which server and account it
is**: core's `ShellWords.switcher` (the bridge's `ShellShown.switcher`) gives each tenant row its name and its detail —
the tenant's domain, as the web's switcher shows it, and the account's address where two signed-in accounts list the same
tenant —, and which one is current; a platform draws them, never a server heading of its own over identical rows.
**_Open a link_ is the sign-in's alone** (and the unlock's), where a signed-out person has no other way in — never in
the account menu, the drawer's foot or a menu bar (ADR 0150 decision 4).

A node's header is core's, for every kind (ADR 0123, the web's `NodePage` + `NodeHeader`): core's `navigation/NodeHeader.kt`
plans it (`NodeHeaderTest`), each app's `NodeHeaderActions` draws it and owns every dialog behind it, and a kind only
registers its page — `KindPages` (Android) / `KindPage` (Apple): it brings a share sheet, takes a cover, contributes a
subtitle, its rights narrowing, its copy and download doors and own actions, and draws its body. The header's state and
actions are core's `NodeHeaderModel` and its sheets core's `TrashSheet`, `MoveSheet`, `ShareSheet` and `ReportSheet`
(ADR 0161's Consequences): an app draws them and decides nothing. Linux (`header.rs`) draws every entry of the plan,
each `HeaderAction` one arm (`header::doer`: the header's own call or the page's window action); Windows (`NodeHeader.cs`)
draws every entry of it too (ADR 0154 decision 2, `scripts/validate_mobile_structure.py`), a page's own ones done by that
page (`PageHooks`). A new kind registers
there and its header order in `AppKinds.headerOrder`; it never builds header actions of its own. Its body places core's head
first in each of its scrolls — `LocalNodeHero.current(inset)` (Android) / `NodeHeroRow()` (Apple) —, never a cover of its own.

**What is the plan's and what is the platform's** (ADR 0154 decision 2). Presence, order and grouping are the core's: a
screen's structure is a list of `@Plan` enum entries (`navigation/Plan.kt`) — a header's `NodeHeader.Plan` (Delete
always last), a level's `LevelPlan` (New's `creates`, the tools Select, Trash, then the view switch), a level's selection bar's
`SelectionAction`s (`LevelSelection.Picking.entries`, inbox #1049), the drawer's
`drawerSections` (`NEW` below the switcher) and `drawerCreates`, `AccountSettings.State.sections` (the web's order, Sign
out last), `SignInPlan.entries` (Submit first), `UnlockPlan.entries` (*Stop trusting this device* last), `LevelRow.plan`, `GalleryModel.tileActions`, `ShareSheet.rowActions`,
`GuestLevel.creates`. A platform draws every entry, in order, in its own control: how many header actions fit inline
(ADR 0110), a menu, a context menu, a long press or a flyout, a FAB, a toolbar or a `CommandBar` is its look. A plan is
never filtered, sorted, whitelisted or extended by a platform; an affordance that is no product structure (the Mac's
*Open in New Window*, the system share sheet's rows) is drawn beside a plan and named in its docs, never an entry. An
application's list draws no New of its own — the drawer's New makes its kinds. A new entry the core adds fails every
platform's build until drawn: Kotlin's `when`, Rust's `match`, Swift's `switch` over the generated `.entry` mirror and
C#'s `switch` expression under `CS8509` are exhaustive; `scripts/validate_mobile_structure.py` refuses a fallback arm, a
whitelist and a filter or sort over a plan (its docstring the rules and blind spots). A node header's and a level row's
plans, each kind's header order and core's favourite, cover and bookmark rights (`navigation/CoreRights.kt`) are the web's
too (`@veyq/core-js/navigation`), held to `contracts/platform/plans/v1-vectors.json` by `PlanVectorsTest`, whose write mode
(`VEYQ_WRITE_VECTORS=1`) records them: such a change is the core's, and the web follows by construction. The Settings
order is held to the web's `sections.ts` by `PlansAreTheWebsTest`: it changes only with the web's.

## Traps

- The core UI's own name clashes with the language on two platforms. In Rust a crate module named `core` makes every
  `core::…` path ambiguous with the language's `core` crate, so Linux's is `core_ui`. In C# the namespace `Veyq.Core`
  makes `Core` inside any `Veyq.*` name resolve to that namespace before the bridge's `Core` class: a file under
  `Veyq.*` that means the bridge writes its `using`s below its `namespace` line (a namespace-level `using Veyq.Bridge;`
  is read first), and the root files, outside `Veyq.Core`, say `Bridge.Core.`.
- Two passes from one working tree never run Gradle at once: `linux/run.py run` and `windows/run.py run` both build the
  core in `src/mobile/build/`, and side by side one deleted what the other was compiling (`:core:buildLibsodium`
  "Unable to delete directory", `:core:buildLibwebp` hashing a missing `CMakeLists.txt`; 2026-11-20). Run them one after
  the other, or each from a worktree of its own. In a fresh worktree `:android:assembleDebug` needs `ANDROID_HOME`
  (there is no `local.properties`), and a Linux pass as a throwaway gives `VEYQ_LIVE` the throwaway's own tenant
  (`http://tw-<stamp>.localhost:8080`): the backend picks the tenant from the Host.
- `PdfWebTest`'s copy cases can go red on the Windows VM with nothing of ours changed: from 2026-11-24 to at least
  2026-11-26 21:30 (inbox #1411) a selection in WebView2's viewer never reached the clipboard (its sequence number
  unchanged, through CDP's keys, `keybd_event` and `Veyq.Drive`'s real input alike), while `Set-Clipboard` worked in the
  same session. On 2026-11-28 the same tree's tests were green under both runtimes that had failed, the Evergreen ARM64
  build (by then 158.0.4370.45, updated 2026-11-27 01:06) and the Fixed Version x64 157.0.4341.60, and a probe copied an
  HTML page's text and a PDF's alike, hardened or bare (Ctrl+C, `execCommand`, `navigator.clipboard.writeText`). The
  cause is not known: a state of the VM's, gone after the runtime's update and the reboot of 2026-11-27 11:15. A red
  copy case is first re-run on a rebooted VM, and an HTML page's copy tried in the same browser, before any code is
  suspected; the Evergreen runtime there is ARM64 (`msedgewebview2.exe` machine `AA64`), a Fixed Version cab x64, so a
  runtime bisect names both.
- The Apple primitives are libsodium 1.0.22 through cinterop (`core/sodium/`): `build_libsodium.py` builds the three
  arm64 slices from the release tarball, refused unless it matches the pinned SHA-256. GitHub's release CDN answers a
  504 now and then; the script retries, and a tarball already in `build/libsodium/` is used as it is.
- A simulator build with `CODE_SIGNING_ALLOWED=NO` carries no entitlements, so the Keychain refuses every item: the
  device trust is never enrolled (`veyq: this device could not be trusted with the account: … bind key not stored` on
  the console, measured 2026-11-10) and the next start is the full sign-in. Build for a simulator signed (the scheme's
  default, no flag); `CODE_SIGNING_ALLOWED=NO` only proves a compile.
- The macOS app runs from a build without a team: `xcodebuild -scheme Veyq -destination 'platform=macOS'
  CODE_SIGN_IDENTITY=- CODE_SIGN_STYLE=Manual DEVELOPMENT_TEAM= CODE_SIGN_ENTITLEMENTS=` (ad hoc). The same keychain
  refusal holds there, so every start signs in anew (a release has the team's Keychain group, `dmg_sign.py`'s
  `team_entitlements`); the `VEYQ_DEV_*` variables `DevLogin.swift` reads, set on the
  binary's own process (`Contents/MacOS/veyq`), sign it in. `xcodegen` writes no `Veyq` scheme (`xcodebuild -list`
  names `VeyqTV` alone, measured 2026-12-07), so a `-scheme Veyq` command needs the scheme Xcode makes when it opens the
  project; `-target Veyq` with `-sdk` builds from the generated project as it is.
- The simulator tool types and pastes nothing into the app (2026-12-07, an iOS 27 simulator): a pass fills a field by
  tapping the on-screen keys, or through `devlogin.py`'s fills, and hands a link to *Open a link*'s `PasteButton` through
  `xcrun simctl pbcopy`. A pass that types plans for that from its start.
- A `TabView` in a `NavigationSplitView`'s detail showed no navigation bar on an iPad (iPadOS 26, measured
  2026-11-10): no title, no back, no header actions. The split view's detail is therefore one `NavigationStack` page
  whose places are a segmented `Picker` in the toolbar (`Bar(tabbed: false)`); its segments are an `Image` with an
  `accessibilityLabel`, since a `Label` there was read out by its symbol's name on a Mac.
- On a Mac `.primaryAction` is the toolbar's LEADING end, beside the title (an iPad's is the trailing one): a page's
  actions there take `.automatic` (`Bar.actions`). A Mac also draws a `Menu` as its own grey pop-up whatever its
  button style: a filled one is drawn in its label, with `.menuStyle(.button)` and `.buttonStyle(.plain)` (the
  sidebar's New), and `toolbarTitleMenu` shows no chevron there, so the switcher was not found (owner 2026-11-10).
- iOS 26 groups neighbouring toolbar items in one glass capsule: a segmented control beside back sat nested in back's
  (owner 2026-11-10). A control with a capsule of its own takes `.sharedBackgroundVisibility(.hidden)` and a
  `ToolbarSpacer(.fixed)` before it. A `.principal` item on an iPad takes the inline title's place but leaves its
  subtitle under it, a second time below the large title: the places' control sits `.topBarLeading` there.
- `VeyqCore` has arm64 slices only, so `apple/project.yml` sets `ARCHS: arm64`; without it a Release build (what
  `xcodebuild -target` builds) asks Kotlin's Xcode hook for x86_64 and fails with "Xcode Requested Architecture Not
  Configured in Gradle".
- The trust marks (the pin store's revision, each scope's floor and held key, `session/TrustMarks.kt`) are the device's
  own, in SharedPreferences / UserDefaults, keyed by a derivation of the Master Key; clearing the app's data is the
  web's no-mark case (a fresh device), never a lockout.
- Staying signed in needs a screen lock or passcode on Android and Apple: the store offers neither level without one
  (the presence key cannot exist, and the login level would open for anyone holding the phone), so no offer shows. On
  the emulator `adb shell
  locksettings set-pin <pin>` sets one and the prompt takes it by `adb shell input text`; it also needs the
  `USE_BIOMETRIC` permission, without which the prompt throws a `SecurityException`. The iOS Simulator stores a
  `.userPresence` item but does not enforce it (measured 2026-11-08), which is why `KeychainStore` asks through
  LocalAuthentication first; enrol and answer Face ID with `xcrun simctl spawn <udid> notifyutil -p
  com.apple.BiometricKit.enrollmentChanged` (after `-s … 1`) and `notifyutil -p com.apple.BiometricKit_Sim.pearl.match`.
  The Simulator keeps the Keychain across an uninstall: `xcrun simctl keychain <udid> reset` starts it empty.
  An emulator with a screen lock that was booted cold keeps its user locked until the lock screen is passed once: no
  app's activity resolves then (`am start` answers "Activity class … does not exist", `devlogin.py` "adb failed",
  measured 2026-11-10) — reinstalling does not help. Unlock it first: `adb shell input keyevent 82`, swipe up, `adb
  shell input text <pin>`, Enter (`adb shell dumpsys trust` then says `deviceLocked=0`).
- DocumentsUI's multi-select (long-press, then taps) is drawn while `uiautomator dump` still lists the plain list: read
  "N selected" from a screenshot and press Select by its place. A 220 MB upload from the swiftshader emulator took about
  20 minutes (2026-11-12): a pass with large files starts their upload first and works on beside it — an app install
  meanwhile kills the queue.
- Forcing Android's background sync (`SyncWorker`, measured 2026-11-20 on a throwaway API 36 AVD): the job is
  WorkManager's, so name its namespace — `adb shell cmd jobscheduler run -f -n androidx.work.systemjobscheduler app.veyq
  <job id>` (the id from `dumpsys jobscheduler | grep -A3 app.veyq`); without `-n` no job is found. A periodic work
  forced before its 15 minutes since the last run is deferred by WorkManager ("Delaying execution … before schedule"):
  force it 15 minutes after the last. `am force-stop app.veyq` cancels the app's jobs until its next start (the job
  count goes 1 → 0), so a pass ends the process with a reboot instead. After a reboot the emulator put the app in
  standby bucket 50 (restricted) and JobScheduler held the job for `WITHIN_QUOTA`: `adb shell am set-standby-bucket
  app.veyq working_set`, as an app in use is. The login level's Keystore key opens after a reboot and one unlock with
  the screen locked (`dumpsys trust`: `deviceLocked=1`).
- A tablet is tried on the phone emulator: `adb shell wm size 2560x1600` and `wm density 320` (1280 dp, expanded;
  `1600x2560` is 800 dp, medium), `wm size reset` and `wm density reset` after. While the size is changed
  `uiautomator dump` lists every Compose node as invisible (measured 2026-11-10): look with `adb exec-out screencap -p`.
- The emulator reaches the developer's machine at 10.0.2.2; the debug build maps every `*.localhost` name there and
  keeps the name in the Host header, since the backend picks the tenant from it. Use the tenant's name
  (`veyq.localhost:8080`), never `10.0.2.2:8080`, as the server. On an API 37 image the app reaches no private address
  until `ACCESS_LOCAL_NETWORK` is allowed (inbox #1441): the first sign-in there fails at once with *on your local
  network* and the system's prompt, and goes through once allowed; `adb shell pm revoke app.veyq
  android.permission.ACCESS_LOCAL_NETWORK` asks again (`pm grant` skips it), after two refusals only with `pm
  clear-permission-flags app.veyq android.permission.ACCESS_LOCAL_NETWORK user-set user-fixed` too. A device link's
  screen is a secure window: shoot it with `adb emu screenrecord screenshot` (§ Secrets on screen). The shell's `nc` reaches the host without it,
  and `run-as app.veyq` proves nothing either. A pass on an emulator image no earlier pass used signs in first, before anything is built on it.
- `VeyqAccount.http` puts the account's bearer on EVERY request it sends, whatever the host (the generated clients reach
  every tenant of the server through it). A request to anyone else — an external service the tenant names, the day's
  exchange rates, the object store's presigned URLs (`putToStore`, `getFromStore`) — goes through `VeyqAccount.outside`
  (`fetchOutside`): no bearer, no cookie, no header of the app's own.
- SwiftUI attaches a modifier on a `Form`'s or `List`'s `Section` to every row of it: a `.sheet` there is presented by
  none, an `.onChange` runs once a row. Presentations of a section go on the `Form` (`ReceiptPresenters`).
- A Kotlin name exported to Swift must not be one of NSObject's: an enum entry `SELF` becomes the class property `self`,
  which overrides `+[NSObject self]`, and the class's first use recurses until the stack overflows (measured 2026-11-09:
  `NodeMove.Block.SELF`, now `ITSELF`). Avoid `self`, `description`, `hash`, `class`, `copy`, `init`, `new` as names, and
  a method name that STARTS with `copy`, `new`, `alloc` or `init`: Objective-C's ownership rule makes Kotlin export it as
  `doCopyTo(…)` (measured 2026-11-09: `PotCopy.copyTo`, now `duplicate`). An enum entry's Swift name takes `the` instead: the
  catalog's `COPY_HINT` is `Msg.theCopyHint` in Swift (measured 2026-11-09).
  A SwiftUI view must not take a core class's name either: a view `ShareSheet` shadowed core's, so the view is
  `NodeShareSheet`. The bridge's generated C# and Rust take a wire class's simple name too: `Action` clashed with
  `System.Action` (now `PlanAction`), so a wire class avoids the platforms' common type names.
  **And a new wire class can rename an existing one's binding.** The bindings name a class by its simple name, or by its
  last two parts where that simple name is taken twice (`Bindings.rustNames`, which the C# writer uses too): adding `Buckets.Outcome`
  turned the existing `PersonTrust.Outcome`'s `Outcome` into `PersonTrustOutcome` in Rust and C#, and the Linux and
  Windows apps that named `Outcome` broke at their next build (2026-11-19). A wire class whose simple name another
  class already has is checked against both desktops' builds, not only `:bridge:jvmTest`. It bit again on 2026-12-07:
  two nested `Row`s renamed the space trash's `Row` to `TrashShownRow`, and a new field the C# writer makes `required`
  (`HeaderFacts.pot`) broke every host that built the call — both red only in `windows/run.py build`, while every JVM
  test, the Linux build and the guards stayed green. So a phase that adds wire types runs `windows/run.py build` first,
  not last, and names a nested wire class by what it is (`TrashedMedium`, `TrashedEntry`), never `Row`.
- A SwiftUI alert or confirmation dialog whose binding cancels on dismissal runs that cancel BEFORE the button's action:
  Apple's "Delete forever" in the space's trash sent nothing, its row already cleared (measured 2026-11-11). A question
  that is a core sheet's state is cancelled only by its Cancel button, and the action hands the row it confirmed
  (`TrashSheet.purge(row)`).
- An iPhone shows a `confirmationDialog` as a popover with no Cancel button: a tap outside dismisses it, and a binding
  that ignores its dismissal (the answer to the trap above) left the erase asked (measured 2026-11-12, a Pot's person).
  The dismissal cancels one main-queue turn later unless the destructive action confirmed meanwhile.
- A text field on the phones reads the model synchronously after its own edit: both hosts set their drawn state from
  `editor.current` right after `change(…)` (Compose's `mutableStateOf`, Apple's `editorState`), and from the watch only
  what the core changes itself (a rate filled). A field bound to a value that arrives a frame later loses keystrokes.
- A SwiftUI view that observes a core model it does not own follows it through a watch its owner holds, never one
  tied to the view's lifecycle: a rename hands the view another header, and a box started on appear kept the old one
  (Report vanished from the menu). The header redraws on `AppModel.headerRevision`, which a watch on every handed-out
  header moves.
- A Swift closure handed to core is called on core's threads (after a request answered, Ktor's), never only on the main
  one: written in the `@MainActor` model it is inferred main-actor isolated, and Swift 6 traps on the first call from
  elsewhere (`_dispatch_assert_queue_fail`, measured 2026-11-09: the re-key's rekey id). Mark it `@Sendable` and reach
  nothing of the model in it. A persist closure is one too (`AppModel.init`'s, which say so):
  `RecentUses`' and `Hidden`'s crashed the sign-out of the last server (`RecentUses.clear` runs on a core thread,
  measured 2026-11-11), which only a pass that signs out of its last account reaches — so an Apple pass ends that way.
  A watch closure a main-actor class or a view hands core is one too: a profile (`PersonSection`) and the curation
  dialogs (`ParticipantsEdit`, `BannerEdit`, `CaptureTimeSheet`) trapped as they opened (2026-11-18); `CoreState` says why.
- A played server's `MockEngine` answers on Ktor's IO threads, several requests at once, while the test reads what it
  recorded. On Kotlin/Native a plain collection shared that way crashes the test binary (SIGSEGV, measured 2026-12-17:
  `PlayedTenant.requests`, `BackgroundRunTest`), it does not merely lose an entry. A played server answers one request at
  a time and hands out snapshots (`PlayedTenant`'s `serving`, `PlayedShare`'s copy-on-write `requests`), or answers on
  the test's own dispatcher (`PlayedMapServices`). A new `MockEngine` a test builds does the same; four of core's
  (`StayLevelTest`, `SignInEntriesTest`, `UnlockForgetTest`, `BreachCheckTest`) still record into plain lists, over
  flows that send one request at a time (not measured to crash).
- Swift cannot implement a Kotlin `suspend fun`: an interface the Apple app implements (a port such as the music's
  `Deck`) is exported with its suspending members as completion handlers Swift may call but not provide. The port Swift
  implements takes callbacks instead, and `appleMain` adapts it into the core's interface with
  `suspendCancellableCoroutine` (`audio/AppleAudio.kt`'s `AppleDeck`, each callback once, on any thread).
- `simctl launch --stdout` wrote no file (measured 2026-11-11): the Apple app's lines are read from the unified log
  (`NSLog`, read with `log show`), Android's from logcat — text before every screenshot.
- A screen model that decrypts or walks a tree runs it off its caller's thread (`withContext(Dispatchers.Default)`, as
  `MoveSheet` does): the copy's preview in Android's `LaunchedEffect` stopped the slow emulator answering (2026-11-11).
- Kotlin initialises properties in declaration order: a flow a collector in `init` writes is declared above that
  `init`, or the first value meets a null field (Android's `_offer`, the first start crashed, measured 2026-11-11).
- Compose's `HorizontalPager` reads its key and page for the page count it last laid out: a trash in the lightbox shrank
  the rows under it and crashed the app (`IndexOutOfBoundsException` in the pager's key map, measured 2026-11-15). A
  pager over a list the core may shorten keys a gone index (`rows.getOrNull(it)?.mediaId ?: "gone:$it"`) and draws
  nothing for it. Run a core model's poll from its own scope (`GalleryModel.startLive()`), never `live()` from a
  composable, which reads and opens the gallery on the main thread.
- A core state that changes in two updates is waited for in both: a medium leaves the rows a moment before its Undo is
  offered, so a test waiting for "gone and no Undo" takes the instant between them for the window's end — wait for the
  offer first. And a test of an Undo needs a door that holds the trash's call open: a door that answers at once never
  shows an Undo racing its own trash (Android did, under load, 2026-11-15).
- A `SurfaceView` inside a Compose `Dialog` got no surface (measured 2026-11-09, the lightbox's video: the player stayed
  unprepared, black): draw a player there into a `TextureView`.
- A Compose `Dialog`'s window keeps out of the status bar, the navigation bar and the display cutout, even with
  `usePlatformDefaultWidth = false` and the activity edge to edge: in landscape the lightbox sat 132 px right of the
  screen's edge, the page showing beside it (measured 2026-11-15, `dumpsys window`: the dialog's `frame=[132,74][2400,1017]`).
  A full-screen dialog takes `decorFitsSystemWindows = false` plus the cutout mode `ALWAYS` on its own window
  (`EdgeToEdgeDialogWindow`, which the lightbox, `KitScanner` and `DeviceLinkScreen` call) and keeps its content in
  `WindowInsets.safeDrawing` (a field under it consumes the scaffold's padding before its `imePadding()`). Measured
  2026-11-15 (#936): the scanner's and the device link's window `frame=[0,0][2400,1080]` in landscape and seascape, the
  lightbox's in landscape, each bar 132 px in from the cutout's side.
- A rotation recreates the activity, and whatever a composable holds in `remember` goes with it: the lightbox closed on
  a rotation while the Memory under it stayed (#934, measured 2026-11-15 — the shell's place is the core's, held by
  `AppModel`, a `ViewModel`). What a rotation must keep is a model's: the page draws anew from it (`GalleryModel.openLightbox`).
  A playing video goes back to its poster, the player being the view's. The sign-in's kit scan is `AppModel.kitScan` for
  the same reason (it was the view's and a rotation closed it), and `KitScanner`'s dispose only stops watching it.
- ffmpeg's `testsrc` at a 16:9 size draws its pattern off centre and cut at the right (the circle, the counter): a
  frame of it looks shifted wherever it is drawn. Before calling a drawn video shifted, compare the screen against
  ffmpeg's own frame of that time (#931 was that, 2026-11-15: the player had drawn it exactly).
- Android's photo picker hands a photo over with its GPS zeroed and under a name of its own (`34.jpg`, measured
  2026-11-09: the bytes the same size, the position 0/0, which the reader drops). The app therefore asks once for full
  media access (`READ_MEDIA_*` and `ACCESS_MEDIA_LOCATION`, one system dialog) and, where it was given, reads the media
  store's item of the picked one's id with `setRequireOriginal` (`AppModel.pickedMedium`): place and name kept. "Limited
  access" keeps the picker's copy. `adb shell pm revoke app.veyq android.permission.READ_MEDIA_IMAGES` (and the
  others) plus clearing the app's data asks again.
- A value a sheet shows that its presenter loads after the sheet opened did not reach it on iOS (measured 2026-11-09, the
  lightbox's uploader): the sheet loads what it shows itself, in its own `.task`.
- A phone shows a file without writing it (ADR 0047): Android hands a PDF to `PdfRenderer` through a `memfd`
  (`Os.memfd_create`, API 30+: anonymous memory, no path) and plays a medium through `ReaderPlayer`'s `MediaDataSource`
  over core's `RangeReader` (`ReaderPlayer.kt`, shared with Memories); Apple opens a PDF with `PDFDocument(data:)` and plays
  through `ReaderPlayback.swift`'s `AVAssetResourceLoader`. The only decrypted copies are the ones the person asked for —
  "Send a copy" (`cacheDir/shared`, `tmp/shared`) and iOS's download for `fileMover` (`tmp/downloads`) —, both swept at
  every start; a Mac's download goes to the save panel's path through core's `FileSink`.
- SwiftUI did not present an alert again once it was answered and its binding turned true anew (measured 2026-11-12: the
  second replace offer of a batch never showed, its state set, even 1.5 s later): what `DepotUploads` says has an alert on a
  view of its own per said (`.id(said.id)`, `ShellView`). And a `.fileImporter`'s binding is cleared on dismissal BEFORE its
  completion runs: a completion that reads the state the binding clears finds nothing (the picked file for Replace was
  dropped) — keep what it needs apart (`AppModel.replaceChosen`). The move sheet's "move out of the drop box?" fell into
  the cancel-before-action trap above (nothing moved); it now cancels only on Cancel. So a name asked in an alert whose
  refusal reopens it is lost on a Mac (New Folder's *Create* click did nothing, the macOS pass of 2026-11-20): New
  Folder asks in a sheet there (`folderNaming`, `ShellView.swift`).
- A Mac's sheet takes its content's ideal size, and a `List`, a `Form` or a `ScrollView` has none: the sheet drew its
  title and toolbar alone (the copy sheet 2026-11-19; the share and trash sheets 2026-11-20, measured by clicking). Every
  sheet's content carries `.sheetFrame(…)` (`Theme.swift`; a no-op on iOS) or its own `#if os(macOS)` frame — a new
  sheet too.
- A coroutine that was cancelled fails every suspending call at once, its own clean-up's too: a cancelled Depot upload
  left a "not uploaded yet" file because its abandon's listing and trash ran cancelled. A give-up runs `NonCancellable`
  (`DepotFiles.upload`, `UploadJob.abandon`). A failed upload whose give-up could not reach the server (offline) keeps the
  node it made, and the next run fills it (`into`, the web's `fileUploadJob`); before, the retry collided with its own empty
  file and offered its replace (measured on the emulator in airplane mode).
- A guest's new folder in a drop box shows only once the tenant's tree is read anew: the session caches it, and nothing polls.
  `ShellModel.refresh()` forgets it first (the desktops' F5 / Refresh, the phones' pull to refresh; ADR 0161's Consequences).
- Driving the web from a mobile pass (headless system Chrome, `?devlogin`): a level row's `locator.click()` waits forever
  for a stable element; click the row's bounding box with `page.mouse`, or open by hash (`#app-depot-2/alpha-txt`). A file
  page's Replace is its hidden `input.files-picker` (`setInputFiles`), then "Ersetzen". A pass of a web change runs on a Vite
  serving the worktree (`VITE_PORT=<own port> pnpm exec vite`, `src/web`): the one on 8081 serves another tree, and its
  `?devlogin` reads that tree's `.run/.env`. A guest needs no devlogin, so its page may stay on 8081 where the web is unchanged.
- A device-linking pass against the web (2026-11-13/15): the web's camera is headless Chrome's fake one
  (`--use-fake-device-for-media-stream --use-file-for-fake-video-capture=<the app's code as .y4m>`), opened only after
  the file is written — rewritten under an open camera it says "Camera unavailable". `?devlogin` reads the `.run/.env`
  of the tree Vite serves; where it has none, sign the web in by linking it from the app first, which needs no password.
  A code lives ten minutes and the web's page closes after four, so every harness step (a key name, a button's role, a
  `Veyq.Drive` command) is tried once against a throwaway state before a ceremony depends on it — the first passes lost
  a ceremony each to the harness. On Android an `input swipe` that starts inside the gesture inset (x below about 100 px)
  is the system's back and closes the link's dialog: start a slide's drag further in. A link that ends `FAILED` is first
  checked against `/api/setup`: a dead dev backend reads exactly so. Each linked family is signed
  out after the run; the device-register entries stay, orphans that eviction takes first (en.account.device-register § Growth).
- An app ↔ app linking pass (2026-11-18, every pair through the test cameras): the shown code is a crop of the showing
  app's shot — Android's through `adb emu screenrecord screenshot` (FLAG_SECURE), Linux's Broadway page, Windows' `drive
  shot` under `VEYQ_DEV_CAPTURABLE=1` — padded white to 640×480. An emulator takes a new poster at run time with `adb emu
  virtualscene-image wall <png>`, but caches it **by path**: a second image at the same path showed the old code (a
  ceremony lost to a stale channel, `GONE`), so each poster gets a fresh name. With a poster of a ~760 px code the gRPC
  aim `-0.55 0.3 3.4` read it; at `3.0` the same code stayed "nothing read". Linux's and Windows' test camera is read at
  each camera start, so it is replaced between scans (Linux's is a single-file bind mount: write it in place, `cat new >
  file`, or the container keeps the old inode). On Android `input keyevent 111` (Escape) closes the link's dialog: hide
  the keyboard with Back. In GTK's link dialog two Tabs from the name land on "The numbers do not match", where Return
  ends the ceremony: for the keys, click the slide's knob first, then the arrows and Return. Windows' unpackaged app keeps
  its data in `<VEYQ_WINDOWS_DIR>\data` when `run.py run` starts it (inbox #1052): two passes with two directories have
  two devices, and a pass's device goes with its directory. Before, every pass shared `%LOCALAPPDATA%\veyq`, and a start
  met the password trust an earlier pass's sign-out kept of a throwaway erased since — as designed, sign-out keeps the
  password trust (ADR 0123 decision 8), and an erasure the tool makes on the server never reaches a device.
- Under a host load around 20 the swiftshader emulator raises "isn't responding" on a long editor sheet: the main thread is
  idle (`kill -3` after `adb root`, `/data/anr/trace_*`), so tap Wait, never Close; a pass reads its state after it.
- On iOS one SwiftUI `Text` of a megabyte drew nothing (measured 2026-11-12, a file's cut text): a long text is a line a
  row in a `LazyVStack` (`FileText`). AVFoundation plays no WebM: a file page reads the asset's `isPlayable` through the
  resource loader and says `file_unsupported`, as a format nothing decodes; Android plays it.
- The shell shows an open object in its list's place and the bar is the object's (ADR 0122), so a list leaves the view
  tree and is composed anew on the way back, at its top (the owner's report, 2026-11-12). Android keeps each list's
  `LazyListState` in the shell (`ListStates`, by list key). On iOS neither `ScrollViewReader.scrollTo` nor
  `scrollPosition` moved that `List` (iOS 27, measured 2026-11-12: the call ran, the list stayed at its top), so
  `KeepsScroll` keeps the offset of the list's own `UIScrollView` per key, found beside its background a moment after
  that background joins the window.
- The Simulator tool's tap does not reliably flip a SwiftUI `Toggle`: a short swipe across it does (measured
  2026-11-09, the report's good-faith switch). A tap with `duration: 0.15` registers where a plain one is often lost.
  The tool cannot type text ("iOS on this simulator does not take a paste from the Mac", 2026-11-11): a pass leaves a
  field empty or fills it through `devlogin.py`. Its screenshots lag 2–3 s, so a 6 s Undo is out of its reach (the tap
  lands on the row below once the toast is gone): a timed flow is proven on Android and in `commonTest`, and Apple's
  Undo is named open (native-apps § Open). An emulator under load is no clock either: a screencap took ~6 s on the
  swiftshader AVD, so a window is measured from logcat's timestamps, never from screenshots. A Compose radio or checkbox row is tapped as the row only once the row
  is `selectable`/`toggleable` (`ReportSheet`): a bare control's label takes no tap, for a person either.
- Every file of `apple/Veyq/` but `VeyqApp.swift` and `DevLogin.swift` is also compiled into the share extension, which
  builds with `APPLICATION_EXTENSION_API_ONLY`: no `UIApplication.shared` or other API an extension may not use there,
  and nothing the app alone may do (moving or removing what it keeps) without `AppModel.inExtension` guarding it.
- On iOS what the share extension needs is shared (ADR 0138): defaults go through `Shared.defaults` (the app group's
  suite), never `UserDefaults.standard`, and a Keychain item through `KeychainStore` (the entitlements' first group is the
  shared one). A value only the app reads may stay its own, but nothing the session or the device trust reads.
- Linux's and Windows' C libraries (libsodium, utf8proc, libwebp — its decoder and, for one's own picture, its encoder, ADR
  0148 decision 2; libwebp's Apple slices are built by Xcode's clang, `xcrun`, as libsodium's) are compiled by Kotlin/Native's own toolchain. It is downloaded by
  `:core:downloadKotlinNativeDistribution`, which `buildLibsodium`, `buildUtf8proc` and `buildLibwebp` depend on, and found by
  `core/konan_toolchain.py` through `konan.properties`. It is never a container's compiler, since a library built
  against a newer glibc carries versioned symbols the link against Kotlin/Native's old sysroot cannot satisfy.
- `kotlin.mpp.enableCInteropCommonization=true` (`gradle.properties`) is what lets the shared native source sets see
  the `sodium` and `utf8proc` interop. Without it every per-target compile stays green and the metadata compiles
  (`:core:compileNativeMainKotlinMetadata`, what the IDE and `:bridge` read) are red. Gradle prints "CInterop
  Commonization Disabled" at configure time.
- A C string API reads to the first NUL: utf8proc's `utf8proc_NFC` cut a name at an embedded U+0000, so
  `Nfc.bridged.kt` calls `utf8proc_map` with the length.
- `libveyq.so` needs `libcrypt.so.1` (Ktor's statically linked libcurl), which Fedora 44 has only with
  `libxcrypt-compat`. The `Containerfile` installs it; a Flatpak runtime must carry it.
- libsecret is never linked: `core/secret/veyq_secret.h` `dlopen`s `libsecret-1.so.0` and declares the few types and
  functions it calls itself, so `libveyq.so` has no `NEEDED` entry for it and runs without it (`LinuxDeviceKeys` then
  keeps nothing). `dlopen` is libdl's in Kotlin/Native's sysroot (glibc 2.19/2.25), which Kotlin/Native links already.
  A Flatpak runtime must carry libsecret for staying signed in.
- gnome-keyring-daemon in the container aborts as root ("error dropping process capabilities") unless the container
  may lock memory (`--cap-add=IPC_LOCK`), and `--unlock` creates the login collection only where
  `~/.local/share/keyrings` exists; otherwise it asks gcr's prompter, which has no display there (measured 2026-11-11).
  `run.py test` does both.
- The bridge library is linked with `-Wl,--exclude-libs,ALL`. Without it, libcurl's, OpenSSL's, libsodium's and
  utf8proc's symbols are exported (11,348, measured 2026-11-10), and a host that loads its own libcrypto binds to
  ours. `run.py bridge` is red on any symbol beyond `bridge.h`'s six and Kotlin/Native's own.
- A pointer the bridge hands to a callback is valid only during that call: the host copies what it keeps. The core
  copies what the host hands in before it returns (`bridge.h`, `Exports.kt`). An answer or update arrives on a core
  thread; the Rust side reaches a widget only from GTK's main loop, through `async_channel`.
- glibc's gettext ignores `LANGUAGE` under a C locale, and C.UTF-8 is C. Under `LANG=C.UTF-8 LANGUAGE=de` every word
  was English (measured 2026-11-10). The image carries `glibc-langpack-en`/`-de`, and `run.py` sets
  `LANG=en_US.UTF-8`.
- kotlinx-datetime on Linux reads the zone from `/etc/localtime`, not from `TZ`. With only `TZ` set it read UTC
  (measured 2026-11-10). `run.py test` links the container's `/etc/localtime` to Europe/Berlin and sets `TZ` for glibc.
- The process's locale is one for every test thread: a Rust test that sets `LC_ALL` or `LC_MONETARY` holds
  `crate::LOCALE` while it does.
- AdwComboRow's `use-subtitle` set after its model showed no subtitle until the selection changed (the payer rows, #901):
  the editor's draw sets the subtitle itself.
- A GTK dialog's state that only weak handlers reach is dropped at once: Linux's first cover dialog did nothing on
  "Choose a picture", every `Weak` upgrading to nothing. A dialog module holds its state until the dialog's `closed`
  (`cover.rs`, `share_sheet.rs`).
- An `AdwDialog` without a `content-height` takes its content's natural height once, when presented, and keeps it: a
  stack page shown later stayed cut at the first page's height, while setting `content-height` on a shown dialog
  resizes it (measured 2026-11-28 on the Fedora VM, libadwaita 1.10, #1431). A form's dialog whose pages differ follows
  them through `core_ui::dialog_fit::follow` on each page's `ScrolledWindow` (natural height propagated); a fixed height
  stays for a list with a search or a navigation picker (participants, move), where a jumping sheet would be worse.
- Broadway hands the app's clipboard to no browser: a Linux pass reads a link's address back through the bridge
  (`LiveBridgeTest.theLinksOfAFolder*`, `VEYQ_LIVE_SHARE_LIST`) for the web's guest page; the copy is proven by its
  toast and stderr.
- `include!` takes no inner attribute, so the generated `bridge.rs` carries none. The app's `wire` module holds the
  lints' allowances.
- Under Broadway a pointer released past the widget it pressed is delivered over whatever lies under it, not to the
  pressed widget: a `GtkScale` dragged past its end never heard the release (measured 2026-11-15, the device link's
  slide, whose dialog content now takes the release too). A gesture whose end matters listens for the release above the
  widget, not on it.
- Broadway in the browser pane takes a click only after the pointer has moved there: hover first, then click. A header
  menu's item is clicked in the same batch that opened its popover: clicked in the next batch, after the popover opened
  in the one before, it did nothing (2026-12-07).
- `gtk::Accessible::announce` (GTK 4.22) ended the Linux app with SIGSEGV in the `run.py run` container (Broadway, a
  session bus without an accessibility bus; measured twice 2026-11-18, the PDF copy's announcement): no app code
  announces.
- A focusable widget that is a `ScrolledWindow`'s whole content and takes the focus at a press makes the `GtkViewport`
  scroll to it (`scroll-to-focus`): mid-drag the view ran to the column's end and a drag over one line selected 24 pages
  (the PDF selection, 2026-11-18). Such a widget turns its viewport's `scroll_to_focus` off.
- A Linux pass proves what a PDF copy put on the clipboard through the debug build's own read-back
  (`file PDF clipboard read back: N characters, the selection: true`), never the text itself; Broadway's clipboard
  reaches no browser.
  `computer type` reaches no GTK entry, but `computer key` with space-separated letters does; a password is never
  typed, `run --devlogin` signs in. A hidden pane lags Broadway's frames, so a screenshot can show the state before the
  last action: hover before each one, and read the state from the app's stderr first. A Broadway window keeps its own
  size until it is maximized once; after that a viewport resize moves it across the 600 sp breakpoint live.
  Headless Chrome (Playwright, no pane at all) is no cure: Broadway there repaints only after input reaches it, so a
  change the app makes by itself — the next track, the music bar's position — shows in a shot only after the pointer
  moved (the music's Linux pass, 2026-11-16). Before reading a change nobody pressed, move the pointer over a neutral
  spot, or read the state from the bridge or stderr.
- A new dependency or target owes the verification-metadata write from an empty Gradle home
  (`GRADLE_USER_HOME=<empty dir> ./gradlew --write-verification-metadata sha256 <the tasks that resolve it>`; on
  Renovate's pull requests `.github/workflows/renovate-follow-derive.yml`'s `mobile-linux` and `mobile-macos` run it,
  ADR 0158 decision 4). `help` alone resolves every configuration, every target's included; only aapt2 waits for
  `:android:assembleDebug` (measured 2026-12-17). The
  Linux targets' warm write missed 90 lines of parent POMs and BOMs that a fresh runner fetches. A new module that
  resolves nothing new still runs it once, as evidence that the file stays unchanged. Seed that empty home with the
  wrapper's Gradle distribution alone if its download times out: it is no dependency. After any build-script edit run
  one task with `--warning-mode all`: the build says only "deprecated features were used" (`val bridgedMain by
  getting` was one, for Gradle 10).
- A Kotlin bump by hand also owes the line of the compiler CI's Linux jobs download, which a Mac never fetches and so
  never writes (the Renovate follow's Linux half writes it for a Renovate bump): `kotlin-native-prebuilt-<version>-linux-x86_64.tar.gz`, its SHA-256 the digest JetBrains' GitHub release
  names for that file (`gh api repos/JetBrains/kotlin/releases/tags/v<version>`). Without it `app-inputs` and
  `core-test-binaries` are red on "Dependency verification failed" (2026-12-16).
- What Linux and Windows share is `bridgedMain` (`bridgedTest`), between `nativeMain` and `linuxMain`/`mingwMain`, in
  `core` and `:bridge` alike: what was `linuxMain`'s (`nfc`/`nfkd`, the wall clock, `Exports.kt`) lives there, and each
  target's own set brings only its Ktor engine. Its metadata compiles (`:core:compileBridgedMainKotlinMetadata`) are the
  check that the interop reaches it, not the per-target compiles.
- On mingw, libsodium's `configure` finds no `_xgetbv` under clang without `-mxsave`, so it never reads XCR0, finds no
  AVX on any CPU and refuses AES-256-GCM at runtime — silently, until the conformance test. `build_libsodium.py` adds
  the flag and fails unless `config.log` says the intrinsic was found (ADR 0123's Consequences, the core on Windows).
  Kotlin/Native's LLVM has no `llvm-ranlib`: `RANLIB` is `llvm-ar s`.
- A cinterop task packs the static library into its klib without taking it as an input: a rebuilt `libsodium.a` left
  the old one inside, and the test binary red, until `--rerun` (measured 2026-11-10). `core/build.gradle.kts`'s
  `libraryInput` declares each `sodium`, `utf8proc` and `webp` library its interop's input; a new interop over a static library
  does the same.
- `veyq.dll` exports only `bridge.h`'s six and `veyq_symbols` because Kotlin/Native's own `veyq.def` is handed to the
  linker; without it lld exports every symbol of the link (185, measured 2026-11-10), and `--exclude-all-symbols`
  removes the six too. `run.py bridge` is red on anything else. The smoke's import library is written from that `.def`
  with a `LIBRARY veyq.dll` line added, else the exe imports from a DLL with an empty name.
- The app's assembly is `Veyq.App`, never `veyq`: a .NET app's own assembly is `<AssemblyName>.dll` beside its exe, and
  as `veyq` it overwrote the core's native `veyq.dll` in the build output. The app then found no `veyq_init` and died in
  `combase.dll` (`0xC000027B`) with nothing in its log (measured 2026-11-10).
- The taskbar keeps an exe's icon by its path: `F:\veyq\app\Veyq.App.exe` ran without an icon first, and after the icon
  came the title bar showed it but the taskbar kept the default one until the user's icon cache was cleared
  (`ie4uinit.exe -show`, then the app started anew; measured 2026-11-11). A changed icon is checked that way, never
  taken as missing.
- A property that implies an SDK package makes the lock file the SDK's: `IsAotCompatible` added
  `Microsoft.NET.ILLink.Tasks` at the SDK's runtime version, and the VM's locked restore under another SDK was red
  (NU1004). The first locked restore of a new C# project runs on both hosts.
- An ssh command on Windows runs in session 0, which has no desktop: an app started from it crashes at once
  (`0xC000027B`, WER `80070005`). The app and `Veyq.Drive` start in the logged-on session through the scheduled tasks
  `register` sets up. Over ssh `$env:USERDOMAIN` reads `WORKGROUP`, which maps to no SID (`0x80070534`), so `register`
  names the account by `[Security.Principal.WindowsIdentity]::GetCurrent().Name`.
  A WebView2 controller cannot be made there either: `CreateCoreWebView2ControllerAsync` on a window of session 0
  throws "Invalid window handle" (`0x80070578`, 2026-11-18), so `PdfWebTest` runs in the logged-on session
  (`run.py build`'s last step, through `in_session`) and the other `Veyq.Tests` by ssh.
- Driving WebView2's PDF viewer: its content is Chromium's own accessibility tree under the `WebView2` control
  (`file-pdf-web`); a test without a person selects and copies through DevTools' `Input.dispatchKeyEvent` with the
  editing command (`selectAll`, `copy`) beside Ctrl+A / Ctrl+C (`PdfWebTest.Keys`), after a click into the page.
  A pass selects by hand: `sweep` across a line (screen coordinates, read off a `screen` shot; the window sits a few
  pixels in from the screen's edge), then `key ctrl+c`, and reads the clipboard back in the
  logged-on session (`Get-Clipboard` through `in_session`). Ctrl+A sent by `key` selected nothing there (2026-11-18).
- The MSIX (2026-11-13, `run.py package`): `Add-AppxPackage` from ssh's session 0 fails `0x80070005` (the AppX log:
  the PLM does not initialize), so install and uninstall run in the logged-on session (`in_session`). An encoded
  command is held to cmd.exe's 8191 characters (`Die Befehlszeile ist zu lang`, about 3000 of script): `powershell()`
  refuses a longer one; split it. Left to plain `%LOCALAPPDATA%`, the packaged app wrote `%LOCALAPPDATA%\veyq` in place
  where an unpackaged build had made it, so every debug pass's sign-out and Stop trusting hit the installed app's device
  state ("it keeps locking", 2026-11-14): the app resolves its data folder by package identity (`AppData`,
  `DataFolder`) — packaged `%LOCALAPPDATA%\Packages\<family>\LocalState` (its log there, `run.py`'s `PACKAGE_LOG`),
  unpackaged `%LOCALAPPDATA%\veyq` (a debug build's `VEYQ_DATA_DIR` before it, `run.py run`'s `<dir>\data`, never
  taken by the packaged app) — and nothing but `AppData` reads `LocalApplicationData`. A `--` in the manifest's XML comment failed the package build behind
  an assembly the MSIX task could not load (`System.Security.Permissions`): `run.py` parses the filled manifest first.
  A packaged build names its .pri `resources.pri`. With UAC off the packaged app starts, elevated like the rest;
  with UAC on at medium integrity (`0x2000`); only with UAC on did the (unpackaged) app take a drop from Explorer (2026-11-13).
- Explorer's Home lists *Recent* entries whose files are gone (every pass deletes its own), and a drop of one hands the
  app a dead path: `dropped onto …: 1 files` then `0 queued`, read as "the packaged app does not upload" (2026-11-13).
  The core says each path it cannot read (`Notices.notRead`), and the drop logs each path's root and attributes
  (`a dropped path: Fixed C:, FileNotFoundException`): read that line before suspecting the package. Purge a pass's
  Recent entries with its files (`%APPDATA%\Microsoft\Windows\Recent\<name>.lnk`).
- `run.py` sends every PowerShell script as `-EncodedCommand` (UTF-16LE, base64), so nothing is quoted through cmd.exe,
  and reads what PowerShell prints as the console's code page, CP850 on the German VM. `dotnet` writes UTF-8 there, so
  `run.py` sets its words English (`DOTNET_CLI_UI_LANGUAGE`).
- Windows resolves no `*.localhost`. The Windows host reaches the Mac's dev backend through `ssh -R`, and its `hosts`
  file maps `veyq.localhost` and every seeded tenant's name to `127.0.0.1`; the backend picks the tenant from the Host
  header, which WinHTTP sends from the URL. A new seeded tenant needs its line there.
- `VEYQ_THEME` sets the application's theme, not only the window's: a brush looked up in code is the application
  theme's, and under the window's dark alone a row's caption stayed light's, dark on dark (measured 2026-11-11).
- UI Automation, as the driver sees it: a `NavigationViewItem` has no Invoke, only SelectionItem, so a pane item is
  chosen by its selection (`SelectionChanged`); a chosen Search hit arrives in `QuerySubmitted` as its row's content,
  not the `ListViewItem` (both carry the hit as `Tag`); a flyout, a menu and a suggestion list are top-level windows
  of their own, which `Veyq.Drive` searches too. A tile's context menu opens without a right button: `type <tile id>`
  (it focuses the tile) then `key shift+f10`. A `ComboBox`'s items are in the tree only while it is open: `invoke` it,
  then `select` the item. A `PasswordBox`'s value reads as one `●` per character — count them (never `cut -c` the
  line: a `●` is three bytes) to check what was typed before a secret is sent (2026-11-19).
- A width-capped column straight in a `ScrollViewer` sits off centre and clips (the Pot's amounts were cut off, measured
  2026-11-11): a list fills the width, a capped column sits inside a stretching `Grid`. Under LeftMinimal the pane's
  button and back lie over the content's top left, so the title takes a left inset there (`DisplayModeChanged`). Two
  defects of this kind showed only in a screenshot, never in the tree: take each form's shot early. A third: a frame
  sized from its layout inside a `ContentDialog`'s scroller collapsed to 480×2 (the cover's): a drawing surface there
  has a size of its own.
- A XAML comment may not contain `--` (WMC9997), and generated C# carries its own `#nullable enable` (CS8669).
- mingw's `fopen` reads its path in the ANSI code page: a UTF-8 name is not refused but written under mojibake
  (`Büro € 中文.bin` became `BÃ¼ro â‚¬ ä¸­æ–‡.bin` on the German VM, measured 2026-11-11), and a round trip through the
  same call passes. The core therefore opens through `_wfopen`/`_wremove` over UTF-16 (`Files.mingw.kt`), and
  `FilesTest` lists the directory through Windows' own wide calls, never the calls under test.
- A payload beside the JSON: NULL means none, a non-NULL pointer with length 0 an empty one (a range past a blob's
  end). `Exports.kt` hands an empty payload as a pointer to a byte never read; both hosts' copy tests hold `Some([])`
  / an empty array apart from NULL.
- `type` is the wire's class discriminator: kotlinx.serialization refuses a variant with a field of that name, so a
  media type on the wire is `mediaType`.
- WebP, the web's picture format, is not every platform's own. GTK 4.22 decodes it through glycin's loaders
  (`glycin-loaders`, which gtk4 pulls in Fedora; without them "No image loaders are configured" and every person shows
  initials), so a Flatpak's runtime must carry them. Windows' WIC decodes it only through the Store's Webp Image
  Extensions: without the package the decode throws (`COMException`), and a sideloaded MSIX cannot depend on it. So a
  member's picture goes through `PictureDecode.Decode`: WIC first, and a WebP WIC refuses to the core (`Picture.Decode`,
  libwebp's decoder built by `core/webp/build_libwebp.py` from the web encoder's `libwebp.pin`), whose answer is a PNG.
  A new place that decodes a picture which may be a WebP goes through it too. The extension's
  registration needs the logged-on session; over ssh it is refused (`0x80070005`). The same holds for any provisioned
  Store extension a pass removes to measure its absence: the music's Web Media pass (2026-11-16) removed it with
  `Remove-AppxPackage` and could register it again (`Add-AppxPackage -Register` of its provisioned manifest) only in the
  logged-on session — from ssh's session 0 it is refused `0x80070005`, so a pass that removes one ends by registering it
  there.
- GTK's own file dialog in the Fedora container speaks English under `LANGUAGE=de` (Home, Cancel, Save): the image
  carries no gtk4 catalogs; only our words in it (its title) are German. On a desktop the portal's dialog is the
  system's. The container's working directory is the read-only source mount, where GTK's dialog opens — a write there
  is the failure case, not a bug.
- The container runs with `--rm`: what the app keeps outside `~/.local/share` (the volume `veyq-linux-home`) is gone at
  the next `run.py run`, and with `--no-secret-service` all of it, Recent included. The device store, gnome-keyring's
  `keyrings/` and the collection's password live on that volume, so a second start resumes what the first trusted;
  without the volume every start would find no store. A pass that trusted something ends with Stop trusting, and
  `docker volume rm veyq-linux-home` starts from nothing. A pass that shows Recent there opens
  its objects first in that run (remembered from the bridge's Linux pass, 2026-11-11).
- The browser pane, hidden, showed a Broadway switch unturned after a click that had turned it (measured 2026-11-11, the
  device trust's Linux pass): the frames lag, not the input. A pass whose pane is hidden drives Broadway from headless
  system Chrome through the workspace's Playwright (`channel: 'chrome'`), one connection per run of steps, and reads
  each state from the app's stderr before its screenshot. `run.py run`'s app is stopped by closing its window: `docker
  stop` ends it by SIGKILL after the timeout (exit 137).
- Windows Hello, as measured 2026-11-11 on the VM (a local account, Windows 11 26H2, x64 under Prism):
  - `dsregcmd /status` is no test for Hello on a local account: `NgcSet : NO` with a PIN set. The core asks cryptngc's
    `NgcGetDefaultDecryptionKeyName` (`WindowsDeviceKeys`' `available`).
  - Enrolment asks for the PIN: creating the Passport key (`NCryptFinalizeKey`) prompts, then each open does. A pass's
    brief to the person lists every prompt.
  - A cancelled prompt is `0x80090036` (`NTE_USER_CANCELLED`) or the smart-card stack's `SCARD_W_CANCELLED_BY_USER`,
    `DeviceAuthFailed(cancelled = true)`, and keeps the screen. A prompt nobody answered stays open, possibly behind
    the app, until Windows closes it (about 17 minutes once) and reads as a failure, not a cancel: the generic line.
  - The prompt is owned by the app's window (`Config.window`, the HWND, `NCRYPT_WINDOW_HANDLE_PROPERTY`); a prompt
    without an owner may open behind the app.
- WinUI shows one `ContentDialog` at a time: a password asked from inside Manage servers is a field in place, not a
  second dialog. A control's content reused under a new parent after its dialog closed crashed the second open of
  Manage servers: build a dialog's content per open, and a pass opens every dialog twice in one run.
- The common file dialog on Windows cannot be pressed through UI Automation: its Save invoked by UIA arrives as an
  input-synchronous call and the dialog cannot reach the file broker (`RPC_E_CANTCALLOUT_ININPUTSYNCCALL`, nothing
  written), and a file name set as a UIA `Value` shows in the tree but is not read. `Veyq.Drive`'s `type` and `press`
  focus the element and send real keys (`SendInput`). The picker is a window of the app's own process. The open
  picker takes a typed name only once it has finished loading (the first `type` landed nowhere): a pass reads the name
  box's value in the tree before it presses Open.
- Windows' share sheet, used once, came back as a stale window in later screenshots while UI Automation drove the
  `ContentDialog` beneath, until the app restarted (2026-11-11; whether a person sees it is open, native-apps § Open):
  a pass that shares does it last, or restarts the app after.
- `PersonPicture` is not in UIA's control view: a tree tells no picture from initials. The app's log says each decode
  (`a member's picture decoded: <bytes> B, <w>×<h>`); a shot is the proof.
- A picture replaced under the same user id keeps the id set, so no update tells a host to ask again. Nothing reads
  the people anew yet; the first caller of `AvatarsModel.peopleRead` owes the hosts that signal (a revision per id,
  say; native-apps § Open).
- Only the shell's `ShellShown.pictures` feeds a host's picture cache. `Update.Pot.pictures` is empty while no Pot is
  open, so feeding it would drop every picture held and ask them all again at the shell's next update.
- A watch delivers a state once per change. A test that waits on one watch for one fact misses a later fact that
  arrived meanwhile (the pictures' update came while `LiveBridgeTest` waited for the open object): read a fresh watch,
  which delivers the state as it is now.
- An answer can arrive before the watch's update its call caused: Linux's first trash toast had no Undo, read from a
  state the update had not reached yet. A write's answer carries what the host needs at once (`Trashed.undoable`,
  `MoveSent`), and a host ends an Undo only on the state's change from offered to not, so an update from before the
  write ends nothing.
- A pass ends in the state the next one needs, not only "no trust": the device trust's passes end with Stop trusting
  (which also forgets "Not now", so the next sign-in offers again) and, on Apple, a sign-out. A "Not now" left behind
  once hid the offer the next pass's first step looked for (2026-11-11).
- A dev origin is the backend, not the web: the address the core builds for a page (`NodeReport.privacyUrl`,
  `<origin>/privacy#reporter-contact`) is right where one origin serves both, but on the dev stack it opens the
  backend's 404 (Windows' Edge) — check the page on Vite's origin (8081), as a dev link's guest page is.
- An app is refused at sign-in by a backend of another major (`server major 1, app 0`): a branch whose `VERSION` lags
  the running dev backend's cannot run a live pass until `main` is merged into it.
- A download's failure on Windows is shown with a nearly full volume (a small FAT VHD filled to one free cluster): the
  common file dialog itself refuses a folder the user cannot write to before the core is called (remembered, not
  measured), so Linux's read-only folder has no counterpart there.
- The bridge launches each call on `Dispatchers.Default`, so two calls sent one after the other may be dispatched the other
  way round. An edit stream is applied on the host's thread in the order called (`Bridge.call`, `Editor.Change`; bitten
  by 400 titles sent unawaited), and Linux's `bridge::call` hands the call to the core when it is called, not when its
  answer is first awaited (C#'s `CallAsync` does the same). A new stream of edits goes the same way (`Editor.DropReceipt`,
  `PotCreate.Name`, `Share.Label`, `Share.Password` — a link's label once lost its last character to a Save sent 0.8 s after it,
  Linux 2026-11-12). No test sees the order of two trivial calls: `Dispatchers.Default` kept them in order in practice,
  so a `PotCreate.Name` launched instead of applied stayed green (2026-11-12); the order rests on `Bridge.call`'s path.
- A text field is set from the state by D5's rule (`linux/src/core_ui/typed.rs`, `windows/Veyq/Core/TypedText.cs`, the same cases):
  states lag the typing by a keystroke or two, so a focused field passes over a state that echoes a text it sent and
  takes any other (a stale save's version, a rate filled). "Differs from what it sent last" alone rewrote the field to an
  older text.
- An `AdwComboRow` whose search or expression is set after its model replaces its selection and notifies `selected`:
  the editor sent "AED" as the currency at its build (measured 2026-11-12). Build a combo row in one builder, and hold the
  drawing flag while a form is built, not only while it is updated.
- WinUI's `TextBox.TextChanged` is raised after the code that set `Text` returned, so a drawing flag does not cover the
  state's own set: a payer's box set to an older state's "" came back as an edit and the save was refused (measured
  2026-11-12). A box remembers the text the state set and passes that change over (`EntryEditorPage.Box`).
- WinUI: an element moved between two panels drawn in a row read `Parent` null while the first still loaded, and its
  add to the second threw `0x800F1000` ("no installed components were detected"); thrown out of a watch's callback it
  ended the app in combase with nothing in the log (the Pot's head after the editor closed, measured 2026-11-12). A page
  keeps the panel it put an element in itself (`PotPage._heroHolder`), and a page's draw logs what it throws.
- **A desktop pass on this Mac needs an unlocked screen**: with the session locked the computer-use tools deliver no
  picture and drive nothing, and a whole phase's macOS pass was lost to it (ADR 0148's Apple phase, 2026-11-19, inbox #976). Check
  first: `ioreg -n Root -d1 -a | grep -A1 CGSSessionScreenIsLocked` shows `<false/>` (or no key) before a pass is
  started; with `<true/>` the pass is the owner's or waits.
- **A macOS pass needs full-screen control, not only the background `app_*` tools** (measured 2026-11-19, inbox #976):
  in the background they press buttons and read the accessibility tree and an alert's field, but they cannot type into
  the app's SwiftUI fields (a sheet's form, an alert's `TextField`: "cannot be typed into while veyq is in the
  background", with or without a click first), open a `Menu` (a session's *More*, *New*), drive `NSOpenPanel` or
  `NSSavePanel` (no keystroke reaches them, so no path is typed; they open on the last folder), nor drag from Finder.
  Ask for full-screen control at the start, and run the pass while the owner leaves the Mac alone: input on it aborts
  the tools' actions ("user interrupt"). That is not the only cause: on the second try (2026-11-19) the owner approved it
  and kept off the Mac, yet every full-screen action — a bare `screenshot` in `computer_batch` — was aborted the same way
  at its first step ("0 of 1 actions"), twice, the second after `app_release`; the background `app_*` tools went on
  working. **Understood 2026-11-19 (measured):** full-screen control works from the **main session** — the coordinator's
  macOS pass ran on it that day (#976, #994, #1005), clicking, typing, `Menu`s, both panels and a drag from Finder — and
  fails from a **background subagent**, every time at its first action. So a macOS pass is run by the main session, never
  delegated; a subagent builds and fixes, and names what it left unclicked.
- **TheBoringNotch shields the top centre of the owner's displays**: that utility (the notch's shelf) swallows clicks
  in a band at the top centre of each display, so a pass's click on whatever the app draws there lands nowhere and reads
  like an app defect (remembered from the coordinator's macOS pass, 2026-11-19). Move the app's window to a side of the
  display or onto the external one before the pass.
- **A git merge of words.json can duplicate a key without a conflict**: two branches that each add the same new key
  (with the same text) at different places merge cleanly into a file holding that key twice — JSON parsers keep the
  last one silently (seen 2026-11-19 merging ADR 0148's platform phases). `generate_words.py`'s `load()` refuses a
  duplicate since then, so every platform's build fails on one; keep one of the two.
- words.json writes a percent sign `%%`, as Android's and Apple's format strings read it; `generate_words.py` writes one
  `%` into the desktops' catalogs (`desktop_text`), and both desktops' words tests expect that.
- Driving the desktops' editors: Playwright names `Backspace` and presses no `Ü` (Broadway); `Veyq.Drive`'s `key` has no
  `.` or `,` — a decimal goes in by `set`, a UIA `set` while a form rebuilds may land on the box it replaces (wait for the
  rebuild), a UIA `select` leaves a `ComboBox`'s drop-down open, and an `AutoSuggestBox`'s inner box is `#TextBox`
  (Search's too): reach it by `press ed-date tab tab`.
- Windows Settings "jumped back to the rename box after a UIA scroll" (a click-through's finding) is the drive's, not the app's
  (measured 2026-11-15, ADR 0140's Windows pass): right after the page opens its first box holds the focus, and UIA's
  `SetScrollPercent(100)` then lands at 5.5 %, where that box stays in view; the mouse wheel (`wheel`) scrolled the same
  page to 31 % and it stayed, with the focus still in the box, and a `scroll` after the box was focused by UIA stayed at
  100 %. Scroll a WinUI page with `wheel` and read where it stands. A view's UIA rectangle can reach past the window
  (Settings' page read 3830 high in a 717 high window), so `wheel` aims at the part of it that shows.
- A desktop pass that needs a full storage (a receipt's skipped notice) copies its Pot first — a copy needs room — and
  then holds the one-byte quota with `DepotLiveTest.aCopyOrAFolder*` (`VEYQ_LIVE_STORAGE_FIT="Reisen/AppUpUi"`,
  `VEYQ_LIVE_STORAGE_FIT_HOLD_S`), started once the app's `run.py run` finished its own Gradle step: the quota is set about
  a minute after the start and put back when the hold ends. The bridge's `LiveBridgeTest` sets it itself: the core's
  bearer-carrying client is internal to `:core`, so the test reads `VeyqAccount.http` by reflection (a test's reach only).
- GTK's open dialog (Broadway, the container): a folder's path typed and Enter pressed in a dialog that opens several
  files hands the folder back as the one file picked (the core refuses it). Type its parent's path, then open the folder
  by a double-click on its row; Ctrl+A in the list picks every file. A double-click a little off the dialog lands on the
  window's title bar and unmaximizes it. A popover stays open across two Playwright connections, but a click on its
  button in the second closes it: open a menu and pick from it in one run of steps.
- Windows' open picker (`Veyq.Drive`): a name typed into `#1148` lands only once the dialog was navigated through its
  list (`select <n>`, `press <n> enter` on a folder's row); several files go in as `"a.jpg" "b.pdf"`, or by `press 0
  ctrl+a` in the list and `press 0 enter`. The id `1` is both the second row and Open: a `press 1` may take either.
- A `ContentDialog` is at most `ContentDialogMaxWidth` wide (548 by default), whatever its content asks: a dialog that
  shows a receipt sets that resource on itself (`ReceiptViewerDialog`).
- poppler-rs opens a document over bytes in memory only with its `v0_82` feature (`Document::from_bytes`, a
  `glib::Bytes` the document holds); `from_data` borrows a slice that must outlive the document. cairo's `ARgb32` is
  B, G, R, A premultiplied in memory on the targets the app is built for (`gdk::MemoryFormat::B8g8r8a8Premultiplied`).
- A closed WinUI `ComboBox` takes each type-ahead key as a selection, and a box rebuilt on every update hands the next
  key to its replacement: "c h f" typed into the settings' base currency wrote CAD (measured 2026-11-12). A box the
  state updates is kept, only its selection set, and writes on `SelectionChangedTrigger.Committed`
  (`PotSettingsView`). Even so, a closed box's first key commits, and the Pot page's redraw after that write takes the
  focus from the box (the place's panel is moved into each redraw), so the next keys land nowhere; in the open list a
  letter moves to the next item starting with it and further letters move nothing (through `Veyq.Drive`'s keys): a
  person reaches CHF by Enter, `c` until CHF, Enter.
- Driving Windows' Pot screens (`Veyq.Drive`): a virtualized `ComboBox` item is chosen by keys — `press <id> enter` opens
  the list, `key c`, `key enter` — or by `select <id>:<item>` while the list is open (an item not yet realized is not
  in the tree); Home's rows open by `invoke` (a `select` only selects); `wait` takes an AutomationId, `sleep`
  milliseconds.
- Broadway: Enter in an `AdwComboRow`'s search selects nothing; click the item in the same Playwright run that typed the
  search (a second connection finds the popover closed at its first click).
- `scripts/validate_mobile_platform_guidelines.py` refuses `list-add-symbolic` anywhere but the create action (a "+" on
  a settings row is a labelled button) and, on Windows, any button aligned at the bottom (`VerticalAlignment.Bottom`
  in an initializer or set on a variable): a dialog's or place's actions sit in the flow, not pinned.
- A redraw on the desktops must not lose the scroll once updates arrive unasked (the live poll): a scroll rebuilt per
  state jumped to the top on every tick (the Linux Pot page, 2026-11-12). Both Pot pages keep one scroll across redraws;
  another place starts at its top.
- GTK: a `gtk::Picture` in a `GtkAspectFrame` got no height for its width, and a height asked inside a widget's
  `resize` was ignored until the next turn of the loop: the Pot's 16:9 head is a `DrawingArea` sized from its width
  (`header.rs`, `Header::hero`). The same for a scroll: a value set in the adjustment's `changed` during its allocation moved
  the scroll bar's thumb but drew the list at its top (measured 2026-11-12); `shell::ListScrolls` sets it on idle.
- The shell draws a list anew on every state and when an object opened from it closes (the object takes its place), so on
  the desktops too a list came back at its top (the owner's report, met on Linux 2026-11-12): `ListScrolls` (Linux
  `shell.rs`, Windows `ListScrolls.cs` with `ShellView.Keep`) keeps each list's offset by its place and puts a new list back
  once it is laid out tall enough.
- One WinUI `TextBox` holding a megabyte drew only its first line, even 15 s later (measured 2026-11-12, a file's cut text):
  a long text is a virtualized `ListView` a line a row (`FilePage.Text`), as on iOS. The Linux container has no monospace
  font, so a `TextView`'s `monospace` falls back to the proportional one there (a desktop has one).
- A session's tree is cached (`TenantSession.trees`); a refresh forgets it (`ShellModel.refresh`: the desktops' Refresh, the
  phones' pull to refresh), and so does an open Memory's live poll where the scope's tree moved (`TenantSession.treeMoved`,
  a conditional `listNodes`; at the gallery's 20 s cadence). Elsewhere a refresh is the one way a write of someone else
  shows: a live case that writes through a second session calls `Shell.Refresh` before it looks.
- Driving a file's save on the desktops: GTK's save dialog takes a whole path in its name field (`key Control+a`, `type
  /tmp/big.bin`, `key Enter`); a 300 MiB save in the container ends in about 3 s, so a Cancel is clicked in the same
  Playwright run. On Windows the save picker's name is typed into `FileNameControlHost` and saved by `press
  FileNameControlHost enter` (a `key enter` goes to the app's window, not the picker's).
- A screen made before the core started cannot watch it: `bridge::watch` before `veyq_init` answers no watch at all (the
  Linux shell is built before the core starts; the uploads' button never showed until its watch moved to the shell's first
  `show`, `Uploads::start`, measured 2026-11-12). A host that watches from a constructor checks when it runs.
- A server call may answer only after work that grows with a file: a 2 GiB + 1 byte `completeFile` stats all 8,193 chunks
  and outlived OkHttp's default 10 s read timeout (measured 2026-11-12, the upload failed at its last step). The core's
  bearer client sets its own (`Account.connect`: connect 30 s, 10 min without a byte, no total). And a presigned URL lapses
  (600 s): a save of 2 GiB through the container took 18 min, so a read signs its URLs again at each lapse, not twice per
  read (`ApplicationBlobs.FrameSource`; it failed at 2.07 GB before, measured 2026-11-12).
- A watch's channel keeps updates that were queued before an action: a test waiting for "the next said" took an update
  that still carried the said it had just taken. Pass over everything up to the last id taken (`LiveBridgeTest.nextSaid`).
- Driving uploads on Linux (Broadway): GTK's open dialog takes a whole path in its location (`key Control+l`, `type
  /tmp/up/big.bin`, `key Enter`) — one file a time: its completion popover over the list kept the list from taking a
  multi-select; a folder's name with a character Playwright cannot press is completed with `Tab` (`/tmp/up/R` → `Reise ü/`),
  then Select. An `AdwToastOverlay` shows one toast at a time and a save's progress toast never times out, so what the
  uploads say waits until a save ended. A path the pass picks lives in the container (`docker exec` writes it; `--rm` drops it).
- Driving uploads on Windows (`Veyq.Drive`): the open picker opens where it last was; `press 1148 alt+up` climbs, `select <n>`
  then `press <n> enter` opens a folder's row or picks a file's, `type 1148 "a.jpg" "b.txt"` picks several once the list was
  navigated. The folder picker takes a path in `#1152` and Enter (into it), then an emptied `#1152` and Enter (choose it). A
  junction moved across volumes (`Move-Item F:\ C:\`) arrives as a plain directory with its target's files copied in: make it
  anew with `mklink /J` where it is used.

- A photo's EXIF orientation on Linux: GTK's own loader (`gdk::Texture`) keeps a JPEG as stored; gdk-pixbuf reads it through
  glycin and turns it (`apply_embedded_orientation`) — measured 2026-11-13 in the Fedora 44 container (an 80×40 JPEG with
  orientation 6: Texture 80×40, Pixbuf 40×80). In the GNOME 51 SDK's build sandbox glycin has no portal, so gdk-pixbuf
  neither decodes nor encodes there — its JPEG saver goes through glycin too ("Loader process exited early" for a save from
  raw pixels) — while GTK's own loader still decodes a JPEG: what needs gdk-pixbuf is in `run.py`'s `SANDBOX_SKIPS`, which
  `build` then runs in the Fedora container. HEIC does not decode in the Fedora container (glycin-heif without libde265:
  "No decoding plugin installed for this compression format: HEVC"); a HEIC then goes up alone with its icon.
- GTK 4.22's media backend is GStreamer, built into libgtk (no `media/` module), and plays a `GInputStream` through
  `giostreamsrc`, seeks included (measured 2026-11-12 in the container: a WebM and an MP4 from a memory stream; GNOME/gtk
  #4062's assert is gone). Its reads arrive on GStreamer's streaming thread, where `reader_stream` waits on the core through
  `bridge::call_blocking`: never call that from the main loop. What no plugin decodes raises the stream's `error` ("missing a
  plug-in"), but an MP4 whose video only is undecodable plays its sound with no frame and no error (H.264 without
  openh264, measured): the image carries openh264 as a desktop does.
- Driving a medium on Linux (Broadway): GTK's controls show at the video's bottom; play and seek by clicking them (the
  scale's x is the position) and read `medium at <s> s of <s> s` on stderr, each fifth second — the frames drawn lag.
- A guest's folder a member trashed is in the space's trash, its name opened through the drop box's drop key and the guest's
  `K_up`, and its restore's token is derived under that `K_up` (`NodeTrash`, as the web's `listTrash`/`restoreOnce`); a row
  whose parent this device's tree does not hold yet (a drop box made elsewhere) reads the tree anew once.
- WinUI's `MediaPlayerElement`: the page makes its own `MediaPlayer`, hands it over with `SetMediaPlayer` and takes it back
  (`SetMediaPlayer(null)`) before disposing it. A player the element made itself and that the page disposed threw `E_ABORT`
  out of the shell's next `Content` set, a dispatcher callback, and ended the app in combase (`0xc000027b`, measured
  2026-11-12 from three dumps: the stowed exception's stack named `DispatcherQueue::DeferInvokeCallback`, and a
  first-chance hook `ContentControl.set_Content`). `MediaSource.CreateFromStream` asks the stream for `CloneStream` first;
  the adapter's `NotSupportedException` there is expected (Media Foundation goes on with the one stream). A format Media
  Foundation cannot decode (ProRes) fails with `MF_E_TOPO_CODEC_NOT_FOUND` (`C00D5212`).
- Driving a medium on Windows (`Veyq.Drive`): `invoke PlayPauseButton`; a seek is `range ProgressSlider <percent>`, which
  leaves the transport controls scrubbing (the playback rate 0, the position held) until a key reaches the slider: follow it
  with `press ProgressSlider left`. A seek lands on a keyframe, and the VM's software decode under emulation draws behind
  the position; the log's `medium at <s> s` and `MediaOpened` are read first.
- A pass never prints an app's environment — `env` in its container, `docker inspect`, `/proc/<pid>/environ`: with `VEYQ_LIVE` it holds the seeded dev principal's password and Secret Key
  (`VEYQ_DEV_*`, `linux/run.py`'s `in_container` passes them by name so its printed command shows none). A music pass
  printed a container's environment and with it those secrets (2026-11-16). Read one variable by name when a pass needs
  to know it is set.
- `linux/run.py run` leaves the container's zone UTC (an instant there is said in UTC); `run.py test` links Berlin. A
  pass reading times off the Linux app reads them as UTC.
- Never hold a XAML element through a `WeakReference`: once its managed wrapper was collected, `TryGetTarget` resolves
  the native object's own weak reference into a second wrapper, and on an element being torn down (a closed dialog's
  `PersonPicture`s) the GC's reference tracking was left with a freed object. The app died with `0xc0000005` in
  `coreclr.dll` — `WalkExternalTrackerObjects` during a GC, or the finalizer releasing that wrapper — at a later,
  unrelated draw (measured 2026-11-12 from two dumps; 2 crashes in 4 tries before the fix, none in 6 after). A host keeps
  an element strongly while it is loaded (`Avatars.cs`), keyed by the managed object (`ConditionalWeakTable`) where it
  must be weak.
- A native crash of the Windows app is read from a WER dump: the VM keeps full dumps of `Veyq.App.exe` in
  `F:\veyq\dumps` (`HKLM\SOFTWARE\Microsoft\Windows\Windows Error Reporting\LocalDumps\Veyq.App.exe`, three kept).
  The app is x64 under emulation, so its dump needs x64 tools: `dotnet tool install dotnet-dump --tool-path
  F:\veyq\tools-x64 --arch x64`, run as `"C:\Program Files\dotnet\x64\dotnet.exe" <its dotnet-dump.dll> analyze`
  (the arm64 one says "SOS does not support the current target architecture"; `clrstack`, `dso`, `lno`, `verifyheap`),
  and the native stack from WinDbg's `amd64\cdb.exe` (`winget install Microsoft.WinDbg`; `-z <dump>`, `.ecxr; kn`,
  `s -q` to find who holds a pointer).
- Driving the Fedora VM's GNOME session (no person there, no `ydotool`, no password-less `sudo`): Mutter's RemoteDesktop and
  ScreenCast D-Bus API from a client of the session bus gives a pointer (`NotifyPointerMotionAbsolute` on a monitor's stream),
  keysyms and frames (`pipewiresrc path=<node> keepalive-time=100`), with no portal dialog; the session stays unlocked
  (`lock-enabled false`). Sound is read from the default sink's monitor (`parec -d <sink>.monitor`), unmuted for it. A drag
  across libadwaita's sidebar activates the row under the pointer (a Pot opened mid-drag, 2026-11-12): cross it on a heading.
  The installed Flatpak (a release build: no `--devlogin`) is read and driven over AT-SPI from the session (python `gi`'s
  `Atspi`, measured 2026-11-28): the tree names every dialog, label and table cell, an entry takes `EditableText`'s
  `set_text_contents` (the sign-in's fields, a throwaway's values read from its file, never printed) and a button
  `do_action(0)`; an `AdwActionRow`/`GtkListBoxRow` has no action and `Atspi.generate_keyboard_event` reaches nothing
  under Wayland — keys go through Mutter RemoteDesktop's `NotifyKeyboardKeysym`, which needs no ScreenCast stream.
- A browser pass into the VM's apps (ADR 0150 § O's, 2026-11-19): the VM's sshd refused a remote forward
  on port 8095 (`remote port forwarding failed`; on 38095 it took — remembered as SELinux's port labels, not measured), and
  Fedora resolves `*.localhost` to `::1` first, so the tunnel lands on a high port and a forwarder in the session listens
  on both `127.0.0.1` and `::1` at the page's port. A Firefox started over ssh while another window has the focus only
  posts "… is ready" (GNOME's focus-stealing prevention): click the notice. Firefox asks *Allow this site to open the veyq
  link with veyq?* before each `veyq:` launch — answer *Open Link*, never *Always allow*. A Firefox first started by a
  pass creates `~/.config/mozilla` and `~/.cache/mozilla` (its history holds the pass's links): removed after. On the
  Android emulator `adb root` restarts adbd and drops every `adb reverse`: set them after it; its Chrome skips the first
  run with `_ --disable-fre --no-first-run` in `/data/local/tmp/chrome-command-line` and `am set-debug-app --persistent
  com.android.chrome`, which declines nothing on the person's behalf.
- A Linux debug build run outside its container (the VM) found no catalogs — they lie in the build's directory — and spoke English
  under `LANGUAGE=de` (measured 2026-11-12): copy `out/locale` beside it and set `VEYQ_LOCALE_DIR`. GTK's file dialog in an app
  that is not sandboxed is GTK's own; `GDK_DEBUG=portals` takes the portal's, as a Flatpak does.
- WinUI got no drop from Explorer on the Windows VM (2026-11-12): Explorer's drag started (its drag image shown over Explorer), the
  app logged no `DragEnter` and none of its windows held an OLE drop target. The VM runs with UAC off, so the app is elevated
  (`0x3000`) like everything else; Windows App SDK is reported to take no drop into an elevated app (remembered). The drop's rule is
  the core's one drop (`Shell.Drop`; `GatesInTheCoreTest`, `DispatchTest.aDropHandsTheItemsAndTheTargetToTheCoresOneDrop`); a visible drop needs a machine with UAC on. Turning UAC on there is the owner's step: it needs a
  reboot, and the VM has no automatic logon (`AutoAdminLogon 0`), so the console then waits for the person's password or PIN —
  which an agent never types — and every recipe needs that logged-on session. Without a reboot, `runas /trustlevel:0x20000` left
  the app at `0x3000`, and a restricted, medium-labelled copy of the drive's token still read elevated (`TokenElevation` 1) and its
  sign-in could not reach the server (measured 2026-11-12). With UAC on (the owner's step, done by 2026-11-15) the app runs at medium integrity and
  Explorer's drop lands: two photos dragged onto a Memory's gallery went up as one batch (`drag memory-page a.jpg|b.jpg`).
- WinUI: a `KeyboardAccelerator` on an element fires only while the focus is inside it — after a system dialog (the save
  picker) the focus came back elsewhere and the lightbox's ← → did nothing (measured 2026-11-15): a view whose keys must
  hold while it stands adds them to the window's content and removes them when it goes (`LightboxView`). And
  `ScrollViewer.ChangeView(h, v, zoom)` clamps the offsets to the extent before the zoom: a zoom by keys stayed at the top
  left; zoom first, then set the offsets once `ViewChanged` reports the new zoom. A trash's Undo (6 s) outlasts no
  `Veyq.Drive` call that also dumps a tree: trash and Undo go in one call (`wait gallery-undo`, `invoke gallery-undo`).
- A camera pass on the Android emulator (2026-11-13): the virtual scene's wall poster is the test camera
  (`-virtualscene-poster wall=<png>`, an 8-bit RGB PNG — a 1-bit one silently does not load), but it hangs behind the
  scene camera's start, so the camera is moved to it over the emulator's gRPC: start with `-grpc <port> -grpc-use-token`
  (bound to 127.0.0.1, the token in the emulator's discovery file `grpc.token`; without `-grpc-use-token` the endpoint
  binds every interface with no auth) and send `setPhysicalModel` POSITION (about `-0.55 0.3 3.9`) and ROTATION
  `0 180 0` with `curl --http2-prior-knowledge`. Its frames are 640×480 at most, so the poster is the crop around the
  code a camera would be aimed at — a whole kit page as one frame reads nothing. A `FLAG_SECURE` scanner is shot through
  `adb emu screenrecord screenshot` (§ Secrets on screen). "No camera" is reached by a device without one
  (`-camera-back none -camera-front none`), never assumed from a feature flag: the image still claims `camera.any`.
- A camera on the Fedora VM's GNOME session: a PipeWire node of `media.class=Video/Source`, `media.role=Camera` is a
  virtual camera the Camera portal counts, no kernel module or root — `gst-launch-1.0 filesrc location=<png> ! pngdec !
  imagefreeze ! videoconvert ! pipewiresink mode=provide stream-properties="props,media.class=Video/Source,media.role=Camera"`.
  The portal then asks "Allow Apps to Use the Camera?", a person's answer an agent never gives; a Deny is kept in the
  permission store (`devices`/`camera`, app id `""` for an app that is not sandboxed) and must be deleted after the pass.
  The Fedora container runs no desktop and no portal, so there every scan is `NoCamera` and only the test camera reads.
- Compare the frame the decoder got as raw bytes, never a picture read back: Java's `BufferedImage.getRGB` gamma-converts
  grey, so a frame that failed in the app decoded on the JVM (2026-11-13, the kit's PDFKit width).
- A bound on a wait inside a coroutine is `withTimeoutOrNull` plus a thrown failure, never `withTimeout`: its
  `TimeoutCancellationException` is a `CancellationException`, so the call ends cancelled and unanswered (the kit test's
  hang, 2026-11-13; `Host.ask`). A path that waits on a host is tested with the host silent, expecting an answer.
- A device pass of a platform's drawing runs every fixture, not the easiest: PDFKit read the photographed kit at every
  width from 1600 to 3600 but the web's 2400, and only the macOS pass showed it. A camera pass includes a caller that
  draws nothing for a state and a first permission grant in the same process: both camera bugs of 2026-11-13 (Android's
  preview never binding after "Allow", Apple's camera restarting when its caller drew nothing) hid behind the debug
  harnesses. A visual pass on Apple needs the owner's grant for the Simulator panel or the Mac app's window — asked at
  the start, not after the build.
- **A Broadway pass from a hidden browser pane loses clicks** (2026-11-18): the pane, hidden, delivered some clicks late
  and others not at all, and the Linux app opened what an earlier click had aimed at. Driving `http://127.0.0.1:<port>`
  from headless system Chrome instead (the workspace's Playwright, `chromium.launch({ channel: 'chrome' })`, a fresh page
  per batch of mouse moves, clicks, keys and a screenshot) was reliable: the app's state is Broadway's, not the page's.
  An upload from the container needs `VEYQ_LIVE_STORE=http://veyq.localhost:8081` beside `VEYQ_LIVE`, or every item
  fails on the store and the queue empties before a pass can look at it.
- **A Windows drag from Explorer did not reach the gallery** in the same pass (`drag memory-page …`: the release landed,
  no drop came), while the open dialog took both files typed by name: `type 1148 <folder>`, `press 1148 enter`, `type
  1148 "a.mp4" "b.jpg"`, `press 1 enter`. Whether the drop needs UAC on (the unpackaged app takes one there) was not
  checked. The import's pass (2026-11-19) saw why once: the host kept the app's window above the `explorer` window, so
  the driven press landed on the app and no drag began; a drop's calls are proved by the core's `Shell.Drop` tests (`DispatchTest`) until a pass places
  Explorer where the press reaches it.
- **A field a constructor's `init` collector writes is declared before that `init`** (`GalleryModel.queuedNow`): a
  model's scope runs on `Dispatchers.Default`, so the collector can run before a field declared below the block is set —
  the bridge's tests caught it as an NPE in a background thread and a gallery that never showed.
- **A fresh worktree has no `Veyq.xcodeproj`**: it is generated and ignored (`src/mobile/.gitignore`), so `xcodebuild`
  there finds no project. Run `xcodegen` in `apple/` first.
- **Dragging a file onto the app on the emulator** (2026-11-19, API 36 `google_apis`): `settings put global
  enable_freeform_support 1` and `am start --windowingMode 5 …` put the Files app in a freeform window over the app.
  `input draganddrop` there only selects rows; the drag starts from a row already selected (a long press first), as
  `input motionevent DOWN <row>; sleep 1.2; MOVE …; UP <target>` in one `adb shell`, and carries every selected row —
  the Files app keeps its selection across opens, so force-stop it first. `adb logcat -s WindowManager` names the clip
  and `Sending DROP to …app.veyq…`.
- **Driving the search on Android** (2026-11-18): `uiautomator events` holds the accessibility service, so a `uiautomator
  dump` beside it fails — end it first. What TalkBack speaks is read from its verbose log (its developer settings' log
  output level at verbose): `adb logcat -s talkback`, the lines `Speaking fragment text="…"` — not from the tree. An `adb shell input swipe` while the keyboard
  is up types by gesture into the field instead of scrolling: hide the keyboard first (Back).
- **Hearing TalkBack on the emulator** (2026-11-19, API 36 `google_apis`, TalkBack 16 built in): its verbose log is a
  preference — `adb root`, the service off, `<string name="pref_log_level">2</string>` written into
  `/data/user_de/0/com.google.android.marvin.talkback/shared_prefs/com.google.android.marvin.talkback_preferences.xml`,
  the service on (`settings put secure enabled_accessibility_services …TalkBackService`). An `adb shell input tap`
  bypasses explore-by-touch (it clicks, nothing is focused); a keyboard's Tab and Shift+Tab (`input keyevent 61`, `input
  keycombination 59 61`) move the focus and TalkBack speaks each node — read its `Speaking fragment text=` lines per key.
  Its first start asks for the notification permission in a dialog no tap reaches: `pm grant
  com.google.android.marvin.talkback android.permission.POST_NOTIFICATIONS`. TalkBack said nothing when Tab reached a chip
  given `clearAndSetSemantics` (its focused state cleared with the rest) — clear a child's semantics instead.
- **`gtk_accessible_announce` crashes under Broadway**: the container's test accessibility context (`GtkTestATContext`)
  jumped to NULL once realized (SIGSEGV, 2026-11-18), so the Linux app announces only through a screen reader's context
  (AT-SPI, AccessKit). An announcement is proven on X11 with `dbus-monitor` watching for `Object.Announcement`.
- **Hearing Orca on Linux** (2026-11-19, #998's pass): GTK creates no AT-SPI context under Broadway, so a screen reader
  pass runs the debug binary `run.py run` built under X11 in the same image — a `docker run` of `veyq-linux-dev` with
  the target volume, the bridge's `debugShared`, the pass's home volume and a socat forward of 8080/8081 as `run.py`
  does, which first `dnf install`s `xorg-x11-server-Xvfb at-spi2-core python3-pyatspi xdotool orca` (about a minute),
  then starts `Xvfb :9`, and under `dbus-run-session` gnome-keyring, `/usr/libexec/at-spi-bus-launcher
  --launch-immediately`, the app with `GDK_BACKEND=x11 DISPLAY=:9`, and, once the app is up, `orca --debug
  --debug-file=/tmp/orca.log`. Keys go in by `xdotool key` (`docker exec` with the bus address the session wrote to a
  file); what Orca says is the log's `SPEECH OUTPUT: '…'` lines, a beat after each key. pyatspi reads the tree
  (`Registry.getDesktop(0)`, the app named `veyq`). The `Hidden` accessible state hid nothing there (neither on a box
  nor on its children): a widget drawn for the eye only is built with `accessible_role(Presentation)`; and
  `update_state` on an `adw::ActionRow` needs `upcast_ref::<gtk::Widget>()`.
- **Driving the search on Windows** (2026-11-18): `Veyq.Drive` registers for notification events per process, so `listen`
  and `heard` go in the same `drive` call, the steps that raise the event between them. UIA's `select` on an
  `AutoSuggestBox` item only highlights it — the box takes no chosen suggestion from it; choose with the keys (Down,
  Enter). Escape while a lightbox is open closes the lightbox, not the search. `run.py run`'s `ssh -R` outlives the run:
  end it by its PID (`ps`), never `pkill -f`. The unpackaged app's data is its directory's `data` (an app ↔ app pass
  above): a clean start is that folder removed, nothing shared with another pass.
- **A plan's entry under Kotlin/Native's Objective-C names** (ADR 0154 decision 2): the framework renames an entry
  whose name Objective-C reserves — `COPY` is `theCopy`, `DELETE` `delete_`, `NEW` `theNew` — so a Swift drawing never
  spells an entry by hand: `apple/generate_plans.py` reads the names from `VeyqCore.h` and stops the build where they and
  the core's sources disagree. A Swift `switch` over the Kotlin enum itself needs a `default:` to compile (an
  Objective-C class) — switch over the generated `.entry`, never over the class.
- **C#'s `CS8524` is off on purpose** (`Directory.Build.props`): on, it fires on a `switch` expression that names every
  entry of an enum (an unnamed `(E)17` is not handled) and so demands the discard the structure guard refuses; `CS8509`
  (an entry not named) is the error that makes a new plan entry fail the build.
- **The Windows VM resolves one tenant name, `tw-win.localhost`** (its `hosts`): a throwaway for a Windows pass must be
  `--tenant tw-win`, and a tenant left on that name blocks every later pass. A throwaway run that fails between
  `createTenant` and the owner's registration leaves a `PENDING` tenant with an unaccepted invite on its name (seen
  2026-11-21 after the dev DB's full disk, #1051); `--erase` cannot reach it (no env file was written). A Host-rewriting
  proxy from `tw-win.localhost:<port>` to another throwaway's tenant reached the backend, but the sign-in was refused
  (measured 2026-11-21, the cause not read) — not a way around it.
- **A held refusal on Windows in a fresh tenant** (no second device): a download that fails. The save picker itself
  refuses a target another process holds ("Die Datei wird verwendet"), so the holder must grab the file only after the
  picker made it — a PowerShell loop started through `Invoke-CimMethod Win32_Process -MethodName Create` (outside ssh's
  job, so it outlives the call) that opens any new `.zip` in Downloads with `FileShare.None`; the core's write then fails
  and the InfoBar shows the Error with its close (measured 2026-11-21). A move onto a taken name is no such case: the move
  sheet says it inside itself.
- A fresh worktree builds everything its first `linux/run.py run` needs — libsodium for each Kotlin/Native target, the
  bridge, the whole cargo tree in a new `veyq-linux-target-<checkout>` volume — about 20 minutes (2026-11-21); remove
  that volume when the worktree goes. A fresh worktree has no `local.properties`: `ANDROID_HOME=$HOME/Library/Android/sdk
  ./gradlew :android:assembleDebug`. The SDK platform it compiles against is the catalog's `android-compileSdk`
  (`37.1`, a minor level: `release(37) { minorApiLevel = 1 }`), and AGP installs it into `ANDROID_HOME` itself where it is
  missing and the SDK's license is accepted (`Installing Android SDK Platform 37.1` in a Mac's first
  `:android:assembleDebug`, measured 2026-12-19; GitHub's Ubuntu image accepts it, as `package.py`'s `sdkmanager` installs
  there with no answer to give): no second pin, no `sdkmanager` line.
- A Broadway pass whose page connects anew per batch finds the app as the last batch left it, an open popover included:
  a click aimed at the popover's button then closes it. Read the state (a shot, the log) before a batch that opens one.
- **A TV (ADR 0159, 0160).** The form is one fact, `ThisDevice.form` (the host sets `DeviceForm.TV`, with no
  `offlineRoot` and `backgroundRuns = false`); every plan reads it as `ShellModel.viewOnly` — a TV client never filters a
  plan. Its PIN is not a `StaySignedIn` entry: `TrustedDevice.Method.DEVICE_PIN` plus `DeviceKeys.pinFactors` (null: not
  offered). The Google TV emulator's Keystore is software-held, so it offers no PIN (`KeyInfo` level 0, 2026-11-25):
  the PIN flow needs a real TV. `:core:tvosSimulatorArm64Test` needs a tvOS simulator runtime, which this Mac did not
  have under Xcode 27.2 (only iOS runtimes): link the test binary instead (`:core:linkDebugTestTvosSimulatorArm64`).
  `:core:compilePosixMainKotlinMetadata` was red before the TV targets (Files.posix.kt's `mode_t` width differs between
  Apple and Linux) and blocks every metadata compile below `posixMain`; the per-target compiles still cover the
  `expect`/`actual` split. A fresh worktree's first Apple build compiles every libsodium slice serially — near an hour a
  slice under load.

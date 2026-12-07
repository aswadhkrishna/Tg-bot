# Adolf-StreamX Android — Deep Code Audit (`ANDROID_CODE_AUDIT.md`)

**Repository:** `aswadhkrishna/Tg-bot`  
**Android Project:** `AdolfStreamX-Android/`  
**Audited Commit (`main`):** `17dc92f` (`Add AdolfStreamX-Android app and GitHub Actions APK CI workflow`)  
**Audit Branch:** `fix/android-streaming-download-performance`  
**Stack:** Kotlin, Jetpack Compose, TDLib (`io.github.tdlib-android:core:0.1.4`, `ktx:0.1.4`), AndroidX Media3 (`1.10.1`)

---

## Executive Summary

A full line-by-line inspection of all Kotlin, Gradle, manifest, and resource files in `AdolfStreamX-Android/` plus the bundled `io.github.tdlib-android:0.1.4` (`TdClient.kt`, `TdApi.java`) sources uncovered **19 concrete findings**:
- **3 Critical** confirmed bugs (streaming chunk-hole stall/EOF bug, downloads disappearing on chat/filter switch or restart + streaming/download `DownloadFile` collision, and uncoordinated backward-seek failure).
- **7 High** findings (insecure silent fallback from `EncryptedSharedPreferences` to plaintext `SharedPreferences`, repeated TDLib IPC polling in `waitForAvailableBytes()`, background TDLib errors kicking authenticated users back to `AuthScreen`, silent exception swallowing across `TdlibManager`, missing foreground service permissions/execution for background downloads, missing live speed/ETA/status tracking, and lack of external-player fallback on streaming codec errors).
- **6 Medium** findings (unthrottled thumbnail download fan-out, uncancelled overlapping `loadLibraryPage` jobs, `O(N)` list copy on every `UpdateFile` without coalescing, orphan upload temp files, missing `SetNetworkType` connection recovery, and missing VLC-style player controls/PiP/audio-focus/track selection).
- **3 Low** findings (zero unit tests, unescaped Gradle `DEFAULT_TG_API_HASH` literal interpolation, and `AdolfStreamXApp.onTerminate()` reliance).

All findings below cite exact files and line numbers observed directly in the repository.

---

## Findings Index

| ID | Classification | Severity | Area | File & Lines |
|---|---|---|---|---|
| AUD-01 | Confirmed Bug | Critical | Streaming Prefetch & Hole Stall | `TdlibDataSource.kt:98-113` |
| AUD-02 | Confirmed Bug | Critical | Backward Seek & Concurrent DataSource Collision | `TdlibDataSource.kt:37,104,143-147,178` |
| AUD-03 | Confirmed Bug | Critical | Downloads Lost on Chat/Filter Switch or Restart | `MainViewModel.kt:40-44`, `TdlibManager.kt:93,539-542,803-813` |
| AUD-04 | Confirmed Bug | High | Repeated IPC Polling in `waitForAvailableBytes()` | `TdlibDataSource.kt:129-156` |
| AUD-05 | Confirmed Bug | High | Silent Fallback to Plaintext `SharedPreferences` | `CredentialsStore.kt:67-82` |
| AUD-06 | Confirmed Bug | High | Background `client.errors` Overwrites Ready Auth State | `TdlibManager.kt:191-195` |
| AUD-07 | Confirmed Bug | High | Silent Exception Swallowing Across `TdlibManager` | `TdlibManager.kt:806-890,950-956` |
| AUD-08 | Confirmed Bug | High | No Live Download Speed, Throughput (Mbps), or ETA | `DownloadsScreen.kt:129-192`, `Models.kt:49-54` |
| AUD-09 | Confirmed Bug | High | No Background Execution Service / Manifest Declarations | `AndroidManifest.xml:4-38`, `TdlibManager.kt:803-813` |
| AUD-10 | Confirmed Bug | High | No Decoder Error Diagnostics or External Fallback While Streaming | `PlayerScreen.kt:155-158,305-347,489-536` |
| AUD-11 | Suspected Perf Issue | Medium | Unbounded & Undeduplicated Thumbnail Download Fan-Out | `TdlibManager.kt:519-526` |
| AUD-12 | Confirmed Bug | Medium | Overlapping `loadLibraryPage()` Coroutines Race `_items` | `TdlibManager.kt:448-548` |
| AUD-13 | Suspected Perf Issue | Medium | Unthrottled `O(N)` `_items` Copy on Every `UpdateFile` | `TdlibManager.kt:702-724` |
| AUD-14 | Confirmed Bug | Medium | `NetworkMonitor` Never Notifies TDLib (`SetNetworkType`) | `NetworkMonitor.kt:20-42`, `TdlibManager.kt:114-219` |
| AUD-15 | Confirmed Bug | Medium | `uploadsCacheDir` Orphan Temp Files & `close()` Re-init Race | `TdlibManager.kt:250-260,743-785,1001-1005` |
| AUD-16 | Confirmed Bug | Medium | Missing Audio Focus, Media3 Playback Features & Portrait Fullscreen Lock | `PlayerScreen.kt:116-186,264-363` |
| AUD-17 | Confirmed Bug | Low | Zero Automated Tests & No Test Dependencies | `app/build.gradle.kts:84-108` |
| AUD-18 | Confirmed Bug | Low | Unescaped `BuildConfig` String Interpolation | `app/build.gradle.kts:39` |
| AUD-19 | Suspected Reliability Issue | Low | Reliance on `Application.onTerminate()` & `read()` `runBlocking` | `AdolfStreamXApp.kt:26-29`, `TdlibDataSource.kt:109` |

---

## Detailed Audit Findings

### AUD-01 — Confirmed Bug (Critical): Premature Prefetch Window Advance Causes Permanent Byte Holes & `EOFException`

- **Exact file & lines:** `AdolfStreamX-Android/app/src/main/java/com/adolfstreamx/app/player/TdlibDataSource.kt:98-113`, `TdlibDataSource.kt:186-187`, `TdlibManager.kt:854-861`
- **Actual observed behaviour:**
  In `TdlibDataSource.read()`, `waitForAvailableBytes(currentPosition)` returns as soon as *any* positive prefix (`prefix > 0L`) exists at `currentPosition` (e.g., 64 KB). Immediately afterward, line 104 checks:
  ```kotlin
  if (currentPosition + PREFETCH_TRIGGER_BYTES >= requestedUntil && requestedUntil < totalSize) {
      val nextStart = requestedUntil
      val nextLimit = min(STREAM_WINDOW_BYTES, totalSize - nextStart)
      ...
      requestedUntil = nextStart + nextLimit
      runBlocking { tdlibManager.requestStreamChunk(fileId, nextStart, nextLimit) }
  }
  ```
- **Root cause:**
  1. The prefetch condition compares `currentPosition + 1.5 MB >= requestedUntil` (4 MB) instead of checking the *downloaded contiguous frontier* (`currentPosition + available`).
  2. Per TDLib's `TdApi.DownloadFile` contract (`TdApi.java:122844`), calling `DownloadFile` for the same `fileId` with a *new* `offset` (`nextStart = 4 MB`) cancels/replaces the active `DownloadFile` request for `[0, 4 MB)`.
  3. If TDLib has only downloaded up to `2.7 MB` when `currentPosition` crosses `2.5 MB`, `requestStreamChunk(fileId, 4 MB, 4 MB)` aborts downloading `[2.7 MB, 4 MB)` and advances `requestedUntil` to `8 MB`.
  4. When playback reaches `2.7 MB`, `waitForAvailableBytes(2.7 MB)` sees `prefix == 0`, checks `position >= requestedUntil` (`2.7 MB >= 8 MB` -> `false`), never re-requests `2.7 MB`, blocks for 30 seconds (`READ_TIMEOUT_MS`), and throws `EOFException`.
- **Reproduction scenario:**
  Stream any video > 8 MB on a moderate or variable connection where playback reads past `2.5 MB` before the initial `4 MB` TDLib chunk finishes downloading.
- **Recommended fix:**
  Coordinate stream requests per `fileId` in a dedicated streaming coordinator:
  - Do not advance `DownloadFile` offset ahead of an incomplete contiguous prefix needed by an active reader.
  - Even better: use `DownloadFile(fileId, priority, offset, limit = 0, synchronous = false)` (or an adaptive contiguous lookahead window that only slides/extends without creating unrequested gaps behind `currentPosition + lookahead`), and verify contiguous availability before advancing.
- **Regression risk:**
  Medium — changing `DownloadFile` chunking affects seek latency and byte consumption; must be verified with forward/backward seek and concurrent read tests.

---

### AUD-02 — Confirmed Bug (Critical): Backward Seeking Fails & Concurrent `DataSource` Instances Collide

- **Exact file & lines:** `TdlibDataSource.kt:37`, `TdlibDataSource.kt:104`, `TdlibDataSource.kt:142-147`, `TdlibDataSource.kt:169-181`, `TdlibManager.kt:854-890`
- **Actual observed behaviour:**
  1. `requestedUntil` is a single scalar (`Long`) that only moves forward. If playback seeks backward to an uncached position `pos < requestedUntil` (or if `DownloadFile` previously evicted/skipped an earlier range), `pos >= requestedUntil` at line 144 is `false`, so `requestStreamChunk` is never called for `pos`.
  2. Media3 extractors (`Mp4Extractor`, `MatroskaExtractor`) and `DefaultDataSource` frequently open a probe `DataSource` or separate audio/video readers or re-open at a different offset (e.g., reading MP4 `moov` at EOF then seeking back to `0`). `TdlibDataSource` instances share no per-`fileId` coordination: closing one `DataSource` calls `tdlibManager.cancelStreamDownloadIfNeeded(fileId)` (line 178), which fires `CancelDownloadFile(fileId, false)` and kills another open `DataSource`'s active download!
- **Root cause:**
  No per-`fileId` stream session/coordinator tracks active open `DataSource` handles, active `DownloadFile` `(offset, limit)` state, or backward/non-contiguous seeks.
- **Reproduction scenario:**
  1. Play an `.mp4` with `moov` atom at the end of the file, or seek backward to a region not yet retained in TDLib's partial cache.
  2. Close one reader while another reader for the same `fileId` is active.
- **Recommended fix:**
  Introduce a per-`fileId` `TdlibStreamCoordinator` (with ref-counted active readers, single-flight serialized request state, explicit active `(requestedOffset, requestedLimit)` tracking, and immediate re-request when `GetFileDownloadedPrefixSize(fileId, position) == 0` regardless of prior `requestedUntil`). Only cancel TDLib stream download when active stream reader count for `fileId` drops to `0` and no offline download is active.
- **Regression risk:**
  Low-Medium — reference counting must handle `close()` idempotency and exceptions during `open()`.

---

### AUD-03 — Confirmed Bug (Critical): Downloads Disappear on Chat/Filter Switch or Process Restart & Collide with Streaming

- **Exact file & lines:** `MainViewModel.kt:40-44`, `TdlibManager.kt:93`, `TdlibManager.kt:539-542`, `TdlibManager.kt:803-826`, `TdlibManager.kt:881-890`
- **Actual observed behaviour:**
  1. `MainViewModel.downloadItems` filters `tdlib.items` (`items.map { list -> list.filter { it.isDownloading || it.isCompleted || it.downloadedBytes > 0L } }`). Whenever the user switches Telegram chat (`selectChatSource`), switches filter chips (`VIDEO`/`AUDIO`), searches, or refreshes (`_items` replaced at line 540), all downloads from other chats/filters/pages vanish from `DownloadsScreen`.
  2. Streaming a video creates `downloadedBytes > 0L`, causing streamed-only items to appear in `DownloadsScreen` as partial downloads.
  3. Offline downloads use `TdApi.DownloadFile(fileId, 16, 0L, 0L, false)` with an in-memory `fullDownloadFileIds` set (`line 93`). Restarting the app clears `fullDownloadFileIds`; streaming the same file overwrites the full `DownloadFile` offset/limit; closing the player after restart cancels the download via `cancelStreamDownloadIfNeeded()`.
- **Root cause:**
  No dedicated persistent download repository or TDLib managed download list (`AddFileToDownloads`, `SearchFileDownloads`, `ToggleDownloadIsPaused`, `RemoveFileFromDownloads`) is used.
- **Reproduction scenario:**
  Start a download in Chat A -> switch to Chat B -> open `Downloads` tab -> the active download from Chat A is gone. Or restart the app while a download is in progress/paused -> download task state is lost.
- **Recommended fix:**
  Create a dedicated persistent `DownloadRepository` / `DownloadController` backed by:
  1. Persistent local task metadata store (JSON/DataStore/SharedPreferences under app `filesDir`, atomic write) storing `(fileId, chatId, messageId, fileName, title, mimeType, sizeBytes, status, error, createdAt, pausedByUser, retryCount)`.
  2. TDLib's persistent download list (`TdApi.AddFileToDownloads`, `TdApi.ToggleDownloadIsPaused`, `TdApi.RemoveFileFromDownloads`, `TdApi.SearchFileDownloads`) — which per `TdApi.java:112542` runs **independently** of `DownloadFile` streaming and persists across restarts when `useMessageDatabase = true`.
  3. Separate `downloadTasks` `StateFlow` independent of `_items` (chat library list).
- **Regression risk:**
  Medium — must synchronize state smoothly between persisted task metadata, `UpdateFile`, `UpdateFileDownload`/`UpdateFileAddedToDownloads`, and `LibraryScreen` cards.

---

### AUD-04 — Confirmed Bug (High): Repeated Polling & Missed Updates in `waitForAvailableBytes()`

- **Exact file & lines:** `TdlibDataSource.kt:129-156`
- **Actual observed behaviour:**
  `waitForAvailableBytes()` runs a `while (System.currentTimeMillis() < deadline)` loop that calls `tdlibManager.getDownloadedPrefixSize(fileId, position)` and `tdlibManager.getFile(fileId)` via `runBlocking` on every iteration, and awaits `tdlibManager.fileUpdates.filter { it.id == fileId }.first()` with a `600 ms` timeout followed by `delay(120L)`.
- **Root cause:**
  1. `fileUpdates` is a `MutableSharedFlow` with `replay = 0`. Every loop iteration creates a new `.first()` collector; any `UpdateFile` emitted while `getDownloadedPrefixSize` is running is missed, forcing a 600 ms timeout + 120 ms sleep.
  2. Even when `UpdateFile` arrives, the code ignores `file.local.downloadOffset`, `file.local.downloadedPrefixSize`, and `file.local.isDownloadingCompleted` carried in `UpdateFile` (`TdApi.java:48795-48805`) and performs additional `GetFileDownloadedPrefixSize` + `GetFile` IPC calls.
  3. On network drop or TDLib failure, `waitForAvailableBytes()` ignores connection/download state and blocks for the full `30_000 ms` timeout.
- **Reproduction scenario:**
  Stream any high-bitrate media or throttle network; monitor TDLib IPC call frequency and stall recovery delay after `600 ms` timeouts.
- **Recommended fix:**
  Maintain a per-`fileId` `StateFlow<TdApi.File?>` (or conflated channel/CompletableDeferred waiter notified by `UpdateFile` and connection/error events). Check the cached `TdApi.File.local` range (`isDownloadingCompleted` or `position in downloadOffset until (downloadOffset + downloadedPrefixSize)`) directly from `UpdateFile` first, only issuing `GetFileDownloadedPrefixSize` when `position` falls outside the last reported `UpdateFile` offset window (e.g., on seek or cache hit check).
- **Regression risk:**
  Low — `GetFileDownloadedPrefixSize` fallback ensures accuracy even for non-contiguous cached prefixes.

---

### AUD-05 — Confirmed Bug (High): Silent Fallback from `EncryptedSharedPreferences` to Plaintext `SharedPreferences`

- **Exact file & lines:** `CredentialsStore.kt:9-11`, `CredentialsStore.kt:67-82`
- **Actual observed behaviour:**
  ```kotlin
  } catch (_: Exception) {
      context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  }
  ```
  If `MasterKey` or `EncryptedSharedPreferences.create` throws (e.g., Keystore corruption after backup restore, biometric/lockscreen change, or OEM Keystore bug), `CredentialsStore` silently falls back to unencrypted `SharedPreferences` under the *same* `PREFS_NAME`, storing `tg_api_id` and `tg_api_hash` in plaintext XML without reporting any error.
- **Root cause:**
  Broad `catch (_: Exception)` silently swaps encrypted storage for plaintext `SharedPreferences`.
- **Reproduction scenario:**
  Simulate corrupted Android Keystore entry or `GeneralSecurityException` during `EncryptedSharedPreferences.create()`.
- **Recommended fix:**
  - Never fall back to unencrypted `SharedPreferences`.
  - Capture and expose initialization failure state (`CredentialsStorageState.Error(reason)`), delete/reset corrupted encrypted prefs only via an explicit user-triggered safe recovery action (re-creating `MasterKey` + `EncryptedSharedPreferences` cleanly while preserving existing TDLib session files if intact), and surface the error visibly on `AuthScreen` / `SettingsScreen`.
- **Regression risk:**
  Low — existing valid encrypted prefs continue working unchanged; corrupted Keystore devices get an actionable recovery UI instead of silent plaintext storage.

---

### AUD-06 — Confirmed Bug (High): Background `client.errors` Kicks Authenticated Users to `AuthScreen`

- **Exact file & lines:** `TdlibManager.kt:191-195`
- **Actual observed behaviour:**
  ```kotlin
  launch {
      newClient.errors.collect { err ->
          _authPhase.value = AuthPhase.Error(err.message ?: "TDLib initialization failed")
      }
  }
  ```
  Any emission on `newClient.errors` unconditionally sets `_authPhase.value = AuthPhase.Error(...)`, which causes `MainActivity.kt:115` (`if (authPhase != AuthPhase.Ready)`) to tear down the entire Library/Player/Downloads UI and show `AuthScreen`.
- **Root cause:**
  No check on whether `authPhase` is already `Ready` or whether the error is actually an initialization/auth failure.
- **Reproduction scenario:**
  Emit a TDLib client error after `AuthorizationStateReady` is reached.
- **Recommended fix:**
  Only transition `_authPhase` to `AuthPhase.Error` when `_authPhase.value` is not `AuthPhase.Ready` (i.e., during initialization/auth); otherwise route errors to `_libraryError` / `_toastMessages` without destroying active navigation/playback.
- **Regression risk:**
  Low.

---

### AUD-07 — Confirmed Bug (High): Silent Exception Swallowing Across `TdlibManager` & `NetworkMonitor`

- **Exact file & lines:** `TdlibManager.kt:317,332,338,349,367,370,429,442,523,810,823,837,858,867,876,887,954`, `NetworkMonitor.kt:40`
- **Actual observed behaviour:**
  Multiple `catch (_: Exception)` blocks discard exceptions completely without logging (`Log.w`/`Log.e`, ensuring zero credentials/tokens logged) or propagating errors to UI/callers. Notably:
  - `startFullDownload` (line 810), `pauseDownload` (line 823), `deleteLocalFile` (line 837), `requestStreamChunk` (line 858), `getFile` (line 867), `getDownloadedPrefixSize` (line 876), `cancelStreamDownloadIfNeeded` (line 887), `clearStreamCache` (line 954).
- **Root cause:**
  Empty `catch (_: Exception) {}` blocks used instead of structured error handling / `Result` / error state propagation.
- **Reproduction scenario:**
  Trigger a `TdException` (e.g., `FLOOD_WAIT`, deleted message, invalid `fileId`, closed client, or network failure) during download start/pause/stream; UI shows nothing or hangs silently.
- **Recommended fix:**
  Propagate structured errors (`Result` or error state on download tasks & stream coordinator), log non-sensitive error codes/messages, and cancel `CancellationException` properly so coroutine cancellation is never swallowed! (Note: catching `Exception` inside `suspend` functions without rethrowing `CancellationException` breaks structured concurrency!)
- **Regression risk:**
  Low.

---

### AUD-08 — Confirmed Bug (High): Missing Live Download Speed, Throughput (Mbps), ETA, Statuses & Unknown-Size Handling

- **Exact file & lines:** `DownloadsScreen.kt:129-192`, `Models.kt:49-54`, `Formatters.kt:9-37`
- **Actual observed behaviour:**
  1. `DownloadsScreen` displays only `downloadedBytes / sizeBytes` and a progress bar. There is no speed (`MB/s`), network throughput (`Mbps`), ETA (`Estimated remaining: 1m 52s`), percentage text (`42.6%`), file name (`item.fileName` vs `item.title`), or status (`Downloading`, `Paused`, `Waiting for network`, `Failed`, `Queued`, `Completed`).
  2. When `sizeBytes <= 0L` (unknown file size), `progressFraction` returns `0f` and the UI shows `... / 0 B`.
  3. No monotonic elapsed-time byte-delta speed estimator exists.
- **Root cause:**
  No download telemetry / EWMA rolling speed tracker or `DownloadTask` domain model exists.
- **Reproduction scenario:**
  Start any file download and open `Downloads` tab.
- **Recommended fix:**
  Implement `DownloadSpeedTracker` using `SystemClock.elapsedRealtimeNanos()` (or injected monotonic clock for deterministic unit tests) and actual downloaded-byte deltas with a smoothed EWMA / rolling window:
  - Report `Calculating...` until minimum sample count/elapsed time is reached.
  - Report `Waiting for network` when offline/TDLib `ConnectionStateWaitingForNetwork`.
  - Report `Paused` when paused.
  - Report `Unknown` ETA when `sizeBytes <= 0L` or smoothed throughput is zero/stalled.
  - Guard against negative, NaN, `Infinity`, and clock-skew values.
  - Coalesce UI state updates (e.g., max 2–4 Hz or on state transitions) to avoid excessive Jetpack Compose recompositions.
- **Regression risk:**
  Low.

---

### AUD-09 — Confirmed Bug (High): No Background Execution Mechanism or Foreground Service Declarations

- **Exact file & lines:** `AndroidManifest.xml:4-38`, `TdlibManager.kt:803-813`
- **Actual observed behaviour:**
  Downloads run solely inside `TdlibManager`'s `CoroutineScope` in the UI process with no Android `ForegroundService` (`dataSync`), no notification channel/progress notification, and no `WorkManager` / recovery mechanism. `AndroidManifest.xml` declares `POST_NOTIFICATIONS` (line 6) but never posts any notifications and omits `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_DATA_SYNC`.
- **Root cause:**
  Background execution was never wired up; Android 12–16 aggressively throttles or kills background network activity once the app goes to background without a `ForegroundService` (`FOREGROUND_SERVICE_TYPE_DATA_SYNC`).
- **Reproduction scenario:**
  Start a 1 GB download and background the app or lock the screen on Android 13–15; OS suspends network/process and no progress notification is shown.
- **Recommended fix:**
  Evaluate `ForegroundService (dataSync)` vs `WorkManager`:
  - Because TDLib's `TdClient` native session, MTProto socket pool, and file cache live inside the app process and stream/download continuously in real time, a **`ForegroundService` (`foregroundServiceType="dataSync"`)** started whenever active downloads are running (paired with a persisted download queue that auto-resumes pending tasks on app/service start) is the exact right fit for Android 8–16; `WorkManager` (`Expedited` / `NetworkType.CONNECTED` retry worker) can act as a recovery trigger for pending tasks after transient failures/process restarts when TDLib credentials exist.
  - Explicitly document Android/TDLib limitations (e.g., Android 14+ `dataSync` 6-hour per-24h foreground service quota, OS battery optimization kills, and TDLib requiring `AuthorizationStateReady`).
- **Regression risk:**
  Medium — must handle Android 13+ `POST_NOTIFICATIONS` denial and Android 14+ `ForegroundServiceStartNotAllowedException` gracefully without crashing.

---

### AUD-10 — Confirmed Bug (High): Poor Decoder Error Diagnostics & Missing External-Player Fallback During Streaming

- **Exact file & lines:** `PlayerScreen.kt:155-158`, `PlayerScreen.kt:305-347`, `PlayerScreen.kt:489-536`
- **Actual observed behaviour:**
  1. `onPlayerError` simply displays `error.localizedMessage ?: "Playback failed"`, hiding whether the failure was a decoder/codec error (e.g., unsupported HEVC 10-bit/Dolby/AC-3/DTS/AV1), network/TDLib timeout, or container parse failure.
  2. The "External" player button (`FileProvider` intent) is only rendered when `item.isCompleted` is `true` (lines 489, 510-536). If a streaming user hits an unsupported codec error, there is no external-player fallback button on the error overlay (nor an option to download & open externally, or open locally cached/streamable file if available).
- **Root cause:**
  `PlaybackException` causes (`errorCode`, `DecoderInitializationException`, `IOException`) are not inspected, and external-player intent logic is tied exclusively to `item.isCompleted`.
- **Reproduction scenario:**
  Stream an MKV with AC-3/EAC-3/DTS audio or unsupported video profile on an Android device without hardware/software support.
- **Recommended fix:**
  Classify `PlaybackException` into actionable messages (Decoder/Codec Unsupported, Network/TDLib Stream Error, Source/Format Error) and expose an "Open in External Player" fallback action (offering direct `FileProvider` launch if downloaded/cached, or quick download-for-external-player action when streaming, plus `ACTION_VIEW` fallback when a completed/playable local file exists).
- **Regression risk:**
  Low.

---

### AUD-11 — Suspected Performance Issue (Medium): Unbounded & Undeduplicated Thumbnail Download Fan-Out

- **Exact file & lines:** `TdlibManager.kt:519-526`
- **Actual observed behaviour:**
  Inside `loadLibraryPage`, for every message with `thumbnailFileId != null && thumbnailPath == null`, it immediately calls `launch { td.send(TdApi.DownloadFile(item.thumbnailFileId, 4, 0L, 0L, false)) }` — potentially launching up to 150 concurrent thumbnail `DownloadFile` requests at once with no deduplication, no semaphore, and no cancellation when switching chats/filters.
- **Root cause:**
  Unthrottled `launch` inside loop over up to 3 pages of 50 messages.
- **Reproduction scenario:**
  Open a Telegram chat or channel with 100+ video files and switch filters/refresh rapidly.
- **Recommended fix:**
  Deduplicate requested `thumbnailFileId`s via a `ConcurrentHashMap`, cap thumbnail concurrency with a `Semaphore(4)`, skip thumbnails when already cached/in-flight, and cancel pending thumbnail jobs on chat/filter change.
- **Regression risk:**
  Low.

---

### AUD-12 — Confirmed Bug (Medium): Concurrent `loadLibraryPage()` Calls Race `_items`

- **Exact file & lines:** `TdlibManager.kt:448-548`
- **Actual observed behaviour:**
  Each call to `refreshLibrary()` or `loadMoreLibrary()` launches a new un-tracked coroutine on `scope`. Rapidly switching chats or tapping filter chips lets an older slow `GetChatHistory`/`SearchChatMessages` finish after a newer one and overwrite `_items` and `oldestMessageId`.
- **Root cause:**
  No `libraryLoadJob` cancellation / generation token.
- **Reproduction scenario:**
  Tap Chat A -> immediately tap Chat B -> Chat A finishes slower and overwrites Chat B's library list.
- **Recommended fix:**
  Track `libraryLoadJob: Job?`, cancel it on `refreshLibrary()`, and guard `_items` writes with an atomic `libraryGeneration` token + `activeChatId` check.
- **Regression risk:**
  Low.

---

### AUD-13 — Suspected Performance Issue (Medium): Unthrottled `O(N)` List Transformation on Every `UpdateFile`

- **Exact file & lines:** `TdlibManager.kt:683-725`
- **Actual observed behaviour:**
  Every TDLib `UpdateFile` invokes `_items.update { current -> current.map { ... } }`, scanning and copying the full library list even if `UpdateFile` is for a streaming chunk or a download firing dozens of times per second.
- **Root cause:**
  Direct unthrottled full-list copy on every `UpdateFile`.
- **Reproduction scenario:**
  Download 3 large files simultaneously at high speed while viewing `LibraryScreen` or `DownloadsScreen` with 100+ items.
- **Recommended fix:**
  Throttle/coalesce non-terminal `UpdateFile` UI state emissions (e.g., 250 ms intervals, while emitting terminal states like `isDownloadingCompleted` or pause/error immediately) and index/short-circuit when `file.id` is not in `_items`.
- **Regression risk:**
  Low.

---

### AUD-14 — Confirmed Bug (Medium): `NetworkMonitor` Never Calls `TdApi.SetNetworkType`

- **Exact file & lines:** `NetworkMonitor.kt:20-42`, `TdlibManager.kt:114-219`
- **Actual observed behaviour:**
  `NetworkMonitor` tracks `_isOnline`, but never notifies TDLib via `TdApi.SetNetworkType(...)` when connectivity changes between Wi-Fi, Mobile, Roaming, or None, and `TdlibManager` never observes `TdApi.UpdateConnectionState`.
- **Root cause:**
  Missing integration between `NetworkMonitor` and `TdlibManager`.
- **Reproduction scenario:**
  Switch from Wi-Fi to 4G/5G mid-stream or mid-download; TDLib waits for old TCP sockets to time out instead of reopening connections immediately (`TdApi.java:159566`).
- **Recommended fix:**
  Emit `TdApi.NetworkType` (`NetworkTypeWiFi`, `NetworkTypeMobile`, `NetworkTypeMobileRoaming`, `NetworkTypeNone`, `NetworkTypeOther`) from `NetworkMonitor` and call `td.send(TdApi.SetNetworkType(type))` on transitions, plus collect `TdApi.UpdateConnectionState` to expose `"Waiting for network"` / `"Connecting..."` accurately.
- **Regression risk:**
  Low.

---

### AUD-15 — Confirmed Bug (Medium): Orphan Upload Temp Files & `AuthorizationStateClosed` Re-Init Race

- **Exact file & lines:** `TdlibManager.kt:250-260`, `TdlibManager.kt:743-785`, `TdlibManager.kt:1001-1005`
- **Actual observed behaviour:**
  1. `uploadsCacheDir` (`cache/uploads/`) temp files are only deleted via in-memory `pendingUploadTempFiles`. If the process dies mid-upload, files remain in `cache/uploads/` indefinitely.
  2. `shutdown()` closes `client` without marking an intentional shutdown flag, so `AuthorizationStateClosed` at line 255 (`if (credentialsStore.hasValidApiCredentials) startClient()`) can re-create `TdClient` if `updatesJob` wasn't cancelled fast enough or runs concurrently.
- **Root cause:**
  Missing startup cleanup of stale `uploadsCacheDir` files and missing `isShuttingDown` guard.
- **Recommended fix:**
  Clean stale files in `uploadsCacheDir` on startup when no uploads are active, and add an `@Volatile private var isShuttingDown = false` guard in `TdlibManager`.
- **Regression risk:**
  Low.

---

### AUD-16 — Confirmed Bug (Medium): Missing Audio Focus, VLC-Style Player Capabilities & Portrait Fullscreen Force

- **Exact file & lines:** `PlayerScreen.kt:116-186`, `PlayerScreen.kt:264-363`, `AndroidManifest.xml:18-27`
- **Actual observed behaviour:**
  1. `ExoPlayer.Builder(context)` does not configure `setAudioAttributes(..., /* handleAudioFocus = */ true)` or `setHandleAudioBecomingNoisy(true)`.
  2. Fullscreen forces `SCREEN_ORIENTATION_SENSOR_LANDSCAPE` unconditionally even for portrait videos.
  3. Missing playback position persistence (resume), double-tap left/right seek, control lock/unlock, auto-hide custom overlay, aspect ratio modes (`Fit`/`Fill`/`Zoom`/`Stretch`/`Original`), brightness/volume swipe gestures, PiP, audio/subtitle track selection, external audio/subtitle loading, subtitle delay/size/style controls, sleep timer, playback queue, and background audio playback.
- **Root cause:**
  Initial MVP implementation used raw `PlayerView(ctx)` defaults without Media3 `TrackSelectionParameters`, `AudioAttributes`, `MediaSession`, or gesture/overlay layers.
- **Reproduction scenario:**
  Open any multi-audio/subtitled MKV or MP4 in `PlayerScreen` or rotate/pause-resume playback.
- **Recommended fix:**
  Upgrade `PlayerScreen` with a full VLC-style control overlay & `PlayerPrefsStore`, `AudioAttributes` + `handleAudioBecomingNoisy`, Media3 `TrackSelectionParameters` for embedded audio/subtitle tracks, external subtitle/audio `MediaItem.SubtitleConfiguration` / `MergingMediaSource`, subtitle delay/appearance (`CaptionStyleCompat`, text size), aspect ratio `AspectRatioFrameLayout` resize modes + stretch, PiP (`PictureInPictureParams`), playback queue, sleep timer, and Media3 `MediaSessionService` for background audio playback.
- **Regression risk:**
  Medium — must carefully isolate touch gestures (double-tap vs single-tap vs vertical brightness/volume drag vs control lock) so `PlayerView` or seek bar drags are never hijacked.

---

### AUD-17 — Confirmed Bug (Low): Zero Automated Tests in Project

- **Exact file & lines:** `AdolfStreamX-Android/app/build.gradle.kts:84-108`
- **Actual observed behaviour:**
  No `src/test` directory and no test dependencies (`junit`, `kotlinx-coroutines-test`, `androidx.test`) exist, and `.github/workflows/android-apk.yml` only runs `gradle assembleDebug`.
- **Root cause:**
  Initial scaffolding omitted unit tests and CI test execution.
- **Recommended fix:**
  Add `junit` + `kotlinx-coroutines-test` unit tests covering speed/ETA calculation, unknown file size, zero throughput, pause/resume/cancel/recovery, duplicate prevention, streaming seek, concurrent reads, TDLib download failure, network interruption, player cleanup, codec error classification, and audio/subtitle track selection, and run `gradle testDebugUnitTest assembleDebug` in CI.
- **Regression risk:**
  None.

---

### AUD-18 — Confirmed Bug (Low): Unescaped `DEFAULT_TG_API_HASH` String Literal in Gradle

- **Exact file & lines:** `AdolfStreamX-Android/app/build.gradle.kts:39`
- **Actual observed behaviour:**
  `buildConfigField("String", "DEFAULT_TG_API_HASH", "\"$defaultApiHash\"")` directly interpolates `defaultApiHash` without escaping quotes or backslashes.
- **Root cause:**
  Raw string interpolation in Gradle DSL.
- **Recommended fix:**
  Escape backslashes and quotes before emitting `buildConfigField`.
- **Regression risk:**
  None.

---

### AUD-19 — Suspected Reliability Issue (Low): `onTerminate()` Reliance & Inline `runBlocking` in `DataSource.read()`

- **Exact file & lines:** `AdolfStreamXApp.kt:26-29`, `TdlibDataSource.kt:109`
- **Actual observed behaviour:**
  `AdolfStreamXApp.onTerminate()` is never invoked on real Android devices (only in emulated environments), and `TdlibDataSource.read()` executes `runBlocking` inline to trigger prefetch.
- **Root cause:**
  Standard Android `Application` lifecycle limitation and synchronous `DataSource.read()` invoking `suspend` TDLib calls via `runBlocking`.
- **Recommended fix:**
  Trigger asynchronous prefetch on a non-blocking coordinator scope (no `runBlocking` in the hot `read()` path when bytes are already available), and rely on `ProcessLifecycleOwner` / service lifecycle + `TdlibManager` shutdown hooks where appropriate rather than `onTerminate()`.
- **Regression risk:**
  Low.

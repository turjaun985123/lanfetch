# LanFetch — Testing

How LanFetch is tested today, which CI job gates each layer, and what remains
unverified. Test counts reflect the checked-in test cases; CI is the authority
on whether those tests pass.

## 1. Current coverage

### Rust — 117 tests across the engine and web server

| Area | Tests | Covers |
|---|---|---|
| Engine unit tests | 68 | Catalog, parsing, download manager, storage and poster behavior |
| `engine_matrix.rs` | 9 | Pause/resume, retry, restart recovery, validator changes, concurrency and removal |
| `engine_integration.rs` | 20 | Real HTTP fixtures, byte-exact downloads, range validation, retries, redirects and feed behavior |
| `perf_smoke.rs` | 3 | Indicative download and catalog timings |
| Web server | 17 | Request parsing, auth, token rotation, Host checks, response headers, SSE limits and API routing |

The engine integration suites use in-process TCP fixtures and exercise the
download manager against scripted server responses.

### Android — 62 JVM unit tests, 12 files

Under `app/src/test/java/com/lanfetch/app/`. `DownloadEngineTest.kt` uses a
real local socket server to cover probing, segmented byte-exactness, resume,
validator handling, retries and cancellation. Sink tests also cover persisted
partial-range SHA-256 checksums and physical file length. There are **no instrumented
tests** (no `app/src/androidTest/`) or coordinator/Room/foreground-service
integration tests.

### Frontend — 6 Vitest files, 47 test cases

Vitest covers formatting, Library derivation, Detail action state, Transfers
row derivation, Settings merging and server-form validation. `npm run check`
type-checks `src/**/*`, including the TypeScript modules and tests, but does
not type-check the inline module script in `index.astro`. There are no browser
rendering or visual-regression tests. CI's responsive guardrails inspect
compiled CSS and are static tripwires, not layout tests.

### Explicitly untested today (Wave 0 findings)

- Tauri command contracts (there are no direct tests in `src-tauri/`); the frontend↔backend
  contract rests on shared Rust DTO types plus unchecked TS casts.
- Android download-coordinator cancellation races, partial-file recovery,
  Room migrations and foreground-service lifecycle behavior.
- End-to-end coordinator recovery still needs an instrumented test: JVM tests
  cover digest serialization and file-sink checksum primitives, while the
  coordinator rejects unverifiable partial ranges and checks stored SHA-256
  prefixes before resuming.
- Rendered UI behavior in any browser (see §8).

## 2. V2 test architecture — principles

1. **Test at the lowest layer that can prove the behavior.** Pure logic
   (planning, parsing, formatting) stays in unit tests; anything involving
   sockets, files, or state machines is an integration test against a real
   local server — never a mock of the engine's own internals.
2. **One in-process test HTTP server** (Rust, std-only `TcpListener` on an
   ephemeral port, scripted per test) serves every engine and web-API
   integration test. It can: serve fixed bodies, honor or ignore `Range`,
   lie about `Content-Range`, truncate mid-body, drip bytes slowly, return
   any status, redirect, and change content/validators between requests.
3. **Every acceptance criterion maps to a named test** (§3). A criterion
   without a test is reported as unverified, never as passed.
4. **Tests run in CI, not locally** (standing project rule). A test that
   only passes on a developer machine does not count.
5. **No test is disabled to reach green.** A failing test blocks the wave
   or the scenario is documented as a known limitation with the failure
   attached.

## 3. Rust engine integration tests — acceptance matrix

Each test records: environment, scripted server behavior, expected result,
actual result, downloaded size, SHA-256 of the result where applicable, and
pass/fail. Mapping to the V2 brief Part 5 acceptance criteria:

| # | Criterion | Test |
|---|---|---|
| 1 | Ordinary HTTP download | `http_plain_download_byte_exact` — full body, checksum match |
| 2 | HTTPS download | `https_download_byte_exact` — local TLS fixture with a test CA; wrong-CA variant must fail |
| 3 | Single-connection download | `single_stream_when_ranges_absent` — one connection, byte-exact |
| 4 | Segmented download | `segmented_download_byte_exact` — N ranges assembled in order, checksum match |
| 5 | Range unsupported | `range_ignored_falls_back_to_single_stream` — server answers 200 to Range requests |
| 6 | Range falsely advertised | `range_206_wrong_content_range_rejected` — 206 with mismatched `Content-Range` must fail, never complete corrupt |
| 7 | Pause/resume | `pause_then_resume_completes` — pause mid-transfer, resume, checksum match; `pause_during_stalled_read_bounded` — pause during a stalled read takes effect within the documented bound |
| 8 | Retry after failure | `retry_after_probe_failure` — first probe fails (server down), retry after server up must re-probe and complete (regression test for the Wave 0 P0 ready-flag deadlock); `retry_after_mid_download_failure` |
| 9 | Recovery after restart | `kill_and_reload_resumes_from_checkpoint` — drop the manager mid-download, reload from the store, complete byte-exact |
| 10 | Server file changed | `validator_change_restarts_safely` — ETag/Last-Modified or length changes between probe and resume → plan resets, no mixed-content file |
| 11 | Redirects | `redirect_same_host_followed`, `redirect_cross_host_rejected`, `redirect_policy_rejects_cross_host_and_downgrade` (unit; the downgrade case needs a TLS endpoint the std-only harness cannot serve) |
| 12 | Authentication failures | `status_401_403_fail_with_typed_error` — no retry loop, error kind surfaces to the DTO |
| 13 | Rate limiting | `status_429_honors_retry_after` — bounded backoff, eventually completes or fails typed, never hammers |
| 14 | Disk-full | `disk_full_fails_cleanly` — target on a size-capped tmpfs (or write-failure injection): task fails typed, `.part` state stays consistent, no false completion |
| 15 | No corrupt completions | Property across all tests above: a task may reach Completed **only** with byte count == known total and checksum == source; `part_deleted_while_closed_is_reconciled` — `.part` truncated/deleted while the app is closed → missing ranges re-fetched, never zero-filled holes |
| 16 | No duplicate workers | `duplicate_enqueue_same_url_single_task` — concurrent enqueues of one URL yield one task, one worker set |
| 17 | Bounded resources | `many_tasks_respect_concurrency_cap` — running workers never exceed `max_concurrent`; connection/thread counts asserted |
| 18 | No permanently stuck tasks | `stalled_server_eventually_fails` — drip server that stops making progress → task fails typed within the documented deadline; `pause_during_reprobe_of_planned_task_is_honored` |
| 19 | Task persistence | `store_roundtrip_preserves_tasks` — queue, segments, validators, states survive save/load; `corrupt_main_falls_back_to_bak`; `legacy_store_still_loads` — a 1.6.0-format fixture loads without dropping tasks |
| 20 | Error reporting | `errors_are_typed_not_strings` — each failure mode asserts its error kind/code, not a message substring |

Plus lifecycle unit tests for the state machine itself: every legal
transition accepted, every illegal one rejected, driven from the Wave 1
lifecycle contract.

## 4. Web API tests

Against the same in-process server harness, exercising the real
`lanfetch-web` binary (or its router in-process):

- **Contract:** every `/api/v1` route returns the documented shape and
  status codes; unknown routes/methods → 404/405 with the standard error
  body; malformed JSON → 400, never a panic or a silent `{}`.
- **Compatibility:** the legacy `POST /api/<cmd>` adapter returns identical
  payloads to the Tauri commands for the same engine state.
- **Auth (Wave 3):** state-changing routes reject missing/invalid tokens
  (401), accept the paired token, and never leak the token in logs or
  error bodies; localhost-only routes stay localhost-only under `--lan`.
- **Limits:** oversized bodies rejected at the documented cap; header
  floods and slow-loris clients are cut by the documented timeouts;
  connection count is capped.
- **Events:** SSE delivers download stamps in order, prunes dead
  subscribers, and sends keepalives.
- **Static/UI:** embedded UI serves at `/`, unknown paths fall back
  correctly, `..` and encoded traversal attempts 404.

## 5. Frontend unit tests (Vitest, pure logic only)

Scope is deliberately narrow — logic that can be proven without a browser:

- `src/lib/format.ts`: byte/speed/ETA formatting, state labels.
- Extracted pure modules as Wave 4 lands them: segment-bar geometry,
  chip/search state derivation, download-list patching decisions
  (signature computation), settings merge.
- Transport seam (`api.ts`): request shaping and error normalization for
  both IPC and HTTP modes, with the transport faked at the seam only.

DOM rendering, layout, focus behavior, and visual appearance are **not**
claimed from Vitest — see §7.

## 6. Android regression

- The existing 60 JVM tests run in CI; any Android change must keep them green.
- **Schema/migration notes:** Room is at v9 with a non-destructive 3→9
  migration chain. Versions 1–2 intentionally use
  `fallbackToDestructiveMigrationFrom(true, 1, 2)` because their schemas
  were never exported; this decision and its data-loss boundary are
  documented in `docs/MIGRATION.md` §5.1 and `app/src/main/java/com/lanfetch/app/data/Db.kt`.
  The exported `9.json` schema is still missing (`app/schemas/` stops at 8),
  so the 8→9 migration cannot yet be verified with MigrationTestHelper.
  Commit the v9 schema and add a migration test for 8→9.
- The Android engine tests are the behavioral reference for the Rust
  matrix in §3; where behaviors differ, the parity spec — not whichever
  implementation happens to exist — decides which side is wrong.
- No instrumented/emulator tests exist; on-device behavior (foreground
  service, notifications) remains verified by the user's own phone, as
  with the 1.3.x line.

## 7. CI gate mapping

`.github/workflows/desktop-tauri.yml`:

| Job | Runs | Gates |
|---|---|---|
| `frontend` | Version consistency, `npm ci`, `tsc --noEmit`, Vitest, Astro build and static responsive guardrails | Type errors, unit-test failures, build breaks and guardrail regressions |
| `backend` | `cargo fmt --check`, `cargo clippy --workspace -- -D warnings`, `cargo test --locked --workspace` | Format, lints, engine and web server tests |
| `bundle` | Tauri build, `.deb` packaging with Package/Version identity assert, web binary `ldd` no-GUI-libs assert | Packaging identity |
| `web-arm64` / `web-android-arm64` | Native ARM64 and Android NDK web-binary builds | Cross-target compilation |
| `release` (tags) | Publishes the four assets after read-back verification | Release integrity |

`.github/workflows/android.yml`: `testDebugUnitTest` (the 60 tests),
`lintDebug`, `assembleDebug`; signed release APKs on `v*` tags. Manual
dispatches run the validation build by default; the optional
`build_signed_release` input enables signed ABI artifacts when needed.

A wave is done only when its CI run is verified green **at job and step
level** — never from a run-level badge or a watcher exit code alone.

## 8. Honest limits

- **No browser end-to-end or visual-regression tests.** The user has a
  standing ban on headless/screenshot CI, and it remains in force until
  they lift it explicitly. Consequence: rendered layout truth is the
  human checklist in `desktop-tauri/RESPONSIVE-QA.md` (11 viewports × 2
  themes), executed by a person on release candidates. CI guardrails are
  static tripwires and are never described as layout tests.
- **WebKitGTK is never exercised in CI.** The desktop app's real webview
  can behave differently from Chromium; only the user's own machine
  verifies it.
- **CI benchmarks are indicative only.** Shared CI runners cannot produce
  trustworthy absolute timings. Performance figures are reported as
  relative before/after comparisons on the same runner class, or as
  measurements from the user's hardware — never as precise claims.
- **ARM and Android-ARM binaries cannot execute on the x86 CI/VM hosts**
  beyond their native-runner test jobs; the Termux runtime verdict
  belongs to the user's device.
- **The inline module script in `index.astro` stays outside TypeScript
  checking.** Screen logic is in checked `.ts` modules, but the shell's
  inline boot and navigation code is not covered by `tsc` or Vitest.
- **Real DhakaFlix servers are unreachable from CI** (ISP-LAN only), so
  all network behavior is proven against the scripted local server; the
  final real-server verdict is the user's, on their network.

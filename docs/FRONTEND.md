# LanFetch frontend architecture

The desktop and standalone web editions share one Astro/TypeScript frontend
under `desktop-tauri/`. Tauri IPC and the web server's HTTP/SSE API are hidden
behind `src/lib/api.ts`; screens do not know which transport is active. The
page is a small shell in `src/pages/index.astro` (markup, the SVG icon sprite,
navigation, boot and global shortcuts) with screen behavior in focused modules
under `src/lib/`.

## Module ownership

| Module | Responsibility |
|---|---|
| `api.ts` | Tauri/HTTP transport, pairing token, SSE subscription and DTO contracts |
| `format.ts` | Shared byte, speed, ETA, title and state formatting |
| `ui.ts` | SVG icons, DOM helpers, keyboard-accessible dropdowns, toasts and confirmation dialog |
| `library.ts` | Progressive feed, search, favorites, category chips, filters and keyed poster grid |
| `detail.ts` | Title metadata, file actions, favorite state and live file refresh |
| `transfers.ts` | Download summaries, keyed task rows, progress updates and queue actions |
| `servers.ts` | Source management, reachability probes and rail health indicators |
| `settings.ts` | Theme, download preferences, storage paths, web pairing and update status |

Each screen owns its mutable state inside a factory closure and receives
cross-screen behavior through a narrow context object. The shell creates the
screen factories and preserves the boot order: bootstrap, settings, screen
mounts, then initial probes and catalog loading. Transfers rows are keyed by
task ID and patched in place so progress events do not rebuild the list or
steal focus. Library cards are keyed by folder URL and reused as feed pages
arrive.

## Lifecycle and asynchronous work

Screen `mount()` methods return cleanup functions that remove their named
listeners and subscriptions. The current single-page shell keeps screens
mounted and hidden, so it does not call those cleanup functions during normal
navigation. Async screen work uses generation or stamp guards where an older
request could otherwise overwrite newer state. New work should keep those
guards with the screen that owns the state.

The downloads event subscription is owned by Transfers. The API returns an
unsubscribe function for both EventSource and Tauri listeners. Detail refresh
is forwarded from the Transfers stamp callback and is a no-op when Detail is
closed. The page's inline pre-paint theme and rail scripts are intentionally
kept in `<head>` to avoid a flash; their SHA-256 hashes are allow-listed in
both web and Tauri CSP definitions. Editing either script requires updating
both CSP hashes in the same change.

## Visual and accessibility contracts

`desktop-tauri/DESIGN.md` is the visual authority and
`desktop-tauri/RESPONSIVE-QA.md` is the manual viewport checklist. The single
token source is `src/styles/global.css`. Keep the poster artwork visually
dominant, use the existing light/dark semantic tokens, preserve the 320px
phone layout and safe-area insets, and respect reduced-motion preferences.

Use semantic buttons and inputs, visible focus rings, descriptive labels for
icon-only actions, and text alongside status colors. Custom dropdowns must
keep trigger/listbox relationships, keyboard navigation and active-option
announcements intact. Destructive actions use the shared confirmation dialog.
Failure messages stay visible until dismissed and must be dismissible by
keyboard as well as pointer.

## Validation

Vitest tests pure derivation and formatting logic in the `*.test.ts` files.
`npm run check` type-checks the standalone TypeScript modules, but it does not
type-check the inline module script in `index.astro`. Vitest does not render
the DOM and does not prove layout, focus, or WebKit behavior. The CI responsive
guardrails are static CSS checks; the human pass in `RESPONSIVE-QA.md` remains
the visual verification for release candidates. Project validation runs in
GitHub Actions; do not run local builds or tests.

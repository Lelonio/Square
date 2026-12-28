# Square on Windows

The phone app's own screens and Spotify engine, built for a PC with Compose
Multiplatform. Nothing outside `desktop/` is changed.

## Build and run

Needs Windows 10 or later, JDK 21 and Rust (MSVC toolchain). No Android SDK.

```powershell
.\gradlew.bat -p desktop run -PfullPort
```

Without `-PfullPort` it builds a much smaller player from `src/mini`, the first
step of the port. Spotify Premium is needed, as on the phone.

## How it works

At each build the sources under `app/` and `innertube/` are copied into
`desktop/build/ported`, so there is one copy of every screen.

| Where | What |
| --- | --- |
| `android-only.txt` | Files left out of the copy. |
| `patches.txt` | Single-line rewrites of copied files. The build fails if one stops matching. |
| `src/main` | Small stand-ins for the `android.*` and `androidx.*` classes the sources use. |
| `src/full` | The window, what the phone's `PlaybackService` does, audio output, and stand-ins for left-out files. |

`native/` is the same Rust core, built as `squarecore.dll`. The sign-in is kept
under `%USERPROFILE%\.square-desktop`, encrypted with Windows DPAPI.

## Not there yet

- Video, Canvas and full-screen video
- Karaoke and a cappella (the model runs on an Android library)
- YouTube Music playback and downloads
- Soloist, the web player fallback, local files, uploads
- Android-only things: widgets, Android Auto, notifications, updates
- An installer: `packageMsi` is configured but has not been tried

## State

Early. Signing in to Spotify, Home, New, Radio, Library, search, album pages,
playback, lyrics and the player have been used on one Windows 11 PC. Much of
the rest has only been compiled. `PlaybackService.kt` under `src/full` repeats
logic from the phone's service; moving that logic somewhere both could share
would be the natural next change, and would touch `app/`.

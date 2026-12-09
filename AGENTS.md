# CarWorkbench agent guide

## Project

CarWorkbench is a hand-built Android vehicle-control app for specific Hozon
vehicle firmware. It uses a root `EngineMain` process, vehicle HAL bindings,
Shizuku/ADB fallbacks, camera and audio services, automation rules, and a local
file-sharing server. Treat vehicle writes, root commands, APK installation,
file deletion, and camera recording as high-risk operations.

## Layout

- `src/com/example/vehiclespeed/` contains the app and root-engine Java code.
- `aidl/` contains the app to engine Binder contracts.
- `hidl-src/` and `hidl-stub/` contain generated or compatibility HIDL Java.
- `res/` contains Android resources. `libs/` contains checked-in JAR files.
- `build.sh` is the manual `aapt2`/`aidl`/`javac`/`d8` build entry point.
- `update.json` describes the published APK and its SHA-256 value.
- `README.md` documents user-facing features and supported vehicle scope.
- `reverse-reference/` is a local-only, read-only reverse-engineering library.
  Its own `AGENTS.md` explains its indexes and evidence rules.

## Before editing

1. Run `git status --short --branch` and preserve changes already in the worktree.
2. Read the complete target method and search all callers before changing a
   shared bridge, AIDL method, shell command, file path check, or persistence
   format.
3. Keep the change narrow. Do not add Gradle, a framework, a dependency, or a
   new abstraction unless the task requires it.
4. Do not use `git reset --hard`, `git checkout --`, or broad file rewrites.

The `reverse-reference/` directory is reference input, not application source.
Use `reverse-reference/README.md`, `reverse-reference/docs/INDEX.md`, and
`reverse-reference/docs/00-总览.md` to locate relevant evidence before reading
large extracted trees. Search it with `rg` by target, class, or string. Do not
modify, regenerate, or repackage its APK, IPA, DEX, native libraries, keys,
certificates, or extracted files as part of normal feature work.

When several agents are used, give each agent a separate worktree or branch if
the tool supports it. If they share this checkout, serialize edits and recheck
`git status` before every write.

## Build and verification

The repository currently has no test suite or CI workflow. `build.sh` is a
Linux/container script with fixed `/opt/android-sdk` and
`/workspace/vehicle-speed-app` paths. It also increments the tracked
`.version_code` file, so do not run it casually. Claim a build only when the
log reaches `BUILD OK` and `apksigner verify` succeeds.

For changes that cannot be built in the available environment, run the narrow
static checks that are available, inspect the diff, and report the missing
toolchain or device validation explicitly. Do not claim that a real vehicle,
HAL, camera, audio path, root shell, or APK update was tested without doing so.

The script's version name and `update.json` release metadata can be out of sync.
Check both before release work. `build-r8.sh` and `r8-rules.pro` are referenced
by the README but are not currently present, so do not document them as working
without adding and verifying them.

The build script only compiles `res/`; files under `reverse-reference/` are not
included in the APK unless a task explicitly selects and copies an approved
asset into an application resource directory.

## Safety and compatibility

- Keep AIDL method signatures and the line-based engine protocol backward
  compatible unless the task explicitly changes them.
- If `EngineMain` protocol or engine behavior changes, update
  `EngineMain.ENGINE_VERSION` in the same change and verify the client-side
  compatibility path.
- Validate user-controlled paths with canonical paths and approved roots before
  reading, writing, deleting, installing, or passing them to a root process.
- Do not interpolate untrusted strings into `sh -c`, `ProcessBuilder`, `pm`,
  `am`, `find`, or other root commands. Prefer argument arrays or a dedicated
  typed bridge method.
- Preserve error handling around writes, uploads, rule files, recordings, and
  engine reconnects. Do not replace a failed write with a silent success.
- Avoid changing exported components, permissions, update URLs, signing, or
  boot behavior as a side effect of an unrelated feature.
- Prefer mock or parser-level checks before any live vehicle operation. Never
  send vehicle property writes, root commands, destructive file operations, or
  APK installs to a connected car as part of an automated agent check unless
  the task explicitly asks for that device action.

## Final report

State the files changed, checks actually run, and anything that remains
unverified. Mention protocol, release, device, or security assumptions that a
reviewer must confirm.

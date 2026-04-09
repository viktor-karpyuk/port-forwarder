# K8S Port Forward

A desktop app that replaces the tedious ritual of juggling multiple `kubectl port-forward` commands across terminals. Define your forwards once, toggle them on and off from a single UI, and let the app handle the rest — health checks, auto-restart, cloud auth, and system tray background operation.

## The problem

Working with Kubernetes services locally means running `kubectl port-forward` in throwaway terminal tabs. When you need five or ten forwards across multiple clusters, this becomes painful:

- Forwards break silently when pods restart or SSO tokens expire.
- You re-type the same commands every morning.
- Port conflicts are a guessing game.
- There is no visibility into which forwards are healthy.

This app solves all of that with a persistent, self-healing forwarding layer and a clean UI to manage it.

## Features

**Cluster management**
- Auto-discovers kubeconfigs from `$KUBECONFIG`, `~/.kube/config`, `~/.kube/configs/*`, user-added paths, and imported files.
- File-watcher driven live refresh — add a kubeconfig and it appears immediately.
- Per-cluster enable/disable toggle and reachability probes.
- Environment tier labels (Dev / Staging / Prod) with configurable TTLs.

**Port forwarding**
- Targets pods, services, or deployments. Services and deployments auto-resolve to a Ready pod on each (re)start.
- Dual engine: Fabric8 Kubernetes Java client (direct SPDY) with automatic fallback to `kubectl` subprocess.
- Per-forward option to force subprocess mode (useful for MFA-heavy auth flows).
- TCP health probes every 5 seconds with latency measurement.
- Exponential-backoff auto-restart on failure (up to 5 retries).
- TTL enforcement per environment tier (e.g. 2 hours for prod).
- In-memory log tail (200 lines) per forward.

**Cloud authentication**
- Pluggable provider model: AWS SSO, GCP, Azure — detected automatically from kubeconfig exec blocks.
- Periodic auth checks (every 5 minutes) with session caching.
- On token expiry: marks affected forwards, prevents new starts, and prompts re-auth.
- After re-auth, automatically restarts all affected forwards.

**Organization**
- Groups and profiles: organize forwards into logical groups and switch between sets of active forwards.
- Import/export configuration as YAML for sharing across machines or teams.
- Search and filter across all forwards.

**Desktop integration**
- System tray: forwards keep running when the window is hidden.
- Auto-start saved forwards on launch (`--no-autostart` to skip).
- Built-in port scanner to diagnose conflicts.
- Light and dark themes (AtlantaFX).

## Tech stack

Java 21, JavaFX, Fabric8 Kubernetes Client, SQLite, Gradle.

## Prerequisites

- JDK 21 (Temurin recommended)
- Gradle 8.10+ (only for the very first run, to generate the wrapper jar)

## First-time setup

The wrapper jar is not committed. Generate it once:

```sh
gradle wrapper --gradle-version 8.10
```

After that, use `./gradlew` for everything.

## Run

```sh
./gradlew run
# skip auto-start of forwards on launch:
./gradlew run --args="--no-autostart"
```

## Package (unsigned)

```sh
rm -rf app/build/jpackage && ./gradlew jpackage
```

Artifacts land in `app/build/jpackage/`. macOS `.dmg` and Windows `.msi` are
**unsigned** — Gatekeeper / SmartScreen will warn users on first launch:
- macOS: right-click → Open, then confirm.
- Windows: SmartScreen → "More info" → Run anyway.

## Data locations

| | macOS | Linux | Windows |
|---|---|---|---|
| Data (SQLite, imported kubeconfigs) | `~/Library/Application Support/PortForwardApp` | `${XDG_DATA_HOME:-~/.local/share}/port-forward-app` | `%LOCALAPPDATA%\PortForwardApp` |
| Logs | `~/Library/Logs/PortForwardApp/app.log` | `${XDG_STATE_HOME:-~/.local/state}/port-forward-app/app.log` | `%LOCALAPPDATA%\PortForwardApp\logs\app.log` |

## Known follow-ups

- Code signing for packaged installers.
- Resource autocomplete in the Add Forward dialog.
- Native system notifications.
- jlink merged-module tuning for non-modular fabric8/okhttp transitives on all OSes (`./gradlew run` works regardless).

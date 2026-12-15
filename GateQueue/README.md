# GateQueue

GateQueue is a standalone Velocity plugin that holds players in a virtual limbo, optionally disconnects named players with a custom message, and dispatches ordinary players to configured backends in FIFO order. It does not depend on any sibling plugin or require a physical queue server.

## Requirements

- Java **25** (JDK for building, JRE for running), and Maven **3.6.3+** for building.
- Velocity **4.4.0** (the API used by this project).
- LimboAPI **1.2.0**, installed separately in Velocity's `plugins/` directory. For Velocity **4.4.0**, use the upstream [1.2.0 dev-build prerelease](https://github.com/Elytrium/LimboAPI/releases/tag/dev-build): it supports Minecraft **26.4 / protocol 778** and fixes a startup crash in the stable 1.2.0 tag. The dev-build JAR still reports plugin version `1.2.0`.
- The FIFO entry backend names in `general.queue-servers` must exist in Velocity's `velocity.toml`. Other backends can be registered there for normal `/server` switching after admission; they do not need to be added to GateQueue. The virtual limbo is not a registered backend and must not be listed there.

## Build and install

From Windows PowerShell:

```powershell
Set-Location 'D:\Downloads\MinecraftPlugins\GateQueue'
java -version
mvn -version
mvn clean package
```

Both version commands should report Java **25**. If Maven reports a different Java version, set `JAVA_HOME` to your JDK 25 directory and restart PowerShell. The build output is `D:\Downloads\MinecraftPlugins\GateQueue\target\GateQueue-1.0.0.jar`.

From the repository root on Linux/macOS or PowerShell, the equivalent is:

```powershell
mvn -f GateQueue/pom.xml clean package
```

### LimboAPI dependency

The upstream Maven coordinate `net.elytrium.limboapi:api:1.2.0` is not published to Elytrium, PaperMC or Maven Central. GateQueue therefore compiles against the public API source subset from the official 1.2.0 tag, checked into `src/main/java/net/elytrium/limboapi/api`. Maven does **not** resolve the missing coordinate or download anything from GitHub during the build. The source is MIT-licensed and is excluded from the output JAR; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). No `.maven-deps` directory or manual `mvn install:install-file` command is needed.

### Install on Velocity

Download [the upstream LimboAPI dev-build JAR](https://github.com/Elytrium/LimboAPI/releases/download/dev-build/limboapi-1.2.0.jar) for **runtime on Velocity 4.4.0**. Stop Velocity, replace the stable `limboapi-1.2.0.jar` if present, and keep only one LimboAPI JAR. Both releases use the same filename; do not keep both copies (even under different filenames) in `plugins/`. Replace `D:\Velocity` with your proxy directory:

```powershell
Copy-Item '.\target\GateQueue-1.0.0.jar' 'D:\Velocity\plugins\' -Force
Copy-Item 'D:\Downloads\limboapi-1.2.0.jar' 'D:\Velocity\plugins\' -Force
```

The upstream dev-build asset referenced here is **3,640,613 bytes**, with published SHA-256 `826c75b61788475bbfa545de327cdc9f2873bc5825727b2ee8e6ca306efe06b9` (optional: `Get-FileHash -Algorithm SHA256 'D:\Downloads\limboapi-1.2.0.jar'`). The stable tag JAR is **3,341,235 bytes**, SHA-256 `25582ebf5567fec1c20a03ad2c6e01fa05911a76749c67e7b0192acf508f7d31`; it crashes on Velocity 4.4.0 and is not the correct runtime JAR for this setup. The dev-build tag is rolling; if a future download has a different checksum, check the upstream release notes before using it. No LimboAPI JAR is required for building GateQueue.

Start or restart Velocity. GateQueue generates `plugins/gatequeue/config.toml` if absent. Edit it, then restart Velocity again; there is no live reload. LimboAPI and Velocity are provided at runtime; GateQueue does not shade or replace them. LimboAPI is marked optional in the plugin descriptor only so GateQueue can still load and deny backend access if it is missing; it is required for the gate to function.

### If GateQueue still says it needs LimboAPI

1. Make sure both JARs are directly in the `plugins/` directory of the **same Velocity instance** you start; use the upstream plugin JAR, not a sources/API-only JAR. For Velocity 4.4.0, use the dev-build above and remove any stable or duplicate LimboAPI JARs, then fully restart Velocity.
2. Look for `Loaded plugin limboapi 1.2.0` in the startup log. GateQueue reports whether Velocity did not register `limboapi`, registered it without an instance, found an incompatible instance, or failed to initialize the virtual gate. It logs the detected version/JAR when available and includes the exception stack trace for initialization failures. If the plugin did not load, check earlier messages such as `Unable to load plugin` or `Can't create plugin limboapi`.
3. The stable 1.2.0 tag fails on Velocity 4.4.0 with `ClassCastException: java.util.LinkedHashMap cannot be cast to com.google.gson.internal.LinkedTreeMap` in `SimpleItemComponentManager`. Velocity 4.4.0 supplies Gson 2.15; the upstream dev-build replaces those casts with `LinkedHashMap`. The separate Guice `Unsupported class file major version 69` warning is from its stack-trace formatter; Java 25 is expected and that warning is not the root cause.
4. If it still fails, share the Velocity startup/version line and the exact LimboAPI/GateQueue errors (including `Caused by` lines) from `logs/latest.log`. On Windows, these commands show the plugin filenames and recent log:

   ```powershell
   Get-ChildItem 'D:\Velocity\plugins\*.jar' | Select-Object Name
   Get-Content 'D:\Velocity\logs\latest.log' -Tail 120
   ```

### If Velocity says “Unable to connect you to lobby”

That message is Velocity's backend-connection failure, not GateQueue's configured `gate-unavailable` message. It means a backend connection was attempted; it does not, by itself, show that LimboAPI or GateQueue loaded, or that GateQueue released the player. With `lobby` offline, GateQueue should hold ordinary players in virtual limbo and never hand them to that backend. It refreshes backend status when a player spawns rather than relying on an older ping; if a handoff fails, it returns the player to limbo and keeps their position.

To diagnose a join, restart Velocity, leave `lobby` off, join once and capture `logs/latest.log` from startup through that attempt. Look for these markers (the username and backend will vary):

- `GateQueue found LimboAPI` and `GateQueue enabled`: startup completed and the login listener was installed.
- `GateQueue login: <player> registered for the virtual gate`, `spawning virtual limbo` and `spawned in virtual limbo`: LimboAPI delivered the login event and GateQueue's spawn callback ran.
- `GateQueue backend lobby is OFFLINE` or `RESTARTING`: the backend did not pass a status ping. A server previously observed online is reported as `RESTARTING` when it subsequently fails.
- `GateQueue initial server`, `GateQueue pre-connect` and `GateQueue kick`: show whether Velocity selected a backend, whether GateQueue authorized it and whether GateQueue handled a failed handoff.

If the startup markers are missing, check that the current GateQueue JAR and a compatible LimboAPI JAR are in the same `plugins/` directory and look for earlier plugin-loading errors. If startup is successful but the player never reaches `spawned in virtual limbo`, include the full log and list of other Velocity plugins; another login/queue plugin may be interfering. Also share the relevant `velocity.toml` sections (`[servers]`, its `try` list, and `[forced-hosts]` if used) and GateQueue's `[general]` / `[queue]` settings. Redact forwarding secrets, tokens and private addresses; do not post credentials.

## Quick start

1. In Velocity's `velocity.toml`, define the real FIFO entry backend (its name must match `queue-servers`). You can also register other backends normally; they do not need to be in GateQueue's config:

   ```toml
   [servers]
   lobby = "127.0.0.1:25566"
   survival = "127.0.0.1:25567"
   ```

   Use your backend's actual address; keep its port private and configure Velocity forwarding as usual. Do not add `gatequeue` as a backend.
2. Start Velocity once to generate `plugins/gatequeue/config.toml`. Edit the existing sections (do not add duplicate section headers), for example:

   ```toml
   [general]
   queue-servers = ["lobby"]

   [disconnect]
   delay-seconds = 5

   [disconnect.players]
   player1 = "Unknown Error occurred."

   [queue]
   enabled = true
   max-queue-size = 200
   auto-connect = true
   ```

3. Restart Velocity and join through the proxy. Ordinary players enter virtual limbo and are queued automatically; `/leave` parks them without disconnecting, and `/queue` rejoins at the tail. Once admitted, `/server survival` works without adding `survival` to GateQueue. A configured name in `disconnect.players` is held for the delay and then disconnected with exactly its message; it never enters the queue.

## Configuration

The bundled [`config.toml`](src/main/resources/config.toml) contains comments and defaults. Key settings:

| Section/key | Default | Behavior |
| --- | --- | --- |
| `general.queue-servers` | `["lobby"]` | FIFO entry destinations only; order is dispatch preference. After admission, `/server` can use any backend registered in Velocity, whether or not it is listed here. |
| `general.limbo-name` | `"gatequeue"` | Internal LimboAPI name. |
| `disconnect.delay-seconds` | `5` | How long a listed player is held before disconnecting. The countdown starts when the limbo has spawned. |
| `disconnect.entry-timeout` | `60` | Disconnects an unqueued, undecided player after this many seconds; `0` disables it. Queued and explicitly parked players are exempt. |
| `disconnect.players` | `player1 = "Unknown Error occurred."` | Names are case-insensitive. Each listed player is held, then disconnected with the exact configured message; listed players never enter the queue. Plain text and MiniMessage are supported. |
| `queue.enabled` | `true` | Disables queueing when false; ordinary players are held rather than sent to a backend. |
| `queue.max-queue-size` | `200` | FIFO capacity; `0` means **no slots**, not unlimited. |
| `queue.notify-interval-seconds` | `5` | Re-announces an unchanged position in the title; tab and action-bar updates are live. |
| `queue.server-capacity` | `0` | Uses the backend's reported maximum when `0`; a positive value caps it further (the lower limit wins). |
| `queue.auto-connect` | `true` | Dispatches eligible players automatically. Set false to require `/queue` before a player can be dispatched. |
| `queue.boss-bar` | `false` | Optional native Adventure boss bar; titles, tab, and action bar work without it. |
| `queue.connect-timeout-millis` | `5000` | Backend handoff and ping timeout. |
| `queue.ping-interval-millis` | `2000` | Status ping interval. |
| `messages` | See bundled file | MiniMessage templates for titles, queue position, status, feedback and disconnects. |

Example for a named disconnect:

```toml
[disconnect.players]
player1 = "Unknown Error occurred."
"BadBoy" = "<red>You are blacklisted.</red>"
```

## Player behavior

- Ordinary players enter the virtual limbo immediately. They are automatically queued when there is room and the queue is enabled.
- Only the FIFO head can receive a single-use handoff token. The token is checked again at `ServerPreConnectEvent`; a failed handoff retains the head's position.
- A player kicked from an admitted backend is requeued at the tail. `/leave` parks the player without disconnecting them; `/queue` rejoins at the tail when room is available.
- `/queue` and `/leave` work while parked or in the queue. Once admitted, `/server <name>` (including the Velocity/Minecraft namespace aliases) can switch to **any backend registered in Velocity**, even if it is not in `general.queue-servers`. For example, with `queue-servers = ["lobby"]`, `/server survival` works when `survival` is registered in Velocity. `/server` without arguments uses Velocity's normal listing for admitted players. An unregistered target reports unavailable; Velocity's command permission still applies. A failed voluntary switch keeps the player on their current backend; a kick from that current backend requeues them. While still in limbo, `/server` lists registered FIFO entry destinations or explains that the player must use `/queue`; it cannot bypass FIFO. Other commands and chat are not forwarded from limbo.
- The UI uses native Adventure titles, subtitles, tab header/footer and action bar. No dialog, text box, or hand-written protocol packets are required.
- An invalid/unreadable config or missing LimboAPI denies backend access and disconnects with a generic gate-unavailable message. An empty FIFO entry list is valid but never admits anyone.

## Security and proxy settings

Velocity's built-in Bungee plugin-message responder handles `KickPlayer` and `KickPlayerRaw` before `PluginMessageEvent`, so a backend can disconnect a player directly if that feature is enabled. For a strict gate, set the following in Velocity's `velocity.toml`:

```toml
[advanced]
bungee-plugin-message-channel = false
```

Disabling it also disables BungeeCord plugin-message features; use it only if your setup does not require them, or trust every backend with that channel. GateQueue denies external Minecraft transfer requests and tokenless backend connections for players still in limbo. After admission, backend registration and Velocity's normal command permissions apply to manual switches. Keep backend ports private and use Velocity's player-info forwarding/security configuration as usual.

## Tests

From `GateQueue` in PowerShell:

```powershell
mvn test
```

From the repository root: `mvn -f GateQueue/pom.xml test`.

The tests cover configuration parsing, FIFO and token semantics, unrestricted registered switching after admission, queue bypass prevention, capacity and restart detection, command parsing, login and kick handling, and fail-closed behavior. They use test doubles for Velocity and LimboAPI; a real proxy/client smoke test is still recommended for protocol upgrades.

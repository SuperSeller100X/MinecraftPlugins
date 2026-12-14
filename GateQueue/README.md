# GateQueue

GateQueue is a standalone Velocity plugin that holds players in a virtual limbo, optionally disconnects named players with a custom message, and dispatches ordinary players to configured backends in FIFO order. It does not depend on any sibling plugin or require a physical queue server.

## Requirements

- Java **25** (JDK for building, JRE for running), and Maven **3.6.3+** for building.
- Velocity **4.4.0** (the API used by this project).
- [LimboAPI **1.2.0**](https://github.com/Elytrium/LimboAPI/releases/tag/1.2.0), installed separately in Velocity's `plugins/` directory. The 1.2.0 tag supports Minecraft **26.3 / protocol 777**; it warns on **26.4 / protocol 778**. Use a matching LimboAPI release when upgrading Velocity or Minecraft.
- The backend names in `general.queue-servers` must exist in Velocity's `velocity.toml`. The virtual limbo is not a registered backend and must not be listed there.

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

### LimboAPI dependency (automatic)

The upstream Maven coordinate `net.elytrium.limboapi:api:1.2.0` is not published to Elytrium, PaperMC or Maven Central. The POM now downloads the **official LimboAPI 1.2.0 release JAR** from GitHub, verifies its SHA-256, and installs it under that coordinate in your local Maven repository before dependency resolution. The official JAR contains the public API; the generated POM has no extra dependencies. The download is cached in `GateQueue/.maven-deps/`, is ignored by Git, and survives `mvn clean`. No manual `mvn install:install-file` command is needed.

If Maven cannot reach GitHub (for example, a corporate proxy), download [limboapi-1.2.0.jar](https://github.com/Elytrium/LimboAPI/releases/download/1.2.0/limboapi-1.2.0.jar) in a browser, then run from `GateQueue`:

```powershell
New-Item -ItemType Directory -Force .\.maven-deps | Out-Null
Copy-Item 'D:\Downloads\limboapi-1.2.0.jar' '.\.maven-deps\limboapi-1.2.0.jar' -Force
Get-FileHash -Algorithm SHA256 '.\.maven-deps\limboapi-1.2.0.jar'
mvn clean package
```

The expected SHA-256 is `25582ebf5567fec1c20a03ad2c6e01fa05911a76749c67e7b0192acf508f7d31`. The build verifies it even when the file already exists.

### Install on Velocity

Copy **both** JARs to Velocity's `plugins/` directory; replace `D:\Velocity` with your proxy directory:

```powershell
Copy-Item '.\target\GateQueue-1.0.0.jar' 'D:\Velocity\plugins\' -Force
Copy-Item '.\.maven-deps\limboapi-1.2.0.jar' 'D:\Velocity\plugins\' -Force
```

Start or restart Velocity. GateQueue generates `plugins/gatequeue/config.toml` if absent. Edit it, then restart Velocity again; there is no live reload. LimboAPI and Velocity are `provided` dependencies; GateQueue does not shade or replace them. LimboAPI is marked optional in the plugin descriptor only so GateQueue can still load and deny backend access if it is missing; it is required for the gate to function.

## Quick start

1. In Velocity's `velocity.toml`, define the real backend (the name must match `queue-servers`):

   ```toml
   [servers]
   lobby = "127.0.0.1:25565"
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

3. Restart Velocity and join through the proxy. Ordinary players enter virtual limbo and are queued automatically; `/leave` parks them without disconnecting, and `/queue` rejoins at the tail. A configured name is held for the delay and then disconnected with exactly its message; it never enters the queue.

## Configuration

The bundled [`config.toml`](src/main/resources/config.toml) contains comments and defaults. Key settings:

| Section/key | Default | Behavior |
| --- | --- | --- |
| `general.queue-servers` | `["lobby"]` | Only these backends are allowed. Order is dispatch preference. |
| `general.limbo-name` | `"gatequeue"` | Internal LimboAPI name. |
| `disconnect.delay-seconds` | `5` | How long a listed player is held before disconnecting. The countdown starts when the limbo has spawned. |
| `disconnect.entry-timeout` | `60` | Disconnects an unqueued, undecided player after this many seconds; `0` disables it. Queued and explicitly parked players are exempt. |
| `disconnect.players` | `player1 = "Unknown Error occurred."` | Names are case-insensitive. Each listed player is held, then disconnected with the exact configured message; listed players never enter the queue. Plain text and MiniMessage are supported. |
| `queue.enabled` | `true` | Disables queueing when false; ordinary players are held rather than sent to an unapproved backend. |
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
- `/queue` and `/leave` work while parked or in the queue. `/server` and its known Velocity/Minecraft namespace aliases are blocked; other commands and chat are not forwarded from limbo.
- The UI uses native Adventure titles, subtitles, tab header/footer and action bar. No dialog, text box, or hand-written protocol packets are required.
- An invalid/unreadable config or missing LimboAPI denies backend access and disconnects with a generic gate-unavailable message. An empty backend allowlist is valid but never admits anyone.

## Security and proxy settings

Velocity's built-in Bungee plugin-message responder handles `KickPlayer` and `KickPlayerRaw` before `PluginMessageEvent`, so a backend can disconnect a player directly if that feature is enabled. For a strict gate, set the following in Velocity's `velocity.toml`:

```toml
[advanced]
bungee-plugin-message-channel = false
```

Disabling it also disables BungeeCord plugin-message features; use it only if your setup does not require them, or trust every backend with that channel. GateQueue denies external Minecraft transfer requests and non-allowlisted backend connections. Keep backend ports private and use Velocity's player-info forwarding/security configuration as usual.

## Tests

From `GateQueue` in PowerShell:

```powershell
mvn test
```

From the repository root: `mvn -f GateQueue/pom.xml test`.

The tests cover configuration parsing, FIFO and token semantics, capacity and restart detection, command parsing, login and kick handling, and fail-closed behavior. They use test doubles for Velocity and LimboAPI; a real proxy/client smoke test is still recommended for protocol upgrades.

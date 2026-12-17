# Minecraft Plugins

A collection of Minecraft plugins.

## HomesGUI 🏠

Personal homes for Minecraft **26.2** (Paper / Purpur / Folia), Java 25. Players start with homes **1–4** and can save, visit, manage, and buy more from a paginated GUI. Paid slots use Vault economy by default and cost **$1,000, $1,250, $1,562.50…** (25% compounding).

- `/home` (`/h`) GUI · `/home <slot>` teleport · `/sethome` (`/sh`) · `/delhome` (`/dh`) · `/buyhome` (`/bh`)
- `/homesadmin` (`/ha`) — reload, inspect, grant/set/remove slots, manage homes, and teleport
- Folia-aware scheduling and `teleportAsync`, permissions, tab completion, configurable GUI/sounds/messages, UUID-based YAML storage

See [HomesGUI/README.md](HomesGUI/README.md) for full commands, permissions, configuration, and data details. Build with `mvn -B clean verify` in `HomesGUI/` (JDK 25 required).

## SwiftTPA ⚡

A fast, fully configurable teleport-request suite for Minecraft **26.2** (Paper /
Purpur / Folia), Java 25. `/tpa` and `/tpahere` with clickable **[Accept] /
[Deny]** chat chips, answering by name or newest-first without one, a requests
GUI with live player heads, warmup countdowns that cancel on move/damage,
cooldowns, per-player toggles and persisted block lists, sounds on every event,
and a full admin toolbox.

- `/tpa (tpr)` · `/tpahere (tph)` · `/tpaccept (tacc) [player]` — no name accepts the latest · `/tpdeny (tdeny)` · `/tpacancel (tpcl)` · `/tpatoggle (tptg)` · `/tpalist (tpls)` · `/tpablock (tpbl)` · `/tpaunblock (tpub)`
- `/swifttpa (stpa)` — help / gui / info / version
- `/swifttpaadmin (stpaadmin)` — reload (rl) · forcetp (ftp) · forcetphere (ftph) · clear (c) · spy (s) · stats (st) · info (i)
- Permissions `swifttpa.*` incl. bypass nodes, full TabCompleter, YAML **or**
  SQLite storage, Folia-safe `teleportAsync`

See [SwiftTPA/README.md](SwiftTPA/README.md). Build with `mvn -B clean package` in
`SwiftTPA/` (JDK 25 required). A CI workflow that runs the consistency checks, the
unit tests and `mvn clean verify` on Temurin 25 is included at
`SwiftTPA/.github/workflows/build.yml` (copy it to the repo root `.github/workflows/`
to activate it).

## PlayerVault 🗄️

A personal, expandable vault for every player on Minecraft **26.2** (Paper / Purpur /
Folia). Everyone starts with **27 slots (3 rows)** and buys extra rows of 9 slots with
server money — **10k, 15k, 22.5k, 33.75k**, each row 1.5× the last. No row limit by
default; vaults that outgrow one chest page are paginated.

- `/pv` — open your vault · `/pv u` upgrade · `/pv p` price · `/pv i` info · `/pv s` sort · `/pv rl` reload
- `/pva o|r|ar|x|c|i|p|rl` — open, set rows, grant rows, reset, clear, inspect, price, reload (works offline)
- Vault / VaultUnlocked (any economy plugin), PlaceholderAPI, YAML **or** SQLite storage,
  permission bonus rows (`playervault.rows.<n>`), full permissions and tab completion

See [PlayerVault/README.md](PlayerVault/README.md). Build with `mvn -B clean package` in
`PlayerVault/` (JDK 25 required). A CI workflow that runs the consistency checks, the
unit tests and `mvn clean verify` on Temurin 25 is included at
`PlayerVault/.github/workflows/build.yml` (copy it to the repo root `.github/workflows/`
to activate it).

## TeleportSigns 🪧

Look at a written sign, bind a destination with `/ts [world] x y z [yaw] [pitch]`, and right-click to teleport. Minecraft **26.2** (Paper / Purpur / Folia), Java 25. Operators create signs; every player can use them. Folia-safe `teleportAsync`, safety checks, cooldown/warmup, optional Vault cost, tab completion, and short aliases (`/ts s`, `/ts r`, `/ts i`, `/ts l`, `/ts c`, `/ts rl`).

See [TeleportSigns/README.md](TeleportSigns/README.md). Build with `mvn -B clean package` in `TeleportSigns/` (JDK 25 required).

## ChestLock 🔐

Passcode and transferable-key protection for chests, trapped chests, barrels, and placed shulker boxes on Minecraft **26.2** (Paper / Purpur / Folia). Native GUI workflows, per-lock timed access, personal settings, secure salted hashes, failed-attempt cooldowns, owner/admin management, and Folia-safe scheduling.

See [ChestLock/README.md](ChestLock/README.md). Build with `mvn -B clean verify` in `ChestLock/` (JDK 25 required).

## Subscriptions 🔁

Recurring marketplace for Minecraft **26.2** (Paper / Purpur / Folia). Players and staff create plans for items, money, commands, permissions and ranks; billing is real-world time (`10m`, `1h`, `1d`) with `k/m/b/t` prices, a subscription inbox, and anti-scam policies (pause / skip / auto-cancel — never charge when stock is out). Vault / VaultUnlocked, PlaceholderAPI, LuckPerms, Discord webhooks, SQLite.

See [Subscriptions/README.md](Subscriptions/README.md). Build with `mvn -B clean package` in `Subscriptions/`.

## ChunkVoter 🗳️

Community-voted chunk regeneration for Minecraft **26.2** (Paper / Purpur /
Folia). Run `/chunkvoter` in a chunk to open a YES/NO vote shown in the
action bar (over the hotbar) with clickable chat buttons; if a majority votes
**YES** the chunk is regenerated from the world seed. ChunkVoter includes
standalone **Anvil (`.mca`) chunk regeneration** (working without WorldEdit)
and also reflectively supports WorldEdit's `//regen` adapter when available.
Optional WorldGuard support lets only the **region owner** decide on claimed
chunks (admins bypass). No persistent storage, fully translatable, Folia-safe.

- `/chunkvoter` / `/cv` — start a vote, vote yes/no, or view the vote
- `/chunkvoteadmin` / `/cva` — reload, list, cancel, force, info
- Permissions: `chunkvoter.*` (use/start/vote default-on, admin/bypass op)

See the full documentation in [ChunkVoter/README.md](ChunkVoter/README.md).
Build with `mvn -B clean package` in `ChunkVoter/` (JDK 25 required).

## PlayerBank 🏦

Isolated bank accounts for Minecraft **26.2** (Paper). Deposit and withdraw via Vault, compound interest (default 2.5% every 10 real minutes). Bank money cannot be used by `/pay`, shops, or other plugins until withdrawn.

See [PlayerBank/README.md](PlayerBank/README.md). Build with `mvn -B clean package` in `PlayerBank/`.

## XPBank 🏦✨

Store and withdraw **experience points** (total XP, **not** levels) in a personal bank on Minecraft **26.2** (Paper / Purpur / Folia), Java 25. Bank your XP before a risky dive, transfer savings to a friend, climb the leaderboard, and manage it all from commands or a GUI. Folia-safe XP handling, configurable **YAML or SQLite** storage, optional savings **interest** (off by default), sound effects, permissions and admin tools.

- `/xpbank` / `/xp` / `/bank` — deposit, withdraw, balance, pay, top, gui
- `/xp deposit (d)` · `/xp withdraw (w)` · `/xp balance (bal)` · `/xp pay (p)` · `/xp top (lb)` · `/xp gui (g)`
- `/xpbankadmin` / `/xpba` — set / add / take / reset / info / stats / interest / reload
- Optional bank-style **interest** on banked XP — configurable rate/interval, off by default
- Amounts accept `all`, `half` and `k/m/b/t` suffixes; full tab completion
- Permissions: `xpbank.*` (deposit/withdraw/pay/top/gui default-on, admin op)

See [XPBank/README.md](XPBank/README.md). Build with `mvn -B clean verify` in `XPBank/` (JDK 25 required).

## Gifty 🍩

A sweet gift & delivery system with a DonutSMP-style GUI for Minecraft
26.2 (Paper / Purpur / Folia).

- `/gift <player>` — compose a gift (items + money + message) in a GUI
- `/inbox` — claim your deliveries from a paginated inbox GUI
- Flat-file storage, Vault economy, PlaceholderAPI, full permissions

See [Gifty/README.md](Gifty/README.md) for the full documentation.
Build with `mvn -B clean package` in `Gifty/` (JDK 25 required).

## FairDeal 🛡️

A planned secure player-to-player item and money trading plugin for Minecraft
**26.2** Paper, Purpur, and Folia servers. Both players lock and confirm the
same final offer, with Vault-compatible economy support, recovery inboxes,
complete trade logs, and anti-bait-and-switch protection.

See [FairDeal/README.md](FairDeal/README.md) for the detailed requirements and
planned feature documentation.

## PlayerHeads 🗿

Give server admins the player head of any Minecraft account (skin fetched
asynchronously, works for accounts that never joined) for Minecraft **26.2**
(Paper / Purpur / Folia). Admin-only by default, no cooldown, Folia-safe.

- `/playerheads <player> [amount]` / `/ph <player> [amount]` — receive heads
- `/playerheads reload` / `/ph reload` — reload config & messages
- Permissions: `playerheads.use` / `.reload` / `.bypass-max` (all default op)

See the full documentation in [PlayerHeads/README.md](PlayerHeads/README.md).
Build with `mvn -B clean package` in `PlayerHeads/` (JDK 25 required). A CI
workflow that builds the jar and smoke-tests it on a live Paper 26.2 server is
included at `PlayerHeads/.github/workflows/build.yml` (copy it to the repo
root `.github/workflows/` to activate it).


## ConnectedTools 🔗

Connect items and tools to nearby blocks (redstone, storage, etc.) for Minecraft **26.2** (Paper / Purpur / Folia). Commands (`/ct connect` / `/ct c`), GUI (`/ct gui`), full permissions (`connectedtools.*`), and redstone pulse emission on right-click. Cross-platform (Linux / Windows / Mac) with Java 25 and Maven.

- `/ct connect (c)` — bind held item to a clicked block
- `/ct disconnect (d)` — unbind held item
- `/ct list (l)` — list connections
- `/ct info (i)` — show info
- `/ct gui` — manage via inventory
- `/ct reload` — reload config (op)
- Permissions: `connectedtools.connect`, `.disconnect`, `.list`, `.info`, `.gui`, `.reload`, `.all`

See [ConnectedTools/README.md](ConnectedTools/README.md). Build with `mvn -B clean package` in `ConnectedTools/` (JDK 25 required).

## RandomStructureChallenge ⚡

A random vanilla-structure challenge for Minecraft **26.2** (Paper / Purpur / Folia). `/challenge start` (or `/ch s`) then type an interval like `60`; every N seconds a real Minecraft structure is placed on **every online player** via `/place structure`. Custom hotbar countdown plus a BossBar titled `seconds left until next structure:` whose fill is the remaining percent.

- `/challenge start` / `/ch s` — start (chat interval or `/ch s 60`)
- `/challenge stop` / `/ch x` — stop
- `/challenge pause` / `/ch p` · `/challenge resume` / `/ch r`
- `/challenge status` / `/ch i` · `/challenge reload` / `/ch rl`
- Permissions: `randomstructurechallenge.*` (status default-on, the rest op)

See [RandomStructureChallenge/README.md](RandomStructureChallenge/README.md). Build with `mvn -B clean package` in `RandomStructureChallenge/` (JDK 25 required).

## JustGambling 🎰

A configurable, house-only casino for Minecraft **26.2** (Paper / Purpur / Folia) and Java 25. `/jg` opens the GUI; players can use money for coin flip, dice, roulette, wheel, high/low, slots, scratch cards, Mines, Crash, Jackpot, Lucky Number, and Double or Nothing. Higher-risk tiers trade lower chance for higher payouts. Vault/EssentialsX is preferred, with an isolated YAML fallback currency, configurable sounds, limits, permissions, audit history, admin tools, and Folia-safe scheduling.

See [JustGambling/README.md](JustGambling/README.md). Build with `mvn -B clean package` in `JustGambling/` (JDK 25 required).

## AtTag 🔔

Discord-style @-mentions for Minecraft **26.2** (Paper / Purpur / Folia):

- `@playername` — the mentioned player hears a ping sound
- `@here` — replaced with your coordinates in chat, e.g. `[100, 64, 100]`
- `@everyone` / `@all` — every online player gets pinged

Zero commands, zero permissions, configurable sounds. See
[AtTag/README.md](AtTag/README.md) for the full documentation. Build with
`mvn -B clean package` in `AtTag/` (or use the offline `AtTag/build.sh`).

## ShardTools ✦

DonutSMP-style **Shards** currency and **Shard Tools** for Minecraft **26.2** (Paper /
Purpur / Folia). Every player earns **5 Shards every 5 minutes** (configurable); the
Shard Shop GUI sells the **Shard Pickaxe / Axe / Shovel** (3×3 mining, whole-tree
felling, Silk Touch & Fortune III variants, Eff 5 / Unb 3 / Mending, 3,000 shards
each), the **Shard Potion of Haste** (24 h Haste II, 6,000), the **Void Totem**
(1,000 shards — consumed to rescue its holder from a lethal void hit: teleport back
to safety, full heal, Resistance + Slow Falling; the only item with the custom
Blockbench model from the bundled resource pack) and DonutSMP's full
enchanted-netherite catalog, styled exactly like DonutSMP's **amethyst** items:
**purple star** currency icon, light-purple names, **amethyst chime + purple portal
particles** when mining/equipping, and a tree-felling axe that clears logs *and*
leaves. The haste potion grants **1 h of Haste II**; tools **self-destruct after
24 h of real time** — wall-clock based, so it keeps ticking while players are
offline and even while the server is stopped. Spawner/crate-key purchases are
supported via configurable command items.

- `/st shop (s)` · `/st balance (b)` · `/st pay (p)` · `/st top (t)` · `/st info (i)`
- Admin: `/st give (g)` · `/st setprice (sp)` · `/st shards (sh)` · `/st interval (iv)`
  · `/st amount (am)` · `/st award (aw)` · `/st reload (rl)`
- Permissions `shardtools.*`, full TabCompleter, everything configurable

See [ShardTools/README.md](ShardTools/README.md) for the full documentation. Build with
`mvn -B clean package` in `ShardTools/` (JDK 25 required).
## EasyMending 🛠️

Repair tools, weapons, and armor that have Mending using your existing XP for Minecraft **26.2** (Paper / Purpur / Folia). Interactive drop-in anvil repair station GUI (`/em`), instant commands with 1-letter short aliases (`/em h`, `/em oh`, `/em a`, `/em hb`, `/em *`), partial repair fallback, customizable sound/particle effects, full permission tree, and admin management commands (`/ema`). Bypass is strictly off by default for all players and OPs. Cross-platform (Linux / Windows / Mac) with Java 25 and Maven.

- `/easymending` / `/em` — open the interactive repair station GUI (drop in any item to repair)
- `/em hand` (`/em h`) — repair main hand item
- `/em offhand` (`/em oh`) — repair offhand item
- `/em armor` (`/em a`) — repair equipped armor
- `/em hotbar` (`/em hb`) — repair hotbar items
- `/em all` (`/em *`) — repair entire inventory
- `/em info` (`/em i`) · `/em cost` (`/em c`) — inspect durability & costs
- `/emadmin` / `/ema` — reload, force-repair, inspect, live ratio adjustment, bypass, stats
- Permissions: `easymending.*` (use/gui/hand/armor default-on, bypass permissions strictly off by default)

See [EasyMending/README.md](EasyMending/README.md). Build with `mvn -B clean package` in `EasyMending/` (JDK 25 required).

## CombatTag ⚔️

PvP **combat tagging** for Minecraft **26.2** (Paper / Purpur / Folia), Java 25. Getting hit
by a player — or their arrow, trident or splash potion — puts you in combat for **10s**
(configurable). While tagged you **cannot open shops** (EconomyShopGUI & co., detected by
command *and* by the GUI itself), **cannot teleport** (`/home`, `/warp`, `/tpa`, `/back`,
`/rtp`, TeleportSigns, ender pearls, chorus fruit — plus every generic `PlayerTeleportEvent`),
and **cannot repair with EasyMending**. Combat logging kills the quitter, and any other
command can be blocked through a blacklist or strict whitelist.

- `/combattag` (`/ct`) — `status` (`s`) · `gui` (`g`) · `time` (`t`) · `check` (`c`) · `info` (`i`)
- `/combattagadmin` (`/cta`) — `tag` (`t`) · `untag` (`u`) · `clear` (`c`) · `list` (`l`) · `exempt` (`e`) · `duration` (`d`) · `stats` (`st`) · `gui` (`g`) · `reload` (`rl`)
- `/cta bypass` (`b`) — live bypass control: the master switch and each individual bypass
  (`tag`, `shop`, `teleport`, `easymending`, `command`, `combatlog`) can be toggled at
  runtime, and switching one **off enforces that restriction instantly for everyone** —
  no reload, no restart, no re-login
- Boss bar + action bar countdown, GUIs, sounds, full `combattag.*` permission tree with
  bypasses off by default, tab completion, PlaceholderAPI (`%combattag_status%`), developer
  API, Folia-safe scheduling, everything configurable and translatable

See [CombatTag/README.md](CombatTag/README.md). Build with `mvn -B clean verify` in
`CombatTag/` (JDK 25 required); a CI workflow is provided at `CombatTag/.github/workflows/build.yml` (copy it to the repo root `.github/workflows/` to activate it).
## RapidHoppers ⚡

Configurable **high-speed item transport** for Minecraft **26.2** (Paper / Purpur / Folia), Java 25. Hoppers, hopper minecarts, chest minecarts, droppers and (optionally) dispensers move items far faster than vanilla — **32× throughput by default** (every 2 ticks instead of 8, 8 items instead of 1) — without replacing vanilla logic, so comparators and item sorters keep working. A TPS auto-throttle slows or pauses the engine before the server suffers, plus per-chunk / per-world / per-tick budgets and a player-activity radius.

- `/rapidhoppers` · `/rhoppers` · `/rh` — `i` info, `s` stats, `g` gui, `h` help
- `/rapidhoppersadmin` · `/rhadmin` · `/rha` — `rl` reload, `t` toggle [type], `sp` speed, `st` stack, `w` world, `th` throttle, `l` limit, `d` debug, `i`, `s`, `g`
- Clickable GUI control panel with live stats, full `rapidhoppers.*` permission tree, TabCompleter, configurable sounds, MiniMessage messages — no dependencies, everything configurable, changes saved back to `config.yml`

See [RapidHoppers/README.md](RapidHoppers/README.md). Build with `mvn -B clean package` in `RapidHoppers/` (JDK 25 required); an offline stub build + smoke tests run via `./build.sh`.
## HourGlass ⌛

Real **playtime tracking** for Minecraft **26.2** (Paper / Purpur / Folia), Java 25.
HourGlass counts both the **realtime** total since your first join and the **active**
time when you were actually doing something (idle is filtered out), and lets you pick
which of the two is the headline number. Stored as plain per-player **YAML** — no
database, no shading, no async driver surprises.

- `/playtime` (`/pt`, `/ptime`, `/hg`, `/hourglass`) — `total` (`t`) · `active` (`a`) · `session` (`s`) ·
  `first` (`fi`, `joined`) · `top` (`lb`, `leaderboard`) · `rank` (`r`) · `player` (`p`, `other`) ·
  `history` (`h`) · `milestones` (`m`) · `gui` (`g`) · `display` (`d`) · `info` (`i`) · `reload` (`rl`)
- `/playtimeadmin` (`/pta`, `/ptadmin`, `/hga`, `/hgadmin`, `/hourglassadmin`) — `info` · `set` · `add` ·
  `remove` · `reset` · `freeze` · `list` · `top` · `purge` · `export` · `stats` · `gui` · `reload`
- Session timer, first join, last seen, offline lookups, cached leaderboard with
  stable tie-breaking, configurable milestones (commands + title + sound), paginated
  admin GUI with ±time buttons and shift-click reset, live **boss bar / action bar**
  timer per player, 16 configurable sound events, CSV export tuned for Excel on
  Windows *and* LibreOffice on Linux
- Full `hourglass.*` permission tree with `.*` parent and explicit children, TabCompleter
  everywhere, MiniMessage `messages.yml`, `gui.yml` for every screen, `%playtime_*%`
  PlaceholderAPI placeholders, `HourGlassApi` + `PlayerMilestoneReachEvent` for other plugins
- Folia-safe single 20-tick timer via a region-aware scheduler, monotonic clock so NTP
  jumps and lag spikes can neither invent nor lose time, byte-identical behaviour on
  Linux, Windows and macOS

See [HourGlass/README.md](HourGlass/README.md). Build with `mvn -B clean verify` in
`HourGlass/` (JDK 25 required). A CI workflow that runs `tools/check_consistency.py`
plus the unit tests and `mvn clean verify` on Temurin 25 is provided at
`HourGlass/.github/workflows/build.yml`; copy `HourGlass/ci/root-workflow.yml` to
`.github/workflows/hourglass-build.yml` to activate it.

## Veltryx ⚡

The **all-in-one server core** for Minecraft **26.3** (Paper / Purpur / Folia), Java 25 —
custom economy, anti-cheat with anti-xray, custom category bans (`/offend`, DonutSMP-style),
the `/sus` investigation GUI and a full admin toolbox, all in one plugin. Version
**0.8.2**. Includes the public `VeltryxEconomy` API, exact cent-based
balances, and YAML **or** SQLite storage. For a damaged YAML economy, stop and
back up before following the [recovery instructions](Veltryx/README.md#recovering-a-damaged-yaml-economy).

- **`/rules`** — virtual German/English rule book; all players must agree once
  before playing. See [Veltryx's rules and agreement documentation](Veltryx/README.md#-server-rules-and-agreement-rules)
  for storage and integration limits.
- **`/kill`** — kills only the caller, including non-operators, after rules
  agreement; target arguments are rejected.
- **`/rank`** lists up to three active ranks. Operators assign labels with
  `/rank set <player> <id> [time]` and remove them with `/rank remove <player> <id>`.
  Edit `plugins/Veltryx/ranks.yml` to define labels. Multiple labels rotate above
  heads, in chat and in Tab; they grant no permissions or operator status. See the
  [rank documentation](Veltryx/README.md#-ranks-rank).
- **`/vote`** — operators create timed or manually closed polls, displayed on
  bossbars; players vote with `/vote <id> <option>`.
- **`/links`** — an initially empty menu configured in `plugins/Veltryx/links.yml`;
  clicking an entry sends a clickable URL in chat.
- **Christmas** — `/adventcalender` (`/adventcalendar`) gives daily shard
  rewards and unlocks a bound leather Christmas Hat with a custom model on day 24.
  Doors 6, 12, 18 and 24 also give Candy Canes. Yesterday's door needs 15 minutes online today,
  including day 24 catch-up on December 25. December also brings a configurable
  `/sell` bonus and client-only snowfall outside vanilla deserts. See the
  [Christmas event documentation](Veltryx/README.md#-christmas-event-adventcalender-collectibles)
  for Berlin-time rules, storage and rendering limitations. The combined
  [resource pack](Veltryx/resourcepack/README.md) contains the hat, candy cane
  and Void Totem; seasonal model appearance has not yet been visually verified.
- `/bal [player]` · `/pay <player> <amount>` · `/baltop`; `/eco` retains its
  balance, pay, top and admin commands.
- **`/sell`** — sell only items placed in the tray using explicit, editable
  per-material base prices in `sell-prices.yml`. Filled containers are returned
  after selling eligible contents. Many custom items can instead be auctioned,
  but owner-bound collectibles cannot be traded. `/shop`, `/store`,
  `/quickshop` and `/qs` are removed; the
  separate shard and spawner shops remain.
- **`/bounty`** — browse player-head bounties, check a player or add money to
  their bounty. A player killer receives it; environmental and mob deaths do
  not clear it.
- **`/settings`** — persistent natural-mob and phantom spawning, night vision,
  and auction purchase confirmation (on, off or a percentage of current balance).
  Other players and spawners can still spawn mobs nearby when a player opts out.
- `/ban <player> [duration] <reason>` — general custom bans (permanent when no duration;
  shadows vanilla `/ban`, never touches Minecraft's ban list) · `/offend <player> <reason>` —
  `xray/esp` = 30-day ban, `hacking` (fly, speed, killaura, …) = permanent,
  custom ban screen (reason, category, ban ID, expiry, staff, appeal URL) with the player's
  recent anti-cheat flags attached as evidence · `/bans` · `/unban`
- **Anti-cheat** — movement (fly — caught with *and* without sprinting, speed —
  sprint-jump chains and lag never false-flag, jesus, phase, timer — elytra and
  falling never false-flag), **server authority**: impossible movement is rolled
  back instantly, so speed/flight hacks physically cannot move.
  Combat (autoclicker, reach,
  multi-aura, aim), interact (fastplace, fastuse, reach) and X-Ray statistics with
  **block obfuscation** (hidden ores sent as stone). Ping/TPS aware at every step:
  tolerances scale with lag, checks skip on bad connections and auto kicks/bans only fire
  while ping and TPS are healthy — designed not to false ban. Creative, spectator
  and bypassed players are never checked. Flag → alert → kick → auto-ban
  escalation, fully configurable per check — and a second kick for the same
  check within 24h becomes a **ban** (permanent for hacking, 30 days for
  xray/esp), so repeat offenders don't just get kicked forever. Fly detection
  catches slow "no-fall" descents and bobbing too (~0.8s), speed only reports
  grounded movement (airborne = Fly), and Jesus is surface-only — divers and
  sea-floor walkers never flag. Anti-xray fakes only enclosed ores; its
  client-side updates are best-effort rather than packet-level protection.
  **Server authority without lag feel**:
  impossible movement is clamped smoothly (no rubber-band, players never bug
  out), isolated lag corrections are ignored entirely, and confirmed flight
  gets a gentle gravity pull — corrections never feed violation levels, so
  they cannot cause false bans.
- `/sus [player]` — suspicion GUI: players sorted by suspicion score, per-check violation
  levels, stored flag evidence, one-click teleport / freeze / kick / offend-xray / offend-hacking
- `/ah` browses searchable, sortable listings; the double-chest Your listings
  screen accepts items and a sign-entered total price, preserving their data.
  `/order` browses buy orders with total escrow and buyer collection (see the
  module README before upgrading). `/home`/`/sethome`/`/homes` provide homes;
  `/tpa`, `/tpahere` and `/tphere` send requests accepted with `/tpaccept`.
- **Shards (`/shard`)** — a second currency earned **1 shard per minute** of
  play (*"you earned 1 shard for playing the server"*). The shard shop sells
  the **Shard Spear** (native Lunge III, 90% less Lunge exhaustion),
  **Shard Trident** (hold and release Riptide III even when dry, with a 5s
  dry-only cooldown; wet use remains vanilla), **Shard Axe**
  (whole-tree felling, configurable log cap, always Silk Touch), **Shard Pickaxe** (3×3 with amethyst
  particles) at 400 shards each — self-destructing **48h after purchase** —
  plus the permanent **Void Totem** (150) that rescues you from the void.
  No way to buy shards with money: earned, paid or given.
- **`/shard spawners`** (also linked from the shard shop) sells permanent pig,
  sheep, cow, iron golem, skeleton, zombie and creeper spawners for **1,000
  shards each**. Right-click with a matching spawner to stack up to **1,024**;
  output scales in mob or inventory mode. Silk Touch returns the whole stack
  with its contents. Each component retains **20 pages × 45 slots**. Large
  stacks can cause severe lag, and normal non-light spawn rules still apply.
  Inventory mode uses
  the no-player-killer loot table; rolls that do not fit are discarded, and
  normal non-light spawn requirements still apply. Back up `spawners/` with world,
  player and market data. Actual spawner items can be listed in `/ah` with their
  identity intact; spawner orders cannot be created or filled.
  Protection plugins need to guard interactions and the `SpawnerSpawnEvent`;
  integrations that only check `CreatureSpawnEvent`
  cannot stop virtual loot. See the module README for details.
- **`/rtp` random teleport** — world picker (Overworld / Caves / Nether / End),
  **10 million block radius**, async **safe-block search** (never lava,
  fire, the void or the nether roof) and a **3 second countdown**. First-time
  players receive a safe Overworld RTP before the rules book opens; if it fails,
  they remain gated and it retries on their next login or plugin re-enable.
- **`/stats [player]`** — everyone can view their own or another recorded
  player's money, shards, deaths, PvP kills and playtime.
- **Stats display** — cash, shards, deaths, kills and playtime with hidden
  ordering numbers, prompt balance/stat updates and a configurable refresh
  interval. Other players optionally see only money below names; no stats are
  added to the tab list.
- **Money suffixes** — `k/m/b/t/q/d/g/l` represent consecutive thousand-fold
  steps from 10³ through 10²⁴; `/eco` balances and transfers retain exact cents.
  Back up economy data before upgrading and do not downgrade large balances.
- Admin toolbox: `/lookup`, `/freeze`, `/vanish`, `/staffchat`, `/mute`/`/unmute`,
  `/warn`/`/warns` (auto-escalation), `/notes`, `/report`/`/reports`, `/broadcast`,
  `/countdown` (optionally runs a console command at zero), `/clearchat`,
  `/slowchat`, `/ping`, `/tps`, `/veltryx reload`
- Full `veltryx.*` permission tree, TabCompleter everywhere, MiniMessage `messages.yml`,
  Folia-safe scheduling, `VeltryxEconomy` developer API. Config and messages
  **auto-update** with new default keys after plugin updates while keeping your values.

See [Veltryx/README.md](Veltryx/README.md) for full commands, permissions, configuration,
storage and API details. Build with `mvn -B clean verify` in `Veltryx/` (JDK 25 required);
an offline stub build + regression tests run via `./build.sh`. Its jar is
**test-only, not deployable**: stub bytecode can be incompatible with the real
API, and SQLite is not shaded. Offline consistency checks:
`cd Veltryx && python3 tools/check_consistency.py`. A CI workflow template is
included at `Veltryx/.github/workflows/build.yml`; copy it to the repo root
`.github/workflows/` to activate it (requires GitHub workflow permission).

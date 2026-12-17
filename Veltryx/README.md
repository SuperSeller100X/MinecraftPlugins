# Veltryx ⚡

**The all-in-one server core for Minecraft 26.3 (Paper / Purpur / Folia), Java 25.**

Veltryx powers your server with one plugin: a custom **economy**, a serious
**anti-cheat** (with anti-xray), a **custom ban system** (`/offend`, the
DonutSMP-style one-hit ban), the **`/sus` investigation GUI** and a full
**staff toolbox**, player markets, bounties, player settings, homes, shard
tools, and custom spawners.

- Version: **0.8.2** · targets Paper API 26.3 and Java 25 ·
  `folia-supported: true`. The descriptor declares `api-version: 26.2`, but
  compatibility with older servers has not been verified; 26.3 items are
  filtered out when the server does not recognize them.
- Storage: **YAML** (default) or **SQLite** — one config switch
- No required dependencies. Vault bridge and PlaceholderAPI hooks are planned.

**Upgrading from a damaged YAML economy?** Version 0.8.2 preserves the file and
provides safer writes, but cannot reconstruct missing balances. Stop and back up
before following the [economy recovery steps](#recovering-a-damaged-yaml-economy).

---

## ✨ Features

### 💾 Server backup (`/backup`)

An operator player or an operator console (including RCON) can run `/backup`. A permission
node or a cosmetic rank alone does not grant access. If another plugin owns
`/backup`, use `/veltryx:backup`. The command takes no arguments and copies
regular files under the **server process working directory** into a ZIP on a
background worker. By default this is `plugins/Veltryx/backup.zip`, using
Veltryx's actual data directory. The outcome is logged and, where possible,
sent to the initiating player or console. RCON requests receive the start
message only; check the server log for completion. Only one Veltryx backup
runs at a time.

Change the output *folder* in `plugins/Veltryx/config.yml`, then run
`/veltryx reload` (or restart):

```yaml
backup:
  folder: ""            # empty = Veltryx data folder
  # folder: "backups"   # relative to the server working directory
  # folder: 'C:/server-backups'  # absolute paths also work, including on Windows
  min-free-mb: 512      # reserve this much destination space; 0 disables the check
```

Every successful run writes `backup.zip`; on subsequent runs the previous
archive is retained as `backup.previous.zip` in the same folder. **Only one
previous archive is retained:** copy backups to another location before later
runs if you need a history. The destination's `backup.zip`,
`backup.previous.zip`, `.veltryx-backup.lock`, and `.veltryx-backup-*.tmp`
files are excluded so a ZIP cannot include itself. A Minecraft world's
`session.lock` beside `level.dat` is also omitted; it is a transient lock, not
world data, and may be unreadable while the server is running. Other files
named `session.lock` and archives elsewhere in the server directory are not
excluded. A new ZIP is staged and flushed before
atomic replacement; the destination must support atomic moves. If publication
fails, check the log and the retained files: the earlier ZIP may be named
`backup.zip` or `backup.previous.zip`, and a complete temporary ZIP may also
remain. Never delete or overwrite these until reviewed. A run may require space
for the new ZIP, the current ZIP and the previous ZIP at once. Veltryx checks
that the destination retains at least 512 MiB free by default and aborts below
that threshold or if free space cannot be determined; `backup.min-free-mb`
changes it, and `0` disables the check.
This is best-effort, not a disk reservation: quotas, concurrent writes or a
filesystem that reports space inaccurately can still fill a disk. Compression
and copying also use CPU and disk I/O; run backups at quiet times where possible.

**Important limitations:** This is a live file copy, not a consistent snapshot.
It does not flush the server or stop players, and it can miss unsaved in-memory
data or copy inconsistent worlds and databases (including SQLite WAL files).
Detected changes during an individual read are reported, but no warning does
not prove consistency. Unreadable files, symbolic links and special files make
the backup fail rather than silently omitting them. External world/plugin
folders, remote databases, and files outside the working directory are not
included; ZIP does not preserve ownership, ACLs or Unix executable permissions.
For a dependable backup, stop the server cleanly and use an offline filesystem
backup and appropriate database dumps. If Veltryx cannot start, `/backup` is
unavailable; use an external backup tool instead.

The archive can contain passwords, keys, player data and logs. Restrict access,
store a separate copy off the server/disk, and test restoration on a disposable
server. The default local ZIP does not protect against failure of that disk.

### 📖 Server rules and agreement (`/rules`)

- Every player, **including returning players and operators**, must explicitly
  agree once before playing. After the client loads the world—and, for a new
  player, the starting teleport succeeds—the rules open as a **virtual book**:
  no book is added to, removed from or stored in the player's inventory. Paper's
  client-ready event has a 60-tick timeout.
  `/rules` opens it again. The client's German locale starts in German; other
  locales start in English. Use the book's language buttons or `/rules de` and
  `/rules en` to switch. Click **ZUSTIMMEN** / **I AGREE** on the final page,
  or type `/rules agree` after the book has opened. If another plugin owns
  `/rules`, use `/veltryx:rules`; the book's buttons use that namespaced command.
- The book prohibits hacking, spam and self-advertising; it says voice chat is
  for users **aged 12 or older**, and warns that violations can lead to a ban
  depending on the violation. This is a player-facing notice, **not** new
  punishment logic or age verification. Existing moderation is unchanged.
- Until agreement, Veltryx blocks normal movement (including looking around),
  chat, other commands, inventory actions, combat and world interactions. It
  prevents item/experience pickup and passive shard income, protects the player
  from damage and hunger, and dismounts an already-mounted player when the book
  opens. The player can close the book and reopen it with `/rules`; closing is
  not agreement. Shard income resumes on its next regular tick after acceptance.
- Agreement is stored per UUID in `plugins/Veltryx/rules-agreements.properties`,
  separately from the YAML/SQLite economy backend. Back up this file with the
  rest of Veltryx's data. Writes are synchronous and serialized, and finish
  before a player is unlocked; slow storage or many simultaneous first-time
  agreements can briefly delay player regions. A write failure keeps that player
  gated and they can retry once the storage problem is fixed. If the file cannot be read or is malformed, Veltryx
  refuses to overwrite it and keeps players gated: check the server log, restore
  or repair the file, then restart Veltryx. A missing file starts with no
  agreements, so deleting it or omitting it from a restore makes everyone agree
  again. Filesystems without atomic replacement use a normal replacement.
  Edit or restore the file only while the plugin is stopped.
- This gate operates through server events while Veltryx is enabled; plugins
  that ignore cancellation, proxy-level commands, external voice-chat services
  or other integrations can bypass it. The book does not verify a player's age
  or independently block voice chat. Test the actual server and integrations
  before relying on the gate.

### 🏷️ Ranks (`/rank`)

- `/rank` lists your labels and each temporary label's remaining time. Everyone
  starts as **Player** (the fallback when no defined, active rank is assigned),
  including operators. Default IDs include **Owner**, **Admin**, **Moderator**,
  **Contributor** and **OG**.
- Operators and console can assign **up to three ranks at once** with
  `/rank set <player> <rank-id> [time]`. Each assignment is independent: setting
  an existing rank updates only its duration, and setting a fourth different
  rank is refused until one is removed. For example:

  ```text
  /rank set Alex Contributor
  /rank set Alex Moderator 7d
  /rank set Alex OG
  /rank remove Alex Moderator
  ```

  A temporary rank expires independently; other ranks remain. Only when no
  active, defined rank remains does **Player** appear. `/rank set Alex Player`
  explicitly clears all assigned ranks. Durations accept seconds or `s`, `m`,
  `h`, `d`, `w` (e.g. `30s`, `2h`, `1w`), or `perm`. Targets can be online or
  previously seen. If another plugin owns `/rank`, use `/veltryx:rank`.
- Edit `plugins/Veltryx/ranks.yml` to define or rename **available labels**,
  then `/veltryx reload` or restart; use `/rank set` to assign them:

  ```yaml
  ranks:
    player: "Player"     # required fallback ID
    og: "OG"
    vip: "VIP Plus"      # assigned with /rank set Alex vip
  ```

  IDs use 1–12 ASCII letters, digits or underscores; plain-text labels have
  1–32 characters. Up to 64 IDs are supported. The file is copied only when
  absent; invalid edits keep the last valid catalog. If a definition is removed,
  its assignment is hidden but retained (and still occupies one of the three
  slots) until removed or expired; restoring the definition restores it.
  `/rank remove Alex vip` also removes a no-longer-defined ID.
- One decorated rank badge is shown at a time above heads, in Tab and in chat.
  Multiple active ranks cycle in assignment order, about **three seconds per
  rank**: `✦ [Contributor] ✦ Alex` → `✦ [Moderator] ✦ Alex` → `✦ [OG] ✦ Alex`.
  Built-in ranks have their own bold RGB gradients and star accents; custom IDs
  get a stable colorful palette. Labels stay literal text, not formatting code,
  and the badge needs no resource pack. The carousel starts with the first
  available assignment on join; a single rank stays visible. Head/Tab refreshes
  normally run once a second, so packets and chat can briefly differ during a
  transition or under lag. Expired, removed or undefined ranks drop out; Player
  appears only when no active, defined rank remains. Assignments **do not grant
  permissions or operator status**; an Owner label cannot administer ranks.
  Separately, an operator may configure cosmetic skin entitlements in
  `skins.yml` (below).
- Head labels use single-rank client-only scoreboard teams, and Tab uses
  per-viewer packets, without changing server teams or permissions. These
  displays are independent of scoreboard settings. Other team/name-tag/Tab/chat
  plugins may override or duplicate labels. Veltryx preserves the existing Tab
  name as a base, respects hidden players and removes its client-only labels on
  disable. The bridge targets Mojang-mapped Paper/Purpur/Folia 26.3; changing
  internals may require an update.
- Back up `plugins/Veltryx/ranks.properties` independently of the economy store.
  Existing single-rank files load unchanged. Writes are synchronized and
  write-through; failed writes do not publish changes. Malformed files are not
  overwritten: check logs, repair or restore while stopped and restart. Older
  plugin versions cannot read multi-rank assignments; keep a backup and do not
  downgrade after writing them. Rank expiry uses wall-clock deadlines,
  including while players are offline.

### 🎨 Item skins (`/skins`, `/skin`)

- Hold the matching item in your **main hand**, then choose an owned skin in
  `/skins`, or use `/skin equip <skin-id>` (display names also work). The GUI
  previews are read-only. Applying changes only the existing item's model; it
  does **not** give an item, replace its enchantments/metadata or impose a
  cooldown. The item material must match the skin. Owner-bound collectibles
  are protected from model changes.
- An operator or console grants a skin to an online or previously seen player
  with `/skin give <player> <skin-id>`; `/skin revoke <player> <skin-id>` removes
  the direct grant. Revocation does not remove separate rank-based access.
  Direct grants are saved by UUID in `plugins/Veltryx/skin-ownership.properties`;
  back it up, and edit/restore it only while the plugin is stopped. A corrupt
  file fails closed rather than being overwritten.
- Operators can configure automatic access in `plugins/Veltryx/skins.yml`,
  then run `/veltryx reload`. Each skin supplies a name, matching Bukkit item
  material, namespaced resource-pack item model and comma-separated rank IDs:

  ```yaml
  skins:
    custom_sword:
      name: "Custom Sword"
      material: DIAMOND_SWORD
      model: "example:custom_sword"
      ranks: "CONTRIBUTOR,MODERATOR"
  ```

  Use `ranks: ""` for direct-grant-only access. Add other skins by adding their
  model to the server resource pack and defining them here; existing files are
  copied only if absent, and invalid edits keep the last valid definitions.
  **OG never grants skins automatically**, including when an older `skins.yml`
  lists `OG`; that file is not rewritten. Other configured ranks still grant
  skins, including to players who also hold OG. A rank entitlement lasts while
  the player holds that rank. Already-applied appearance stays on the item
  after a rank expires, a grant is revoked, or the item is traded. These
  cosmetic ranks do not provide gameplay permissions.
- **Theo Trident** (`theo_trident`) is not automatically granted by OG. By
  default an operator grants it with `/skin give <player> theo_trident`; a
  directly granted Theo skin, including an alias of its model, can be equipped
  without any rank. Alternatively, a configured non-OG rank can grant it
  automatically to a player who also holds OG. **Shard Trident is a shard-shop
  item, not a skin**; it is sold with its own model and abilities. Old skin definitions
  for its ID or model are ignored without rewriting `skins.yml` or deleting old
  grant records. Appearances already applied to items are not removed.
- Host the combined [resource pack](resourcepack/README.md). Both trident
  projects contain their own embedded textures; the pack uses item models
  without changing ordinary vanilla tridents. Held and inventory models use
  fallback poses because the uploaded files contain no display poses. Their
  appearance needs verification in a real 26.3 client. Vanilla uses a separate
  renderer for a **thrown trident**, so its in-flight model/texture is not
  guaranteed to match the equipped skin.

### 🗳️ Voting (`/vote`)

```text
/vote create "Next event?" PvP Build "Treasure hunt" --time 5m
/vote list
/vote 1 PvP
/vote 1 3
/vote close 1
```

Operators or the console create and close votes; ordinary players can list
and cast them with `veltryx.vote` (default true). A bossbar for online players,
including new arrivals, contains the question, options and counts; long text
may be truncated by the client, so use `/vote list` for the full details.
Creation reports an ID; use that ID, or a quoted question, to vote. Select an
option by name or its 1-based number. Each player gets one ballot per vote and
may change it while the vote remains open. Closing announces the final counts.

Quote questions or options containing spaces. There can be up to eight active
votes, each with 2–8 distinct options; questions are limited to 48 characters
and options to 20. `--time` is optional: without it, an operator closes the
vote manually. A timed vote closes after 1 second to 30 days; use a single
value such as `30s`, `5m`, `1h30m` or `01:30`. Votes and ballots are held in
memory and are **not resumed after a server/plugin restart**. If another plugin
claims `/vote`, use `/veltryx:vote`. On Folia, close votes before hot-unloading
and wait for the bars to disappear; otherwise marked stale bars are cleaned up
on the next enable or reconnect.

### 🔗 Server links (`/links`)

`/links` opens a read-only menu. It is **empty by default**: edit
`plugins/Veltryx/links.yml` and uncomment/adapt the example there, then run
`/veltryx reload`. Each entry has an HTTP(S) `url` and optional `name`, item
`icon`, and zero-based `slot` (0–53); names can use `&` color codes. Omitted
slots are assigned automatically, and the menu grows to six rows as needed.
Invalid edits are logged and leave the last valid menu active. The file is
created only when missing, so reloads never overwrite your edits.

Minecraft inventory clicks cannot directly launch a browser. Clicking a menu
item closes the menu and sends a clickable chat link; click that link and
accept the client's usual confirmation. Clients with web links disabled cannot
open it this way. The rules agreement and `veltryx.links` permission still apply.

### 🎄 Christmas event (`/adventcalender`, `/collectibles`)

- Dates use **Europe/Berlin**, independently of the server's local timezone or
  Minecraft time. `/adventcalender` (also spelled `/adventcalendar`) opens 24
  doors. From December 1–24, today's door is free; yesterday's requires
  **15 minutes online today**, across sessions. Older and future doors cannot
  be claimed. On December 25 the calendar stays open only to catch up day 24
  under that same rule; it closes on December 26. Each door can be claimed once
  per player per year. The day and eligibility are checked again on click.
- Days 1–23 award **10 shards**, or **25 shards** on multiples of three.
  Day 24 permanently unlocks the **Christmas Hat** collectible instead of
  shards. `/collectibles` lists owned collectibles: select the hat, then
  **Give**, to receive a UUID-bound leather cap with the custom hat model.
  Existing owned paper hats are converted when checked. Giving it again has a
  per-player, per-collectible **10-minute** cooldown; an empty inventory slot
  is needed. The cooldown is saved before delivery, so an exceptional delivery
  failure may still consume it. Ownership remains after death and is not
  restricted to December.
- Doors **6, 12, 18 and 24** also give one **Candy Cane**, without replacing
  their existing shards or hat. The bonus applies to claims made after this
  version is installed; old claims are not re-awarded. Eating takes **4 seconds**,
  restores **10 hunger points** (five bars), and fills saturation up to the new
  hunger level. Even a full player can eat one. For **400 ticks** (20 seconds
  at 20 TPS), sprinting is **20% faster**; walking is unchanged. Eating another
  refreshes the timer. The effect ends on logout and is not persisted. Veltryx's
  speed check accounts for the modifier; other anti-cheat plugins may need their
  own configuration. On Folia, avoid hot-unloading during an active boost:
  if entity cleanup cannot run, the player may need to reconnect or the server
  to restart. Actual Folia and third-party anti-cheat behavior remain untested.
- If the inventory is full, the candy reward remains pending: free a slot and
  use `/adventcalender` again, even outside December. The claim, shards/hat and
  pending candy are committed together. Reservation and Minecraft's inventory
  save cannot be one transaction, so an exceptional delivery failure or crash
  between them can lose the item; check logs and replace it manually if needed.
- While Veltryx is enabled, bound items cannot be dropped, traded, sold,
  auctioned, put into containers or moved to another player through normal
  server events; valid items are retained on death. Unowned or invalid copies
  are removed during inventory checks. As with other server-event protections,
  plugins that ignore cancellation, external inventory editors and staff
  commands can bypass this: test integrations on your server.
- All December, `/sell` adds a configurable **10%** by default (`5` gives
  5%, `0` disables it). The percentage applies to the full eligible sale,
  rounded half-up to cents once, not to auctions or player payments. Reload
  config changes with `/veltryx reload`.
- December also enables a **client-only snowfall overlay** in normal worlds:
  non-desert biome cells are presented as snowy plains, while vanilla
  `minecraft:desert` cells remain desert. World biomes, weather and blocks are
  not changed. Snow is shown during normal precipitation and extends an
  observed storm visually by up to 90% of its observed duration. It does not
  create snow layers in warm biomes; client biome colors and sounds can change.
  Custom desert-like biomes are not automatically excluded. Set
  `christmas.snow-enabled: false` and reload to disable this overlay and the
  visual weather extension.
- The overlay uses version-specific 26.3 biome packets. If unavailable, it is
  disabled and a warning is logged. Biome restores on config reload capture
  current data, but a hot plugin disable uses cached snapshots which may be
  stale if another plugin changed a biome; reconnect to restore the current
  server view. Personal-weather cleanup on Folia hot unload may also require a
  reconnect or re-enable. Other weather or biome-packet plugins can conflict.
  Paper packet behavior has been exercised headlessly; **visual appearance
  and actual Folia behavior still need testing** on your server and client.
- Host the combined **[combined resource pack](resourcepack/README.md)**
  at an HTTPS URL and set its URL and SHA-1 in `server.properties`. The hat and
  candy models have not yet been visually verified in a 26.3 client; test the
  hat's worn placement too. Players without the pack do not see custom models.

### 💰 Economy (`/eco`)

Exact cent-based balances (no floating point drift), persistent across
restarts and shared by every future Veltryx module through the public
`VeltryxEconomy` API.

- `/bal [player]` · `/balance [player]` · `/money [player]` — check your own
  balance or that of a player the server has seen before.
- `/pay <player> <amount>` — pay an online player (`1.5k`, `2m`, `$1,000` all parse).
- `/baltop` — money leaderboard.
- `/eco [balance|pay|top|give|take|set|reset]` remains the economy hub;
  `/eco pay` and `/eco top` still work, as do the old multi-argument
  `/bal pay ...` and `/bal balance <player>` forms. A single `/bal` argument
  is now a player name: use `/baltop` or `/eco top` for the leaderboard.
- `/eco give|take|set <player> <amount>` and `/eco reset <player>` — admin management.
  If another plugin claims a command, use its `veltryx:`-prefixed form, for
  example `/veltryx:pay`. Explicit permission denials still apply.
- Starting balance for new players and configurable minimum transfer.
  `/eco` amounts support case-insensitive `k/m/b/t/q/d/g/l`, where the
  multipliers are respectively **10³/10⁶/10⁹/10¹²/10¹⁵/10¹⁸/10²¹/10²⁴**.
  Balances and transfers use exact arbitrary-precision cents; untrusted amount
  inputs are limited to 160 characters and sub-cent results round half up.
  Auction listings, buy orders and bounties also use exact totals; individual
  server sell prices have their own bounds.

### 🛒 Selling to the server (`/sell`)

- `/sell` opens a **45-slot deposit tray**. Place or shift-click items into
  the tray and click the green pane, or **close the tray**, to sell eligible
  deposited items. It never scans the rest of your inventory. Take an item
  back out before closing if you do not want to sell it. Unsellable items and
  items from a failed sale are returned on close; overflow is dropped with the
  player's ownership. Closing on disconnect also attempts the sale. If a drop
  is rejected or fails, the undelivered items are kept in memory and retried
  when the player reopens `/sell` or reconnects. A return whose outcome cannot
  be determined is not retried automatically, to avoid duplication; an admin
  must review it. Open trays and pending returns are not crash-persistent, so
  resolve them before reload or shutdown.
- `plugins/Veltryx/sell-prices.yml` is the editable **material-to-base-price
  list** in dollars per item. The bundled list covers every non-legacy item
  material in the target Paper version, including non-survival items. A zero
  price disables sale of that material. A missing material is unsellable and
  never receives a generic fallback. A malformed or out-of-range price rejects
  the reload and keeps the last valid list; if no valid list has loaded, sales
  are disabled. Fix the file and run `/veltryx reload`. New materials from
  future server versions must be priced explicitly. Defaults are starter
  values, not a guarantee of a balanced economy; audit them for your server.
  Custom prices from the removed `shop.yml` are not automatically imported
  into this new file.
- The payout is the sum of individual stack prices. Enchantments increase
  their configured base; durability loss decreases it. Containers with items
  inside are **returned** with the sellable contents removed; nested
  containers are returned too, and protected or unpriced contents stay
  inside. Empty containers themselves can be sold. If there is insufficient
  room for all returned containers, the sale does not proceed. Unopened
  loot-table containers must be opened first; their unknown contents are not
  sold as if empty.
- Spawners, shard tools, renamed or lore-bearing items, and items with plugin
  tags, custom models, attributes or unbreakable data are not sold to the
  server; many can be listed in `/ah` instead, but owner-bound collectibles
  cannot. Named filled containers may still sell
  eligible contents because the container itself is returned. Containers with
  plugin identities or unknown block-entity data are left untouched. No
  generic test can identify every untagged third-party custom item, so audit
  other plugins' items before enabling sales. Sale credit and player inventory
  are separate writes, so an abrupt crash between them can require review.
- `/shop`, `/store`, `/quickshop` and `/qs` have been removed. The **shard
  shop and spawner shop remain** available via `/shard shop` and `/shard spawners`.

#### Sell-price defaults and upgrades

The bundled defaults are starting points for a high-balance economy, such as
one where wealthy players hold $1–100 billion. Values vary with natural rarity,
repeatable farms, villager trades and crafting rather than following a single
multiplier. Sand and red sand are **$35** each, sugar cane **$18.50**, bamboo
**$14**, iron **$72**, emerald **$650**, diamond **$4,250** and a totem
**$3,900**. Some higher-end **plain-item base prices**, per item, are:

| Item | Default sell price |
| --- | ---: |
| Dragon egg | $100,000,000 |
| Elytra | $75,000,000 |
| Netherite block | $27,000,000 |
| Heavy core | $12,000,000 |
| Enchanted golden apple | $6,000,000 |
| Netherite ingot or mace | $3,000,000 |
| Ancient debris or netherite scrap | $750,000 |
| Trident | $350,000 |
| Nether star | $75,000 |

Rare ores, dragon heads, structure music discs and other exploration rewards
also have higher defaults. The spawner entry is **$0**; spawners cannot be
sold through `/sell` even if a custom file assigns a positive price.

Diamond armor sold by villagers is valued below the diamonds used to craft it;
the non-villager diamond spear and rare diamond nautilus armor retain higher
values. Netherite equipment and the mace have bases intentionally below their
rare ingredients to leave room for enchantment premiums; netherite equipment
remains above diamond equipment. The plain bundled prices are checked against
modeled recipe and transformation inputs, but this is not a runtime cap or a
guarantee of safe prices. Enchantments add **12% of base per total level**
without a buy-price cap, and positive-priced items pay at least one cent. For
example, an undamaged elytra with Unbreaking III and Mending I pays
**$111 million**, above its $75 million base. Wear reduces the payout. Review
the higher prices against your actual economy, especially renewable drowned and
wither farms, large custom spawner farms, trades, custom loot and possible
duplication or enchantment arbitrage.

The pricing change affects **only the sell list**: player balances, starting
money and other costs are not multiplied. For example, the new-install defaults still give
$100 starting money and charge $1,000 for the first extra home slot, while a
stack of 64 sugar cane sells for $1,184. Review those settings and any other
plugins' prices before adopting the higher scale.

**Existing `sell-prices.yml` entries are never automatically repriced** —
including old bundled values, customized prices and zeroes. New installations
use the rebalanced list. For example, an existing `ELYTRA: "935000.00"` stays
at $935,000 until an administrator deliberately changes it to `"75000000.00"`
or another value. On startup and `/veltryx reload`, synchronization can add
missing bundled materials to an existing file; doing so may make a formerly
unpriced material sellable. To keep a material disabled, set its price to
`"0.00"` rather than deleting it. If ordinary sand cannot be sold, check the
active file's `SAND` entry: a configured zero is preserved and disables it.
After editing a price, run `/veltryx reload`. The bundled list includes
non-survival materials, so audit it before enabling sales.

To adopt the new defaults on an existing server, back up
`plugins/Veltryx/sell-prices.yml` first. Extract the new template to a **separate**
file, adjusting the jar path to your installed filename:

```sh
unzip -p plugins/vx-0.8.2.jar sell-prices.yml > sell-prices.rebalanced.yml
```

Compare the two files and deliberately copy in the prices you want, preserving
customizations and explicit zeroes, then run `/veltryx reload`. Replacing the
whole existing file opts into all new defaults and discards all custom values;
do that only if intended and after taking a backup. Custom prices from the old
`shop.yml` are not imported. If a file uses inline maps, quoted or duplicate
keys, invalid YAML, or another format that cannot be merged safely, Veltryx
logs a warning and leaves it untouched; adjust it manually before retrying.
Ordinary block mappings preserve existing values and comments. Filesystems
without atomic replacement use a normal replacement; keep backups in either case.

### 🎯 Bounties (`/bounty`)

- `/bounty` opens the paginated player-head board; `/bounty <player>` checks
  a target; `/bounty <player> add <amount>` adds money from your balance to
  that player's bounty. Amounts are exact cents and multiple contributions add
  together. The target must be known to the server and may be offline.
- When a player is killed by another player, the killer receives the full
  bounty and the bounty is cleared. Environmental, mob and self deaths, and
  cancelled death events, leave it in place. Account and bounty changes are
  persisted together in YAML or a SQLite transaction.

### ⚙️ Personal settings (`/settings`)

Each player can toggle natural mob spawning attributed to them, phantom
spawning for them, and persistent night vision. Settings are saved across
restarts. Turning off natural spawning removes that player's chunks from
Paper's natural-spawn selection; **other players, spawners, and other spawn
mechanisms can still produce mobs nearby**. Phantom spawning is also blocked
while natural mobs are disabled. Night vision avoids overwriting an existing
external effect and removes the effect when the plugin owns it.

Auction purchase confirmation cycles between **on**, **off**, and
**percentage**. Percentage mode opens a client-only sign for a whole-number
threshold from 1 to 100: confirmation appears when the listing total is at
least that percentage of the buyer's **current balance**. Existing preferences
upgrade to confirmation on by default.

### 📊 Stats display

`/stats` shows your money, shards, playtime, deaths and PvP kills; use
`/stats <player>` to view another online player or a previously recorded
player while offline. Everyone has `veltryx.stats` by default, including
access to other players' shard balances. Hidden online players are omitted
from name suggestions and cannot be queried by viewers who cannot see them.
Console must supply a player name. Offline names come from Veltryx's locally
stored profiles, not a remote name lookup; if a name was reused, the most
recently seen matching profile is selected. Messages can be customized in
`messages.yml`. If another plugin owns `/stats`, use `/veltryx:stats`.

The command uses the same balances and Veltryx-tracked stats as the sidebar,
including the current online session. Kills count player-versus-player kills;
deaths count all deaths. These are Veltryx's records since tracking began,
not imported lifetime vanilla statistics. `/stats` works even if scoreboards
are disabled or unavailable.

The sidebar shows cash, shards, deaths, kills, and playtime without visible
ordering numbers. Money and shard changes schedule a refresh on the next
player tick; death/kill changes refresh affected displays. Playtime uses the
periodic `scoreboard.update-seconds` interval (default **1** on new installs).
Existing configured values are preserved on upgrade, so change an older
`20` to `1` if faster playtime updates are wanted. `scoreboard.nametag`
controls whether **other players' money only** is displayed below their names.
No stat suffix is added to names in the tab list, and a viewer's own score is
not added to their below-name board. Veltryx uses a separate scoreboard for
each viewer; test compatibility with other scoreboard/team plugins. Folia
26.3 currently disables Bukkit's scoreboard API: if it rejects the stats
board, Veltryx logs a warning and disables the sidebar and money below names
instead of repeatedly failing. Rank labels remain available independently.

### 🏷️ Auction house & orders (`/ah`, `/order`, `/orders`)

- **`/ah`** opens a sparse listing browser. Search item names or material IDs,
  cycle sorting by name A–Z/Z–A or price low–high/high–low, and click the chest
  for a paginated double-chest **Your listings** view. Place an inventory item
  or cursor stack into an empty listing slot and enter the **total stack
  price** in the client-only sign editor. No real sign block is placed. If a
  prompt cannot open, wait or move and try again; an unreclaimed draft remains
  in Your listings. Pending drafts persist across restarts. Click an active or expired listing to
  reclaim it; click a draft to enter its price or shift-click it to reclaim.
  `/ah mine` opens your listings; `/ah sell <price>` remains a shortcut for listing the held stack. Defaults are 20 listings and
  48 hours; pending drafts count toward the limit.
- Listings store serialized item data, including names, lore, enchants,
  components and NBT, rather than recreating the item from its material. The
  original is delivered on purchase or reclaim; preview labels do not change
  the stored item. Buyers are prompted according to `/settings` and stale
  listings are rechecked at purchase.
- **`/order`** (and `/orders`) opens the buy-order browser. Click **Create an
  order**, then the item icon to browse all item materials recognized by the
  server, or choose a material from your inventory. Set the quantity and click
  **Total price** to type the total in chat. Confirm to escrow that total.
  The direct syntax is **`/order <item> <amount> <total-price>`**; `/order mine`
  manages yours. Price prompts are cancelled by typing `cancel`, opening a new
  market menu, disconnecting or starting another Veltryx input prompt.
- Both commands interpret the entered price as the **whole listing/order**,
  not a per-item price. There is no fixed maximum monetary price; exact cents
  and `k/m/b/t/q/d/g/l` suffixes are supported (inputs have a 160-character
  safety limit). The minimum is $0.01. The order quantity limit remains 23,040.
  Partial fills divide the total in exact cents; the first remainder items get
  one extra cent, and the unfilled value is refunded on cancellation. Expired
  orders are closed and refunded lazily when an order browser is opened.
  For totals smaller than the item quantity in cents, later fills can pay $0;
  the order browser shows both normal and shift-click payouts before selling.
- Sellers can fill orders from their inventory. In your orders, **left-click
  to collect supplied items** and **right-click to cancel** and refund the
  unfilled remainder. Claims persist across logout, restart, cancellation and
  expiry; full inventories collect partially. Orders track **only a material**
  and accept **plain items only**: custom, enchanted, damaged or other
  metadata-bearing variants cannot fill them. Spawner orders are not allowed;
  old spawner orders cannot be filled but can be cancelled. Ordinary potions
  with effect data and custom items belong in `/ah`. Eligible plain stacks are
  used without consuming other variants.
- `/ah` can list an actual identity-bearing spawner because the original stack is
  serialized intact. Its contents remain in the separate spawner storage;
  back up that storage together with the market. Old material-only spawner
  auction records still fail closed and require administrator review rather
  than recreating an identity-less item.
- **Upgrade carefully:** existing auction records already store a total and
  remain material-only; existing per-item buy orders are migrated to the same
  original total and remaining escrow. New commands now interpret the typed
  price as a total, so update any player guidance or customized message
  templates that say “each”. **Do not downgrade** after creating new
  listings/orders: older versions cannot read their full prices or item data.
  Earlier beta versions also recorded fills without delivering purchased
  items. Historical fills have **unknown delivery/compensation status** and
  are not automatically made claimable; back up and reconcile them manually.
  Player inventories, economy and market storage are not one crash-atomic
  transaction. An abrupt crash or disk failure during a trade can require
  administrator review. Ordinary save/payment errors trigger best-effort
  rollback; a rollback failure is logged for administrator reconciliation.

### 🏠 Homes & teleporting (`/home`, `/tpa`, …)

- **`/home` or `/homes`** opens numbered home slots. Click an empty unlocked
  slot to set it; on a saved home, left-click to teleport, right-click to
  update, shift-left-click to delete, or shift-right-click for icons and the
  manage/rename screen. Updating or deleting from the GUI asks for
  confirmation. Renames are typed in chat (or `cancel`). The icon picker
  pages through Minecraft item materials.
- **`/sethome [slot|name]`** sets the first empty unlocked slot if omitted;
  **`/home <slot|name>`** teleports, and **`/delhome <slot|name>`** deletes
  without losing the slot. For names that match a subcommand, use the slot or
  `/home go <name>` instead. `/home manage <slot|name>` opens the management
  screen; `/home rename <slot|name> <new-name>` renames directly.
  `/buyhome [amount]` buys permanent extra slots, while `/home price [amount]`
  and `/home info` show their cost and capacity. The GUI also buys one slot.
- New configurations provide **four free slots**; the first purchased slot
  costs **$1,000**, then each successive purchased slot costs **1.25×** the
  previous ($1,250, $1,562.50, …). By default up to 25 may be bought at once;
  `home.max: -1` means no configured limit, subject to a 10,000-slot safety cap.
  The largest effective `homesgui.slots.<number>` permission grants that many
  additional slots on top of free and purchased capacity; the prefix is
  configurable. Existing homes remain accessible if the configured cap is
  lowered. Deleting a home never removes purchased capacity.
- **Upgrades:** existing Veltryx named homes, locations and icons are retained
  and assigned stable numbered slots; capacity for existing homes is inferred
  without depending on temporary permission bonuses. Inferred purchased slots
  count toward the price tier; old deleted homes cannot be reconstructed.
  Existing `home.free` and `home.max` settings are preserved, so an old
  installation may still have three free slots and a 45-slot cap. The old
  `home.price-step` setting is no longer used; adjust `home.first-extra-slot`
  and `home.multiplier` instead.
  This does **not** import data from the separate HomesGUI plugin. Back up
  Veltryx data before upgrading. Charging and saving slot capacity are
  separate writes: failures attempt a refund, but a crash between them can
  require administrator reconciliation.
- **`/tpa <player>`** asks to go to them; **`/tpahere <player>`** and
  **`/tphere <player>`** ask them to come to you. All three are requests,
  even when sent by an operator: the recipient must use **`/tpaccept`**.
  The legacy no-argument `/tp` and `/tphere` also accept the newest request,
  but `/tp` may belong to Minecraft or another plugin; `/veltryx:tpaccept`
  is the unambiguous form. `/tp <player>` remains an instant staff teleport
  requiring `veltryx.tp`.
- Requests use `veltryx.tpa` (default true, subject to explicit permission
  overrides), expire after 60s by default and replace older requests to the
  same recipient. The default 10s send cooldown is **per target**: asking B
  does not reset the cooldown for A. Both durations are configurable.

### 🛡️ Anti-cheat

Server-side detections that auto-escalate: **flag → alert staff → kick →
automatic ban**, all configurable per check. Anti-cheat respects **ping and
TPS** at every step — tolerances scale up on laggy connections, checks are
skipped entirely on terrible ping/low TPS, and kicks/bans only fire while the
connection and server are healthy. A join-grace period and continuous
violation-level decay reduce, but cannot eliminate, false positives. Test the
checks on your server before relying on automatic punishment.

| Group | Checks |
|---|---|
| Movement | Fly (hover, slow descent, bobbing, ascend), Speed (sprint-jump aware), Jesus (water-skating), Phase (noclip), Timer |
| Combat | AutoClicker (CPS + robot-consistency), Reach (hitbox-precise), MultiAura, Aim (hits while looking away) |
| Interact | FastPlace/FastBreak, FastUse, InteractReach |
| Mining | X-Ray statistics (hidden-ore scoring) + block obfuscation |

- **Movement support:** the fly and speed checks inspect the player's whole
  footprint at both ends of a move, using block collision shapes rather than
  the client-controlled on-ground bit. Partial blocks and tall shapes such as
  slabs, stairs and fences are considered. Contact with powder snow, cobwebs,
  berry bushes, liquids and climbable blocks clears incompatible flight/speed
  evidence; honey wall-slides are also accounted for.
- **Fly and timer:** unexplained airtime uses elapsed time, not a fixed tick per
  move event. Real falls drain the counter, and long gaps discard stale
  evidence. Rotation-only events don't count as extra timer or speed samples.
  The timer check requires two consecutive excessive position-update windows;
  repeated movement flags are rate-limited. Hovering and slow-descent flight
  can still trigger checks when sufficient movement samples are available.
- **Phase and speed:** phase requires repeated deep overlap with actual
  collision boxes at both endpoints. Speed allowances account for sprint-jump
  chains, potions, supporting ice, soul terrain, slime/honey and lag. These are
  heuristics, not proof of cheating, and cannot model every plugin or movement
  mechanic.
- **Server authority:** sustained hard-cap speed excess can be clamped and a
  fly detection can apply a downward velocity. Set
  `anticheat.server-authority: false` to stop these movement corrections; this
  does **not** disable flags, kicks or bans. To disable a check and its
  correction, set its `anticheat.checks.movement.<check>.enabled` to `false`.
- **Sampling limits:** checks are skipped when the required chunks are
  unloaded or not owned by the current Folia region, or when the hitbox is
  too large to sample safely. This avoids loading/cross-region reads but is a
  temporary detection blind spot. Movement regressions use offline doubles;
  edge jumps and powder snow still need verification with actual clients on
  Paper/Purpur/Folia, including other movement and protection plugins.
- **Jesus:** the water-skating check uses consecutive surface-skimming samples;
  swimming, diving and solid support are taken into account.
- **Kicks escalate to bans:** a player kicked twice for the same check within
  24 hours is **banned instead** — permanent for hacking (fly, speed, jesus,
  …), 30 days for xray/esp. Kicking alone used to reset the violation levels,
  which is why hacks mostly just got kicked; now repeat offenders are banned.
- **Anti-xray (obfuscation):** only ores surrounded on all six sides by
  occluding blocks are faked as stone. Ores exposed to air, water, glass or
  another non-occluding block stay visible; the old `hide-exposed: true`
  setting is ignored. Breaks, placements, explosions, pistons, falling blocks,
  fading and burning trigger exposure rechecks for affected viewers; eligible player
  movement also rechecks nearby ores. At
  unloaded or unowned Folia region boundaries the plugin conservatively leaves
  ore visible. An ore restored from a fake is not re-hidden for that player
  during that session. This is **best-effort client-side block faking**, not packet-level chunk
  obfuscation: flashes, caching and delayed updates from other plugins' direct
  world edits remain possible. Use a correctly configured server-level
  anti-xray for stronger protection. Reconnect after disabling obfuscation to
  clear fake blocks already sent to clients.
- **X-Ray detection:** every broken ore is scored by how hidden it was
  (0–6 exposed faces). Unknown or unowned neighbouring blocks count as
  exposed rather than suspicious. Players who keep pulling ores out of solid
  rock at an impossible ratio get flagged and escalated like any other check.
- Creative and spectator players, and players with
  `veltryx.anticheat.bypass`, are not checked. Vehicle/gliding/riptide states,
  levitation and slow falling are considered by movement checks.
- **Every flag is stored as evidence (player, check, VL, detail, time) and shown
  in `/sus` and on ban records.**

### 🔨 `/offend` — the custom ban system

One command, permanent consequences:

```
/offend player1 xray/esp     →  30 day ban  (category: xray-esp)
/offend player1 hacking      →  permanent   (category: hacking)
/offend player1 flying       →  permanent   (alias → hacking)
/offend player1 xray tunneling from spawn   (free-text details, evidence appended)
/offend player1              →  opens the ban menu GUI (all reasons, categories
                                and durations — click a reason to ban)
```

There is also a general **`/ban`** command using the same custom ban system
(never Minecraft's vanilla ban list — it shadows vanilla `/ban`):

```
/ban player1 7d cheating at PvP     →  7 day ban
/ban player1 griefing               →  permanent ban
/ban player1 perm cheating          →  permanent ban
```

- Every ban shows the **custom ban screen**: reason, category, ban ID, expiry,
  staff member and appeal URL.
- The player's recent anti-cheat flags are attached to the ban automatically.
- `/bans [player]` — active bans or a player's ban history · `/unban <player|id>`
- Reasons, categories, durations and aliases are fully configurable in
  `config.yml` (defaults: `xray`/`esp` = 30d, `hacking`/`fly`/`speed`/… = perm).
- Bans live in Veltryx storage (not the vanilla ban list) and are enforced at
  login — expired bans drop off automatically.

### 🔍 `/sus` — the investigation GUI

A chest GUI listing every online player sorted by **suspicion score**
(violation levels + recent flags). Click a head to open the detail view:

- per-check violation levels and the last 8 stored flags (check, VL, detail, time)
- one-click staff actions: **Teleport**, **Freeze**, **Kick**,
  **Offend** (opens the ban menu with every configured reason, category
  and duration — click a reason to ban)

`/sus <player>` jumps straight into the detail view.

### 🧰 Admin toolbox

| Command | What it does |
|---|---|
| `/lookup <player>` (`/whois`) | Identity, playtime, joins, balance, ping, moderation record |
| `/freeze <player>` | Freeze in place — movement, interaction, damage and teleport locked |
| `/vanish` (`/v`) | Staff vanish (optional persistence across relogs) |
| `/staffchat <msg>` (`/sc`) | Private staff chat (+ `toggle` to opt out) |
| `/mute <player> [duration] [reason]` · `/unmute` | Chat mutes (default 1h) |
| `/warn <player> <reason>` · `/warns <player>` | Warnings with auto-escalation at the threshold (kick/mute/ban) |
| `/notes <player> add\|list\|clear` | Persistent staff notes |
| `/report <player> <reason>` · `/reports` | Player reports + staff review queue with resolve |
| `/broadcast <msg>` (`/bc`) | Formatted server announcements |
| `/countdown <time> [--color] [title] [--command /command...]` (`/bossbartimer`) | Operator-only countdown bossbars and optional completion command |
| `/clearchat` (`/cc`) | Clear chat for non-staff |
| `/slowchat [seconds\|off]` | Slow down chat (staff bypass) |
| `/ping [player]` · `/tps` | Diagnostics |
| `/veltryx reload\|version\|info` (`/vx`) | Plugin administration |

#### Countdown bossbars

Operators (and the console) can create a custom countdown above every player's
screen. New arrivals see the remaining time too, and the bar empties and
vanishes when the timer finishes. For example:

```text
/countdown 30s &eStarting soon!
/countdown 5 minutes --red &cServer restart
/countdown 1h30m --blue &bTreasure hunt
/countdown 01:30 Break ends
/countdown 5m --red Event --command /say The event starts now!
/countdown 30s Ready /say Go!
/countdown list
/countdown stop 1
/countdown stop all
```

Use `s`, `m` or `h`, full unit words, combined units such as `1h30m`, or
`MM:SS` / `HH:MM:SS`; a plain number means seconds. Durations range from one
second to 30 days. The optional bar colors are `--pink`, `--blue`, `--red`,
`--green`, `--yellow`, `--purple` and `--white` (purple by default). Titles
support legacy `&` color/format codes; if omitted, the title is `Countdown`.
Up to eight countdowns can run at once. Creation reports an ID; use `list` and
`stop <id>` to manage them, or `stop`/`stop all` to clear all of them. The
command requires both operator status and `veltryx.admin.countdown`; granting
the permission alone does not allow a non-op to use it. If another plugin
claims `/countdown`, use `/veltryx:countdown` instead. Minecraft's built-in
`/bossbar` command is left untouched.

An optional `--command` and everything after it form **one command line**,
run as the server console when the countdown naturally reaches zero. A
slash-prefixed token after the title can also start the command. The leading
slash is optional with `--command`; line breaks and commands over 512
characters are rejected. The command is queued once on the global scheduler;
stopping a countdown before it expires does not run it. Only trust operators
with this capability, and test commands that require a player or Folia region.

Countdowns use elapsed real time, although display updates can be delayed by
server lag. They are held in memory, not resumed after a plugin/server restart;
`/veltryx reload` does not restart them. Before hot-unloading on Folia, run
`/countdown stop all` while the plugin is active and wait for the bars to
disappear so player-region tasks can finish. If that is not possible, marked
bars are cleaned up when the plugin is enabled again or the player reconnects.

---

### ✦ Shards (`/shard`, `/shardtools`, `/st`)

A second currency earned **by playing**: every online player earns **1 shard
per minute** of playtime (with a small gray chat line: *"you earned 1 shard
for playing the server"*). Shards buy the shard weapons and tools — there is
deliberately **no way to buy shards with money**; they are earned, paid
between players (`/shard pay`) or given by staff (`/shard give`).

| Item | Price | What it does | Lifetime |
|---|---|---|---|
| Shard Spear | 400 ✦ | Native spear with **Lunge III**; its Lunge exhaustion is reduced by 90% | **48 h real time** |
| Shard Trident | 400 ✦ | **Riptide III**, hold and release even when dry; 5-second dry-only cooldown (water/rain use stays vanilla) | **48 h real time** |
| Shard Axe | 400 ✦ | **Fells whole trees at once** (default 256-log cap), 3×3 on the allowed list — includes **Silk Touch** | **48 h real time** |
| Shard Pickaxe | 400 ✦ | **3×3 mining** with **amethyst-like particles on every block mined** — pick **Fortune III or Silk Touch** | **48 h real time** |
| Void Totem | 150 ✦ | **Rescues you from a lethal void hit** — consumed, teleports you to safety, full heal + Resistance & Slow Falling | permanent |

- Paper does not attribute its exhaustion event to a specific enchantment or
  hand. The Lunge reduction correlates a matching recent event while the shard
  spear is in the main hand; other plugins or custom enchantments can interfere.
- Hold the Shard Trident to charge and release to launch, even when dry. A
  dry release needs at least 10 server ticks of charge; only a successful dry
  launch starts the 5-second cooldown. Water/rain releases remain vanilla and
  do not use or reset that cooldown. The dry cooldown survives reconnects.
- Dry charging uses Paper's active-item synchronization to emulate vanilla
  charge/release. Paper does not guarantee player-client behavior for this API,
  and it has **not been tested with a real 26.3 client/server**. An unmodified
  client can predict an offhand action or animation while the server is
  starting a dry main-hand charge; the server suppresses the duplicate action.
  Block-use handling is conservative around interactable blocks; the grounded
  lift is a small velocity approximation of vanilla's collision-aware movement.
  Test it with your clients and protection plugins before production.
- A void rescue returns you to the last remembered grounded location in the
  current world, or that world's spawn if none is known; ensure the spawn is
  safe. A failed teleport refunds the totem in memory (not across a crash).
- The Void Totem uses `shardtools:void_totem`. Host the combined
  `Veltryx/resourcepack.zip`, configure its URL and SHA-1 in
  `server.properties`, and have players accept it to see the Void Totem,
  Christmas Hat and Candy Cane models. The original `ShardTools/resourcepack.zip`
  alone does not contain the seasonal models.
- The weapons/tools self-destruct **48 real-time hours after purchase** and
  warn you before they go. Existing 24-hour tools are extended from their
  original purchase time when checked; already-destroyed items cannot be recovered.
- `/shard toggle` turns the held tool's ability on or off (each tool
  remembers its own state).
- `/shard top` shows the richest shard holders; `/shard balance` yours.
- Area mining applies the tool's Fortune/Silk Touch to **every** broken
  block on the ShardTools shared allow-list and drops ore XP for the extras
  (never with Silk Touch), skips containers, spawners and bedrock, and
  supports optional sapling replanting for the axe. Existing `shards:`
  settings remain unchanged on upgrade; new configs default to 256 logs and
  no replanting, like ShardTools.

### 🐖 Custom spawners (`/shard spawners`)

- Open the spawner shop from `/shard shop` or directly with `/shard spawners`
  (`veltryx.shards`). **Pig, sheep, cow, iron golem, skeleton, zombie and
  creeper** spawners cost **1,000 shards each**. They are permanent and do
  not inherit shard-tool expiry.
- Place one, then right-click it with another **Veltryx spawner of the same
  mob type** to add one item, up to **1,024** placed spawners. A different
  type or a full stack is rejected without consuming the item. Newly issued
  items use real Minecraft stack quantities and can be split; repeated
  purchases and inventory clicks can group compatible same-type items.
  Unversioned items from older Veltryx builds instead represent their **whole
  stored group** and place or combine that group as one item. Mining converts
  a legacy group into the new quantity-based items.
- Right-click a placed spawner with an empty hand to open its storage. It
  automatically collects generated loot; there is no mode switch and it never
  spawns physical mobs. Each component retains its own **20 pages of 45 slots**
  (a stack of two has 40 pages); saved loot and stack membership survive pickup
  and restart. Use arrows to navigate, left-click a loot stack to collect it,
  or right-click for one.
- Custom spawners keep the normal number of native attempts and make one
  independent loot-table roll per spawner in the stack, using the spawned
  entity but **no player killer**. Player-kill-only loot, Looting, XP and
  separate equipment drops do not apply. If an entire attempt's batch cannot
  fit, it produces no mob or loot; it resumes when space is free.
  On an I/O error during a batch spanning multiple component files, earlier
  components may already contain part of the batch; it is not retried. Monitor
  disk space and errors, and use consistent backups for recovery.
  Spawning still requires a loaded chunk and obeys nearby-player, space,
  nearby-entity and other non-light rules; it is not a guaranteed output rate.
  The custom light rule permits all block and sky light levels. Vanilla and
  other plugins' spawners are unaffected. Previously placed Veltryx spawners
  automatically use loot storage, including those previously set to spawn mobs;
  their native counts are repaired when their chunks are loaded. Existing loot
  and identities are preserved. Startup checks are batched by chunk and run on
  its owning region; region schedulers may temporarily ticket those regions.
  Old standard item descriptions update on join or spawner actions; customized
  item metadata is left intact. A manual inventory merge involving an old
  description may need a second click after the description is updated.
- Mine a custom spawner with **Silk Touch** to put its entire group directly
  into your inventory as one item per component, split across ordinary-size
  item stacks. Each component's contents are retained. Insufficient inventory
  space or a non-Silk tool prevents the break. Explosions do not destroy these
  spawners. If placement cannot be completed after the block-place event, the
  affected spawner is returned at that location as a non-expiring, owner-only
  drop.
- Identity-bearing spawner items can be listed in `/ah`, which retains their
  metadata and quantity. Their loot remains in `spawners/`, so back it up
  together with market and player data. Spawner buy orders cannot be created
  or filled; existing orders can still be cancelled.
  Old material-only spawner auction records require administrator review.
  World blocks, player inventories and spawner records are separate writes,
  not a crash-atomic transaction; an abrupt crash or rollback failure during
  placement, pickup, purchase or merging can require administrator recovery.
  Do not downgrade after using the new quantity-based items.
- There is no built-in owner lock on a placed spawner. Protect access with a
  claim/protection plugin that cancels `PlayerInteractEvent` as well as block
  placement/breaking. Test protection integrations before enabling it. The
  handlers finalize at `MONITOR`; plugins that alter event outcomes afterwards
  can cause inconsistent results. A late-cancelled pickup is rolled back only
  if the inventory is unchanged and still on the block's region; otherwise the
  log requests administrator review. Loot conversion respects earlier
  cancelled `SpawnerSpawnEvent`s, but no mob is actually added to the world:
  plugins listening **only** to the later `CreatureSpawnEvent` cannot block
  those loot rolls.

### 🎲 Random teleport (`/rtp`)

- On a player's **first server login**, Veltryx automatically searches for a
  safe Overworld surface location without a countdown or cooldown. The search
  starts immediately and the teleport waits for the client to load. It happens
  before rules acceptance; the rules book opens afterward and all gameplay
  restrictions remain until the player agrees. If the search or teleport fails,
  the player remains gated and the pending teleport is retried on the next
  login (or plugin re-enable). If it keeps failing, staff should check the RTP
  settings and protection plugins. It is not repeated on dimension changes.
- **`/rtp`** opens a picker for **Overworld surface**, **Caves**, **Nether**
  and **End**. Use `/rtp overworld|caves|nether|end` to go directly
  (`/rtp cave` is an alias). Caves are in the loaded Overworld.
- Overworld and End searches check only the top of a column; an unsafe surface
  is rejected, never replaced with an underground pocket. Caves require safe
  footing and headroom at least four blocks below the column top, with a
  natural ceiling within 64 blocks. This is a terrain heuristic, so it can
  include natural overhangs and does not guarantee protection from mobs.
- The Nether naturally has a roof, so its normal destination instead looks
  below the roof for safe footing with eight blocks of air, avoiding cramped
  pockets. Ground hazards, the void and locations outside the world border
  are rejected in all modes.
- The search radius is **10 million blocks** by default (the Nether radius is
  divided by 8); `rtp:` also configures the minimum distance, cooldown,
  countdown and attempts. Radius and minimum distance are squares around
  world origin (0, 0); the Nether minimum is not divided. Candidates are
  sampled within the intersection with the world's current border, and up to
  16 eligible columns in each asynchronously loaded chunk are checked. Border
  reads use the global scheduler; block reads use the destination region.
- There are at most 256 chunk attempts; no new attempt starts after 90 seconds,
  and each chunk request times out after 15 seconds. The border and chosen spot
  are rechecked after the default **3-second** countdown, and a failed search
  refunds the cooldown. A border entirely inside the minimum-distance square,
  or a border containing no suitable terrain (particularly End void), cannot
  produce a destination: adjust the border or `rtp:` settings. The server logs a
  warning when the configured radius, minimum and border do not overlap.

## 📜 Commands

| Command | Permission | Default |
|---|---|---|
| `/backup` | operator status (or console) | op |
| `/rules` [de\|en\|agree] | none | all players |
| `/kill` | none; yourself only, no target argument | all players after agreeing to the rules |
| `/rank` · `/rank set <player> <rank> [time]` · `/rank remove <player> <rank>` | none / operator status | all players / op |
| `/skins` · `/skin equip <skin>` · `/skin give\|revoke <player> <skin>` | `veltryx.skins` / operator status for grants | true / op |
| `/eco` · `/bal` · `/balance` · `/money` · `/pay` · `/baltop` | `veltryx.eco.balance` / `.pay` / `.top` / `.admin` | true / op |
| `/stats` [player] | `veltryx.stats` | true |
| `/vote` [list\|id option\|create\|close] | `veltryx.vote`; create/close also require operator status | true / op |
| `/tpa` · `/tpahere` · `/tphere` · `/tpaccept` | `veltryx.tpa` | true |
| `/tp <player>` | `veltryx.tp` | op |
| `/bounty` [player [add amount]] | `veltryx.bounty` | true |
| `/sell` | `veltryx.sell` | true |
| `/adventcalender` (`/adventcalendar`) | `veltryx.adventcalendar` | true |
| `/collectibles` | `veltryx.collectibles` | true |
| `/links` | `veltryx.links` | true |
| `/shard` (`/shardtools`, `/st`) <balance\|pay\|top\|shop\|spawners\|toggle\|info> | `veltryx.shards` (give/set: `veltryx.shards.admin`) | true / op |
| `/home` (`/h`) · `/homes` (`/hs`) · `/sethome` (`/sh`) · `/delhome` (`/dh`) · `/buyhome` (`/bh`) | `veltryx.home` | true |
| `/settings` | `veltryx.settings` | true |
| `/rtp` [overworld\|caves\|nether\|end] | `veltryx.rtp` | true |
| `/offend` | `veltryx.offend` | op |
| `/ban` | `veltryx.bans.ban` | op |
| `/bans` · `/unban` | `veltryx.bans.manage` | op |
| `/sus` | `veltryx.sus` | op |
| `/lookup` | `veltryx.moderation.lookup` | op |
| `/freeze` | `veltryx.moderation.freeze` | op |
| `/vanish` | `veltryx.staff.vanish` | op |
| `/staffchat` | `veltryx.staff.chat` | op |
| `/mute` · `/unmute` | `veltryx.moderation.mute` | op |
| `/warn` · `/warns` | `veltryx.moderation.warn` | op |
| `/notes` | `veltryx.moderation.notes` | op |
| `/report` | `veltryx.report` | true |
| `/reports` | `veltryx.moderation.reports` | op |
| `/broadcast` | `veltryx.admin.broadcast` | op |
| `/countdown` (`/bossbartimer`) | `veltryx.admin.countdown` **and operator status** | op |
| `/clearchat` · `/slowchat` | `veltryx.admin.chat` | op |
| `/ping` (`/ping <player>` → `veltryx.ping.others`) | `veltryx.ping` | true |
| `/tps` | `veltryx.tps` | true |
| `/veltryx` (`/vx`) | `veltryx.admin.reload` (for reload) | — |

Umbrella nodes: `veltryx.*`, `veltryx.eco.*`, `veltryx.moderation.*`,
`veltryx.staff.*`, `veltryx.admin.*`. Anti-cheat: `veltryx.anticheat.alerts`
(receive flags, op) and `veltryx.anticheat.bypass` (never checked, op).
Every command has tab completion.

---

## ⚙️ Configuration

`config.yml` (reload with `/veltryx reload`) — the important knobs:

> **Configuration upgrades:** On start and reload the plugin tries to add new
> default keys to existing `config.yml` and `messages.yml` while keeping
> existing values. `ranks.yml` and `skins.yml` are copied only if missing;
> edit them to define labels and rank skin entitlements. `sell-prices.yml` is separately editable; missing bundled
> defaults may be merged in, but no generic price is invented for unknown materials. The runtime message loader also
> falls back to bundled templates for missing keys, without
> replacing custom translations. Invalid YAML is reported in the server log;
> fix it to restore custom values.

```yaml
storage:
  type: yaml              # or "sqlite"
backup:
  folder: ""              # empty = plugins/Veltryx; see /backup above
  min-free-mb: 512        # best-effort destination free-space reserve
economy:
  starting-balance: 100
christmas:
  sell-bonus-percent: 10  # 0–100; set to 5 for 5%
  snow-enabled: true      # client-only overlay and extended visual snowfall
anticheat:
  max-ping: 350           # skip checks above this ping
  min-tps: 18.0           # skip checks below this TPS
  punish-max-ping: 250    # kicks/bans need a healthy connection
  punish-min-tps: 19.0
  server-authority: true    # roll back impossible movement (speed/flight hacks)
  speed-hard-cap: 1.75      # limit x this = impossible -> rolled back
  checks:
    movement.fly:  { alert-vl: 6, kick-vl: 18, ban-vl: 40, ban-duration: 7d }
  xray:
    obfuscation: true     # hide buried ores from clients
punishments:
  offend-reasons:
    xray:    { duration: 30d,  category: xray-esp }
    hacking: { duration: perm, category: hacking }
moderation:
  warn-threshold: 3
  warn-action: kick       # kick | mute | ban
```

All messages are MiniMessage templates in `messages.yml` (placeholders use
`{name}` style and are always inserted unparsed — player input can never
inject formatting).

## 💾 Storage

- `yaml` — `economy.yml`, `profiles.yml`, `moderation.yml`, `flags.yml`,
  `homes.yml` and other data files in the plugin folder. Great for most servers.
- `sqlite` — one `veltryx.db` file (driver is shaded into the Maven jar).
  Recommended for large servers and networks.
- `player-preferences.properties` — persistent per-player settings, including
  auction confirmation, regardless of economy storage mode. Legacy
  `quickshop-slots.properties` is no longer used.
- Advent claim masks, pending Candy Canes and collectible ownership live with
  shard balances in `shards.yml` (YAML) or `veltryx.db` (SQLite). Back them up together with
  player data; do not downgrade without a backup. Each claim and its reward
  are committed together. YAML claims and shard transfers require atomic file
  replacement; if the filesystem cannot provide it, they fail rather than
  split a reward. Atomic replacement alone is not a power-loss durability
  guarantee. Date checks run under the storage lock and immediately before
  commit, though a commit already in progress can cross midnight. If SQLite
  logs that a shard transaction failed and its connection was abandoned, stop
  the server promptly, inspect storage and restart. The shared connection is
  not reused; other SQLite-backed changes may also fail or remain in memory
  only. A storage error can leave the outcome uncertain, so reconcile the
  balances before retrying a transfer.
- `christmas-progress.properties` stores daily online time and collectible
  delivery cooldowns independently of the selected backend. Back it up too.
  Live time is checkpointed every 100 ticks (about five seconds at 20 TPS) and
  on quit/disable; a crash or
  failed write can lose time since the last successful checkpoint. If the file
  cannot be read, catch-up claims and collectible delivery fail closed until
  it is repaired; current-day claims remain available. Delivery cooldowns
  require atomic replacement. Edit or restore this file only while stopped.
- `spawners/<uuid>.properties` — each purchased identity's type, parent link,
  location and 900 loot slots; written through separately from YAML/SQLite. The
  old mode field is read for compatibility but no longer controls behavior;
  it is normalized when a record is next written. Back up the **entire
  directory together with world and player data**, preferably while the server
  is stopped. An unreadable record or invalid
  parent graph disables custom spawners rather than inventing missing data;
  inspect the log and restore the complete backup. Large stacks can increase
  disk I/O and CPU use.

Economy account and bounty updates write through: YAML requires atomic file
replacement; SQLite uses transactions. Existing long-cent YAML/SQLite balances
are migrated automatically to exact decimal strings. **Back up data before
upgrading and do not downgrade after using the new market format or creating
balances beyond the old 64-bit limit**: old versions cannot read full market
prices/item payloads or exact SQLite balances. Other YAML subsystems also autosave.

### Recovering a damaged YAML economy

If startup reports an invalid `economy.yml` (including a NUL/`0x0` byte),
Veltryx **does not remove the byte, reset balances, or automatically restore a
backup**. The file may have lost data, and even a valid-looking backup can be
stale. A failed storage startup also prevents shutdown from overwriting the
original. To recover:

1. **Stop the server.** Make an independent, complete copy of `plugins/Veltryx/`
   and related world/player data, including all temporary and backup files.
   Keep the original corrupted file as evidence; do not delete it or strip NULs.
2. Find a known-good server backup. Version 0.8.2 also maintains a local rolling
   `economy.yml.vx-backup` when it can; 0.8.1 did **not**, so one may not exist.
   Existing `economy.yml.bak`, `economy.yml.tmp` or
   `economy.yml.vx-backup.tmp` files may be candidates, but temporary files may
   be incomplete or contain **uncommitted** transactions. No candidate is
   automatically trusted. Compare with other backups, market records,
   inventories, and player data; a snapshot can roll back balances or bounties.
3. While the server remains stopped, archive the damaged primary and **all**
   candidates outside the live plugin folder. Only after review, copy the chosen
   backup to `plugins/Veltryx/economy.yml`. Archive any leftover `economy.yml.tmp`
   and `economy.yml.vx-backup.tmp` outside that folder too: Veltryx deliberately
   refuses economy writes while either exists. If the rolling `.vx-backup`
   itself is damaged, archive/move it outside the live folder as well; otherwise
   it will fail validation on startup. Do not discard the archives.
4. Start in maintenance mode, check the logs and reconcile balances, bounties
   and related market/inventory state before allowing trades. If no trustworthy
   backup exists, recovery is not guaranteed; retain the files for investigation.

A zero-byte or comment-only economy file is also refused: it could be an old,
legitimately empty economy **or** a truncated one. Only if you have independently
confirmed there were no balances or bounties, you may deliberately replace it
with an explicit `{}` after making the backups above. A missing primary with
`economy.yml.*` candidates is refused rather than treated as a fresh economy.
A missing primary **without** such candidates cannot always be distinguished
from a brand-new installation.

For future protection, 0.8.2 checks the account/bounty structure and rejects
ambiguous duplicate, missing, malformed or unsupported fields. It accepts the
block mappings written by Veltryx; unusual hand-edited YAML such as flow maps,
anchors, aliases and multi-line scalars must be reviewed and converted manually
while stopped. A previously created rolling backup is validated too. Economy
writes stage and force the complete file, save the prior primary to the reserved
rolling-backup path, and require an atomic rename. A valid existing economy is
copied to the backup on upgrade when none exists, and a fresh economy's first
committed snapshot is copied too. Unchanged saves do not rotate it. Existing
staging files and unexpectedly changed primary or backup files are not
clobbered. Only one local rolling snapshot is retained, and it can be stale;
keep independent, consistent backups. File contents are forced, and directory
sync is attempted where the platform supports it, but power-loss or hardware
failure can still lose data. A syntactically valid truncated file can also evade
validation. Do not edit these files or run multiple server processes against the
same folder while Veltryx is running. On an unsupported filesystem or a storage
error, writes fail rather than falling back to a non-atomic replacement; stop,
back up and inspect the files.

## 🔌 Developer API

```java
VeltryxEconomy.get().ifPresent(eco -> {
    java.math.BigInteger cents = eco.getBalanceExact(playerId);
    eco.withdrawExact(playerId, name, java.math.BigInteger.valueOf(1_500)); // $15.00
    String pretty = eco.formatExact(cents);
});
```

The server sell tray, bounties and player markets use this economy service. Legacy `long` balance reads and
return values clamp at `Long.MAX_VALUE`; use the `*Exact` methods for the full
balance. Legacy long deposits/withdrawals still operate on the exact balance,
while an explicit legacy `setBalance` replaces it with the supplied value.

---

## 🛠️ Building

Canonical build (needs network for the Paper API):

```bash
cd Veltryx
mvn -B clean verify        # JDK 25 required — output: target/vx-0.8.2.jar
```

Offline development fallback: the bundled Eclipse compiler and compile-only
API stubs run the smoke/regression tests. Its jar is **test-only and must not be
deployed**: the stub-compiled classes can be binary-incompatible with real
Paper/Adventure, and the jar does not include SQLite JDBC. Supplying a real
Paper classpath below tests a separate compilation; it does not change the
stub-compiled jar. Use the Maven jar for deployment:

```bash
cd Veltryx
JAVA_BIN=/path/to/java25 ./build.sh   # output: target/vx-0.8.2.jar
```

To run the additional real SQLite integration tests during the offline build,
set `SQLITE_JDBC_JAR` to a local xerial SQLite JDBC jar (and include any runtime
dependencies it needs). This still does not run a Paper server:

```bash
JAVA_BIN=/path/to/java25 SQLITE_JDBC_JAR=/absolute/path/sqlite-jdbc.jar ./build.sh
```

To additionally test sell-price synchronization with Paper's actual YAML
implementation, supply a classpath containing the Paper API and its YAML
runtime dependencies (including SnakeYAML and Guava):

```bash
JAVA_BIN=/path/to/java25 PAPER_YAML_CLASSPATH='/path/paper-api.jar:/path/dependencies/*' ./build.sh
```

This exercises the API's YAML parser and file synchronization, not a live
server. To also compile the plugin against a supplied Paper API and test the
vote, countdown, rules, rank and skin descriptors, commands, chat/Tab components,
RTP click events, Adventure books and text/bossbar objects, provide the API and all compile/runtime
dependency jars as an explicit classpath:

```bash
PAPER_API_CLASSPATH="$(printf '%s:' /path/to/paper-and-dependencies/*.jar)" \
  JAVA_BIN=/path/to/java25 ./build.sh
```

These API tests do not start a live server. Use jars from a trusted
distribution matching your server. To exercise the real 26.3 biome codec,
rank teams and packet constructors too, supply `NMS_SERVER_CLASSPATH` with the unpacked
Paper server jar and its libraries, plus `PAPER_API_CLASSPATH` as above; this
still does not launch a server. An additional opt-in [rank packet codec probe](nms-live-smoke/README.md)
can be run on a **disposable** Paper server; it shuts that server down and does
not test a connected client.

Offline consistency and combined resource-pack checks:

```bash
cd Veltryx
python3 tools/check_consistency.py
python3 tools/build_resourcepack.py --check
```

The CI template at `Veltryx/.github/workflows/build.yml` runs consistency and
resource-pack checks, offline regressions, real Paper YAML recovery and SQLite
integration tests, and `mvn clean verify` on Temurin 25. If activated, it uploads
the Maven-built plugin jar when the job succeeds. Copy it to the repo root
`.github/workflows/` to activate it; updating active workflows requires GitHub
workflow permission.

## 🚑 Troubleshooting

### The plugin name shows red (in `/plugins` or the console)

A red name means the plugin did **not** enable. Check the console — the fix depends on what is printed:

| Console output | Cause | Fix |
|---|---|---|
| `Veltryx failed to enable during stage '...'` + stack | A bug during a specific startup stage | Send the whole error — the stage name pinpoints it |
| `Could not load 'plugins/Veltryx...jar' ... plugin.yml` | Not a real built jar was dropped in | Build with `mvn -B clean package` and use `target/vx-0.8.2.jar` (NOT `original-...jar`, not `target/classes`) |
| `UnsupportedClassVersionError` | Server runs an old Java | Minecraft 26.x needs **Java 25** — update the server's Java |
| `api-version` / "made for a newer version" | Server is older than the plugin expects | Veltryx declares `api-version: '26.2'` and targets 26.3; send the exact server version and error |
| `config.yml is missing from the plugin jar!` | Incomplete/repacked jar | Rebuild with Maven; don't unzip/rezip the jar |

After a successful enable the console shows `[Veltryx] Veltryx 0.8.2 enabled on ...` and `plugins/Veltryx/` is created with `config.yml` and `messages.yml`.

## 🗺️ Roadmap (next versions)

- Vault / VaultUnlocked bridge so existing plugins can use the Veltryx economy
- PlaceholderAPI placeholders, Discord webhook alerts for anti-cheat flags
- Punishment GUIs, ban appeal workflow

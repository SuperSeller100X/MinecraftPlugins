# Opt-in Paper live integration probes

**Use only isolated, disposable offline-mode servers and fresh world data.**
These probes change world/player data and may shut the server down. Never use
one on a production server. Use a real-Paper-built Veltryx plugin, not the
stub-compiled `target/vx-0.8.2.jar` produced by `build.sh`.

## Backup command (connected clients and RCON)

This test writes and rotates ZIP files and should be used only with a disposable
server, fresh worlds and no real credentials. It tests Paper, not Folia. Use
the unmodified default Veltryx messages and an offline-mode server reachable
only locally. Disable the test server's whitelist and secure-profile requirement.
Before starting it, add these **test-only offline identities** to
`plugins/Veltryx/rules-agreements.properties`:

```properties
4c6dcf91-4dc9-332b-8fe3-856b7fd57005=true
970761c4-3e51-3643-970d-4a24f828346f=true
```

Create `ops.json` containing only the following fixture (do not use real ops):

```json
[{"uuid":"4c6dcf91-4dc9-332b-8fe3-856b7fd57005","name":"vxOp","level":4,"bypassesPlayerLimit":false}]
```

Compile `backup_client.c` against the same pinned `mcprotocol.c` `api.c` and
`api.h` described below for the gameplay probe. Start the disposable server,
then run `./backup_client <port> vxNoOp nonop` followed by
`./backup_client <port> vxOp op`. Both must print `BACKUP_CLIENT_PASS`: the
non-operator must be denied and must not create an archive, while the operator
must receive both the start and completion messages. Inspect the resulting ZIP
with `unzip -t` and confirm it contains server files but not itself or the
world's `session.lock`.

Optionally configure RCON with a disposable password, change `backup.folder`,
run `/veltryx reload`, and issue `veltryx:backup` over RCON twice. Confirm the
log reports completion in that folder, the second run retains the first as
`backup.previous.zip`, and a later RCON request does not receive a delayed
backup message. A deliberately excessive `backup.min-free-mb` should make the
next run fail without changing either existing ZIP. Delete the entire test
server afterward; do not reuse its configuration or data.

## Economy recovery and persistence

`EconomyProbe` accesses and changes test balances and bounties and shuts down
the server. It runs only with `-Dveltryx.economy-live-smoke=true`; never install
it on a real server. Use a fresh offline-mode server and separate test data.

1. Install the real-Paper-built Veltryx and copy `fixtures/economy.yml` to the
   disposable server's `plugins/Veltryx/economy.yml.vx-backup`. Create a
   separate `economy.yml` containing a NUL byte followed by that fixture.
2. Start Paper without the probe. Confirm the `storage` stage fails, and after
   stopping, verify the corrupt primary and backup are byte-identical to their
   originals; the plugin must not silently restore or reset either one.
3. Copy the reviewed fixture backup to `economy.yml` while stopped. Package
   `EconomyProbe` as a separate JAR with `economy-plugin.yml` at the JAR root
   as `plugin.yml`. `build.sh` with `PAPER_API_CLASSPATH` compiles the class.
4. Start with `-Dveltryx.economy-live-smoke=true -Dveltryx.economy-live-update=true`.
   Require `LIVE_ECONOMY_ALL_PASS update=true`; this checks the restored balance
   and bounty, then atomically changes them. Confirm the rolling backup still
   contains the previous fixture. Start again with only
   `-Dveltryx.economy-live-smoke=true` and require
   `LIVE_ECONOMY_ALL_PASS update=false` to verify the new state survived restart.
   Any `LIVE_ECONOMY_FAILURE` is a failure; each probe run shuts down Paper.

## RTP and shop (proxy players)

This probe does nothing unless started with `-Dveltryx.live-smoke=true`.
It changes world borders, generates chunks, and tests the real RTP service
against generated Overworld, cave, Nether and End terrain with a 10-million-
block configured radius and much smaller, shifted and centered borders. It
validates selected blocks and a border change during the countdown. It also
loads old Shard Trident skin/grant fixtures and checks the shop item and direct
Theo grant using real Paper item metadata. Players and teleport completions are
**proxies**: this is not a connected-client, actual player teleport, Folia or
Purpur test.

1. Set up a fresh offline-mode Paper 26.3 test server with normal terrain,
   Nether and End enabled, and install Veltryx.
2. Copy `fixtures/skins.yml` and `fixtures/skin-ownership.properties` into the
   fresh server's `plugins/Veltryx/` directory before starting it. They are test
   fixtures, not production configuration.
3. Compile `dev/superseller/veltryx/live/RtpAndShopProbe.java` with Java 25,
   the Paper API and Veltryx on the classpath. Package those classes plus this
   directory's `plugin.yml` as a separate plugin JAR. Alternatively, running
   `build.sh` with `PAPER_API_CLASSPATH` compiles the probes into
   `target/paper-live-smoke-classes`; package that directory and `plugin.yml`.
4. Start the disposable server with `-Dveltryx.live-smoke=true`. Look for
   `LIVE_RTP_SHOP_ALL_PASS` and 16 `LIVE_RTP_DESTINATION` lines; any
   `LIVE_RTP_SHOP_FAILURE` is a failed probe. The server shuts itself down.

## First join, self-kill, hat and shard expiry (connected clients)

`GameplayProbe` is destructive: it uses the offline test players `vxAlice` and
`vxBob`, modifies their inventories, kills Alice, reconnects Bob and shuts down
the server. It does nothing without `-Dveltryx.gameplay-live-smoke=true`. Use a
fresh server/world and fresh Veltryx data each time, with neither player op or
previously seen. The test checks that an early rules attempt cannot bypass
first-join RTP, that the rules gate remains until consent, non-op self-only
`/kill`, reconnect behavior, Paper item metadata and legacy shard migration.
It uses two headless protocol clients, not a
rendering client, Folia or Purpur.

1. Set up a disposable offline-mode Paper 26.3 server with an Overworld and
   install Veltryx. Set `rtp.radius` to `1000` and `rtp.min-distance` to `0`
   to keep test chunk generation local. Do not use real player data.
2. Compile `GameplayProbe.java` with Java 25, Paper API and Veltryx. Package
   the compiled probe classes into a separate JAR with
   `gameplay-plugin.yml` copied to the JAR root as `plugin.yml`. Do not use
   the RTP/shop descriptor for this probe. `build.sh` with
   `PAPER_API_CLASSPATH` also compiles the probe classes.
3. Compile `gameplay_client.c` against `api.c` and `api.h` from
   [mcprotocol.c](https://github.com/sk8erboi17/mcprotocol.c), commit
   `3b36365a39f39107345b8c8ec17ae383648ef10d`, and system zlib, for example:
   `cc -O2 -std=c11 -I/path/to/mcprotocol paper-live-smoke/gameplay_client.c /path/to/mcprotocol/api.c -lz -o gameplay_client`.
   Review third-party code before using it.
4. Start the server with `-Dveltryx.gameplay-live-smoke=true`, wait for
   `LIVE_GAMEPLAY_READY`, then run `./gameplay_client <server-port>` on the
   same machine. Success requires both `LIVE_GAMEPLAY_ALL_PASS` in the server
   log and `HEADLESS_CLIENT_PASS` from the client; a failure or timeout is not
   a pass. The server shuts itself down.

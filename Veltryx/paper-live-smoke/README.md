# Opt-in Paper live integration probes

**Use only isolated, disposable offline-mode servers and fresh world data.**
These probes change world/player data and shut the server down. Never install
one on a production server. Use a real-Paper-built Veltryx plugin, not the
stub-compiled `target/vx-0.8-beta.jar` produced by `build.sh`.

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

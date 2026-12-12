# Opt-in Paper live integration probe

**Use only an isolated, disposable server and fresh world data.** This probe
changes world borders, generates chunks and shuts the server down. Never install
it on a production server. It does nothing unless the JVM is started with
`-Dveltryx.live-smoke=true`.

The probe tests the real RTP service against generated Overworld, cave, Nether
and End terrain with a 10-million-block configured radius and much smaller,
shifted and centered borders. It validates the selected blocks and a border change during the
countdown. It also loads old Shard Trident skin/grant fixtures and checks the
shop item and direct Theo grant using real Paper item metadata. Players and
teleport completions are **proxies**: this is not a connected-client, actual
player teleport, Folia or Purpur test.

1. Set up a fresh offline-mode Paper 26.3 test server with normal terrain,
   Nether and End enabled, and install a real-Paper-built Veltryx plugin (not
   the stub-compiled `target/vx-0.8-beta.jar` from `build.sh`).
2. Copy `fixtures/skins.yml` and `fixtures/skin-ownership.properties` into the
   fresh server's `plugins/Veltryx/` directory before starting it. They are test
   fixtures, not production configuration.
3. Compile `dev/superseller/veltryx/live/RtpAndShopProbe.java` with Java 25,
   the Paper API and Veltryx on the classpath. Package those classes plus this
   directory's `plugin.yml` as a separate plugin JAR. Alternatively, running
   `build.sh` with `PAPER_API_CLASSPATH` compiles the probe into
   `target/paper-live-smoke-classes`; package that directory and `plugin.yml`.
4. Start the disposable server with `-Dveltryx.live-smoke=true`. Look for
   `LIVE_RTP_SHOP_ALL_PASS` and 16 `LIVE_RTP_DESTINATION` lines; any
   `LIVE_RTP_SHOP_FAILURE` is a failed probe. The server shuts itself down.

# Opt-in Paper rank packet codec probe

**Use only an isolated, disposable Paper 26.3 server.** With the opt-in JVM
flag below, this test constructs and round-trips real head-team and Tab packets,
then **shuts the server down**. Never install or run it on a production server.
Without the flag it does nothing. No real player or graphical client connects;
this verifies serialization of the literal badge, colors and bold styling, not
how a client font or another plugin renders them.

1. Run `build.sh` with Java 25, `PAPER_API_CLASSPATH` and
   `NMS_SERVER_CLASSPATH` pointing to trusted Paper 26.3 API, unpacked server
   and dependency jars. This compiles the probe without starting a server.
2. Package a **test-only plugin**, not the deployable Veltryx plugin. From the
   `Veltryx` directory:

   ```sh
   rm -rf target/rank-live-jar
   mkdir -p target/rank-live-jar
   cp -R target/paper-api-classes/dev target/rank-live-jar/
   cp -R target/nms-live-smoke-classes/dev target/rank-live-jar/
   cp nms-live-smoke/plugin.yml target/rank-live-jar/
   (cd target/rank-live-jar && zip -qr ../rank-live-probe.jar .)
   ```

3. Put `target/rank-live-probe.jar` in the fresh test server's `plugins/`
   directory and start that server with `-Dveltryx.rank-live-smoke=true`.
   Look for `LIVE_RANK_PACKET_SERIALIZATION_PASS 70`; any
   `LIVE_RANK_PACKET_SERIALIZATION_FAILURE` is a failure. The process then
   stops. The probe contains a test copy of Veltryx classes; it is not the real
   plugin and should not be distributed as a production build.

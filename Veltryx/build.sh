#!/usr/bin/env bash
# ---------------------------------------------------------------------------
# Veltryx offline build.
#
# The canonical build is:   mvn -B clean verify
# It compiles against io.papermc.paper:paper-api for Minecraft 26.3 and needs
# network access to https://repo.papermc.io.
#
# This script is the fallback for sandboxes / CI runners without that access:
# it compiles the plugin against the bundled compile-only API stubs in
# stub-api/ using the Eclipse batch compiler (libs/ecj.jar, ECJ 3.45 which
# supports --release 25), then runs the smoke tests and assembles a test jar.
# That jar can be binary-incompatible with real Paper/Adventure and does not
# include SQLite JDBC. Never deploy it; use the canonical Maven build.
#
# Usage:  JAVA_BIN=/path/to/java ./build.sh
# ---------------------------------------------------------------------------
set -euo pipefail

cd "$(dirname "$0")"

JAVA_BIN="${JAVA_BIN:-java}"
ECJ="${ECJ:-libs/ecj.jar}"
OUT="target/offline-classes"
SMOKE_OUT="target/smoke-classes"
FOLIA_SMOKE_OUT="target/folia-smoke-classes"
FOLIA_MARKER_OUT="target/folia-marker-classes"
PACKET_SMOKE_OUT="target/packet-smoke-classes"
PAPER_API_OUT="target/paper-api-classes"
PAPER_SMOKE_OUT="target/paper-smoke-classes"

if ! command -v "$JAVA_BIN" >/dev/null 2>&1; then
  echo "error: java not found. Set JAVA_BIN=/path/to/java (Java 25 required)." >&2
  exit 1
fi

if [[ ! -f "$ECJ" ]]; then
  echo "error: Eclipse compiler not found at $ECJ (set ECJ=/path/to/ecj.jar)." >&2
  exit 1
fi

echo "==> compiling plugin sources (release 25)"
rm -rf "$OUT" "$SMOKE_OUT" "$FOLIA_SMOKE_OUT" "$FOLIA_MARKER_OUT" "$PACKET_SMOKE_OUT" "$PAPER_API_OUT" "$PAPER_SMOKE_OUT"
mkdir -p "$OUT" "$SMOKE_OUT" "$FOLIA_SMOKE_OUT" "$FOLIA_MARKER_OUT" "$PACKET_SMOKE_OUT"
find stub-api/src src/main/java -name '*.java' >target/sources.txt
"$JAVA_BIN" -jar "$ECJ" -nowarn --release 25 -encoding UTF-8 -d "$OUT" @target/sources.txt

echo "==> compiling and running smoke tests"
find smoke -name '*.java' >target/smoke-sources.txt
"$JAVA_BIN" -jar "$ECJ" -nowarn --release 25 -encoding UTF-8 \
  -cp "$OUT" -d "$SMOKE_OUT" @target/smoke-sources.txt
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.SmokeTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.MovementRegressionTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.OreVisibilityTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.Round12Test
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.SpawnerTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.BigMoneyTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.storage.EconomyRecoveryTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.backup.BackupServiceTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.PlayerCommandsTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.GameplayAdjustmentsTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.stats.StatsCommandTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.CountdownTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.VoteTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.RulesTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.RankTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.SkinTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.rank.RankRotationTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.rank.RankDisplayTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.RtpGuiTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.rtp.RtpColumnSearchTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.rtp.RtpSearchAreaTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.LinksCatalogTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.CandyAndLinksTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.ChristmasStorageTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.ChristmasGameplayTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.SnowCodecTest
# The packet bridge uses a separate 26.3-shaped NMS runtime double. These
# classes are test-only and never bundled into the plugin jar.
find packet-smoke -name '*.java' >target/packet-smoke-sources.txt
"$JAVA_BIN" -jar "$ECJ" -nowarn --release 25 -encoding UTF-8 \
  -cp "$OUT" -d "$PACKET_SMOKE_OUT" @target/packet-smoke-sources.txt
"$JAVA_BIN" -cp "$PACKET_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.rank.RankPacketBridgeTest
"$JAVA_BIN" -cp "$PACKET_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.christmas.SnowPacketBridgeTest
# Isolated scheduler doubles expose Paper's Folia methods without changing the
# classic-Bukkit doubles used by the rest of the offline suite.
# Paper and Folia expose the same scheduler API, but only Folia has the
# RegionizedServer marker. Keep the marker on a separate classpath so both
# detection paths exercise the identical scheduler doubles.
find folia-smoke -name '*.java' ! -path '*/io/papermc/paper/threadedregions/RegionizedServer.java' >target/folia-smoke-sources.txt
"$JAVA_BIN" -jar "$ECJ" -nowarn --release 25 -encoding UTF-8 \
  -d "$FOLIA_MARKER_OUT" folia-smoke/io/papermc/paper/threadedregions/RegionizedServer.java
"$JAVA_BIN" -jar "$ECJ" -nowarn --release 25 -encoding UTF-8 \
  -cp "$OUT" -d "$FOLIA_SMOKE_OUT" @target/folia-smoke-sources.txt
"$JAVA_BIN" -cp "$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.smoke.SchedulerDetectionTest false
"$JAVA_BIN" -cp "$FOLIA_MARKER_OUT:$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.smoke.SchedulerDetectionTest true
"$JAVA_BIN" -cp "$FOLIA_MARKER_OUT:$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.smoke.FoliaCountdownTest
"$JAVA_BIN" -cp "$FOLIA_MARKER_OUT:$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.smoke.FoliaFeaturesTest
"$JAVA_BIN" -cp "$FOLIA_MARKER_OUT:$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.backup.FoliaBackupTest
"$JAVA_BIN" -cp "$FOLIA_MARKER_OUT:$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.smoke.FoliaOreVisibilityTest
"$JAVA_BIN" -cp "$FOLIA_MARKER_OUT:$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.smoke.FoliaRulesTest
"$JAVA_BIN" -cp "$FOLIA_MARKER_OUT:$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.smoke.FoliaRankTest
"$JAVA_BIN" -cp "$FOLIA_MARKER_OUT:$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.smoke.FoliaSkinTest
"$JAVA_BIN" -cp "$FOLIA_MARKER_OUT:$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.rank.FoliaRankDisplayTest
"$JAVA_BIN" -cp "$FOLIA_MARKER_OUT:$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.christmas.FoliaSnowTest
"$JAVA_BIN" -cp "$FOLIA_MARKER_OUT:$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.christmas.FoliaCandyTest
"$JAVA_BIN" -cp "$FOLIA_MARKER_OUT:$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.rtp.FoliaRtpTest
# Optional real JDBC integration: use a locally supplied xerial driver jar.
if [[ -n "${SQLITE_JDBC_JAR:-}" ]]; then
  "$JAVA_BIN" --enable-native-access=ALL-UNNAMED -cp "$OUT:$SMOKE_OUT:src/main/resources:$SQLITE_JDBC_JAR" dev.superseller.veltryx.smoke.SqliteIntegrationTest
fi
# Optional Paper YAML integration: the supplied real API and its dependencies
# must precede the offline stubs. This does not start or test a Paper server.
if [[ -n "${PAPER_YAML_CLASSPATH:-}" ]]; then
  "$JAVA_BIN" -cp "$PAPER_YAML_CLASSPATH:$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.PaperYamlIntegrationTest
  "$JAVA_BIN" -cp "$PAPER_YAML_CLASSPATH:$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.storage.EconomyRecoveryTest
  "$JAVA_BIN" -cp "$PAPER_YAML_CLASSPATH:$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.ChristmasStorageTest
  "$JAVA_BIN" -cp "$PAPER_YAML_CLASSPATH:$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.LinksCatalogTest empty
fi
# Optional full source compile plus countdown, rules, rank and RTP integration
# against real Paper and Adventure. ECJ needs explicit jar paths.
if [[ -n "${PAPER_API_CLASSPATH:-}" ]]; then
  echo "==> compiling against the supplied real Paper API"
  mkdir -p "$PAPER_API_OUT" "$PAPER_SMOKE_OUT"
  find src/main/java -name '*.java' >target/paper-api-sources.txt
  find paper-smoke -name '*.java' >target/paper-smoke-sources.txt
  "$JAVA_BIN" -jar "$ECJ" -nowarn --release 25 -encoding UTF-8 \
    -cp "$PAPER_API_CLASSPATH" -d "$PAPER_API_OUT" @target/paper-api-sources.txt
  "$JAVA_BIN" -jar "$ECJ" -nowarn --release 25 -encoding UTF-8 \
    -cp "$PAPER_API_CLASSPATH:$PAPER_API_OUT" -d "$PAPER_SMOKE_OUT" @target/paper-smoke-sources.txt
  "$JAVA_BIN" -cp "$PAPER_API_CLASSPATH:$PAPER_API_OUT:$PAPER_SMOKE_OUT:src/main/resources" \
    dev.superseller.veltryx.smoke.PaperFeatureApiTest
  "$JAVA_BIN" -cp "$PAPER_API_CLASSPATH:$PAPER_API_OUT:$PAPER_SMOKE_OUT:src/main/resources" \
    dev.superseller.veltryx.smoke.PaperCountdownApiTest
  "$JAVA_BIN" -cp "$PAPER_API_CLASSPATH:$PAPER_API_OUT:$PAPER_SMOKE_OUT:src/main/resources" \
    dev.superseller.veltryx.smoke.PaperRulesApiTest
  "$JAVA_BIN" -cp "$PAPER_API_CLASSPATH:$PAPER_API_OUT:$PAPER_SMOKE_OUT:src/main/resources" \
    dev.superseller.veltryx.smoke.PaperRulesEventsTest
  "$JAVA_BIN" -cp "$PAPER_API_CLASSPATH:$PAPER_API_OUT:$PAPER_SMOKE_OUT:src/main/resources" \
    dev.superseller.veltryx.smoke.PaperRankApiTest
  "$JAVA_BIN" -cp "$PAPER_API_CLASSPATH:$PAPER_API_OUT:$PAPER_SMOKE_OUT:src/main/resources" \
    dev.superseller.veltryx.smoke.PaperSkinApiTest
  "$JAVA_BIN" -cp "$PAPER_API_CLASSPATH:$PAPER_API_OUT:$PAPER_SMOKE_OUT:src/main/resources" \
    dev.superseller.veltryx.rank.PaperRankDisplayTest
  "$JAVA_BIN" -cp "$PAPER_API_CLASSPATH:$PAPER_API_OUT:$PAPER_SMOKE_OUT:src/main/resources" \
    dev.superseller.veltryx.stats.PaperStatsApiTest
  "$JAVA_BIN" -cp "$PAPER_API_CLASSPATH:$PAPER_API_OUT:$PAPER_SMOKE_OUT:src/main/resources" \
    dev.superseller.veltryx.backup.PaperBackupApiTest
  "$JAVA_BIN" -cp "$PAPER_API_CLASSPATH:$PAPER_API_OUT:$PAPER_SMOKE_OUT:src/main/resources" \
    dev.superseller.veltryx.smoke.PaperRtpGuiTest
  # Compile, but never start, the opt-in destructive live-server probe.
  # Running it requires a disposable Paper server; see paper-live-smoke/README.md.
  LIVE_OUT="target/paper-live-smoke-classes"
  rm -rf "$LIVE_OUT"; mkdir -p "$LIVE_OUT"
  find paper-live-smoke -name '*.java' >target/paper-live-smoke-sources.txt
  "$JAVA_BIN" -jar "$ECJ" -nowarn --release 25 -encoding UTF-8 \
    -cp "$PAPER_API_CLASSPATH:$PAPER_API_OUT" -d "$LIVE_OUT" @target/paper-live-smoke-sources.txt
fi
# Optional actual-NMS integration. Supply the unpacked 26.3 Paper server jar
# and its libraries, not the Paperclip launcher. This does not start a server.
if [[ -n "${NMS_SERVER_CLASSPATH:-}" ]]; then
  if [[ -z "${PAPER_API_CLASSPATH:-}" ]]; then
    echo "error: NMS_SERVER_CLASSPATH also requires PAPER_API_CLASSPATH." >&2; exit 1
  fi
  echo "==> testing against actual Paper 26.3 NMS classes"
  NMS_OUT="target/nms-smoke-classes"
  rm -rf "$NMS_OUT"; mkdir -p "$NMS_OUT"
  find nms-smoke -name '*.java' >target/nms-smoke-sources.txt
  "$JAVA_BIN" -jar "$ECJ" -nowarn --release 25 -encoding UTF-8 \
    -cp "$NMS_SERVER_CLASSPATH:$PAPER_API_OUT" -d "$NMS_OUT" @target/nms-smoke-sources.txt
  "$JAVA_BIN" --enable-native-access=ALL-UNNAMED \
    -cp "$NMS_SERVER_CLASSPATH:$PAPER_API_OUT:$NMS_OUT" dev.superseller.veltryx.christmas.RealSnowNmsTest
  "$JAVA_BIN" --enable-native-access=ALL-UNNAMED \
    -cp "$NMS_SERVER_CLASSPATH:$PAPER_API_OUT:$NMS_OUT" dev.superseller.veltryx.rank.RealRankNmsTest
  # Compile the opt-in, disposable-server-only packet codec probe; do not run it here.
  NMS_LIVE_OUT="target/nms-live-smoke-classes"
  rm -rf "$NMS_LIVE_OUT"; mkdir -p "$NMS_LIVE_OUT"
  find nms-live-smoke -name '*.java' >target/nms-live-smoke-sources.txt
  "$JAVA_BIN" -jar "$ECJ" -nowarn --release 25 -encoding UTF-8 \
    -cp "$NMS_SERVER_CLASSPATH:$PAPER_API_OUT" -d "$NMS_LIVE_OUT" @target/nms-live-smoke-sources.txt
fi

# Keep the plugin's displayed version separate from the branded jar name.
VERSION="0.8.2"
JAR_NAME="vx-${VERSION}"
echo "==> assembling test-only target/${JAR_NAME}.jar"
rm -rf target/jar
rm -f "target/${JAR_NAME}.jar"
mkdir -p target/jar
cp -r "$OUT"/dev target/jar/
cp src/main/resources/*.yml src/main/resources/*.txt target/jar/
sed -i.bak "s/\\\${project.version}/${VERSION}/" target/jar/plugin.yml && rm -f target/jar/plugin.yml.bak
(cd target/jar && zip -qr "../${JAR_NAME}.jar" .)

echo "OK: target/${JAR_NAME}.jar (test-only; do not deploy: stub ABI and no shaded SQLite)"

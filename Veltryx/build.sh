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
rm -rf "$OUT" "$SMOKE_OUT" "$FOLIA_SMOKE_OUT" "$PACKET_SMOKE_OUT" "$PAPER_API_OUT" "$PAPER_SMOKE_OUT"
mkdir -p "$OUT" "$SMOKE_OUT" "$FOLIA_SMOKE_OUT" "$PACKET_SMOKE_OUT"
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
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.PlayerCommandsTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.CountdownTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.VoteTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.RulesTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.RankTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.rank.RankDisplayTest
"$JAVA_BIN" -cp "$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.RtpGuiTest
# The packet bridge uses a separate 26.3-shaped NMS runtime double. These
# classes are test-only and never bundled into the plugin jar.
find packet-smoke -name '*.java' >target/packet-smoke-sources.txt
"$JAVA_BIN" -jar "$ECJ" -nowarn --release 25 -encoding UTF-8 \
  -cp "$OUT" -d "$PACKET_SMOKE_OUT" @target/packet-smoke-sources.txt
"$JAVA_BIN" -cp "$PACKET_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.rank.RankPacketBridgeTest
# Isolated scheduler doubles expose Paper's Folia methods without changing the
# classic-Bukkit doubles used by the rest of the offline suite.
find folia-smoke -name '*.java' >target/folia-smoke-sources.txt
"$JAVA_BIN" -jar "$ECJ" -nowarn --release 25 -encoding UTF-8 \
  -cp "$OUT" -d "$FOLIA_SMOKE_OUT" @target/folia-smoke-sources.txt
"$JAVA_BIN" -cp "$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.smoke.FoliaCountdownTest
"$JAVA_BIN" -cp "$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.smoke.FoliaFeaturesTest
"$JAVA_BIN" -cp "$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.smoke.FoliaOreVisibilityTest
"$JAVA_BIN" -cp "$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.smoke.FoliaRulesTest
"$JAVA_BIN" -cp "$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.smoke.FoliaRankTest
"$JAVA_BIN" -cp "$FOLIA_SMOKE_OUT:$OUT:src/main/resources" dev.superseller.veltryx.rank.FoliaRankDisplayTest
# Optional real JDBC integration: use a locally supplied xerial driver jar.
if [[ -n "${SQLITE_JDBC_JAR:-}" ]]; then
  "$JAVA_BIN" --enable-native-access=ALL-UNNAMED -cp "$OUT:$SMOKE_OUT:src/main/resources:$SQLITE_JDBC_JAR" dev.superseller.veltryx.smoke.SqliteIntegrationTest
fi
# Optional Paper YAML integration: the supplied real API and its dependencies
# must precede the offline stubs. This does not start or test a Paper server.
if [[ -n "${PAPER_YAML_CLASSPATH:-}" ]]; then
  "$JAVA_BIN" -cp "$PAPER_YAML_CLASSPATH:$OUT:$SMOKE_OUT:src/main/resources" dev.superseller.veltryx.smoke.PaperYamlIntegrationTest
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
    dev.superseller.veltryx.rank.PaperRankDisplayTest
  "$JAVA_BIN" -cp "$PAPER_API_CLASSPATH:$PAPER_API_OUT:$PAPER_SMOKE_OUT:src/main/resources" \
    dev.superseller.veltryx.smoke.PaperRtpGuiTest
fi

VERSION="vx-0.8-beta"
echo "==> assembling test-only target/${VERSION}.jar"
rm -rf target/jar
rm -f "target/${VERSION}.jar"
mkdir -p target/jar
cp -r "$OUT"/dev target/jar/
cp src/main/resources/*.yml src/main/resources/*.txt target/jar/
sed -i.bak "s/\\\${project.version}/${VERSION}/" target/jar/plugin.yml && rm -f target/jar/plugin.yml.bak
(cd target/jar && zip -qr "../${VERSION}.jar" .)

echo "OK: target/${VERSION}.jar (test-only; do not deploy: stub ABI and no shaded SQLite)"

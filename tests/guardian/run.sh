#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
jar="${JSON_JAR:-/Applications/Android Studio.app/Contents/plugins/grazie/lib/org.json-json.jar}"
if [ ! -f "$jar" ]; then
  echo "Set JSON_JAR to a locally installed org.json jar." >&2
  exit 1
fi
classes="$(mktemp -d)"
trap 'rm -rf "$classes"' EXIT
app=app/src/main/java/com/safeway/app
javac --release 17 -encoding UTF-8 -cp "$jar" -d "$classes" \
  "$app"/{SafeWayPrefs,GuardianProtocol,GuardianOutbox,PushAlertClient}.java \
  tests/guardian/stubs/android/*/*.java tests/guardian/GuardianFlow.java
java -cp "$classes:$jar" com.safeway.app.GuardianFlow

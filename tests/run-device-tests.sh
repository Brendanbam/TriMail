#!/usr/bin/env bash
set -euo pipefail
./gradlew --no-daemon connectedDebugAndroidTest
mkdir -p app/build/reports/androidTests/screenshots
for shot in inbox selection; do
  adb exec-out run-as com.trimail.app.debug cat "files/ui-audit/$shot.png" > "app/build/reports/androidTests/screenshots/$shot.png"
  test -s "app/build/reports/androidTests/screenshots/$shot.png"
done

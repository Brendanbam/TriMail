#!/usr/bin/env bash
set -euo pipefail
./gradlew --no-daemon connectedDebugAndroidTest
mkdir -p app/build/reports/androidTests/screenshots
for shot in inbox selection; do
  adb pull "/sdcard/Download/TriMailUiAudit/$shot.png" "app/build/reports/androidTests/screenshots/$shot.png"
  python3 -c 'import sys; assert open(sys.argv[1], "rb").read(8) == b"\x89PNG\r\n\x1a\n"' "app/build/reports/androidTests/screenshots/$shot.png"
done

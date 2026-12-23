#!/usr/bin/env bash
# Stage 6: Temurin 25 JRE from the Adoptium apt repository, pinned to one version (05 §3). Node 24 stays installed.
# Run once per VM as root, after the owner approves the change. Re-running is harmless.
set -euo pipefail
PIN="${TEMURIN_VERSION:-25.0.5.1.0+2-0}"   # measured on the standby (K161); bump deliberately, never by apt upgrade
install -d -m 0755 /etc/apt/keyrings
curl -fsSL https://packages.adoptium.net/artifactory/api/gpg/key/public -o /etc/apt/keyrings/adoptium.asc
. /etc/os-release
echo "deb [signed-by=/etc/apt/keyrings/adoptium.asc] https://packages.adoptium.net/artifactory/deb ${VERSION_CODENAME} main" \
  > /etc/apt/sources.list.d/adoptium.list
apt-get update -q
apt-get install -y -q "temurin-25-jre=${PIN}"
apt-mark hold temurin-25-jre
/usr/lib/jvm/temurin-25-jre-arm64/bin/java -version
install -D -m 0755 "$(dirname "$0")/mallakhamb-backend" /usr/local/bin/mallakhamb-backend
install -d /usr/local/share/mallakhamb
install -m 0644 "$(dirname "$0")"/backend-java.conf "$(dirname "$0")"/backend-java-e2e.conf \
  "$(dirname "$0")"/socket-upstream.java "$(dirname "$0")"/socket-upstream.node /usr/local/share/mallakhamb/
echo "Temurin $PIN installed; backend is $(/usr/local/bin/mallakhamb-backend status)"

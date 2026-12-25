#!/usr/bin/env bash
# Compila os dois apps (requer Android SDK e Gradle).
set -euo pipefail
cd "$(dirname "$0")"
./gradlew :eclipse:assembleDebug :luar:assembleDebug

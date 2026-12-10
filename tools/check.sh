#!/usr/bin/env bash
# Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
# Check commands shared by CI and local runs: each CI job calls one section; locally, run without arguments to run all.
#   tools/check.sh            # all
#   tools/check.sh core cli   # run only these sections: core | cli | app | relay
# Requires: core and app need JDK 17; app also needs the Android SDK; cli needs Python 3.10+; relay needs Go.
set -euo pipefail
cd "$(dirname "$0")/.."
PY="${PYTHON:-python3}"

core() {
  ./gradlew :core:test --stacktrace
}

cli() {
  # cliTest first runs cliContractTest (calls the Python CLI through a real subprocess), then the unittests under companions/mika/tests.
  ./gradlew :core:cliTest -PmikaPython="$PY" --stacktrace
  "$PY" -m unittest discover -s tools/i18n -v
  "$PY" tools/i18n/translations.py check
  "$PY" -m unittest discover -s tools -p 'test_pull_logs.py' -v
  "$PY" -m unittest discover -s tools/voice-models -v
  "$PY" -m unittest discover -s plugins -p 'test_*.py' -v
  "$PY" -m unittest discover -s tools/mcp/tests -p 'test_*.py' -v
  "$PY" -m unittest discover -s tools/sandbox -p 'test_*.py' -v
  "$PY" -m unittest discover -s tools/release -p 'test_*.py' -v
  # The fork's translation sync tools (tools/ko-fork/en-sync/README.md).
  "$PY" -m unittest discover -s tools/ko-fork/en-sync -p 'test_*.py' -v
}

app() {
  # assembleDebug verifies the packaging paths unit tests cannot reach; device tests are only compiled, not run.
  ./gradlew :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin --stacktrace
  # Existing issues are frozen in app/lint-baseline.xml; only new error-level issues are blocked.
  ./gradlew :app:lintDebug --stacktrace
}

relay() {
  (cd companions/relay && go test ./...)
  # relayTest first runs go build to produce the real gateway, then runs the full Kotlin -> gateway -> tunnel chain over loopback.
  ./gradlew :core:relayTest --stacktrace
}

steps=("$@")
[ ${#steps[@]} -eq 0 ] && steps=(core cli app relay)
for s in "${steps[@]}"; do
  case "$s" in
    core|cli|app|relay) echo "== $s"; "$s" ;;
    *) echo "未知的检查段：$s（可选 core、cli、app、relay）" >&2; exit 2 ;;
  esac
done

#!/usr/bin/env bash
# Self-test for app-ios/scripts/xcode-project.sh, which makes the Xcode project with one fixed XcodeGen. No network: curl
# and the archive are stand-ins made here. What is asserted:
#   1. every workflow job that builds the Xcode project makes it with that script first, and no workflow gets XcodeGen, or
#      anything else from Homebrew, by itself;
#   2. the pinned archive is fetched over https only, by its own hash, and its XcodeGen runs once, in app-ios;
#   3. a changed archive, a cut one and a download that fails each stop the job, with nothing unpacked or run.
set -uo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SCRIPT="$REPO/app-ios/scripts/xcode-project.sh"
FAILED=0
fail() { echo "    FAIL: $*" >&2; FAILED=1; }

WORK="$(mktemp -d)" && [ -d "$WORK" ] || { echo "xcode-project.test.sh: mktemp failed" >&2; exit 1; }
trap 'rm -rf "$WORK"' EXIT

# 1. The workflows, line by line. Capitals and small letters count the same. A name after two spaces is taken for a job.
shopt -s nocasematch
JOBS=0
for flow in "$REPO"/.github/workflows/*.y*ml; do
  name="${flow##*/}" job="" made=no
  while IFS= read -r line; do
    [[ "$line" =~ ^[[:space:]]*# ]] && continue
    [[ "$line" =~ ^"  "([a-z][a-z0-9_-]*):$ ]] && { job="${BASH_REMATCH[1]}"; made=no; }
    case "$line" in
      *" app-ios/scripts/xcode-project.sh") made=yes; JOBS=$((JOBS + 1)) ;;
      *xcodegen* | *"brew "* | *homebrew*) fail "$name, job $job: a tool from somewhere else: $line" ;;
      *"-project app-ios/"*) [ "$made" = yes ] || fail "$name, job $job: xcodebuild runs before app-ios/scripts/xcode-project.sh has made the project: $line" ;;
    esac
  done < "$flow"
done
shopt -u nocasematch
[ "$JOBS" -gt 0 ] || fail "no workflow job makes its project with app-ios/scripts/xcode-project.sh"

[ -f "$SCRIPT" ] || { fail "there is no app-ios/scripts/xcode-project.sh"; exit 1; }
VERSION="$(grep '^VERSION=' "$SCRIPT" | cut -d= -f2)" SHA256="$(grep '^SHA256=' "$SCRIPT" | cut -d= -f2)"
[[ "$SHA256" =~ ^[0-9a-f]{64}$ ]] || { fail "app-ios/scripts/xcode-project.sh has no SHA-256"; exit 1; }

# An archive shaped like Homebrew's, whose xcodegen only notes where it runs and what it was given.
mkdir -p "$WORK/made/xcodegen/$VERSION/bin" "$WORK/bin" "$WORK/repo/app-ios/scripts"
printf '#!/bin/sh\necho "$PWD $*" >> "$RAN"\n' > "$WORK/made/xcodegen/$VERSION/bin/xcodegen"
chmod +x "$WORK/made/xcodegen/$VERSION/bin/xcodegen"
tar -czf "$WORK/right.tar.gz" -C "$WORK/made" xcodegen
cp "$WORK/right.tar.gz" "$WORK/changed.tar.gz"
echo "one line more" >> "$WORK/changed.tar.gz"
head -c 60 "$WORK/right.tar.gz" > "$WORK/cut.tar.gz"
# This curl notes what it was given, the address last, and writes the archive that the case names. With none it fails,
# as on a 404.
cat > "$WORK/bin/curl" <<'SH'
#!/usr/bin/env bash
out="" last=""
for arg in "$@"; do
  [ "$last" = -o ] && out="$arg"
  last="$arg"
done
printf '%s\n' "$@" > "$ASKED"
[ -n "$ANSWER" ] || { echo "curl: (22) The requested URL returned error: 404" >&2; exit 22; }
cp "$ANSWER" "$out"
SH
chmod +x "$WORK/bin/curl"

# The script as it stands, but with the hash of the archive made here in place of its own.
OURS="$(shasum -a 256 "$WORK/right.tar.gz" | cut -d' ' -f1)"
COPY="$(cat "$SCRIPT")"
printf '%s\n' "${COPY/$SHA256/$OURS}" > "$WORK/repo/app-ios/scripts/xcode-project.sh"

# run <the archive its download gives, or nothing>
run() {
  rm -rf "${WORK:?}/run"
  mkdir "$WORK/run"
  ANSWER="${1:+$WORK/$1.tar.gz}" ASKED="$WORK/run/asked" RAN="$WORK/run/ran" RUNNER_TEMP="$WORK/run" PATH="$WORK/bin:$PATH" \
    bash "$WORK/repo/app-ios/scripts/xcode-project.sh" > "$WORK/run/log" 2>&1
}

# 2.
if run right; then
  [ "$(cat "$WORK/run/ran")" = "$(cd "$WORK/repo/app-ios" && pwd) generate" ] || fail "XcodeGen ran more than once, or somewhere else: $(cat "$WORK/run/ran")"
  [[ "$(tail -n 1 "$WORK/run/asked")" == "https://ghcr.io/v2/homebrew/core/xcodegen/blobs/sha256:$OURS" ]] || fail "another address was asked: $(tail -n 1 "$WORK/run/asked")"
  [ "$(grep -A1 -x -e --proto -e --proto-redir "$WORK/run/asked" | grep -cx '=https')" = 2 ] || fail "the download may leave https"
else
  fail "the pinned archive is refused: $(cat "$WORK/run/log")"
fi

# 3. stops <what is wrong> <the archive its download gives, or nothing>
stops() {
  run "$2" && fail "$1: the job goes on"
  if [ -e "$WORK/run/xcodegen" ] || [ -e "$WORK/run/ran" ]; then fail "$1: something was unpacked or run"; fi
}
stops "a changed archive" changed
stops "a cut archive" cut
stops "a download that fails" ""

[ "$FAILED" = 0 ] || exit 1
echo "    $JOBS workflow jobs make the Xcode project with app-ios/scripts/xcode-project.sh, which stops at any archive but the pinned one"

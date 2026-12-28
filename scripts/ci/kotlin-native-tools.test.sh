#!/usr/bin/env bash
# Self-test for gradle/kotlin-native-tools.sh, which pins the two archives that Kotlin/Native builds with in the iPhone
# build that ships. No network: curl, uname and the archives are stand-ins made here. What is asserted:
#   1. the workflow whose build ships fetches them before Gradle runs, and checks after Gradle that Kotlin unpacked no
#      other;
#   2. on the Mac runner both archives are fetched, over https only, and put where Kotlin looks for them;
#   3. a changed archive, the two swapped, a download that fails, another runner, another Kotlin and a runner that has
#      such tools already each stop the job, and no unchecked archive lies where Kotlin looks;
#   4. once the two lie there, their folder takes no new file, and the job stops if it still does;
#   5. the check after Gradle stops the job if Kotlin unpacked one archive more, one less or another one, or left no list.
set -uo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SCRIPT="$REPO/gradle/kotlin-native-tools.sh"
SHIPS="$REPO/.github/workflows/ios-unsigned.yml"
FAILED=0
fail() { echo "    FAIL: $*" >&2; FAILED=1; }

WORK="$(mktemp -d)" && [ -d "$WORK" ] || { echo "kotlin-native-tools.test.sh: mktemp failed" >&2; exit 1; }
trap 'chmod -R u+w "$WORK"; rm -rf "$WORK"' EXIT

# 1. The shipping workflow, line by line: the fetch, then everything that runs Gradle, then the check, then the upload.
step=start
while IFS= read -r line; do
  [[ "$line" =~ ^[[:space:]]*# ]] && continue
  case "$line" in
    *"run: bash gradle/kotlin-native-tools.sh") [ "$step" = start ] && step=fetched || fail "a second fetch, or a late one: $line" ;;
    *./gradlew* | *app-ios/scripts/prepare.sh*)
      case "$step" in fetched | built) step=built ;; *) fail "Gradle runs before the fetch, or after the check: $line" ;; esac ;;
    *"run: bash gradle/kotlin-native-tools.sh check") [ "$step" = built ] && step=checked || fail "the check is not after Gradle: $line" ;;
    *"uses: actions/upload-artifact"*) [ "$step" = checked ] || fail "a build is uploaded before the check: $line" ;;
  esac
done < "$SHIPS"
[ "$step" = checked ] || fail "ios-unsigned.yml does not check what Kotlin/Native unpacked"

[ -f "$SCRIPT" ] || { fail "there is no gradle/kotlin-native-tools.sh"; exit 1; }
value() { grep "^$1=" "$SCRIPT" | cut -d= -f2; }
LLVM="$(value LLVM)" LIBFFI="$(value LIBFFI)" LLVM_SHA256="$(value LLVM_SHA256)" LIBFFI_SHA256="$(value LIBFFI_SHA256)"
for hash in "$LLVM_SHA256" "$LIBFFI_SHA256"; do
  [[ "$hash" =~ ^[0-9a-f]{64}$ ]] || { fail "gradle/kotlin-native-tools.sh has no SHA-256 for one of its archives"; exit 1; }
done

# Two archives made here stand in for the real ones. The script runs as it is, but with their hashes in place of its own,
# and beside the repository's own list of versions.
mkdir "$WORK/right" "$WORK/bin" "$WORK/gradle"
echo "stand-in LLVM" > "$WORK/right/$LLVM.tar.gz"
echo "stand-in libffi" > "$WORK/right/$LIBFFI.tar.gz"
hash_of() { shasum -a 256 "$WORK/right/$1.tar.gz" | cut -d' ' -f1; }
COPY="$(cat "$SCRIPT")"
COPY="${COPY/$LLVM_SHA256/$(hash_of "$LLVM")}"
COPY="${COPY/$LIBFFI_SHA256/$(hash_of "$LIBFFI")}"
printf '%s\n' "$COPY" > "$WORK/gradle/kotlin-native-tools.sh"

cat > "$WORK/bin/uname" <<'SH'
#!/bin/sh
echo "$RUNNER"
SH
# This curl notes what it was given, the address last, and writes the archive of that name from the case's folder. If the
# folder has none, it fails as on a 404.
cat > "$WORK/bin/curl" <<'SH'
#!/usr/bin/env bash
out="" last=""
for arg in "$@"; do
  [ "$last" = -o ] && out="$arg"
  last="$arg"
done
printf '%s\n' "$@" >> "$ASKED"
[ -f "$ANSWERS/${last##*/}" ] || { echo "curl: (22) The requested URL returned error: 404" >&2; exit 22; }
cp "$ANSWERS/${last##*/}" "$out"
SH
# These checks may run as root, who can write into any folder. This touch goes by the folder's mode, as for any other user.
cat > "$WORK/bin/touch" <<'SH'
#!/usr/bin/env bash
[ -n "$(find "$(dirname "$1")" -maxdepth 0 -perm -u+w)" ] || { echo "touch: $1: Permission denied" >&2; exit 1; }
: > "$1"
SH
chmod +x "$WORK/bin/uname" "$WORK/bin/curl" "$WORK/bin/touch"

# fresh: an empty runner. run [check]: the script on it, with a home folder of its own.
TOOLS="$WORK/run/its-home/.konan/dependencies"
fresh() {
  [ ! -d "$WORK/run" ] || chmod -R u+w "$WORK/run"
  rm -rf "${WORK:?}/run" "$WORK/bin/chmod"
  mkdir -p "$WORK/run/its-home"
  cp "$REPO/gradle/libs.versions.toml" "$WORK/gradle/"
  RUNNER="Darwin arm64" ANSWERS="$WORK/right"
}
run() {
  RUNNER="$RUNNER" ANSWERS="$ANSWERS" ASKED="$WORK/run/asked" RUNNER_TEMP="$WORK/run" HOME="$WORK/run/its-home" \
    PATH="$WORK/bin:$PATH" bash "$WORK/gradle/kotlin-native-tools.sh" "$@" > "$WORK/run/log" 2>&1
}

# 2.
fresh
run || fail "the pinned archives are refused: $(cat "$WORK/run/log")"
[ "$(ls "$TOOLS/cache")" = "$(printf '%s\n' "$LIBFFI.tar.gz" "$LLVM.tar.gz")" ] || fail "other files lie where Kotlin looks: $(ls "$TOOLS/cache")"
for name in "$LLVM" "$LIBFFI"; do cmp -s "$WORK/right/$name.tar.gz" "$TOOLS/cache/$name.tar.gz" || fail "$name is not the archive that was fetched"; done
[ "$(grep -c '^https://download\.jetbrains\.com/kotlin/native/' "$WORK/run/asked")" = 2 ] || fail "another address was asked: $(grep : "$WORK/run/asked")"
[ "$(grep -A1 -x -e --proto -e --proto-redir "$WORK/run/asked" | grep -cx '=https')" = 4 ] || fail "a download may leave https"

# 3. stops <what is wrong>: the job stops, and only checked archives lie where Kotlin looks.
stops() {
  run && fail "$1: the job goes on"
  for file in "$TOOLS"/cache/*; do
    [ ! -e "$file" ] || cmp -s "$file" "$WORK/right/${file##*/}" || fail "$1: an unchecked archive lies where Kotlin looks: ${file##*/}"
  done
}
asked_nothing() { [ ! -e "$WORK/run/asked" ] || fail "$1: something was fetched"; }
changed() { # <a name>: a folder of answers with that archive changed
  cp -r "$WORK/right" "$WORK/changed-$1"
  echo "one line more" >> "$WORK/changed-$1/$1.tar.gz"
  ANSWERS="$WORK/changed-$1"
}
fresh; changed "$LLVM"; stops "a changed LLVM"
fresh; changed "$LIBFFI"; stops "a changed libffi"
mkdir "$WORK/swapped"
cp "$WORK/right/$LLVM.tar.gz" "$WORK/swapped/$LIBFFI.tar.gz"
cp "$WORK/right/$LIBFFI.tar.gz" "$WORK/swapped/$LLVM.tar.gz"
fresh; ANSWERS="$WORK/swapped"; stops "the two swapped"
mkdir "$WORK/none"
fresh; ANSWERS="$WORK/none"; stops "a download that fails"
fresh; RUNNER="Darwin x86_64"; stops "another runner"; asked_nothing "another runner"
fresh; mkdir -p "$TOOLS/$LLVM"; stops "a runner with such tools"; asked_nothing "a runner with such tools"
fresh; echo 'kotlin = "0.0.0"' > "$WORK/gradle/libs.versions.toml"; stops "another Kotlin"; asked_nothing "another Kotlin"

# 4.
fresh; run || fail "the pinned archives are refused: $(cat "$WORK/run/log")"
[ -n "$(find "$TOOLS/cache" -maxdepth 0 ! -perm -u+w ! -perm -g+w ! -perm -o+w)" ] || fail "the folder of the two still takes new files: $(ls -ld "$TOOLS/cache")"
[ -f "$TOOLS/cache/.lock" ] || fail "Kotlin's lock file is missing, and Kotlin can't make it there anymore"
fresh; printf '#!/bin/sh\nexit 0\n' > "$WORK/bin/chmod"; chmod +x "$WORK/bin/chmod"
stops "a folder that still takes new files"

# 5. unpacked <name>...: Kotlin's list of what it unpacked.
unpacked() { fresh; mkdir -p "$TOOLS"; printf '%s\n' "$@" > "$TOOLS/.extracted"; }
unpacked "$LLVM" "$LIBFFI"; run check || fail "the check refuses the two pinned archives: $(cat "$WORK/run/log")"
unpacked "$LIBFFI" "$LLVM"; run check || fail "the check refuses the two pinned archives in the other order"
unpacked "$LLVM" "$LIBFFI" lldb-4-macos; run check && fail "one archive more: the job goes on"
unpacked "$LLVM"; run check && fail "one archive less: the job goes on"
unpacked "$LLVM" "$LIBFFI-2"; run check && fail "another libffi: the job goes on"
fresh; run check && fail "no list: the job goes on"
[ ! -e "$WORK/run/asked" ] || fail "the check fetched something"

[ "$FAILED" = 0 ] || exit 1
echo "    the iPhone build that ships takes the two pinned Kotlin/Native archives and stops at any other"

#!/usr/bin/env bash
# Fetches the two archives that Kotlin/Native builds with in the iPhone build that ships: LLVM, for its clang, and libffi,
# both from JetBrains. Each is pinned by SHA-256, and one with another hash stops the job. They go where Kotlin looks for
# them before Gradle runs, so Kotlin downloads neither. After that, their folder takes no new file, so Kotlin can't save
# another archive there.
#   gradle/kotlin-native-tools.sh          before Gradle, on a runner that has no Kotlin/Native tools yet
#   gradle/kotlin-native-tools.sh check    after Gradle: Kotlin has unpacked these two and nothing else
#
# The two archives belong to one version of Kotlin. To move to another version, change KOTLIN, both names, both hashes and
# the folder in the address of LLVM here, in the same commit as gradle/libs.versions.toml. The names stand in the
# compiler's konan/konan.properties, as llvm.macos_arm64.user and libffiDir.macos_arm64. Before a hash goes in, check its
# archive by hand:
#   - its SHA-256 is the one that JetBrains publishes at the same address with .sha256 at the end;
#   - its signature, at the same address with .asc at the end, is good, by the key that also signs Kotlin on Maven
#     Central, with the fingerprint 6F538074CCEBF35F28AF9B066A0975F8B1127B83. If that key ever changes, take the new
#     fingerprint from somewhere other than this server.
# scripts/ci/kotlin-native-tools.test.sh checks this script, and that the build that ships uses it.
set -euo pipefail

KOTLIN=2.4.21
SERVER=https://download.jetbrains.com/kotlin/native
LLVM=llvm-21-aarch64-macos-essentials-97
LLVM_SHA256=62fd78f090353aa7b2c6601ad6f95bd7a0b0558b18f86978043cc878321b408a
LIBFFI=libffi-3.3-1-macos-arm64
LIBFFI_SHA256=8ca0102ad5b626e8b1699f311ab098354a90154ea3e44951f28ebdd256862ba9
TOOLS="$HOME/.konan/dependencies"

# fetch <the folder on the server> <the archive's name> <its hash>
fetch() {
  local archive="$RUNNER_TEMP/$2.tar.gz"
  echo "$2 from $1"
  curl --proto '=https' --proto-redir '=https' --connect-timeout 30 --max-time 900 -sSfL --retry 3 -o "$archive" "$1/$2.tar.gz"
  echo "$3  $archive" | shasum -a 256 -c -
  mv "$archive" "$TOOLS/cache/"
}

case "${1-}" in
  "")
    [ "$(uname -sm)" = "Darwin arm64" ] || { echo "no Kotlin/Native tools are pinned for $(uname -sm)" >&2; exit 1; }
    grep -qx "kotlin = \"$KOTLIN\"" "$(dirname "${BASH_SOURCE[0]}")/libs.versions.toml" ||
      { echo "these tools belong to Kotlin $KOTLIN, and gradle/libs.versions.toml names another version" >&2; exit 1; }
    [ ! -e "$HOME/.konan" ] || { echo "this runner has Kotlin/Native tools already" >&2; exit 1; }
    mkdir -p "$TOOLS/cache"
    fetch "$SERVER/resources/llvm/21-aarch64-macos" "$LLVM" "$LLVM_SHA256"
    fetch "$SERVER" "$LIBFFI" "$LIBFFI_SHA256"
    # Kotlin saves what it downloads in this folder and unpacks it from there. From here on, the folder takes no new file,
    # so a download ends before there is anything to unpack. Kotlin also keeps a lock file here. It couldn't make that
    # itself anymore, so it's made now.
    touch "$TOOLS/cache/.lock"
    chmod a-w "$TOOLS/cache"
    if touch "$TOOLS/cache/.new" 2>/dev/null; then
      echo "the folder where Kotlin/Native saves its downloads still takes new files" >&2
      exit 1
    fi ;;
  check)
    # Kotlin writes the name of each archive it unpacks into this file.
    printf '%s\n' "$LIBFFI" "$LLVM" | diff - <(LC_ALL=C sort "$TOOLS/.extracted") ||
      { echo "Kotlin/Native has not unpacked exactly the two archives pinned here" >&2; exit 1; }
    echo "Kotlin/Native unpacked $LLVM and $LIBFFI, and nothing else" ;;
  *) echo "usage: gradle/kotlin-native-tools.sh [check]" >&2; exit 2 ;;
esac

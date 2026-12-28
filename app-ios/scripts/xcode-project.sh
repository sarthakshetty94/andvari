#!/usr/bin/env bash
# Makes app-ios/Andvari.xcodeproj from app-ios/project.yml in the hosted workflows, with one fixed XcodeGen: Homebrew's
# build of it for Apple's chips, pinned by SHA-256. A file with another hash stops the job before any of it is unpacked.
#
# To move to another XcodeGen, change VERSION and SHA256 together. The hash is the one that Homebrew names for
# arm64_sequoia in https://formulae.brew.sh/api/formula/xcodegen.json. Before it goes in, check its file by hand:
#   gh attestation verify <the file> --repo Homebrew/homebrew-core
# shows that Homebrew's own workflow on GitHub built it.
# scripts/ci/xcode-project.test.sh checks this script, and that no workflow gets XcodeGen from somewhere else.
set -euo pipefail

VERSION=2.49.1
SHA256=118005d5942cea9a1cb625c01ee0e87754592c226edff01b82f0bd6903c07b98
URL="https://ghcr.io/v2/homebrew/core/xcodegen/blobs/sha256:$SHA256"

ARCHIVE="$RUNNER_TEMP/xcodegen-$VERSION.tar.gz"
echo "XcodeGen $VERSION from $URL"
# This server answers only a request that carries a token. This one is no secret: Homebrew sends the same for everybody.
curl --proto '=https' --proto-redir '=https' --connect-timeout 30 --max-time 300 -sSfL --retry 3 \
  -H 'Authorization: Bearer QQ==' -o "$ARCHIVE" "$URL"
echo "$SHA256  $ARCHIVE" | shasum -a 256 -c -
tar -xzf "$ARCHIVE" -C "$RUNNER_TEMP"

cd "$(dirname "${BASH_SOURCE[0]}")/.."
"$RUNNER_TEMP/xcodegen/$VERSION/bin/xcodegen" generate

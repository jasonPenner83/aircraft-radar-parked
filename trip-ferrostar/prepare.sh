#!/bin/sh
# Copies Road Trip's source into build/shared and makes the test app's changes to the copy.
set -e
cd "$(dirname "$0")"
rm -rf build/shared
mkdir -p build/shared
cp -r ../trip/src/main ../trip/src/test build/shared/
patch -d build/shared -p1 --no-backup-if-mismatch < changes.patch

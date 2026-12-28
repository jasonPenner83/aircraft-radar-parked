#!/bin/sh
# After changing build/shared by hand: makes changes.patch again from the difference with ../trip/src.
set -e
cd "$(dirname "$0")"
T=$(mktemp -d)
mkdir "$T/a"
cp -r ../trip/src/main ../trip/src/test "$T/a/"
cp -r build/shared "$T/b"
(cd "$T" && diff -ruN a b || true) | sed 's/^\(---\|+++\) \([^\t]*\)\t.*/\1 \2/' > changes.patch
rm -rf "$T"

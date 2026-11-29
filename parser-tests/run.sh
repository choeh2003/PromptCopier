#!/usr/bin/env bash
# Runs the prompt/code parser against every post format collected so far.
set -euo pipefail
cd "$(dirname "$0")"
SRC=../app/src/main/java/com/choeh/promptcopier
KOTLINC=${KOTLINC:-kotlinc}
"$KOTLINC" -nowarn Ctx.kt Stubs.kt "$SRC/ImageCodes.kt" "$SRC/PromptTrim.kt" Tests.kt -include-runtime -d /tmp/parser-tests.jar
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -jar /tmp/parser-tests.jar | tee /tmp/parser-tests.out
grep -q "ALL PASS" /tmp/parser-tests.out

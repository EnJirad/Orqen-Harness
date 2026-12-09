#!/usr/bin/env bash
# Fast, JVM-only test runner for the SIVE pure-logic modules.
#
# Why this exists: `./gradlew testDebugUnitTest` compiles the whole Android app module first
# (10+ minutes) which makes the review/verification logic painful to iterate on. The SIVE core
# files are deliberately free of Android imports, so they can be compiled and executed on a plain
# JVM with the Kotlin compiler that is already in the Gradle cache.
#
# This is a FAST FEEDBACK tool. It is not a replacement for `./gradlew testDebugUnitTest`, which
# remains the authoritative gate for the Android build.
#
# Usage: scripts/run-sive-unit-tests.sh [extra kotlin sources...]
set -uo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
M2="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
WORK="${TMPDIR:-/tmp}/sive-unit-tests"
OUT="$WORK/classes"
mkdir -p "$OUT"

find_jar() {
  find "$M2/$1" -name "$2" 2>/dev/null | head -1
}

# Resolve the Kotlin version from the local Gradle cache instead of pinning one by hand: a stale
# pin makes this script die with exit 2 ("could not locate KCE") on any machine whose cache holds
# a different compiler, which silently destroys the test evidence the reviewer depends on.
detect_kotlin_version() {
  local dir="$M2/org.jetbrains.kotlin/kotlin-compiler-embeddable"
  [ -d "$dir" ] || return 1
  # Highest version first (sort -V), and only a version that actually has a jar on disk.
  local v
  for v in $(ls -1 "$dir" 2>/dev/null | sort -Vr); do
    if find "$dir/$v" -name "kotlin-compiler-embeddable-$v.jar" 2>/dev/null | head -1 | grep -q .; then
      printf '%s' "$v"
      return 0
    fi
  done
  return 1
}

KOTLIN_VERSION="${KOTLIN_VERSION:-$(detect_kotlin_version || true)}"
if [ -z "${KOTLIN_VERSION:-}" ]; then
  echo "FAIL: no kotlin-compiler-embeddable found in $M2" >&2
  exit 2
fi

KCE="$(find_jar org.jetbrains.kotlin/kotlin-compiler-embeddable "kotlin-compiler-embeddable-$KOTLIN_VERSION.jar")"
STDLIB="$(find_jar org.jetbrains.kotlin/kotlin-stdlib "kotlin-stdlib-$KOTLIN_VERSION.jar")"
SCRIPT_RT="$(find_jar org.jetbrains.kotlin/kotlin-script-runtime "kotlin-script-runtime-$KOTLIN_VERSION.jar")"
TROVE="$(find_jar org.jetbrains.intellij.deps/trove4j 'trove4j-*.jar')"
JUNIT="$(find_jar junit/junit 'junit-4.13.2.jar')"
HAMCREST="$(find_jar org.hamcrest/hamcrest-core 'hamcrest-core-1.3.jar')"
JSON="$(find_jar org.json/json 'json-*.jar')"
ANNOTATIONS="$(find_jar org.jetbrains/annotations 'annotations-*.jar')"
COROUTINES="$(find_jar org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm 'kotlinx-coroutines-core-jvm-*.jar')"
REFLECT="$(find_jar org.jetbrains.kotlin/kotlin-reflect 'kotlin-reflect-*.jar')"

# Coroutines are required: the SIVE core APIs expose suspend functions and the tests drive them
# through runBlocking, so a classpath without kotlinx-coroutines cannot even compile the suite.
for jar_name in KCE STDLIB JUNIT COROUTINES; do
  if [ -z "${!jar_name}" ]; then
    echo "FAIL: could not locate $jar_name in $M2" >&2
    exit 2
  fi
done

COMPILER_CP=""
for j in "$KCE" "$STDLIB" "$SCRIPT_RT" "$TROVE" "$ANNOTATIONS" "$REFLECT" "$COROUTINES"; do
  [ -n "$j" ] && COMPILER_CP="${COMPILER_CP:+$COMPILER_CP:}$j"
done
RUN_CP="$OUT:$STDLIB:$JUNIT:$HAMCREST:$COROUTINES${JSON:+:$JSON}"

# SIVE core: keep this list limited to files with no Android dependencies.
SOURCES=(
  "app/src/main/java/com/jarves/mh/multiagent/engine/ReviewProtocol.kt"
  "app/src/main/java/com/jarves/mh/multiagent/engine/SiveVerification.kt"
  "app/src/main/java/com/jarves/mh/multiagent/engine/SiveRuntime.kt"
  "app/src/main/java/com/jarves/mh/runtime/VerificationLedger.kt"
  "app/src/main/java/com/jarves/mh/multiagent/engine/GitRevision.kt"
  "app/src/main/java/com/jarves/mh/multiagent/engine/RetryController.kt"
  "app/src/main/java/com/jarves/mh/multiagent/engine/VerificationCycleBudget.kt"
  "app/src/main/java/com/jarves/mh/multiagent/engine/FailureDiagnosis.kt"
)
TESTS=(
  "app/src/test/java/com/jarves/mh/multiagent/engine/ReviewProtocolTest.kt"
  "app/src/test/java/com/jarves/mh/multiagent/engine/SiveVerificationTest.kt"
  "app/src/test/java/com/jarves/mh/runtime/VerificationLedgerTest.kt"
  "app/src/test/java/com/jarves/mh/multiagent/engine/SivePhase1GateTest.kt"
  "app/src/test/java/com/jarves/mh/multiagent/engine/SivePhase2Test.kt"
  "app/src/test/java/com/jarves/mh/multiagent/engine/SivePhase3Test.kt"
  "app/src/test/java/com/jarves/mh/multiagent/engine/SiveEvidenceWiringTest.kt"
  "app/src/test/java/com/jarves/mh/multiagent/engine/SivePhase4ObservabilityTest.kt"
  "app/src/test/java/com/jarves/mh/multiagent/engine/SiveParallelCoordinatorTest.kt"
)

PRESENT_MAIN=()
for f in "${SOURCES[@]}"; do [ -f "$REPO_ROOT/$f" ] && PRESENT_MAIN+=("$REPO_ROOT/$f"); done
PRESENT_TESTS=()
for f in "${TESTS[@]}"; do [ -f "$REPO_ROOT/$f" ] && PRESENT_TESTS+=("$REPO_ROOT/$f"); done
PRESENT_TESTS+=("$@")

echo "== compiling ${#PRESENT_MAIN[@]} source file(s) and ${#PRESENT_TESTS[@]} test file(s) =="
rm -rf "$OUT"; mkdir -p "$OUT"
java -cp "$COMPILER_CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect \
  -classpath "$STDLIB:$JUNIT:$HAMCREST${JSON:+:$JSON}" \
  -d "$OUT" \
  "${PRESENT_MAIN[@]}" "${PRESENT_TESTS[@]}" 2>&1 | grep -v '^warning: unable to find' || true

if [ ! -d "$OUT/com" ]; then
  echo "FAIL: compilation produced no classes" >&2
  exit 1
fi

# Collect JUnit4 test class names from the compiled output.
TEST_CLASSES=()
while IFS= read -r cls; do TEST_CLASSES+=("$cls"); done < <(
  cd "$OUT" && find . -name '*Test.class' | sed 's|^\./||; s|\.class$||; s|/|.|g' | sort
)

if [ ${#TEST_CLASSES[@]} -eq 0 ]; then
  echo "FAIL: no compiled test classes found" >&2
  exit 1
fi

echo "== running ${#TEST_CLASSES[@]} test class(es) =="
java -cp "$RUN_CP" org.junit.runner.JUnitCore "${TEST_CLASSES[@]}"
status=$?
echo "== exit code: $status =="
exit $status

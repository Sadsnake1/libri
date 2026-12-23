#!/bin/sh
# Builds and tests the pure-Kotlin modules (engine, core, desk) with the Kotlin compiler alone:
# no Gradle run, no Android SDK, a few seconds. This is how the ground work was checked.
#   tools/kc.sh build    compile core, engine and desk into build/kc
#   tools/kc.sh test     compile and run every test
#   tools/kc.sh desk ... run the desk tool (render pages to PNG, time the engine)
#   tools/kc.sh app      run the app's own tests (app/src/test) through Gradle: they compile against Android's stubs
#
# It needs the Kotlin compiler's jars and JUnit 4. Every Gradle distribution has them in its lib
# folder, so it looks there: $KOTLIN_LIB if set, then $GRADLE_HOME/lib, /opt/gradle-*/lib and the
# Gradle wrapper's downloads under $GRADLE_USER_HOME (else ~/.gradle). When none is found it runs the same thing through
# ./gradlew instead (the wrapper is added in stage 0).
set -e
cd "$(dirname "$0")/.."

G=""
for d in "$KOTLIN_LIB" "$GRADLE_HOME/lib" /opt/gradle-*/lib "${GRADLE_USER_HOME:-$HOME/.gradle}"/wrapper/dists/*/*/gradle-*/lib; do
  if [ -n "$d" ] && ls "$d"/kotlin-compiler-embeddable-*.jar >/dev/null 2>&1; then G="$d"; break; fi
done
if [ -z "$G" ]; then
  echo "tools/kc.sh: no Kotlin compiler jars found; using ./gradlew. (Set KOTLIN_LIB to a Gradle distribution's lib folder for the quick way.)" >&2
  case "$1" in
    build) exec ./gradlew :engine:assemble :core:assemble :desk:assemble ;;
    test) exec ./gradlew :engine:test :core:test ;;
    desk) shift; exec ./gradlew -q :desk:run --args="$*" ;;
    app) exec ./gradlew -q :app:testDebugUnitTest ;;
    *) echo "usage: tools/kc.sh build | test | app | desk <args>"; exit 2 ;;
  esac
fi

# Java on Windows (Git Bash) takes ';' between classpath entries and C:/ paths; elsewhere ':'.
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) SEP=';'; native_path() { cygpath -m "$1"; } ;;
  *) SEP=':'; native_path() { printf '%s' "$1"; } ;;
esac
# The JDK Gradle uses (JAVA_HOME), else the first java on the path.
JAVA=java
[ -n "$JAVA_HOME" ] && JAVA="$JAVA_HOME/bin/java"
# Classpath entries joined for this Java.
cp() { out=""; for p in "$@"; do [ -n "$p" ] && out="$out${out:+$SEP}$(native_path "$p")"; done; printf '%s' "$out"; }

# The first jar matching a pattern, in lib or lib/plugins; JUnit also in Gradle's download cache
# (any build that ran its tests left it there).
jar() { ls "$G"/$1 "$G"/plugins/$1 2>/dev/null | head -1; }
cached() { ls "${GRADLE_USER_HOME:-$HOME/.gradle}"/caches/modules-2/files-2.1/$1 2>/dev/null | head -1; }
STD=$(jar 'kotlin-stdlib-[0-9]*.jar')
KC_JARS="$STD"
for p in 'kotlin-compiler-embeddable-*.jar' 'kotlin-script-runtime-*.jar' 'kotlin-reflect-*.jar' 'kotlin-daemon-embeddable-*.jar' 'trove4j-*.jar' 'annotations-[0-9]*.jar' 'kotlinx-coroutines-core-jvm-*.jar'; do
  j=$(jar "$p"); [ -n "$j" ] && KC_JARS="$KC_JARS $j"
done
# shellcheck disable=SC2086
KC=$(cp $KC_JARS)
JUNIT_JAR=$(jar 'junit-4*.jar'); [ -n "$JUNIT_JAR" ] || JUNIT_JAR=$(cached 'junit/junit/4.13.2/*/junit-4.13.2.jar')
HAMCREST_JAR=$(jar 'hamcrest-core-*.jar'); [ -n "$HAMCREST_JAR" ] || HAMCREST_JAR=$(cached 'org.hamcrest/hamcrest-core/1.3/*/hamcrest-core-1.3.jar')
# KC_OUT: another output folder, so two runs side by side do not overwrite each other.
OUT=${KC_OUT:-build/kc}

# Compiles; a compile error stops the script (no tests run against old classes).
kotlinc() {
  log=$("$JAVA" -Xshare:auto -cp "$KC" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -nowarn -jvm-target 17 -Xjdk-release=17 "$@" 2>&1) || status=$?
  # Newer JDKs warn about the compiler's own use of sun.misc.Unsafe: not ours, left out.
  printf '%s\n' "$log" | grep -v "^Picked up" | grep -vE "^WARNING: .*(Unsafe|maintainers of class)" | grep . || true
  return ${status:-0}
}
build() {
  # Cleared first: a class whose source was deleted would otherwise stay and run.
  rm -rf $OUT/main; mkdir -p $OUT/main
  kotlinc -cp "$(cp "$STD")" -d $OUT/main $(find core/src/main engine/src/main desk/src/main -name "*.kt")
  # What the modules read from their own jar (core's sync-model.bin).
  for r in core/src/main/resources engine/src/main/resources; do if [ -d "$r" ]; then command cp -R "$r/." "$OUT/main/"; fi; done
}
case "$1" in
  build) build ;;
  test)
    if [ -z "$JUNIT_JAR" ] || [ -z "$HAMCREST_JAR" ]; then
      echo "tools/kc.sh: JUnit 4 not found (lib, or Gradle's cache); using ./gradlew." >&2
      exec ./gradlew :engine:test :core:test
    fi
    build
    rm -rf $OUT/test; mkdir -p $OUT/test
    # The tests see what is internal in the modules, as Gradle lets them.
    kotlinc "-Xfriend-paths=$(native_path "$PWD/$OUT/main")" -cp "$(cp "$STD" "$PWD/$OUT/main" "$JUNIT_JAR" "$HAMCREST_JAR")" -d $OUT/test $(find core/src/test engine/src/test -name "*.kt")
    for r in core/src/test/resources engine/src/test/resources; do if [ -d "$r" ]; then command cp -R "$r/." "$OUT/test/"; fi; done
    CLASSES=$(cd $OUT/test && find . -name "*Test.class" | sed 's#^./##; s#.class$##; s#/#.#g' | sort)
    # shellcheck disable=SC2086
    "$JAVA" -Djava.awt.headless=true -cp "$(cp "$STD" $OUT/main $OUT/test "$JUNIT_JAR" "$HAMCREST_JAR")" org.junit.runner.JUnitCore $CLASSES 2>&1 | grep -v "^Picked up"
    ;;
  desk)
    # The tool's own exit status is kept through the filter (a sweep that finds a row wider than the page ends with 1).
    # Under set -e a failing command would end the braces before its status is written: 0 first, the status on failure.
    shift; status_file=$(mktemp); echo 0 > "$status_file"
    { "$JAVA" -Djava.awt.headless=true -cp "$(cp "$STD" $OUT/main)" libri.desk.DeskKt "$@" 2>&1 || echo $? > "$status_file"; } | grep -v "^Picked up"
    status=$(cat "$status_file"); rm -f "$status_file"; exit "$status" ;;
  app) exec ./gradlew -q :app:testDebugUnitTest ;;
  *) echo "usage: tools/kc.sh build | test | app | desk <args>"; exit 2 ;;
esac

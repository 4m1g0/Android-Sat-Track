#!/usr/bin/env bash
# One Gradle at a time, for several people or agents working in the same tree. Usage: tools/gradle.sh :core:test --tests '*Sgp4*'
cd "$(dirname "$0")/.." || exit 1
export JAVA_HOME="${ANDROID_JDK:-$HOME/Android/jdk}"
mkdir -p build; exec flock build/.gradle-lock ./gradlew -q --console=plain "$@"

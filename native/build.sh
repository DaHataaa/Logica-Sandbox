#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

JAVA_HOME="${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}"
CXX="${CXX:-g++}"

mkdir -p build linux-x64
"$CXX" -O3 -funroll-loops -shared -fPIC -std=c++17 -fomit-frame-pointer \
  -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" -pthread \
  src/logiccore.cpp -o build/liblogiccore.so

cp -f build/liblogiccore.so linux-x64/liblogiccore.so
mkdir -p ../src/main/resources/native/linux-x64
cp -f build/liblogiccore.so ../src/main/resources/native/linux-x64/liblogiccore.so
printf 'Built: %s\n' "$(pwd)/linux-x64/liblogiccore.so"

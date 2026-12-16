# Logica-Sandbox Native Core

Нативное C++/JNI ядро симуляции для Logica-Sandbox.

## Что здесь лежит

- `src/logiccore.cpp` — dense event-driven ядро: клетки, сигналы, гейты, `bridge`, `getter`, `power`, `peg`,
  многослойные пеги, интегральные схемы (`CircuitRuntime` портирован в C++), JNI-экспорт для Java.
- `build.ps1` — сборка DLL через Zig (`zig c++`, target `x86_64-windows-gnu`, по умолчанию
  `-mcpu=znver1 -O3 -funroll-loops`) и копирование результата в ресурсы проекта:
  `src/main/resources/native/windows-x64/logiccore.dll` и `target/classes/native/windows-x64/logiccore.dll`.
- `windows-x64/logiccore.dll` — готовая собранная библиотека (та же, что лежит в ресурсах и попадает в jar).

## Сборка

```powershell
powershell -ExecutionPolicy Bypass -File native\build.ps1
```

Для другого CPU (например, если `znver1` не поддерживается):

```powershell
powershell -ExecutionPolicy Bypass -File native\build.ps1 -Cpu baseline
```

Требуется JDK с `include/jni.h` (по умолчанию `C:\Program Files\Java\latest\jdk-27`, можно задать `-JdkHome`).
Zig ищется в `native\_pydeps\ziglang\zig.exe`, затем в соседнем `Logica-Sandbox-Native\_pydeps\ziglang\zig.exe`,
затем в `PATH`. Поставить портативный Zig:

```powershell
python -m pip install --target native\_pydeps ziglang
```

## Linux x64

Для Linux ядро собирается в `liblogiccore.so`. Нужны `g++` и JDK с `include/jni.h`:

```bash
./native/build.sh
```

Скрипт компилирует `src/logiccore.cpp` в `native/linux-x64/liblogiccore.so` и копирует результат
в `src/main/resources/native/linux-x64/liblogiccore.so`. Готовая `.so` уже лежит в репозитории.
`NativeCore` на Linux x64 загружает её из jar-ресурса `/native/linux-x64/liblogiccore.so` так же,
как DLL на Windows; при ошибке загрузки приложение переключается на Java-ядро.

## Как DLL попадает в приложение

- Maven упаковывает `src/main/resources/native/windows-x64/logiccore.dll` в jar как
  `/native/windows-x64/logiccore.dll`.
- `NativeCore` извлекает её в `data/native/logiccore-<hash>.dll` (или во временную папку, если `data/`
  недоступна) и загружает через `System.load`.
- Если DLL не загрузилась, `SimulationEngine` автоматически переключается на Java-ядро.

При сборке exe через `jpackage` для JDK 24+ передаётся `--java-options "--enable-native-access=ALL-UNNAMED"`,
чтобы не было предупреждений о нативной загрузке.

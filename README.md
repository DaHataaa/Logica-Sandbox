<div align="center">

# Logica-Sandbox

**Простые правила. Бесконечные возможности.**

Песочница цифровой логики, в которой из стрелок, гейтов, мостов и пегов собираются
счётчики, сумматоры, память, процессоры и целые машины.

`Windows x64` · `Linux x64` · `Java 17+` · `C++/JNI` · `MIT`

</div>

---

## О проекте

**Logica-Sandbox** — редактор и симулятор цифровых схем в реальном времени. Каждый блок делает
одну простую вещь: пропускает сигнал, инвертирует, складывает или связывает слои. Тик за тиком
из этих кирпичиков вырастают сначала осциллятор, потом полусумматор, потом регистр, а потом
и собственный процессор.

- **10 блоков** — `arrow`, `getter`, `bridge`, `peg`, `power`, `not`, `or`, `and`, `xor`, `text`
- **5 слоёв** — многослойные схемы с вертикальными связями через `peg`
- **Интегральные схемы** — выделил область, назначил порты, получил готовый чип в библиотеке
- **Скрипты** — встроенный язык для автоматизации сборки и работы с картой
- **Нативное ядро** — C++/JNI-симуляция с реальным realtime-тиком и Java-fallback
- **Комфортный редактор** — выделение, буфер обмена, Undo/Redo, повороты, отражения
- **Кастомизация** — текстурпаки, цвета и звуки в `data/`
- **Обновления** — тихая проверка новых релизов на GitHub и установка по кнопке с сохранением карт и схем
- **Content Library** — каталог карт, схем и текстурпаков из отдельного репозитория: просмотр, скачивание и обновление

---

## Запуск

### Готовый exe

1. Скачай последний архив со страницы [**Releases**](https://github.com/DaHataaa/Logica-Sandbox/releases).
2. Распакуй `Logica-Sandbox-2.2.1.zip`.
3. Запусти `Logica-Sandbox\Logica-Sandbox.exe`.

В архиве — приложение и две карты: **`QUICK GUIDE`** (короткий интерактивный гайд) и
**`dht8h-micro`**. Остальные карты, схемы и скрипты появляются в `data/` по ходу игры.

### Из исходников

Нужны **JDK 17+** и **Maven 3.9+**.

```bash
git clone https://github.com/DaHataaa/Logica-Sandbox.git
cd Logica-Sandbox
mvn javafx:run
```

Или собрать jar:

```bash
mvn clean package
# → target/Logica-Sandbox-2.2.1.jar
```

Для запуска jar держи рядом с ним папку `data/`. В IntelliJ IDEA достаточно открыть `pom.xml`,
дать Maven подтянуть зависимости и запустить `com.app.Launcher`.

### Linux x64

Maven на Linux подтянет Linux-нативы JavaFX:

```bash
sudo apt install -y openjdk-21-jdk maven
git clone https://github.com/DaHataaa/Logica-Sandbox.git
cd Logica-Sandbox
mvn javafx:run
```

Нативное C++ ядро для Linux собирается через `./native/build.sh` (нужны `g++` и JDK с
`include/jni.h`). Готовая `native/linux-x64/liblogiccore.so` уже лежит в репозитории.
Если `.so` недоступна, приложение автоматически работает на Java-ядре.

---

## Управление

| Действие | Клавиши |
|---|---|
| Выбрать блок | `1`–`0` или палитра справа |
| Направление блока | `W` `A` `S` `D` |
| Поставить / удалить | `LMC` или `F` / `R` |
| Панорама / зум | `RMC+drag` / колесо, `-` `+` |
| Слой вверх / вниз | `T` / `G` |
| Курсор с клавиатуры | Стрелки |
| Выделение | `E` + перетаскивание |
| Копировать / вставить / вырезать | `C` / `V` / `X` |
| Снять выделение / удалить выделенное | `D` / `R` |
| Повернуть / отразить | `Ctrl+D` / `Ctrl+A`, `Shift+W/A/S/D` |
| Undo / Redo | `Ctrl+Z` / `Ctrl+Shift+Z` |
| Сохранить / сохранить как | `Ctrl+S` / `Ctrl+Shift+S` |
| Скрипты / схемы / debug | `F2` / `F4` / `F3` |
| Пауза / продолжить | `Space` |
| Справка | `H` или `? HELP` |

Скорость задаётся в поле **SIM. SPEED** справа. Введи `-1` или `max`, чтобы убрать лимит TPS.

В меню: двойной клик по карте — играть, `RMC` — переименовать или удалить. В библиотеке схем
и скриптов `RMC` открывает контекстное меню; опасные действия требуют второго подтверждения.

---

## Блоки

`ns` — количество активных входов, пришедших в клетку за прошлый тик.

| Блок | Что делает |
|---|---|
| `arrow` | Провод: передаёт сигнал на 1 клетку в своём направлении. Горит при `ns > 0`. |
| `getter` | Направленный съём: читает клетку сзади и питает себя и клетку через одну впереди. |
| `bridge` | Передаёт сигнал на 2 клетки вперёд; промежуточная клетка не затрагивается. |
| `peg` | Вертикальный via: связывает одинаковые `(x, y)` на всех слоях. |
| `power` | Всегда `1`; даёт `+1` всем ортогональным непустым соседям. |
| `not` | Инвертор: `1` при `ns == 0`. Без входа горит. |
| `or` | `1` при `ns >= 1`. |
| `and` | `1` при `ns >= 2`. |
| `xor` | `1` при нечётном `ns`. |
| `text` | Показывает одну из двух подписей (ON/OFF через `|`); логика как у провода. |

**Направления:** `u / r / d / l`. Вход учитывается, только если источник смотрит в клетку своим
выходом (кроме `power`, который бьёт во все 4 стороны). `peg` — вертикальный узел: управляй им
стрелкой или гейтом, направленным в пег, а читай на другом слое через `getter`.

---

## Интегральные схемы

- Выдели область (`E` + перетаскивание) → `Ctrl+I` — создать схему из выделения.
- `F4` — библиотека схем. Двойной клик берёт схему в руку, `RMC` — `PLACE / EDIT / DUPLICATE / DELETE`.
- В руке: `LMC` / `V` — штамп; `Ctrl+D` / `Ctrl+A` — вращение; `Shift+W/A/S/D` — отражение;
  `D` / `Esc` — отмена.
- Удалить установленную схему: `R` по любой клетке корпуса.
- **Fast mode**: кнопка-молния в правом верхнем углу установленного чипа компилирует комбинационную
  схему в таблицу истинности (один тик на чип). Повторный клик включает/выключает режим; таблица
  живёт только в текущей сессии и сбрасывается при удалении или изменении блока. Схемы с циклами
  не компилируются — кнопка покажет ошибку.

### Мастер схемы

- Клик по `arrow` / `bridge` / `getter` циклически меняет `IN → OUT → выкл`
  (или `I` / `O` / `R` при наведении).
- `E` + перетаскивание — выделить блоки; `I` / `O` / `R` — назначить `IN` / `OUT` / очистить порты.
- `RMC` по выделению или порту — те же действия; очистка портов подтверждается.
- Клик по подписи порта — редактировать (до 4 символов), по центру блока — до 16 символов.
- Порт можно перетаскивать: менять порядок или переносить на другую сторону.
- Карточки слоёв справа: наведение + `E`/`D` — включить или исключить слой;
  `RMC` — `SET AS MAIN` / включить / исключить.
- **MAIN**-слой (всегда Layer 1) владеет портами; назначение другого MAIN очищает порты.
  MAIN нельзя исключить; исключённые слои остаются в схеме с пометкой `OFF`.
- Одна сторона блока — только входы или только выходы. Схемы не вкладываются друг в друга
  и хранят своё состояние.
- При приближении видно живое превью внутренней схемы: клетки-связи и активные сигналы.

---

## Скрипты

Скрипты открываются по `F2`: выбери скрипт, отредактируй, нажми `SAVE` или `RUN`. Код сохраняется
автоматически. `RUN` запускает скрипт после задержки `script_run_delay` (секунды) из `config.json`.

<details>
<summary><b>Справочник по скриптовому языку</b></summary>

### Основа

- Одна команда на строку; команды регистронезависимы, метки регистрозависимы.
- `//` — комментарий; завершающая `;` необязательна.
- Метка: `name:`; переход: `goto name`.
- Условия: `if (a == b) goto label`, `if (cond) command`, `if (cond) { ... }`;
  сравнения `==`, `!=`, `<=`, `>=`, `<`, `>`; выражение без сравнения истинно при ненулевом значении.
- Процедуры: `procedure name { ... }`, вызов `call name` или просто по имени; `return` — возврат.

### Переменные и массивы

- `int x` — переменная (до 64); `x = 5` тоже создаёт переменную, если её ещё нет.
- `int arr[N]` — массив размера `1..64` (до 8 массивов); доступ `arr[i]`, запись `arr[i] = expr`.
- Операторы: `<<`, `>>`, `+`, `-`, `*`, `/`, `%`, `&`, `|`, `^`. Деление и остаток на ноль дают `0`.
- `GET` — ID блока под курсором клавиатуры на текущем слое:
  `0` empty, `1` arrow, `2` getter, `3` bridge, `4` peg, `5` power, `6` not, `7` or, `8` and, `9` xor,
  `10` text; `-1` — если клетки нет.

### Файлы и время

- `OPENFILE "path"` — загрузить UTF-8 файл; `FILE[y][x]` — `1`/`0` по символу `'1'` в строке `y`
  (с нуля), `-1` вне границ.
- `SLEEP_MS n`, `SLEEP_US n` — пауза в миллисекундах или микросекундах.
- `SLEEP_TICKS n` — ждать `n` тиков симуляции (запускает движок, если он стоял).

### Команды карты

| Команда | Действие |
|---|---|
| `RIGHT [n]`, `LEFT [n]`, `UP [n]`, `DOWN [n]` | Двигать курсор на `n` клеток (по умолчанию 1). |
| `SET id` | Поставить блок с ID `id` в позицию курсора с текущим направлением палитры; `0` — удалить. |
| `REMOVE` | Удалить блок под курсором. |
| `REMOVE w h` | Удалить область `w×h` от курсора. |
| `COPY w h`, `CUT w h` | Копировать или вырезать область `w×h` в буфер. |
| `PASTE` | Вставить буфер в позицию курсора. |
| `DESELECT` | Снять выделение и очистить буфер. |

### Пример

```text
OPENFILE "data/ROM.txt"
int line
int bit
int i

procedure write_byte {
    i = 0
    loop:
    if (FILE[line][bit] == 1) set 5
    right
    i = i + 1
    bit = bit + 1
    if (i < 8) goto loop
    sleep_ms 2
    return
}

main_loop:
if (FILE[line][0] == 0) goto done
bit = 0
write_byte
line = line + 1
goto main_loop
done:
```

</details>

---

## Под капотом

```mermaid
flowchart LR
    UI[JavaFX UI<br/>GridRenderer · редактор] --> SE[SimulationEngine]
    SE -->|JNI| C[C++ ядро<br/>logiccore]
    SE -.->|fallback| J[Java dense engine]
    C --> W[World + интегральные схемы]
    J --> W
    W -->|sync сигналов и версий| UI
```

- **Нативное C++/JNI ядро** — основной режим: плотные активные слоты, состояние клетки в одном
  `uint16_t` (`kind + ns + сигнал + dirty/sync/want`), eager-обновление по `WANT_BIT`, отсев
  холостых пробуждений по классу выхода, предрасчитанные рёбра `Link`, инкрементальные правки
  и пул свободных слотов.
- **Интегральные схемы** портированы в C++ и работают прямо в нативном ядре, включая мультислойные
  пеги и геттеры, порты и live-сигналы для рендера.
- **Чистый realtime** — каждый тик реально выполняется; виртуальных пропусков и накрутки TPS нет.
- **Java-fallback** — если нативная библиотека недоступна или используются скрипты с ожиданием тиков,
  `tickListeners` или debug-профилирование, состояние мира синхронизируется, и приложение
  продолжает работать на Java-ядре.
- **Рендер** — программный `int[]` framebuffer, кэш тайлов клеток, кэш превью схем, один `drawImage`
  на кадр, целочисленный зум без щелей и ограниченные LRU-кэши.
- **Нативная библиотека** лежит ресурсом в jar (`/native/windows-x64/logiccore.dll`,
  `/native/linux-x64/liblogiccore.so`), извлекается в `data/native/` и загружается через `System.load`.

<details>
<summary><b>Конфигурация и данные</b></summary>

Все пользовательские файлы лежат в `data/`:

```text
data/
├─ config.json          настройки
├─ help_text.txt        краткая шпаргалка (H)
├─ styles.css           CSS интерфейса
├─ maps/                карты <Название>.logicmap
├─ circuits/            библиотека схем <Название>.logiccircuit
├─ scripts/             скрипты *.logicscript
├─ sfx/                 звуки *.wav
└─ texturepacks/        текстурпаки
```

Основные ключи `config.json`: `window_width`, `window_height`, `fullscreen`, `simulation_speed`
(`-1`/`max` — без лимита), `available_speeds`, `undo_depth`, `cell_size_min`, `cell_size_max`,
`default_cell_size`, `script_run_delay`, `world_size`, `layers`, `current_texturepack`,
`master_volume`, `ui_click_volume`, `editor_volume`, `debug_overlay`, `debug_sample_every`,
`debug_avg_window`, `circuit_preview_min_px`.

По умолчанию мир — **512×512 клеток**, **5 слоёв**. Конфиг сохраняется при выходе.

</details>

<details>
<summary><b>Структура проекта</b></summary>

```text
Logica-Sandbox/
├─ src/main/java/com/app/
│  ├─ Launcher.java, Main.java, MasterState.java, Config.java
│  ├─ audio/            AudioManager, WavNormalizer
│  ├─ circuit/          CircuitDefinition, CircuitInstance, CircuitRuntime,
│  │                    CircuitFactory, CircuitLibrary, CircuitRenderer, Port, Side
│  ├─ core/             SimulationEngine, NativeCore, World, MapManager,
│  │                    ScriptInterpreter, ScriptManager, UndoManager, Selection
│  ├─ graphics/         GridRenderer, Camera, SpriteManager, SpriteCache,
│  │                    MenuBackgroundRenderer, ColorConfig, TexturepackManager
│  ├─ states/           MainState, MenuState, SettingsState, TexturepackState
│  └─ ui/               BlockPalette, CircuitLibraryDialog, ScriptsDialog,
│                       HelpDialog, TextEditorDialog, ContextMenuPopup, UiKit
├─ src/main/resources/native/
│  ├─ windows-x64/logiccore.dll
│  └─ linux-x64/liblogiccore.so
├─ data/                карты, схемы, скрипты, звуки, текстурпаки, конфиг
├─ native/              C++/JNI ядро: src/logiccore.cpp, build.ps1, build.sh,
│                       windows-x64/logiccore.dll, linux-x64/liblogiccore.so
├─ pom.xml              JavaFX 21.0.3 · Gson 2.10.1 · shade-plugin
└─ LICENSE              MIT
```

</details>

---

## Content Library

В приложении есть менеджер загрузок: кнопка **CONTENT LIBRARY** в главном меню открывает раздел карт, **GET MORE CIRCUITS** в библиотеке схем — раздел схем, **GET MORE PACKS** на экране текстурпаков — раздел паков (а также **CONTENT LIBRARY** в настройках). Каталог карт, схем и текстурпаков живёт в отдельном репозитории [DaHataaa/Logica-Sandbox-Content](https://github.com/DaHataaa/Logica-Sandbox-Content): приложение читает `index.json`, проверяет SHA-256, сохраняет карты в `data/maps/`, схемы в `data/circuits/`, паки в `data/texturepacks/` и не перезаписывает пользовательские файлы без подтверждения. Без сети используется кэш `data/content-cache/index.json`.

У каждой карты, схемы и текстурпака есть превью: карточки и панель деталей показывают миниатюру микросхемы или схемы, а для текстурпака — все 10 спрайтов в его цветах и полную палитру. Превью кэшируются в `data/content-cache/previews/`.

---

## Сборка

### Jar через Maven

```bash
mvn clean package
# → target/Logica-Sandbox-2.2.1.jar
```

Jar собирается под текущую ОС: для Windows и Linux нужны отдельные сборки, потому что JavaFX
упаковывает платформенные нативные библиотеки.

### Нативное ядро

**Windows:**

```powershell
powershell -ExecutionPolicy Bypass -File native\build.ps1
```

Скрипт собирает `logiccore.dll` через Zig (`x86_64-windows-gnu`, по умолчанию
`-mcpu=znver1 -O3 -funroll-loops`) и копирует результат в `native\windows-x64\`,
`src\main\resources\native\windows-x64\` и `target\classes\native\windows-x64\`. Для другого CPU:

```powershell
powershell -ExecutionPolicy Bypass -File native\build.ps1 -Cpu baseline
```

Нужен JDK с `include/jni.h` (`-JdkHome` в `build.ps1`). Zig ищется в
`native\_pydeps\ziglang\zig.exe`, затем в `PATH`. Поставить портативный Zig в проект:

```powershell
python -m pip install --target native\_pydeps ziglang
```

**Linux:**

```bash
./native/build.sh
```

Скрипт собирает `liblogiccore.so` через `g++` и копирует его в `native/linux-x64/` и
`src/main/resources/native/linux-x64/`. Нужны `g++` и JDK с `include/jni.h`.

### Exe через jpackage

```powershell
mvn clean package
mkdir target\jpackage-input -Force
copy target\Logica-Sandbox-2.2.1.jar target\jpackage-input\
xcopy data target\jpackage-input\data /E /I

jpackage --type app-image `
  --name Logica-Sandbox `
  --app-version 2.2.1 `
  --input target\jpackage-input `
  --main-jar Logica-Sandbox-2.2.1.jar `
  --main-class com.app.Launcher `
  --icon path\to\icon.ico `
  --win-console `
  --java-options "--enable-native-access=ALL-UNNAMED" `
  --dest target\jpackage
```

Готовый exe: `target\jpackage\Logica-Sandbox\Logica-Sandbox.exe`. Библиотека уже внутри jar;
при её отсутствии или ошибке загрузки приложение переключится на Java-ядро.

---

## Лицензия

**MIT** © 2026 DaHataaa. См. [`LICENSE`](LICENSE).

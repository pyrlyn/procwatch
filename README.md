# procwatch

Библиотека на **Kotlin/Native** для наблюдения за процессом по PID в реальном времени:
загрузка CPU (всего и по потокам), память, дисковый ввод-вывод, потоки, файловые
дескрипторы, сетевые сокеты. Плюс состояние всей машины: загрузка каждого ядра, свободная
память и swap, load average, трафик по сетевым интерфейсам, свободное место на диске.

- Платформы: **macOS** (arm64, x64) и **Linux** (x64, arm64).
- Без внешних зависимостей, кроме `kotlinx-coroutines`. Данные берутся напрямую из ОС:
  `libproc`/Mach/`sysctl` на macOS, `/proc` и `/sys` на Linux.
- Публичный API полностью задокументирован (KDoc), включён `explicitApi()`.

## Быстрый старт

```kotlin
import procwatch.*
import kotlin.time.Duration.Companion.seconds

// 1. Поток отчётов. Flow завершается сам, когда процесс завершается.
ProcWatch.watch(pid, MonitorOptions(interval = 1.seconds)).collect { r ->
    println("CPU ${r.cpu.usagePercent}%  RSS ${formatBytes(r.memory.residentBytes)}")
    r.system?.cpu?.cores?.forEach { println("  cpu${it.index}: ${it.usagePercent}%") }
}

// 2. Один отчёт, измеренный за окно (по умолчанию 1 секунда).
val report = ProcWatch.measure(pid)
println(report.summary())   // pid 1234 (java) SLEEPING cpu 12.5% mem 512.0 MiB thr 41 fd 120 ...

// 3. Pull-модель для собственного цикла или планировщика.
val monitor = ProcWatch.monitor(pid)
while (true) {
    delay(500)
    val r = monitor.sample()          // проценты и скорости считаются с прошлого вызова
}
```

Только система, без процесса:

```kotlin
ProcWatch.watchSystem(2.seconds).collect { s ->
    println("CPU ${s.cpu.usagePercent}%, свободно ${formatBytes(s.memory.availableBytes)}")
    println("сеть ↓ ${formatBytes(s.network.received.perSecond.toLong())}/s")
}
val info = ProcWatch.systemInfo()     // ОС, ядро, модель CPU, число ядер, объём RAM, время загрузки
val disk = ProcWatch.diskSpace("/")   // всего / свободно / доступно
```

### Настройки

```kotlin
MonitorOptions(
    interval = 1.seconds,        // период опроса, он же окно для расчёта процентов и скоростей
    collectThreads = false,      // список потоков с загрузкой CPU по каждому
    collectConnections = true,   // TCP/UDP сокеты процесса
    collectSystem = true,        // добавлять SystemReport к каждому ProcessReport
)
```

### Ошибки

| Исключение | Когда |
|---|---|
| `ProcessNotFoundException` | процесса нет (или это зомби) при старте наблюдения |
| `ProcessAccessDeniedException` | ОС не даёт читать счётчики процесса (чужой пользователь на macOS) |
| `IllegalArgumentException` | `pid <= 0`, интервал не положительный |

Когда процесс завершается во время наблюдения, `watch` просто завершает Flow, а
`ProcessMonitor.sample()` бросает `ProcessNotFoundException`. Если PID успели переиспользовать,
это определяется по изменившемуся времени старта и считается завершением.

## Что измеряется

### Процесс — `ProcessReport`

| Поле | macOS | Linux |
|---|---|---|
| `cpu.usagePercent` — % одного ядра (200% = два ядра) | ✓ | ✓ |
| `cpu.normalizedPercent` — % всей машины | ✓ | ✓ |
| `cpu.userPercent`, `systemPercent`, `userTime`, `systemTime` | ✓ | ✓ |
| `memory.residentBytes` (RSS), `virtualBytes`, `percentOfTotal` | ✓ | ✓ |
| `memory.footprintBytes` (как в Activity Monitor) | ✓ | — |
| `memory.peakBytes` | пик footprint | `VmHWM` |
| `memory.swapBytes` | — | `VmSwap` |
| `disk.read` / `disk.written` (всего и в секунду) | ✓ | ✓¹ |
| `threadCount`, `threads` (загрузка по потокам, имя, состояние) | ✓ | ✓ (+ последнее ядро) |
| `openFileDescriptors` | ✓ | ✓¹ |
| `contextSwitches`, `pageFaults` (всего и в секунду) | ✓ | ✓ |
| `network.connections` — TCP/UDP, IPv4/IPv6, адреса, порты, состояние | ✓ | ✓¹ |
| `info` — имя, путь, аргументы, родитель, uid, время старта, состояние | ✓ | ✓ |

¹ Для процессов другого пользователя ядро Linux скрывает `/proc/<pid>/{io,fd}`, поэтому эти
поля будут `null`; CPU и память остаются доступны.

### Система — `SystemReport`

| Поле | macOS | Linux |
|---|---|---|
| `cpu.usagePercent`, `userPercent`, `systemPercent`, `idlePercent` | ✓ | ✓ |
| `cpu.ioWaitPercent` | — | ✓ |
| `cpu.cores` — загрузка каждого логического ядра | ✓ | ✓ |
| `memory` — всего, доступно, свободно, кеш, swap | ✓ | ✓ (`MemAvailable`) |
| `loadAverage` (1/5/15 мин) | ✓ | ✓ |
| `network.interfaces` — байты, пакеты, ошибки по интерфейсам, скорость | ✓ | ✓ |
| `network.received` / `sent` — сумма по поднятым не-loopback интерфейсам | ✓ | ✓ |
| `uptime` | ✓ | ✓ |

## Права доступа

- **Свои процессы** доступны полностью без повышенных прав.
- **macOS, чужие процессы** (в том числе системные, например PID 1): `proc_pidinfo` требует
  root, поэтому без `sudo` будет `ProcessAccessDeniedException`.
- **Linux, чужие процессы**: CPU, память, потоки и состояние читаются; диск, дескрипторы и
  сокеты — только от того же пользователя или от root (`CAP_SYS_PTRACE`).
- Системные метрики не требуют прав на обеих платформах.

## Как это устроено

- Каждый замер — это сырые накопительные счётчики ОС. Проценты и скорости считаются по
  разнице двух замеров, поэтому первый отчёт приходит через один интервал после старта.
- Чтение идёт на `Dispatchers.IO`; `watch` — холодный Flow, держится монотонных часов и
  пропускает такты, если коллектор не успевает.
- Общая загрузка CPU — сумма дельт по ядрам. Это корректно переживает переполнение
  32-битных счётчиков тиков на macOS.
- Время CPU потоков на macOS приходит в Mach-тиках и переводится в наносекунды через
  `mach_timebase_info` (на Apple Silicon 1 тик ≠ 1 нс).
- Сокеты: на macOS через `proc_pidfdinfo`, на Linux — сопоставление inode из
  `/proc/<pid>/fd` с таблицами `/proc/<pid>/net/{tcp,tcp6,udp,udp6}`.

## Using from Maven Central

Releases go to Maven Central as `io.github.pyrlyn:procwatch` (a Kotlin Multiplatform library for
`macosArm64`, `macosX64`, `linuxX64` and `linuxArm64`). The first release is `0.1.0-rc.2`; it is not published yet.

```kotlin
// build.gradle.kts of a Kotlin Multiplatform project
repositories { mavenCentral() }

kotlin {
    sourceSets.nativeMain.dependencies {
        implementation("io.github.pyrlyn:procwatch:0.1.0-rc.2")
    }
}
```

## Сборка

Нужен JDK 17+; Gradle Wrapper и тулчейн Kotlin/Native скачаются сами.

```bash
./gradlew :procwatch:macosArm64Test          # тесты (на Linux: linuxX64Test / linuxArm64Test)
```

```bash
./gradlew :procwatch:dokkaGenerate           # HTML-документация в procwatch/build/dokka
```

```bash
./gradlew :procwatch:publishToMavenLocal     # io.github.pyrlyn:procwatch:0.1.0-rc.2
```

Подключение из другого Kotlin Multiplatform проекта:

```kotlin
kotlin {
    sourceSets.nativeMain.dependencies {
        implementation("io.github.pyrlyn:procwatch:0.1.0-rc.2")
    }
}
```

## Демо: консольная утилита

Модуль `procwatch/cli` (Gradle-проект `:procwatch:cli`) — top-подобный дашборд на этом API.

```bash
./gradlew :procwatch:cli:linkReleaseExecutableMacosArm64
```

```bash
procwatch/cli/build/bin/macosArm64/releaseExecutable/procwatch.kexe $(pgrep -x Finder) -t
```

Опции: `-i/--interval MS`, `-t/--threads` (самые загруженные потоки), `-n/--count N`,
`--once`, `--plain` (без очистки экрана). Без PID наблюдает за самим собой.

## Ограничения

- Только macOS и Linux. Windows, iOS и JVM не поддерживаются.
- На macOS нет `ioWait` и swap отдельного процесса — ОС их не предоставляет.
- Сетевой трафик **отдельного процесса** (байты в секунду) ни одна из ОС не отдаёт без
  привилегированных механизмов (eBPF, `nettop`/NetworkStatistics). Поэтому по процессу
  доступен список соединений, а скорость — по интерфейсам системы.
- Linux: сокеты берутся из сетевого namespace самого процесса; контейнеры с отдельным
  `/proc` нужно наблюдать изнутри контейнера.

# Babble on ESP32 (`-target native-nogc`, `BIP050-I5`)

Pure-Babble embedded firmware proof of concept targeting `ESP32-C3` / `ESP32-C6` (`riscv32-esp-elf-g++`) and `ESP32-S3` (`xtensa-esp32s3-elf-g++`) within `~320 KB` SRAM via `-target native-nogc` (`-fno-exceptions -fno-rtti`, `BABBLE_NO_GC`):

- [`pid_control.ba`](pid_control.ba) — **Level B (`-gc zero`, zero-heap real-time control loop):** 0 `malloc`/`free` calls across the entire process lifetime. Symbolic `enum`s live in static `.bss` (`kImmortalRc`), `<= 32` B `ImuSample` and `PidState` `record`s pass unboxed in registers, bounded scalars (`int(0..4095)`, `int(0..255)`) enforce ADC/PWM invariants at compile time, and sensor faults return `int?` (`Opt<int32_t>`) without exceptions.
- [`firmware.ba`](firmware.ba) — **Level A (`-gc none`, deterministic `unique` heap + zero-RC borrows):** imports `pid_control.ba` and adds a deterministic `unique_ptr` telemetry ring buffer and `TelemetrySummary` class accessed through zero-RC `__restrict__` borrowed views and `freeze(move(...))`.
- [`main/esp_hal_bridge.c`](main/esp_hal_bridge.c) — C HAL bindings for ESP-IDF (`gpio_set_level`, `ledc_set_duty`, `ESP_LOGI`) plus a deterministic `-DESP_PLATFORM -DBABBLE_HOST_ESP_SIM` host simulator.

## Build & Run on Host (`ESP_PLATFORM` HAL Simulation)

```bash
# 1. Emit Level B zero-heap C++17 (-gc zero) or Level A deterministic unique-heap C++17 (-gc none)
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar \
    -compile -target native-nogc -gc zero -O2 --emit-cpp \
    examples/esp32/pid_control.ba -o /tmp/esp32_zero/firmware.cpp

# 2. Compile with -fno-exceptions -fno-rtti -DESP_PLATFORM against the C HAL simulator
g++ -x c -O2 -DESP_PLATFORM -DBABBLE_HOST_ESP_SIM -c examples/esp32/main/esp_hal_bridge.c -o /tmp/esp32_zero/hal.o
g++ -std=c++17 -O2 -fno-exceptions -fno-rtti -fwrapv -ffp-contract=off -DESP_PLATFORM \
    -I /tmp/esp32_zero -c /tmp/esp32_zero/firmware.cpp -o /tmp/esp32_zero/firmware.o
g++ /tmp/esp32_zero/firmware.o /tmp/esp32_zero/hal.o -lm -o /tmp/esp32_zero/esp32_sim
/tmp/esp32_zero/esp32_sim
```

## Build & Flash for Physical ESP32-C3 / ESP32-S3 with ESP-IDF v5.x

```bash
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar \
    -compile -target native-nogc -O2 --emit-cpp \
    examples/esp32/firmware.ba -o examples/esp32/main/firmware.cpp

cd examples/esp32
idf.py set-target esp32c3
idf.py build flash monitor
```

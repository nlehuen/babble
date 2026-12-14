# Generate main/firmware.cpp + main/babble_rt.hpp prior to `idf.py build`:
#   java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar \
#       -compile -target native-nogc -O2 --emit-cpp \
#       examples/esp32/firmware.ba -o examples/esp32/main/firmware.cpp

idf_component_register(
    SRCS "firmware.cpp" "esp_hal_bridge.c"
    INCLUDE_DIRS "."
    REQUIRES driver esp_adc
)

target_compile_options(${COMPONENT_LIB} PRIVATE
    $<$<COMPILE_LANGUAGE:CXX>:-std=c++17 -fno-exceptions -fno-rtti -fwrapv -ffp-contract=off -Wno-unused-function -Wno-unused-variable -Wno-unused-but-set-variable -Wno-unused-label -Wno-unused-parameter>
)

/*
 * ESP32 C HAL bridge for Babble `-target native-nogc` (`BIP050-I5`).
 *
 * - On real ESP-IDF builds (`ESP_PLATFORM` without `BABBLE_HOST_ESP_SIM`), binds directly to
 *   ESP-IDF GPIO / LEDC PWM / ESP-LOG drivers, and FreeRTOS boots Babble's emitted `app_main()`.
 * - On host simulation / CI builds (`-DESP_PLATFORM -DBABBLE_HOST_ESP_SIM`), simulates a
 *   deterministic IMU + NTC thermistor waveform (including an overheat fault spike and recovery)
 *   and invokes Babble's emitted `extern "C" void app_main(void)`.
 */

#include <stdint.h>
#include <stdio.h>

#if defined(ESP_PLATFORM) && !defined(BABBLE_HOST_ESP_SIM)

#include "driver/gpio.h"
#include "driver/ledc.h"
#include "esp_log.h"

static const char* kTag = "babble-esp32";
static int g_sim_adc_step = 0;

int32_t esp_hal_read_adc(int32_t channel) {
    (void)channel;
    /* Replace with adc_oneshot_read() for physical NTC thermistor channel. */
    int s = g_sim_adc_step++;
    return (s == 5 || s == 9) ? 3300 : 1800;
}

int32_t esp_hal_read_accel_mg(int32_t axis, int32_t step) {
    if (axis == 0) return (step - 4) * 55; /* pitch disturbance in millig */
    if (axis == 1) return 15;
    return 980;
}

void esp_hal_write_pwm(int32_t channel, int32_t duty) {
    ledc_set_duty(LEDC_LOW_SPEED_MODE, (ledc_channel_t)channel, (uint32_t)duty);
    ledc_update_duty(LEDC_LOW_SPEED_MODE, (ledc_channel_t)channel);
}

void esp_hal_set_led(int32_t gpio, int32_t level) {
    gpio_set_level((gpio_num_t)gpio, level);
}

void esp_hal_report_telemetry(
        int32_t step, int32_t mode_ord, int32_t duty, int32_t tilt_permille) {
    ESP_LOGI(
            kTag,
            "step=%d mode=%d duty=%d tilt=%d",
            (int)step,
            (int)mode_ord,
            (int)duty,
            (int)tilt_permille);
}

#else /* Host / CI ESP_PLATFORM simulation */

static int g_adc_seq = 0;
static int g_overheat_led_highs = 0;
static int g_last_pwm_duty = -1;

int32_t esp_hal_read_adc(int32_t channel) {
    (void)channel;
    int s = g_adc_seq++;
    if (s == 5 || s == 17) return 3300; /* > 85 C overheat trip */
    if (s == 6 || s == 18) return 4095; /* rail-saturated sensor fault -> null Opt<int32_t> */
    return 1600 + (s % 5) * 40;
}

int32_t esp_hal_read_accel_mg(int32_t axis, int32_t step) {
    if (axis == 0) return ((step % 8) - 3) * 60;
    if (axis == 1) return 10;
    return 980;
}

void esp_hal_write_pwm(int32_t channel, int32_t duty) {
    (void)channel;
    g_last_pwm_duty = (int)duty;
}

void esp_hal_set_led(int32_t gpio, int32_t level) {
    (void)gpio;
    if (level != 0) {
        g_overheat_led_highs++;
    }
}

void esp_hal_report_telemetry(
        int32_t step, int32_t mode_ord, int32_t duty, int32_t tilt_permille) {
    printf(
            "telemetry step=%d mode=%d duty=%d tilt=%d\n",
            (int)step,
            (int)mode_ord,
            (int)duty,
            (int)tilt_permille);
}

#ifdef ESP_PLATFORM
extern void app_main(void);

int main(void) {
    app_main();
    printf("hal-sim ledHighs=%d lastPwm=%d\n", g_overheat_led_highs, g_last_pwm_duty);
    return 0;
}
#endif

#endif

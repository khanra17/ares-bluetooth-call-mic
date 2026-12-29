#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Shared helpers; sourced during installation, at boot and by apply.sh.
APP_ID=io.github.khanra17.btmic
APP_DATA=/data/user/0/$APP_ID
HAL=/vendor/lib/hw/audio.primary.mt6893.so
HAL_SERVICE=vendor.audio-hal
STOCK_HAL_SHA256=09d98780f2456f61c44eaea32d9823a6cc4c12f673388d4f80a8ff26ab7b2f4c
PATCHED_HAL_SHA256=12ee75c40b54461905cd11ebdf0db7bc7d3ba0b0eb024a4d3f869af4ee26cb87
# The patched HAL reads this whenever it picks the mic of a SIM call.
PHONE_MIC_PROP=vendor.audiohal.bt_phone_mic
# The HAL prefers files in CUSTOM_PARAMS and reloads one when it is written.
STOCK_PARAMS=/vendor/etc/audio_param
CUSTOM_PARAMS=/data/vendor/audiohal/audio_param

file_hash() {
    hash_output=$(sha256sum "$1") || return 1
    printf '%s\n' "${hash_output%% *}"
}

supported_device() {
    case "$(/system/bin/getprop ro.product.device)" in
        ares|aresin) return 0 ;;
    esac
    return 1
}

same_file() {
    [ "$(stat -c '%d:%i' "$1")" = "$(stat -c '%d:%i' "$2")" ]
}

log_error() {
    /system/bin/log -p e -t ares-bt-mic "$1"
}

# patch_bytes FILE OFFSET HEX
patch_bytes() {
    printf "$(echo "$3" | sed 's/../\\x&/g')" |
        dd of="$1" bs=1 seek="$2" conv=notrunc 2>/dev/null
}

# For SIM calls the stock HAL ignores Android's mic choice: Bluetooth output
# always means Bluetooth mic. In getInputDeviceForPhoneCall(), this sends the
# Bluetooth case to code that returns the phone mic if PHONE_MIC_PROP is 1. The
# code and the property name replace two log messages. See README.md.
patch_hal() {
    patch_bytes "$1" 1505712 530000ea &&
        patch_bytes "$1" 1505992 1500000a &&
        patch_bytes "$1" 1506020 f2ffff0a &&
        patch_bytes "$1" 1506052 24008fe2242504eb000050e32241a0e31241a013e5ffffea &&
        patch_bytes "$1" 1506096 76656e646f722e617564696f68616c2e62745f70686f6e655f6d696300000000 &&
        [ "$(file_hash "$1")" = "$PATCHED_HAL_SHA256" ]
}

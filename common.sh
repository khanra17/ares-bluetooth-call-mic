#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Shared helpers; sourced during installation, at boot and by apply.sh.
APP_ID=io.github.khanra17.btmic
# Device-protected storage, which is readable before the first unlock.
APP_DATA=/data/user_de/0/$APP_ID
KSU_BIN=/data/adb/ksu/bin
HAL=/vendor/lib/hw/audio.primary.mt6893.so
HAL_SERVICE=vendor.audio-hal
STOCK_HAL_SHA256=09d98780f2456f61c44eaea32d9823a6cc4c12f673388d4f80a8ff26ab7b2f4c
PATCHED_HAL_SHA256=816431f0e8fea1a927a12fd07ef8da047f8807aee285f89da9852b7d90e98498
# The patched HAL reads this whenever a SIM call starts or changes its device.
PHONE_MIC_PROP=vendor.audiohal.bt_phone_mic
# The HAL prefers files in CUSTOM_PARAMS and reloads one when it is written.
STOCK_PARAMS=/vendor/etc/audio_param
CUSTOM_PARAMS=/data/vendor/audiohal/audio_param
# The gain that apply.sh has set since the last boot.
APPLIED_GAIN=${MODDIR:-$MODPATH}/gain.applied

wait_for_boot() {
    until [ "$(/system/bin/getprop sys.boot_completed)" = 1 ]; do
        # Sleeps until the property is set or changes from 0.
        "$KSU_BIN/resetprop" -w sys.boot_completed 0 || sleep 5
    done
}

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

# In a Bluetooth SIM call the modem exchanges sound with the earbuds directly and
# ignores the phone's mics. While PHONE_MIC_PROP is 1, the patched open() and
# routing() of AudioALSASpeechPhoneCallController use the phone mic and the
# unused headphone output instead, from which call_mirror feeds the earbuds.
# The machine code comes from native/hal_hook.S.
patch_hal() {
    patch_bytes "$1" 2102088 1eff2fe110402de9100000eb000054e30820a01360309f151040bde8f04f2de9\
b3befdea10402de90c002de90120a0e1060000eb0c00bde8000054e30810a013\
34209f151040bde8f04f2de93cc8fdea0040a0e3100052e32000521340005213\
1eff2f110f502de910008fe20010a0e3ccd801eb0040a0e10f90bde804000080\
76656e646f722e617564696f68616c2e62745f70686f6e655f6d6963000000a0 &&
        patch_bytes "$1" 1510968 434102ea &&
        patch_bytes "$1" 1520776 b73702ea &&
        [ "$(file_hash "$1")" = "$PATCHED_HAL_SHA256" ]
}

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
PATCHED_HAL_SHA256=8a224f0dd093f8be200ce76f07a3210b96156a425fb94d51c6d8f6215f94e1f2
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
# ignores the phone's mics. While PHONE_MIC_PROP is 1, the patched HAL uses the
# phone mic and the unused headphone output instead, from which call_mirror feeds
# the earbuds. In all Bluetooth calls with the phone mic it selects the noise
# reduction of earpiece calls. The first line is native/hal_hook.S assembled,
# the others branch to it.
patch_hal() {
    patch_bytes "$1" 2102088 1eff2fe110402de96d0000eb000054e30820a013f8319f151040bde8f0\
4f2de9b3befdea10402de90c002de90120a0e1630000eb0c00bde8000054e308\
10a013cc219f151040bde8f04f2de93cc8fdea70402de9080052e36f36fc1aa0\
319fe503309fe7000053e30120a0136a36fceaf04b2de98c319fe503309fe700\
0053e33c10a0139d3afcea70402de90150a0e11c6091e5202091e574319fe503\
0052e10620a0014b0000eb000054e30120a0131c208515b673ffeb1c6085e570\
80bde8704f2de944419fe504409fe73050d0e5188090e524609de5e0c09fe501\
0054e300005503010058030200001a005096e50c0055e10100002a704fbde817\
ff2fe10c50a0e10db0a0e116dc4de20040a0e10180a0e10290a0e103a0a0e118\
e08de20c508de510508de514e08de520c09be50ce08de228509be500508de808\
508de508c0a0e318c084e537ff2fe101c0a0e318c084e50050a0e120c09be528\
e09be500c08de504608de508e08de50400a0e10810a0e10920a0e10a30a0e137\
ff2fe1005095e10b00001a081096e518208de20330a0e3061c81e2062c82e242\
cfa0e3045092e4045081e404c05ce2fbffff1a013053e2f6ffff1a0bd0a0e170\
8fbde8c815000001402de9020000eb38009fe500408fe70180bde80040a0e310\
0052e320005213400052131eff2f110f502de920008fe20010a0e36ad801eb00\
40a0e10f90bde8a0d6080088d6080030d5080038d608000400008076656e646f\
722e617564696f68616c2e62745f70686f6e655f6d6963000000a0 &&
        patch_bytes "$1" 1510968 434102ea &&
        patch_bytes "$1" 1520776 b73702ea &&
        patch_bytes "$1" 1109344 8cc903ea &&
        patch_bytes "$1" 1113668 5bc503ea &&
        patch_bytes "$1" 952700 936204eb &&
        patch_bytes "$1" 2523720 6e64feeb &&
        [ "$(file_hash "$1")" = "$PATCHED_HAL_SHA256" ]
}

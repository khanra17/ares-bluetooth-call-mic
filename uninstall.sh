#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
rm -f /data/vendor/audiohal/audio_param/VoIPv2_AudioParam.xml \
    /data/vendor/audiohal/audio_param/Speech_AudioParam.xml
(
    until [ "$(/system/bin/getprop sys.boot_completed)" = 1 ]; do
        /data/adb/ksu/bin/resetprop -w sys.boot_completed 0 || sleep 5
    done
    /system/bin/pm uninstall io.github.khanra17.btmic
) >/dev/null 2>&1 &

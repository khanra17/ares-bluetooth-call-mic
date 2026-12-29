#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
MODDIR=${0%/*}
. "$MODDIR/common.sh"
supported_device || exit 0

until [ "$(/system/bin/getprop sys.boot_completed)" = 1 ]; do sleep 2; done
until /system/bin/service check media.audio_policy 2>/dev/null | grep -q ': found'; do
    sleep 1
done
/system/bin/pm path "$APP_ID" >/dev/null 2>&1 ||
    /system/bin/pm install -r "$MODDIR/btmic.apk" >/dev/null 2>&1

/system/bin/sh "$MODDIR/apply.sh"
while :; do
    # Missing until the first unlock, or while the app is not installed.
    until [ -d "$APP_DATA" ]; do sleep 5; done
    /system/bin/sh "$MODDIR/apply.sh"
    # Sleeps in the kernel until the app saves a choice, then runs apply.sh.
    # Ends if the folder is removed.
    /data/adb/ksu/bin/busybox inotifyd "$MODDIR/apply.sh" "$APP_DATA:w"
    sleep 5
done

#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
MODDIR=${0%/*}
. "$MODDIR/common.sh"
supported_device || exit 0

wait_for_boot
/system/bin/pm path "$APP_ID" >/dev/null 2>&1 ||
    /system/bin/pm install -r "$MODDIR/btmic.apk" >/dev/null 2>&1

rm -f "$APPLIED_GAIN"
while [ -d "$APP_DATA" ]; do
    /system/bin/sh "$MODDIR/apply.sh"
    # Sleeps in the kernel until the app saves a choice, then runs apply.sh.
    # Ends if the app is uninstalled. The pause only matters if it was killed.
    "$KSU_BIN/busybox" inotifyd "$MODDIR/apply.sh" "$APP_DATA:w"
    sleep 1
done
# Without the app everything goes back to stock.
exec /system/bin/sh "$MODDIR/apply.sh"

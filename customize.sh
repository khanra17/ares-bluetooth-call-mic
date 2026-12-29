#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
# KernelSU sources this hook after extracting the ZIP.
[ "$KSU" = true ] || abort "Install this module using KernelSU Manager."
. "$MODPATH/common.sh"

supported_device || abort "Only ares / aresin is supported."

for type in VoIPv2 Speech; do
    awk -v gain=0 -f "$MODPATH/gain.awk" "$STOCK_PARAMS/${type}_AudioParam.xml" \
        "$STOCK_PARAMS/${type}_AudioParam.xml" >/dev/null ||
        abort "Unsupported audio parameters. No changes were made."
done

# Copies the stock HAL, even while a version of this module covers it.
unshare -m /system/bin/sh -c '
    while umount -l "$1" 2>/dev/null; do :; done
    cat "$1" > "$2"' sh "$HAL" "$MODPATH/hal.so"
case "$(file_hash "$MODPATH/hal.so")" in
    "$STOCK_HAL_SHA256")
        ui_print "- Patching the audio HAL copy"
        patch_hal "$MODPATH/hal.so" || abort "The HAL patch failed its integrity check."
        ;;
    *)
        rm "$MODPATH/hal.so"
        ui_print "! Unknown audio HAL: SIM calls will keep using the earbud mic"
        ;;
esac

set_perm_recursive "$MODPATH" 0 0 0755 0644
for file in service.sh apply.sh uninstall.sh mixer_ctl call_mirror; do
    set_perm "$MODPATH/$file" 0 0 0755
done
[ ! -f "$MODPATH/hal.so" ] || set_perm "$MODPATH/hal.so" 0 0 0644 u:object_r:vendor_file:s0

# Keeps the current choices during an update; see apply.sh.
cp "$APP_DATA/config" "$MODPATH/config" 2>/dev/null ||
    cp "/data/adb/modules/${MODPATH##*/}/config" "$MODPATH/config" 2>/dev/null

ui_print "- Installing the BT Call Mic app"
pm install -r "$MODPATH/btmic.apk" >/dev/null 2>&1 ||
    ui_print "! App install failed; it will be retried after reboot"
ui_print "- Reboot to apply"

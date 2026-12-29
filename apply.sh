#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Applies the choices saved by the app. service.sh runs this after boot, then
# inotifyd runs it (EVENT DIRECTORY FILE) when the app writes a file.
MODDIR=${0%/*}
# Mounts belong in init's mount namespace, also when run from a root shell.
if [ "$(readlink /proc/self/ns/mnt)" != "$(readlink /proc/1/ns/mnt)" ]; then
    exec nsenter -t 1 -m -- /system/bin/sh "$0" "$@"
fi
. "$MODDIR/common.sh"
ROUTER=btmic-router
# "closed" unless a SIM call uses a mic of the phone.
SIM_CALL=/proc/asound/card0/pcm24c/sub0/hw_params

# A filled status file is our own write; an empty one is the app asking for it.
[ "$3" = status ] && [ -s "$APP_DATA/status" ] && exit 0
[ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0

saved_choices() { cat "$APP_DATA/config" 2>/dev/null; }

# choice NAME DEFAULT
choice() {
    value=$(echo "$choices" | sed -n "s/^$1=//p")
    echo "${value:-$2}"
}

# Only the app creates this file, which keeps its owner and label correct.
show_status() {
    if [ -e "$APP_DATA/status" ]; then
        printf '%s' "$1" > "$APP_DATA/status"
    fi
}

# Never read the "status" files next to hw_params: during a SIM call that makes
# this kernel access memory outside a table, which freezes the phone.
audio_busy() {
    ! /system/bin/dumpsys -t 5 media.audio_policy 2>/dev/null |
        grep -q 'Phone state: AUDIO_MODE_NORMAL' ||
        grep -q '^rate:' /proc/asound/card*/pcm*/sub*/hw_params 2>/dev/null
}

restart_hal() {
    /system/bin/setprop ctl.restart "$HAL_SERVICE"
    sleep 4
    first=$(pidof android.hardware.audio.service)
    sleep 4
    [ -n "$first" ] && [ "$first" = "$(pidof android.hardware.audio.service)" ] &&
        /system/bin/service check media.audio_flinger | grep -q ': found'
}

# Done once per boot, after boot completed, so that a problem cannot affect
# booting. If the patched HAL does not stay up, the stock one comes back.
enable_hal() {
    [ -f "$MODDIR/hal.so" ] || return 1
    same_file "$MODDIR/hal.so" "$HAL" && return 0
    [ "$(file_hash "$HAL")" = "$STOCK_HAL_SHA256" ] || return 1
    [ "$(file_hash "$MODDIR/hal.so")" = "$PATCHED_HAL_SHA256" ] || return 1
    while audio_busy; do
        show_status "Waiting for calls and audio to stop."
        sleep 3
    done
    mount -o bind "$MODDIR/hal.so" "$HAL" || return 1
    restart_hal && return 0
    log_error "The patched HAL did not start; restoring the stock one."
    umount "$HAL"
    mv "$MODDIR/hal.so" "$MODDIR/hal.so.failed"
    restart_hal
    return 1
}

# Writes in place: the HAL ignores files that are moved into the directory.
set_params() {
    stock=$STOCK_PARAMS/$1_AudioParam.xml
    custom=$CUSTOM_PARAMS/$1_AudioParam.xml
    if [ "$2" = 0 ]; then
        [ -e "$custom" ] || return 0
        cat "$stock" > "$custom"
        sleep 1
        rm "$custom"
        return 0
    fi
    new=$MODDIR/$1.new
    awk -v gain="$2" -f "$MODDIR/gain.awk" "$stock" "$stock" > "$new" || return 1
    if ! cmp -s "$new" "$custom"; then
        if [ ! -e "$custom" ]; then
            # Correct owner and label first, so that the HAL can read it.
            empty=${CUSTOM_PARAMS%/*}/.btmic
            : > "$empty"
            chown audioserver:audio "$empty"
            chmod 660 "$empty"
            chcon u:object_r:mtk_audiohal_data_file:s0 "$empty"
            mv "$empty" "$custom"
        fi
        cat "$new" > "$custom"
    fi
    rm "$new"
}

set_gain() {
    [ "$(cat "$APPLIED_GAIN" 2>/dev/null)" != "$1" ] || return 0
    rm -f "$APPLIED_GAIN"
    set_params VoIPv2 "$1" && set_params Speech "$1" && echo "$1" > "$APPLIED_GAIN"
}

# Replaces the calling (sub)shell.
exec_router() {
    export CLASSPATH="$MODDIR/btmic.apk"
    exec /system/bin/app_process /system/bin --nice-name="$1" \
        "$APP_ID.Router" "$2" "$MODDIR" </dev/null >/dev/null 2>&1
}

# Runs the router until another mic is chosen. Starts it again if it was killed
# or ended because Android's audio services restarted. The lock allows only one
# of these; the wait is for a previous one that is just ending.
keep_router() {
    (
        timeout 3 flock 9 || exit
        while [ "$(/system/bin/getprop "$PHONE_MIC_PROP")" = 1 ]; do
            (exec_router "$ROUTER" run)
            sleep 1
        done
    ) 9>"$MODDIR/router.lock" </dev/null >/dev/null 2>&1 &
}

sim_call() { grep -q '^rate:' "$SIM_CALL"; }

problem=
enable_hal || problem="The phone mic is not available with this audio HAL."

choices=$(saved_choices)
gain=$(choice gain 0)
case "$gain" in
    [0-9]|1[0-5]) ;;
    *) gain=0 ;;
esac
mic=$(choice mic earbuds)
[ -z "$problem" ] || mic=earbuds
previous=$(/system/bin/getprop "$PHONE_MIC_PROP")

# inotifyd waits for this script, so quick changes are applied one by one.
if [ "$mic" = phone ]; then
    /system/bin/setprop "$PHONE_MIC_PROP" 1
    keep_router
    [ "$previous" = 1 ] || (exec_router btmic-reroute reroute)
else
    /system/bin/setprop "$PHONE_MIC_PROP" 0
    if [ "$previous" = 1 ] || pgrep -xf "$ROUTER" >/dev/null; then
        # The router provides the sound of a SIM call that uses the phone mic,
        # so it must not stop before the call has switched.
        until (exec_router btmic-reroute reroute) || ! sim_call; do sleep 1; done
        pkill -xf "$ROUTER"
        (exec_router btmic-reset reset)
    fi
fi

# After the mic, which should change quickly during a call.
set_gain "$gain" || problem="${problem:+$problem }The gain could not be applied."

# After boot nothing watches the file yet while this runs.
[ "$(saved_choices)" = "$choices" ] || exec /system/bin/sh "$0"

show_status "Module active, using the $mic mic.${problem:+ $problem}"

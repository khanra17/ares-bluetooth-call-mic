// SPDX-License-Identifier: Apache-2.0
package io.github.khanra17.btmic;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaRecorder.AudioSource;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;

/**
 * Gives calls the phone's mic while their sound plays in Bluetooth earbuds. Run
 * as root by apply.sh, only while the phone mic is selected, and started again
 * whenever it ends. It sleeps until Android reports a change and never records
 * audio. For internet calls it
 * chooses the mic. For SIM calls the patched HAL does that, and this runs
 * call_mirror, which brings their sound to the earbuds.
 */
public final class Router {
    private static final String TAG = "btmic";
    private static final int SOURCE = AudioSource.VOICE_COMMUNICATION;
    /**
     * Whether calls are recorded through the audio DSP. Its echo canceller
     * outputs silence for the phone mic with Bluetooth output; the CPU path works.
     */
    private static final String DSP_CAPTURE = "dsp_captureul1_default_en";

    /** AudioSystem.DEVICE_ROLE_PREFERRED. */
    private static final int ROLE_PREFERRED = 1;

    private static final int MIRROR_RESTART_MS = 1000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AudioManager audio;
    private final String moduleDir;
    private Process mirror;
    private Boolean dspCapture;
    private Boolean preferred;

    /** Arguments: run|reroute|reset, folder of the module. */
    public static void main(String[] args) throws Exception {
        // Everything here is lost when one of these restarts, so start over then.
        endWithService("media.audio_policy");
        endWithService("audio");
        Looper.prepareMainLooper();
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Context context = (Context) thread.getMethod("getSystemContext")
                .invoke(thread.getMethod("systemMain").invoke(null));
        Router router = new Router(context, args[1]);
        if (args[0].equals("reset")) {
            router.preferPhoneMic(false);
            router.setDspCapture(true);
            System.exit(0);
        }
        if (args[0].equals("reroute")) {
            try {
                router.rerouteSimCall();
                System.exit(0);
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.e(TAG, "could not switch the mic of the SIM call", e);
                System.exit(1);
            }
        }
        router.start();
        Looper.loop();
    }

    /** Waits until the service runs, and ends this process when the service does. */
    private static void endWithService(String name) throws Exception {
        IBinder service = (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("waitForService", String.class).invoke(null, name);
        service.linkToDeath(() -> {
            Log.w(TAG, name + " ended; starting over");
            System.exit(1);
        }, 0);
    }

    private Router(Context context, String moduleDir) throws ReflectiveOperationException {
        audio = AudioManager.class.getConstructor(Context.class).newInstance(context);
        this.moduleDir = moduleDir;
    }

    private void start() {
        audio.registerAudioDeviceCallback(new AudioDeviceCallback() {
            @Override
            public void onAudioDevicesAdded(AudioDeviceInfo[] devices) {
                update();
            }

            @Override
            public void onAudioDevicesRemoved(AudioDeviceInfo[] devices) {
                update();
            }
        }, handler);
        audio.addOnCommunicationDeviceChangedListener(handler::post, device -> update());
        audio.addOnModeChangedListener(handler::post, mode -> update());
        update();
    }

    private void update() {
        // Switched when earbuds connect, not when a call starts: a recording
        // that is already open would stay on the DSP.
        setDspCapture(!earbudsConnected());
        // Calls on a wired headset, the earpiece or the speaker keep their mic.
        preferPhoneMic(earbudsInUse());
        mirrorSimCall(earbudsInUse() && audio.getMode() == AudioManager.MODE_IN_CALL);
    }

    private boolean earbudsInUse() {
        AudioDeviceInfo device = audio.getCommunicationDevice();
        return device != null && device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO;
    }

    /**
     * The HAL picks the mic when a SIM call changes its device, so this selects
     * the earpiece for a moment. It asks the audio policy directly: the same
     * change through AudioManager can deadlock Android 16's AudioService.
     */
    private void rerouteSimCall() throws ReflectiveOperationException, InterruptedException {
        if (audio.getMode() != AudioManager.MODE_IN_CALL || !earbudsInUse()) {
            return;
        }
        Method select = Class.forName("android.media.AudioSystem")
                .getMethod("setDevicesRoleForStrategy", int.class, int.class, List.class);
        int strategy = callStrategy();
        Object earbuds = attributes(audio.getCommunicationDevice());
        Object earpiece = attributes(find(AudioManager.GET_DEVICES_OUTPUTS,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, null));
        check(select.invoke(null, strategy, ROLE_PREFERRED, Collections.singletonList(earpiece)));
        try {
            Thread.sleep(300);
        } finally {
            check(select.invoke(null, strategy, ROLE_PREFERRED, Collections.singletonList(earbuds)));
        }
        Thread.sleep(700);  // until the HAL has followed
        Log.i(TAG, "SIM call selected its mic again");
    }

    private static void check(Object status) {
        if ((int) status != 0) {
            throw new IllegalStateException("audio policy error " + status);
        }
    }

    private static int callStrategy() throws ReflectiveOperationException {
        Class<?> strategy = Class.forName("android.media.audiopolicy.AudioProductStrategy");
        AudioAttributes call = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build();
        for (Object item : (List<?>) strategy.getMethod("getAudioProductStrategies").invoke(null)) {
            if ((boolean) strategy.getMethod("supportsAudioAttributes", AudioAttributes.class)
                    .invoke(item, call)) {
                return (int) strategy.getMethod("getId").invoke(item);
            }
        }
        throw new IllegalStateException("no strategy for calls");
    }

    private void mirrorSimCall(boolean wanted) {
        if (wanted == (mirror != null)) {
            return;
        }
        if (!wanted) {
            mirror.destroy();
            mirror = null;
            return;
        }
        try {
            Process started = new ProcessBuilder(moduleDir + "/call_mirror").start();
            mirror = started;
            new Thread(() -> {
                waitFor(started);
                handler.postDelayed(() -> mirrorEnded(started), MIRROR_RESTART_MS);
            }).start();
        } catch (IOException e) {
            Log.e(TAG, "could not start call_mirror", e);
        }
    }

    private void mirrorEnded(Process ended) {
        if (mirror == ended) {
            Log.w(TAG, "call_mirror ended with code " + ended.exitValue());
            mirror = null;
            update();
        }
    }

    private static int waitFor(Process process) {
        while (true) {
            try {
                return process.waitFor();
            } catch (InterruptedException e) {
                // Nothing interrupts this program; keep waiting.
            }
        }
    }

    private boolean earbudsConnected() {
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                return true;
            }
        }
        return false;
    }

    private void setDspCapture(boolean enabled) {
        if (dspCapture != null && dspCapture == enabled) {
            return;
        }
        try {
            int result = waitFor(new ProcessBuilder(
                    moduleDir + "/mixer_ctl", DSP_CAPTURE, enabled ? "1" : "0").start());
            if (result != 0) {
                throw new IOException("exit code " + result);
            }
            dspCapture = enabled;
        } catch (IOException e) {
            Log.e(TAG, "could not set " + DSP_CAPTURE, e);
        }
    }

    private void preferPhoneMic(boolean wanted) {
        if (preferred != null && preferred == wanted) {
            return;
        }
        try {
            if (wanted) {
                // The phone also lists its rear mic with the same type.
                Object mic = attributes(find(AudioManager.GET_DEVICES_INPUTS,
                        AudioDeviceInfo.TYPE_BUILTIN_MIC, "bottom"));
                AudioManager.class
                        .getMethod("setPreferredDeviceForCapturePreset", int.class, mic.getClass())
                        .invoke(audio, SOURCE, mic);
            } else {
                AudioManager.class.getMethod("clearPreferredDevicesForCapturePreset", int.class)
                        .invoke(audio, SOURCE);
            }
            preferred = wanted;
            Log.i(TAG, wanted ? "call uses the phone mic" : "calls use their default mic");
        } catch (InvocationTargetException e) {
            Log.e(TAG, "could not choose the mic", e.getCause());
        } catch (ReflectiveOperationException e) {
            Log.e(TAG, "could not choose the mic", e);
        }
    }

    private static Object attributes(AudioDeviceInfo device) throws ReflectiveOperationException {
        return Class.forName("android.media.AudioDeviceAttributes")
                .getConstructor(AudioDeviceInfo.class).newInstance(device);
    }

    /** Prefers the given address if several devices have the type. */
    private AudioDeviceInfo find(int direction, int type, String address) {
        AudioDeviceInfo found = null;
        for (AudioDeviceInfo device : audio.getDevices(direction)) {
            if (device.getType() == type
                    && (found == null || device.getAddress().equals(address))) {
                found = device;
            }
        }
        return found;
    }
}

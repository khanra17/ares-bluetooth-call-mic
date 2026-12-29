// SPDX-License-Identifier: Apache-2.0
package io.github.khanra17.btmic;

import android.content.Context;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaRecorder.AudioSource;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;

/**
 * Gives calls the phone's mic while their sound plays in Bluetooth earbuds. Run
 * as root by apply.sh, only while the phone mic is selected. It sleeps until
 * Android reports a change and never records audio. For internet calls it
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

    private final AudioManager audio;
    private final String moduleDir;
    private Process mirror;
    private Boolean dspCapture;
    private Boolean preferred;

    /** Arguments: run|reset, folder of the module. */
    public static void main(String[] args) throws Exception {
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
        router.start();
        Looper.loop();
    }

    private Router(Context context, String moduleDir) throws ReflectiveOperationException {
        audio = AudioManager.class.getConstructor(Context.class).newInstance(context);
        this.moduleDir = moduleDir;
    }

    private void start() {
        Handler handler = new Handler(Looper.getMainLooper());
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
        AudioDeviceInfo device = audio.getCommunicationDevice();
        boolean earbuds = device != null
                && device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO;
        preferPhoneMic(earbuds);
        mirrorSimCall(earbuds && audio.getMode() == AudioManager.MODE_IN_CALL);
    }

    private void mirrorSimCall(boolean wanted) {
        if (wanted == (mirror != null && mirror.isAlive())) {
            return;
        }
        if (!wanted) {
            mirror.destroy();
            return;
        }
        try {
            mirror = new ProcessBuilder(moduleDir + "/call_mirror").start();
        } catch (IOException e) {
            Log.e(TAG, "could not start call_mirror", e);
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
            int result = new ProcessBuilder(moduleDir + "/mixer_ctl", DSP_CAPTURE, enabled ? "1" : "0")
                    .start().waitFor();
            if (result != 0) {
                throw new IOException("exit code " + result);
            }
            dspCapture = enabled;
        } catch (IOException | InterruptedException e) {
            Log.e(TAG, "could not set " + DSP_CAPTURE, e);
        }
    }

    private void preferPhoneMic(boolean wanted) {
        if (preferred != null && preferred == wanted) {
            return;
        }
        try {
            if (wanted) {
                Class<?> attributes = Class.forName("android.media.AudioDeviceAttributes");
                AudioManager.class
                        .getMethod("setPreferredDeviceForCapturePreset", int.class, attributes)
                        .invoke(audio, SOURCE, attributes.getConstructor(AudioDeviceInfo.class)
                                .newInstance(phoneMic()));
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

    /** The bottom mic. The phone also lists its rear mic with the same type. */
    private AudioDeviceInfo phoneMic() {
        AudioDeviceInfo found = null;
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (device.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC
                    && (found == null || device.getAddress().equals("bottom"))) {
                found = device;
            }
        }
        return found;
    }
}

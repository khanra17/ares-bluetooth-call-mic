// SPDX-License-Identifier: Apache-2.0
package io.github.khanra17.btmic;

import android.app.Activity;
import android.content.ComponentName;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.TileService;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public final class MainActivity extends Activity {
    private static final int EARBUDS = 1;
    private static final int PHONE = 2;
    private static final int ANSWER_MS = 5000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private AudioManager audio;
    private FileObserver files;
    private LinearLayout page;
    private RadioGroup mic;
    private TextView gainTitle;
    private SeekBar gain;
    private TextView status;
    private boolean unanswered;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        audio = getSystemService(AudioManager.class);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(20), dp(8), dp(20), dp(20));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(page);
        setContentView(scroll);
        micChoice();
        gainSlider();
        status = text("", 14, 0.7f);
        status.setPadding(0, dp(24), 0, 0);
        // The module writes the status, and the tile can change the mic meanwhile.
        files = new FileObserver(Config.directory(this), FileObserver.CLOSE_WRITE) {
            @Override
            public void onEvent(int event, String name) {
                handler.post(MainActivity.this::refresh);
            }
        };
    }

    @Override
    protected void onStart() {
        super.onStart();
        unanswered = false;
        files.startWatching();
        audio.registerAudioDeviceCallback(devices, handler);
        askForStatus();
        handler.postDelayed(noAnswer, ANSWER_MS);
        refresh();
    }

    @Override
    protected void onStop() {
        files.stopWatching();
        audio.unregisterAudioDeviceCallback(devices);
        handler.removeCallbacksAndMessages(null);
        super.onStop();
    }

    private final AudioDeviceCallback devices = new AudioDeviceCallback() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
            refresh();
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            refresh();
        }
    };

    private final Runnable noAnswer = () -> {
        unanswered = true;
        refresh();
    };

    private void refresh() {
        Config config = new Config(this);
        mic.check(config.phoneMic() ? PHONE : EARBUDS);
        if (!gain.isPressed()) {
            gain.setProgress(config.gain());
            gainTitle.setText(gainTitle(config.gain()));
        }
        String answer = "";
        try {
            answer = new String(Files.readAllBytes(Config.statusFile(this).toPath()),
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            // The same as no answer.
        }
        if (!answer.isEmpty()) {
            status.setText(answer + "\n" + earbuds());
        } else if (unanswered) {
            status.setText("The module does not answer, so nothing here has any effect. "
                    + "Flash it in KernelSU and reboot.");
        }
    }

    private void micChoice() {
        text("Mic for Bluetooth calls", 18, 1f).setPadding(0, dp(18), 0, 0);
        text("The call plays in the earbuds with both. Keep Bluetooth selected in the call "
                + "screen; selecting Phone there moves the sound to the phone. You can change this "
                + "during a call.", 14, 0.7f);
        mic = new RadioGroup(this);
        mic.addView(option(EARBUDS, "Earbuds"));
        mic.addView(option(PHONE, "Phone (bottom mic)"));
        mic.setOnCheckedChangeListener((view, id) -> {
            Config config = new Config(this);
            if (config.phoneMic() != (id == PHONE)) {
                config.setPhoneMic(id == PHONE);
                save(config);
                TileService.requestListeningState(this, new ComponentName(this, MicTile.class));
            }
        });
        page.addView(mic);
    }

    private RadioButton option(int id, String label) {
        RadioButton button = new RadioButton(this);
        button.setId(id);
        button.setSaveEnabled(false);  // the saved file decides
        button.setText(label);
        button.setTextSize(16);
        button.setMinHeight(dp(48));
        return button;
    }

    private void gainSlider() {
        gainTitle = text("", 18, 1f);
        gainTitle.setPadding(0, dp(24), 0, 0);
        text("Makes the earbud mic louder for the other person. The phone mic keeps its normal "
                + "level. Applies from the next call.", 14, 0.7f);
        gain = new SeekBar(this);
        gain.setMax(Config.MAX_GAIN);
        gain.setMinimumHeight(dp(48));
        gain.setPadding(dp(16), dp(16), dp(16), dp(16));
        gain.setContentDescription("Earbud mic gain");
        gain.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean dragging;

            @Override
            public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                gainTitle.setText(gainTitle(value));
                // Keyboard and accessibility changes come without a drag.
                if (fromUser && !dragging) {
                    saveGain(value);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                saveGain(bar.getProgress());
            }
        });
        page.addView(gain);
    }

    private void saveGain(int value) {
        Config config = new Config(this);
        if (config.gain() != value) {
            config.setGain(value);
            save(config);
        }
    }

    private static String gainTitle(int gain) {
        return "Earbud mic gain: " + (gain == 0 ? "0 dB (stock)" : "+" + gain + " dB");
    }

    private void save(Config config) {
        try {
            config.save();
        } catch (IOException e) {
            Toast.makeText(this, "Could not save: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** The module fills the empty file, so an old message cannot pass as current. */
    private void askForStatus() {
        try {
            Files.write(Config.statusFile(this).toPath(), new byte[0]);
        } catch (IOException e) {
            // The page then says that the module does not answer.
        }
    }

    private String earbuds() {
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                return device.getProductName() + " connected.";
            }
        }
        return "No Bluetooth earbuds connected.";
    }

    private TextView text(String value, int size, float alpha) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setAlpha(alpha);
        page.addView(view);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

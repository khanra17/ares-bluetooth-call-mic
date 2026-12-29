// SPDX-License-Identifier: Apache-2.0
package io.github.khanra17.btmic;

import android.app.Activity;
import android.content.ComponentName;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.quicksettings.TileService;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public final class MainActivity extends Activity {
    private static final int EARBUDS = 1;
    private static final int PHONE = 2;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout page;
    private TextView status;
    private long statusDeadline;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(20), dp(8), dp(20), dp(20));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(page);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        page.removeAllViews();
        Config config = new Config(getDataDir());
        micChoice(config);
        gainSlider(config);
        status = text("", 14, 0.7f);
        status.setPadding(0, dp(24), 0, 0);
        askForStatus();
        refreshStatus.run();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refreshStatus);
        super.onPause();
    }

    private void micChoice(Config config) {
        text("Mic for Bluetooth calls", 18, 1f).setPadding(0, dp(18), 0, 0);
        text("The call plays in the earbuds with both. Keep Bluetooth selected in the call "
                + "screen; selecting Phone there moves the sound to the phone. To change the mic "
                + "during a SIM call, select Phone and then Bluetooth there afterwards.", 14, 0.7f);
        RadioGroup group = new RadioGroup(this);
        group.addView(option(EARBUDS, "Earbuds"));
        group.addView(option(PHONE, "Phone (bottom mic)"));
        group.check(config.phoneMic() ? PHONE : EARBUDS);
        group.setOnCheckedChangeListener((view, id) -> {
            config.setPhoneMic(id == PHONE);
            save(config);
            TileService.requestListeningState(this, new ComponentName(this, MicTile.class));
        });
        page.addView(group);
    }

    private RadioButton option(int id, String label) {
        RadioButton button = new RadioButton(this);
        button.setId(id);
        button.setText(label);
        button.setTextSize(16);
        button.setMinHeight(dp(48));
        return button;
    }

    private void gainSlider(Config config) {
        TextView title = text(gainTitle(config.gain()), 18, 1f);
        title.setPadding(0, dp(24), 0, 0);
        text("Makes the earbud mic louder for the other person. The phone mic keeps its normal "
                + "level. Applies from the next call.",
                14, 0.7f);
        SeekBar slider = new SeekBar(this);
        slider.setMax(Config.MAX_GAIN);
        slider.setProgress(config.gain());
        slider.setMinimumHeight(dp(48));
        slider.setPadding(dp(16), dp(16), dp(16), dp(16));
        slider.setContentDescription("Earbud mic gain");
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean dragging;

            @Override
            public void onProgressChanged(SeekBar bar, int gain, boolean fromUser) {
                title.setText(gainTitle(gain));
                config.setGain(gain);
                // Keyboard and accessibility changes come without a drag.
                if (fromUser && !dragging) {
                    save(config);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                save(config);
            }
        });
        page.addView(slider);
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
            Files.write(Config.statusFile(getDataDir()).toPath(), new byte[0]);
        } catch (IOException e) {
            // The page then says that the module does not answer.
        }
        statusDeadline = SystemClock.elapsedRealtime() + 3000;
    }

    private final Runnable refreshStatus = new Runnable() {
        @Override
        public void run() {
            File file = Config.statusFile(getDataDir());
            String text = "";
            try {
                text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            } catch (IOException e) {
                // Shown as a missing module below.
            }
            if (!text.isEmpty()) {
                status.setText(text + "\n" + earbuds());
            } else if (SystemClock.elapsedRealtime() > statusDeadline) {
                status.setText("The module does not answer, so nothing here has any effect. "
                        + "Flash it in KernelSU and reboot.");
            }
            handler.postDelayed(this, 1000);
        }
    };

    private String earbuds() {
        for (AudioDeviceInfo device : getSystemService(AudioManager.class)
                .getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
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

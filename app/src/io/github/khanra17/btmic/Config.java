// SPDX-License-Identifier: Apache-2.0
package io.github.khanra17.btmic;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Properties;

/**
 * The saved choices. Writing this file makes the module run apply.sh. It is in
 * device-protected storage, so that the module can read it before the first unlock.
 */
final class Config {
    static final int MAX_GAIN = 15;
    private static final String NAME = "config";

    private final File file;
    private final Properties values = new Properties();

    Config(Context context) {
        file = new File(directory(context), NAME);
        try (FileInputStream in = new FileInputStream(file)) {
            values.load(in);
        } catch (IOException missing) {
            // First run: defaults apply.
        }
    }

    boolean phoneMic() {
        return "phone".equals(values.getProperty("mic"));
    }

    void setPhoneMic(boolean phone) {
        values.setProperty("mic", phone ? "phone" : "earbuds");
    }

    /** Extra earbud microphone gain in dB. */
    int gain() {
        try {
            int gain = Integer.parseInt(values.getProperty("gain", "0"));
            return Math.max(0, Math.min(MAX_GAIN, gain));
        } catch (NumberFormatException damaged) {
            return 0;
        }
    }

    void setGain(int gain) {
        values.setProperty("gain", Integer.toString(gain));
    }

    void save() throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            values.store(out, null);
        }
    }

    static File directory(Context context) {
        return context.createDeviceProtectedStorageContext().getDataDir();
    }

    /** Filled by the module after it applied the choices. */
    static File statusFile(Context context) {
        return new File(directory(context), "status");
    }
}

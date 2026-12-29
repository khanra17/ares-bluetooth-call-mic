# ares Bluetooth Call Mic

A KernelSU module for the POCO / Redmi `ares` (MT6893) that controls the microphone of
Bluetooth calls.

## What it does

- **Earbud mic gain**, 0 to +15 dB, for Bluetooth calls only. Wired, earpiece and
  loudspeaker calls are not changed.
- **Phone mic with earbud sound**: hold the phone to your mouth while the call plays in
  the earbuds.
- **Quick Settings tile** *BT call mic*: tap to switch between earbud and phone mic.

Both settings are in the *BT Call Mic* app, stay until you change them, and cover SIM
calls and call apps such as WhatsApp and Telegram. After installing, everything is stock:
earbud mic, 0 dB.

## Good to know

- Changes apply from the next call.
- Gain also raises background noise, and loud speech can distort at high settings. Raise
  it in small steps.
- Android always shows the earbuds as the call device. Ask the other person, or tap each
  mic, to check which one is used.

## Install

1. Flash the ZIP in KernelSU Manager and reboot. Audio restarts once shortly after boot.
2. Open *BT Call Mic*. Add the tile from the Quick Settings editor if you want it.

**Uninstall:** remove the module in KernelSU Manager and reboot. Vendor files are never
modified.

## How it works

| Part | Purpose |
| --- | --- |
| `gain.awk` | Sets the uplink digital gain of the Bluetooth profiles in MediaTek's `VoIPv2` (call apps) and `Speech` (SIM) parameters. The copies go to `/data/vendor/audiohal/audio_param`, which the audio HAL reloads by itself. |
| `Router.java` | For call apps: asks Android for the phone mic while a call uses the earbuds. Runs only while the phone mic is selected. It also moves call recording from the audio DSP to the CPU while earbuds are connected, because the DSP echo canceller outputs silence for this combination. |
| `patch_hal` in `common.sh` | For SIM calls: the stock HAL ignores Android's choice and always pairs Bluetooth output with the Bluetooth mic. A 62-byte patch makes it follow the property `vendor.audiohal.bt_phone_mic`. |
| `service.sh` + `apply.sh` | Apply the choices after boot, then sleep in `inotifyd` until the app saves a new one. |

The HAL is patched on the phone during installation and only if its SHA-256 is known; with
another HAL, SIM calls keep the earbud mic and the rest still works. It is bind-mounted
after boot has completed. If it does not stay up, the stock HAL is restored.

## Test status

Measured on `ares`, Android 16, with realme Buds Air7 (wideband) and a VoIP test app:

| Check | Result |
| --- | --- |
| Gain field, room noise on the phone mic | 0 / 8 / 15 set: -72 / -65 / -57 dBFS |
| Bluetooth VoIP profile loads the chosen gain | yes, without restarting audio |
| Phone mic with Bluetooth output, 16 and 48 kHz VoIP | works |
| Patched HAL function, all outputs, property 0 and 1 | only Bluetooth changes |
| Real SIM call | **not tested yet** |

## Build

`python tools/build.py` needs a JDK and the Android SDK with NDK. Run the tests with
`python -m unittest discover -s tests`.

# ares Bluetooth Call Mic

A KernelSU module for the POCO F3 GT / Redmi K40 Gaming (`ares`) that lets you choose the
microphone for Bluetooth calls, and makes the earbud mic louder.

## What it does

- **Phone mic with earbud sound**: the call plays in the earbuds while the other side
  hears you through the phone's bottom mic, with the same noise reduction as a normal call.
- **Earbud mic gain**, 0 to +15 dB, for Bluetooth calls only. The phone mic and wired,
  earpiece and loudspeaker calls are not changed.
- **Quick Settings tile** *BT call mic*: tap to switch between earbud and phone mic, also
  during a call. A lit phone icon means the phone mic, a dim headset icon the earbud mic.

Both settings are in the *BT Call Mic* app, stay until you change them, and cover SIM
calls and call apps such as WhatsApp and Telegram. After installing, everything is stock:
earbud mic, 0 dB.

## Good to know

- Keep **Bluetooth** selected in the call screen, also for the phone mic. Selecting *Phone*
  there moves the call sound to the phone.
- The mic can be changed during a call, which takes a second or two and briefly
  interrupts the sound. The gain applies from the next call.
- Gain also raises background noise, and loud speech can distort at high settings. Raise
  it in small steps.
- The phone mic in SIM calls needs wideband (mSBC) earbuds, which nearly all TWS earbuds
  are. Older narrowband headsets need the earbud mic.
- The app says so if the module does not answer.

## Install

1. Download the ZIP from [Releases](https://github.com/khanra17/ares-bluetooth-call-mic/releases).
2. Flash it in KernelSU Manager (not in recovery) and reboot. Audio restarts once shortly
   after boot.
3. Open *BT Call Mic*. Add the *BT call mic* tile from the Quick Settings editor if you
   want it.

Only for `ares` / `aresin`, tested with Android 16 (`BP2A.250805.005`) and KernelSU 4.2.0. The installer
checks the vendor audio files.

**Uninstall:** remove the module in KernelSU Manager and reboot. Vendor files are never
modified. If audio fails, use KernelSU safe mode.

## How it works

| Part | Purpose |
| --- | --- |
| `gain.awk` | Sets the uplink digital gain of the Bluetooth profiles in MediaTek's `VoIPv2` (call apps) and `Speech` (SIM) parameters. The copies go to `/data/vendor/audiohal/audio_param`, which the audio HAL reloads by itself. |
| `Router.java` | Runs only while the phone mic is selected. For call apps it asks Android for the phone mic. For SIM calls it runs `call_mirror`, and makes a running call select its mic again after a change. |
| `patch_hal` in `common.sh`, `native/hal_hook.S` | In a Bluetooth SIM call the modem exchanges sound with the earbuds directly and ignores the phone's mics. The patch makes the HAL use the phone mic with the headphone output instead, which is not connected to anything. In both call types it also selects the noise reduction described below. It follows the property `vendor.audiohal.bt_phone_mic`. |
| `native/call_mirror.c` | Copies the call sound from the modem to the earbuds, about 30 ms behind. |
| `service.sh` + `apply.sh` | Apply the last choices after boot, also before the first unlock, then sleep in `inotifyd` until the app saves a new one. |

Every part sleeps until something happens:

| Part | Runs | Waits for | If it dies |
| --- | --- | --- | --- |
| `inotifyd` | always (about 2.5 MB with its shell) | the app saving a choice | `service.sh` starts it again |
| `Router.java` | while the phone mic is selected | Android's device, mode and service callbacks | `apply.sh` starts it again, also after Android's audio services restarted |
| `call_mirror` | during a SIM call with the phone mic | call sound and mixer events, with a check every second in case one is missed | `Router.java` starts it again; it never outlives the router |

**Noise reduction** runs in the phone's audio DSP, with settings the HAL picks by output
device. With Bluetooth selected they do not fit the phone's mic: SIM calls get noisier, and
call apps get silence. The patch therefore uses the phone's own settings: those of an
earpiece call for the mic, and in SIM calls those of headphones for the sound you hear. The
module contains no audio processing of its own.

The app needs no permissions, and nothing stores or sends audio.

The HAL is patched on the phone during installation and only if its SHA-256 is known; with
another HAL, all calls keep the earbud mic and only the gain works. It is bind-mounted
after boot has completed. If it does not stay up, the stock HAL is restored.

**For developers:** during a SIM call, never read `/proc/asound/card0/pcm24*/sub0/status`.
A bug in the MT6885 kernel driver (`mtk_afe_pcm_pointer`) then freezes and restarts the
phone. `hw_params` is safe.

## Test status

Measured on `ares`, Android 16, with realme Buds Air7 (wideband). Lines marked *SIM* used
a SIM call audio path opened without dialing:

| Check | Result |
| --- | --- |
| Gain field, room noise on the phone mic | 0 / 8 / 15 set: -72 / -65 / -57 dBFS |
| Louder voice from the earbud mic at higher gain | not measured: the earbuds mute sounds that are not their wearer's voice |
| Call apps: phone mic with Bluetooth output, 16 and 48 kHz | works in a VoIP test app |
| SIM: sound the modem sends, Bluetooth with the stock HAL | earbud mic |
| SIM: the same with the patch and the phone mic | phone mic, live |
| SIM: 1 kHz tone from the modem to the earbuds' driver | clean, no gaps in 4 s |
| SIM: sound for the earbuds, white noise in 6 bands | within 0.3 dB of the HAL's headphone sound |
| Real SIM calls (2) and WhatsApp call (1) with the phone mic | work (v1.1 and v1.2) |
| Tile during a simulated SIM or VoIP call, both directions, also with quick taps | the mic follows in 1-2 s |
| Killing the router, `call_mirror` or `inotifyd`, also during a simulated SIM call | back within about 2 s |
| Killing Android's audio server and the audio HAL | the phone mic works again in both call types |

Sound sent to the other side, for the same recording played to the phone's mic (dBFS):

| Call | Quiet room | Speech | Noise alone, after 3 s |
| --- | --- | --- | --- |
| SIM: normal earpiece call | -74 | -47 | -62 |
| SIM: phone mic with earbuds, v1.4.0 | -74 | -47 | -58 |
| SIM: phone mic with earbuds, v1.3.0 | -61 | -42 | -51 |
| Call app: normal earpiece call | -86 | -59 | -77 |
| Call app: phone mic with earbuds, v1.4.0 | -84 | -58 | -77 |

## Build

```sh
python -m unittest discover -s tests -v
python tools/build.py
```

Needs a JDK and the Android SDK (platform, build-tools and NDK); no Gradle. The APK is
signed with the Android debug key unless `BTMIC_KEYSTORE` and `BTMIC_KEYSTORE_PASSWORD`
are set. Tests additionally need POSIX `sh` and `awk`.

## License

[Apache-2.0](LICENSE). The repository and the ZIP contain no vendor files: the patched
audio HAL and the changed audio parameters are made from the phone's own files during
installation and stay on the phone.

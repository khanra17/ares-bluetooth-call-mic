// SPDX-License-Identifier: Apache-2.0
// Copies the sound of a SIM call from the modem to Bluetooth earbuds.
//
// The modem can only use the phone's mic while its sound goes to a phone
// output, so the patched HAL sends it to the unused headphone output. This
// records that sound, encodes it as mSBC and hands it to the Bluetooth driver.
// Router.java runs it during such calls and stops it with SIGTERM.
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <math.h>
#include <signal.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <time.h>
#include <unistd.h>
#include <android/log.h>
#include <sound/asound.h>

#define SPEECH "/proc/asound/card0/pcm24c/sub0/"  // Hostless_Speech
#define MODEM_SOUND "/dev/snd/pcmC0D18c"          // Capture_Mono_1
#define EARBUDS "/dev/snd/pcmC0D59p"              // BTCVSD
#define MODEM_ROUTE "UL_MONO_1_CH1 PCM_2_CAP_CH1"

#define RATE 16000
#define FRAME 120        // samples in one mSBC frame, 7.5 ms
#define PACKET 60        // bytes of one frame with its header and padding
#define TAPS 64
// The Bluetooth driver takes 3 packets at a time and holds 18.
#define START_PACKETS 6
#define MAX_PACKETS 13

static volatile sig_atomic_t stopped;

static void stop(int signal) { (void)signal; stopped = 1; }

static void note(int level, const char *format, ...) {
    va_list args;
    va_start(args, format);
    __android_log_vprint(level, "btmic", format, args);
    va_end(args);
    if (isatty(2)) {
        va_start(args, format);
        vfprintf(stderr, format, args);
        va_end(args);
        fputc('\n', stderr);
    }
}

static void nap(int ms) {
    struct timespec time = {ms / 1000, ms % 1000 * 1000000L};
    nanosleep(&time, NULL);
}

// --- ALSA ---

static void set_control(const char *name, long value) {
    struct snd_ctl_elem_value element = {0};
    int fd = open("/dev/snd/controlC0", O_RDWR | O_CLOEXEC);
    element.id.iface = SNDRV_CTL_ELEM_IFACE_MIXER;
    strncpy((char *)element.id.name, name, sizeof element.id.name - 1);
    element.value.integer.value[0] = value;
    if (fd < 0 || ioctl(fd, SNDRV_CTL_IOCTL_ELEM_WRITE, &element) < 0)
        note(ANDROID_LOG_ERROR, "%s: %s", name, strerror(errno));
    if (fd >= 0) close(fd);
}

static void set_mask(struct snd_pcm_hw_params *params, int name, unsigned value) {
    struct snd_mask *mask = &params->masks[name - SNDRV_PCM_HW_PARAM_FIRST_MASK];
    memset(mask, 0, sizeof *mask);
    mask->bits[value / 32] = 1U << value % 32;
}

static void set_interval(struct snd_pcm_hw_params *params, int name, unsigned value) {
    struct snd_interval *interval =
        &params->intervals[name - SNDRV_PCM_HW_PARAM_FIRST_INTERVAL];
    memset(interval, 0, sizeof *interval);
    interval->min = interval->max = value;
    interval->integer = 1;
}

static int open_pcm(const char *path, unsigned channels, unsigned rate, unsigned period,
                    unsigned periods, unsigned start) {
    struct snd_pcm_hw_params hardware = {0};
    struct snd_pcm_sw_params software = {0};
    int fd = open(path, O_RDWR | O_CLOEXEC | O_NONBLOCK);
    if (fd < 0) return -1;
    fcntl(fd, F_SETFL, fcntl(fd, F_GETFL) & ~O_NONBLOCK);
    memset(hardware.masks, 0xff, sizeof hardware.masks);
    for (size_t i = 0; i < sizeof hardware.intervals / sizeof *hardware.intervals; i++)
        hardware.intervals[i].max = ~0U;
    hardware.rmask = ~0U;
    hardware.info = ~0U;
    set_mask(&hardware, SNDRV_PCM_HW_PARAM_ACCESS, SNDRV_PCM_ACCESS_RW_INTERLEAVED);
    set_mask(&hardware, SNDRV_PCM_HW_PARAM_FORMAT, SNDRV_PCM_FORMAT_S16_LE);
    set_mask(&hardware, SNDRV_PCM_HW_PARAM_SUBFORMAT, SNDRV_PCM_SUBFORMAT_STD);
    set_interval(&hardware, SNDRV_PCM_HW_PARAM_SAMPLE_BITS, 16);
    set_interval(&hardware, SNDRV_PCM_HW_PARAM_FRAME_BITS, 16 * channels);
    set_interval(&hardware, SNDRV_PCM_HW_PARAM_CHANNELS, channels);
    set_interval(&hardware, SNDRV_PCM_HW_PARAM_RATE, rate);
    set_interval(&hardware, SNDRV_PCM_HW_PARAM_PERIOD_SIZE, period);
    set_interval(&hardware, SNDRV_PCM_HW_PARAM_PERIODS, periods);
    software.period_step = 1;
    software.avail_min = 1;
    software.start_threshold = start;
    software.boundary = period * periods;
    while (software.boundary * 2 <= INT32_MAX - period * periods) software.boundary *= 2;
    software.stop_threshold = software.boundary;  // never stop by itself
    if (ioctl(fd, SNDRV_PCM_IOCTL_HW_PARAMS, &hardware) < 0 ||
        ioctl(fd, SNDRV_PCM_IOCTL_SW_PARAMS, &software) < 0 ||
        ioctl(fd, SNDRV_PCM_IOCTL_PREPARE) < 0) {
        int error = errno;
        close(fd);
        errno = error;
        return -1;
    }
    return fd;
}

// Moves all frames. The kernel may stop early, for example after a signal, and a
// stream that stopped can be started again without closing it.
static bool transfer(int fd, unsigned long request, void *data, unsigned channels,
                     unsigned frames) {
    int failures = 0;
    for (unsigned done = 0; done < frames;) {
        struct snd_xferi part = {.buf = (int16_t *)data + done * channels,
                                 .frames = frames - done};
        if (ioctl(fd, request, &part) == 0 && part.result > 0) {
            done += part.result;
        } else if (stopped || ++failures > 3) {
            return false;
        } else if (errno != EINTR && errno != EAGAIN) {
            ioctl(fd, SNDRV_PCM_IOCTL_PREPARE);
        }
    }
    return true;
}

// The sample rate of the modem's sound, or 0 while no call uses a phone output.
// Only hw_params is safe to read: "status" of this device freezes the phone.
static unsigned speech_rate(void) {
    char line[64];
    unsigned rate = 0;
    FILE *file = fopen(SPEECH "hw_params", "re");
    if (!file) return 0;
    while (fgets(line, sizeof line, file))
        if (sscanf(line, "rate: %u", &rate) == 1) break;
    fclose(file);
    return rate;
}

// --- Encoding ---

static unsigned (*encoder_size)(void);
static void *(*encoder_init)(void *);
static void (*encode)(void *, const int16_t *, uint32_t *, uint8_t *, uint32_t *);

static bool load_encoder(void) {
    // Programs outside /vendor may load vendor libraries only through this.
    void *support = dlopen("libvndksupport.so", RTLD_NOW);
    void *(*load)(const char *, int) = NULL;
    if (support) *(void **)&load = dlsym(support, "android_load_sphal_library");
    void *library = load ? load("libmsbc_mtk.so", RTLD_NOW) : NULL;
    if (library) {
        *(void **)&encoder_size = dlsym(library, "MSBC_ENC_GetBufferSize");
        *(void **)&encoder_init = dlsym(library, "MSBC_ENC_Init");
        *(void **)&encode = dlsym(library, "MSBC_ENC_Process");
    }
    if (encoder_size && encoder_init && encode) return true;
    note(ANDROID_LOG_ERROR, "no mSBC encoder: %s", dlerror());
    return false;
}

// Low-pass filter for reducing the rate by STEP.
static void make_filter(float *filter, unsigned step) {
    float sum = 0;
    for (int i = 0; i < TAPS; i++) {
        float x = i - (TAPS - 1) / 2.0f, cutoff = 0.46f / step;
        float window = 0.54f - 0.46f * cosf(2 * (float)M_PI * i / (TAPS - 1));
        filter[i] = window * sinf(2 * (float)M_PI * cutoff * x) / x;
        sum += filter[i];
    }
    for (int i = 0; i < TAPS; i++) filter[i] /= sum;
}

// --- Mirroring ---

struct stream {
    int input, output;
    unsigned step;       // input samples per output sample
    unsigned number;     // packets encoded so far, for the sequence number
    void *encoder;
    float filter[TAPS];
    int16_t history[TAPS + FRAME * 3];
};

static bool copy_frame(struct stream *stream) {
    int16_t sound[FRAME];
    uint8_t packet[PACKET] = {1, (const uint8_t[]){0x08, 0x38, 0xc8, 0xf8}[stream->number & 3]};
    uint32_t samples = FRAME, bytes = PACKET - 3;
    unsigned fresh = FRAME * stream->step;
    snd_pcm_sframes_t queued = 0;

    memmove(stream->history, stream->history + fresh, TAPS * sizeof *stream->history);
    if (!transfer(stream->input, SNDRV_PCM_IOCTL_READI_FRAMES, stream->history + TAPS, 1, fresh)) {
        note(ANDROID_LOG_ERROR, "reading call sound: %s", strerror(errno));
        return false;
    }
    for (unsigned i = 0; i < FRAME; i++) {
        const int16_t *newest = stream->history + TAPS + i * stream->step;
        float value = 0;
        if (stream->step == 1) {
            sound[i] = *newest;
            continue;
        }
        for (int tap = 0; tap < TAPS; tap++) value += stream->filter[tap] * newest[-tap];
        sound[i] = value > 32767 ? 32767 : value < -32768 ? -32768 : (int16_t)lrintf(value);
    }
    // The two clocks differ slightly. Skip a frame before the delay grows.
    if (ioctl(stream->output, SNDRV_PCM_IOCTL_DELAY, &queued) == 0 &&
        queued > MAX_PACKETS * PACKET / 4)
        return true;
    encode(stream->encoder, sound, &samples, packet + 2, &bytes);
    stream->number++;
    if (!transfer(stream->output, SNDRV_PCM_IOCTL_WRITEI_FRAMES, packet, 2, PACKET / 4)) {
        note(ANDROID_LOG_ERROR, "playing in the earbuds: %s", strerror(errno));
        return false;
    }
    return true;
}

static void mirror(unsigned rate) {
    struct stream stream = {.step = rate / RATE, .input = -1, .output = -1};
    if (rate % RATE || stream.step < 1 || stream.step > 3) {
        note(ANDROID_LOG_ERROR, "call sound has an unexpected rate of %u", rate);
        return;
    }
    make_filter(stream.filter, stream.step);
    stream.encoder = encoder_init(calloc(1, encoder_size() + 1024));
    set_control(MODEM_ROUTE, 1);
    set_control("BTCVSD Band", 1);
    // Period sizes that the Bluetooth driver requires, as used by the HAL.
    stream.output = open_pcm(EARBUDS, 2, RATE, 45, 6, START_PACKETS * PACKET / 4);
    if (stream.output >= 0)
        stream.input = open_pcm(MODEM_SOUND, 1, rate, FRAME * stream.step, 8, 1);
    if (stream.input < 0) {
        note(ANDROID_LOG_ERROR, "opening audio: %s", strerror(errno));
    } else {
        note(ANDROID_LOG_INFO, "mirroring call sound (%u Hz)", rate);
        // The HAL needs the earbuds' output as soon as the call ends.
        while (!stopped && copy_frame(&stream))
            if (speech_rate() != rate) break;
        note(ANDROID_LOG_INFO, "stopped after %u frames", stream.number);
    }
    if (stream.output >= 0) close(stream.output);
    if (stream.input >= 0) close(stream.input);
    set_control(MODEM_ROUTE, 0);
}

int main(void) {
    struct sigaction action = {.sa_handler = stop};
    sigaction(SIGTERM, &action, NULL);
    sigaction(SIGINT, &action, NULL);
    prctl(PR_SET_PDEATHSIG, SIGTERM);  // also when the router is killed
    if (!load_encoder()) return 1;
    while (!stopped) {
        unsigned rate = speech_rate();
        if (rate) mirror(rate);
        nap(100);
    }
    return 0;
}

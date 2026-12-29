// SPDX-License-Identifier: Apache-2.0
// Sets one integer control of sound card 0: mixer_ctl NAME VALUE
#include <fcntl.h>
#include <sound/asound.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>

int main(int argc, char **argv) {
    if (argc != 3) {
        fputs("usage: mixer_ctl NAME VALUE\n", stderr);
        return 2;
    }
    int card = open("/dev/snd/controlC0", O_RDWR | O_CLOEXEC);
    if (card < 0) {
        perror("controlC0");
        return 1;
    }
    struct snd_ctl_elem_value control;
    memset(&control, 0, sizeof control);
    control.id.iface = SNDRV_CTL_ELEM_IFACE_MIXER;
    strncpy((char *) control.id.name, argv[1], sizeof control.id.name - 1);
    if (ioctl(card, SNDRV_CTL_IOCTL_ELEM_READ, &control) < 0) {
        perror(argv[1]);
        return 1;
    }
    control.value.integer.value[0] = atol(argv[2]);
    if (ioctl(card, SNDRV_CTL_IOCTL_ELEM_WRITE, &control) < 0) {
        perror(argv[1]);
        return 1;
    }
    return 0;
}

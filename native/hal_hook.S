@ Replaces ExtMD_btsco_cvsd_UL_Read_main(), which only external modems use.
    .arm
    .syntax unified
    .text
    .global _start
_start:
    bx lr                       @ the replaced function now does nothing
open_hook:                      @ open(this, mode, output, input)
    push {r4, lr}
    bl split
    cmp r4, #0
    movne r2, #8                @ AUDIO_DEVICE_OUT_WIRED_HEADPHONE
    ldrne r3, builtin_mic
    pop {r4, lr}
    push {r4-r11, lr}           @ first instruction of open()
    b open_fn + 4
routing_hook:                   @ routing(this, output, input)
    push {r4, lr}
    push {r2, r3}               @ two registers keep the stack aligned
    mov r2, r1
    bl split
    pop {r2, r3}
    cmp r4, #0
    movne r1, #8
    ldrne r2, builtin_mic
    pop {r4, lr}
    push {r4-r11, lr}           @ first instruction of routing()
    b routing_fn + 4
split:                          @ r4 = 1 if r2 is Bluetooth SCO and the property is set
    mov r4, #0
    cmp r2, #0x10
    cmpne r2, #0x20
    cmpne r2, #0x40
    bxne lr
    push {r0-r3, ip, lr}
    adr r0, name
    mov r1, #0
    bl property_get_bool
    mov r4, r0
    pop {r0-r3, ip, pc}
builtin_mic: .word 0x80000004
name: .asciz "vendor.audiohal.bt_phone_mic"
    .balign 4

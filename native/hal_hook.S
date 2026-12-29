@ SPDX-License-Identifier: Apache-2.0
@ Lets Bluetooth calls use the phone's mic with the same noise reduction as calls
@ on the earpiece. patch_hal() in common.sh contains the assembled code. It
@ replaces ExtMD_btsco_cvsd_UL_Read_main(), which only external modems use.
    .arm
    .syntax unified
    .text
    .global _start
_start:
    bx lr                       @ the replaced function now does nothing

@ SIM calls: AudioALSASpeechPhoneCallController::open(this, mode, output, input)
open_hook:
    push {r4, lr}
    bl select
    cmp r4, #0
    movne r2, #8                @ AUDIO_DEVICE_OUT_WIRED_HEADPHONE
    ldrne r3, builtin_mic
    pop {r4, lr}
    push {r4-r11, lr}           @ first instruction of open()
    b open_fn + 4

@ AudioALSASpeechPhoneCallController::routing(this, output, input)
routing_hook:
    push {r4, lr}
    push {r2, r3}               @ two registers keep the stack aligned
    mov r2, r1
    bl select
    pop {r2, r3}
    cmp r4, #0
    movne r1, #8
    ldrne r2, builtin_mic
    pop {r4, lr}
    push {r4-r11, lr}           @ first instruction of routing()
    b routing_fn + 4

@ SpeechDriverOpenDSP::SetSpeechMode(this, input, output) selects the processing.
mode_hook:
    push {r4, r5, r6, lr}       @ first instruction of SetSpeechMode()
    cmp r2, #8
    bne mode_fn + 4
    ldr r3, active_offset
active_base_1:
    ldr r3, [pc, r3]
    cmp r3, #0
    movne r2, #1                @ AUDIO_DEVICE_OUT_EARPIECE
    b mode_fn + 4

@ SpeechDriverOpenDSP::SetUplinkGain(this, gain)
gain_hook:
    push {r4-r9, r11, lr}       @ first instruction of SetUplinkGain()
    ldr r3, active_offset + 4
active_base_2:
    ldr r3, [pc, r3]
    cmp r3, #0
    movne r1, #60               @ as on the earpiece, in 1/4 dB
    b gain_fn + 4

@ Call apps: replaces the DSP client's call of configStreamAttribute(this, attributes).
@ For Bluetooth output the DSP expects the earbud mic, and mutes the phone's.
capture_hook:
    push {r4, r5, r6, lr}
    mov r5, r1
    ldr r6, [r1, #0x1c]         @ output device
    ldr r2, [r1, #0x20]         @ input device
    ldr r3, builtin_mic
    cmp r2, r3
    moveq r2, r6
    bl check
    cmp r4, #0
    movne r2, #1
    strne r2, [r5, #0x1c]
    bl config_fn                @ copies the attributes
    str r6, [r5, #0x1c]
    pop {r4, r5, r6, pc}

@ aurisys_arsi_parsing_param_file(): replaces the call (blx r7) of the noise reduction
@ library's parse(task, library, product, file, custom, result, log). mode_hook makes
@ it load the earpiece's tuning, which would muffle the call in the earbuds. So this
@ loads the headphone tuning too and takes the part for the sound of the call from it.
    .equ RESULT_SIZE, 5576
    .equ SEND_SIZE, 1536        @ the result starts with a send and a receive part
    .equ RECEIVE_SIZE, 264      @ for each of the three audio bandwidths
    .equ FRAME, 5632            @ 3 arguments, a buffer descriptor and the buffer
parse_hook:
    push {r4-r6, r8-r11, lr}
    ldr r4, active_offset + 12
active_base_4:
    ldr r4, [pc, r4]
    ldrb r5, [r0, #0x30]        @ task scene, 0 for SIM calls
    ldr r8, [r0, #0x18]         @ output device
    ldr r6, [sp, #36]           @ result: allocated size, used size, address
    ldr ip, result_size
    cmp r4, #1
    cmpeq r5, #0
    cmpeq r8, #1
    bne 1f
    ldr r5, [r6]
    cmp r5, ip                  @ the allocation can be larger than the result
    bhs 2f
1:  pop {r4-r6, r8-r11, lr}
    bx r7
2:  mov r5, ip
    mov r11, sp
    sub sp, sp, #FRAME
    mov r4, r0
    mov r8, r1
    mov r9, r2
    mov r10, r3
    add lr, sp, #24
    str r5, [sp, #12]
    str r5, [sp, #16]
    str lr, [sp, #20]
    ldr ip, [r11, #32]
    add lr, sp, #12
    ldr r5, [r11, #40]
    stm sp, {ip, lr}
    str r5, [sp, #8]
    mov ip, #8                  @ AUDIO_DEVICE_OUT_WIRED_HEADPHONE
    str ip, [r4, #0x18]
    blx r7
    mov ip, #1
    str ip, [r4, #0x18]
    mov r5, r0
    ldr ip, [r11, #32]
    ldr lr, [r11, #40]
    str ip, [sp]
    str r6, [sp, #4]
    str lr, [sp, #8]
    mov r0, r4
    mov r1, r8
    mov r2, r9
    mov r3, r10
    blx r7
    orrs r5, r5, r0
    bne 3f
    ldr r1, [r6, #8]
    add r2, sp, #24
    mov r3, #3
1:  add r1, r1, #SEND_SIZE
    add r2, r2, #SEND_SIZE
    mov ip, #RECEIVE_SIZE
2:  ldr r5, [r2], #4
    str r5, [r1], #4
    subs ip, ip, #4
    bne 2b
    subs r3, r3, #1
    bne 1b
3:  mov sp, r11
    pop {r4-r6, r8-r11, pc}
result_size: .word RESULT_SIZE

select:                         @ check, and remember the result for the call
    push {r0, lr}
    bl check
    ldr r0, active_offset + 8
active_base_3:
    str r4, [pc, r0]
    pop {r0, pc}
check:                          @ r4 = 1 if r2 is Bluetooth SCO and the property is set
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
@ "active" is a word in the unused rest of the last .bss page, which starts as 0.
active_offset:
    .word active - active_base_1 - 8
    .word active - active_base_2 - 8
    .word active - active_base_3 - 8
    .word active - active_base_4 - 8
builtin_mic: .word 0x80000004
name: .asciz "vendor.audiohal.bt_phone_mic"
    .balign 4

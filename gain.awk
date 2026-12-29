# SPDX-License-Identifier: Apache-2.0
# Sets the uplink gain of the Bluetooth profiles in a MediaTek *_AudioParam.xml.
# Usage: awk -v gain=0..15 -f gain.awk FILE FILE
# speech_mode_para[7] holds the uplink digital gain in dB in its low four bits.
# Units that other devices also use stay untouched. Fails if nothing matched.
function attribute(name,    text) {
    if (!match($0, name "=\"[^\"]*\"")) return ""
    text = substr($0, RSTART, RLENGTH)
    return substr(text, length(name) + 3, length(text) - length(name) - 3)
}
FNR == NR {
    if ($0 ~ /<Param path=/) {
        if (attribute("path") ~ /BT_/) bluetooth[attribute("param_id")] = 1
        else other[attribute("param_id")] = 1
    }
    next
}
/<ParamUnit / { unit = attribute("param_id") }
/"speech_mode_para"/ && (unit in bluetooth) && !(unit in other) {
    count = split($0, field, ",")
    if (count > 8 && field[8] ~ /^0x[0-9A-Fa-f]+$/) {
        field[8] = substr(field[8], 1, length(field[8]) - 1) \
            substr("0123456789ABCDEF", gain + 1, 1)
        line = field[1]
        for (i = 2; i <= count; i++) line = line "," field[i]
        $0 = line
        changed++
    }
}
{ print }
END { exit !changed }

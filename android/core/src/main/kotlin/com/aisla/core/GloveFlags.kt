package com.aisla.core

/**
 * The `flags` byte of a glove DATA packet (hand_sign_glove_ble.ino, loop()):
 *   bit0        MPU ok (the IMU answered at start-up; when clear accel/gyro are sent as zeros)
 *   bit1        calibrated (the glove ran its CAL at least once since power-up)
 *   bit2..bit6  flex F1..F5 saturated: the raw ADC reading of that packet was <= 5 or >= 4090
 *   bit7        unused
 */
class GloveFlags(val raw: Int) {
    val mpuOk: Boolean get() = raw and MPU_OK != 0
    val calibrated: Boolean get() = raw and CALIBRATED != 0

    /** Index 0..4 = F1..F5. A new array on every call. */
    val saturated: BooleanArray get() = BooleanArray(5) { isSaturated(it) }

    /** finger: 0..4 = F1..F5. */
    fun isSaturated(finger: Int): Boolean = raw and saturatedMask(finger) != 0

    companion object {
        const val MPU_OK = 0x01
        const val CALIBRATED = 0x02
        const val FIRST_SATURATED_BIT = 2

        /** Bit mask of the "saturated" flag of one finger (0..4 = F1..F5). */
        fun saturatedMask(finger: Int): Int {
            require(finger in 0 until 5) { "finger must be 0..4, got $finger" }
            return 1 shl (FIRST_SATURATED_BIT + finger)
        }

        /**
         * What a STATUS text of the glove says about the IMU:
         * "MPU:OK" -> true, "MPU:MISSING (sending zeros for accel/gyro)" -> false,
         * "CAL:DONE ... mpu=1" / "mpu=0" -> true / false, anything else (or null) -> null.
         */
        fun parseMpuStatus(status: String?): Boolean? {
            val s = status?.trim() ?: return null
            if (s.startsWith("MPU:OK")) return true
            if (s.startsWith("MPU:MISSING")) return false
            if (s.startsWith("CAL:DONE")) {
                if (Regex("""\bmpu=1\b""").containsMatchIn(s)) return true
                if (Regex("""\bmpu=0\b""").containsMatchIn(s)) return false
            }
            return null
        }
    }
}

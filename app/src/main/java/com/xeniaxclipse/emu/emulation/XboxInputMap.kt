package com.xeniaxclipse.emu.emulation

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Single mapping from Android hardware controllers & touch controls to `xendroid_emu.cpp`
 * `key_maps` ordinals (`0..23`), avoiding duplicated button tables across input paths.
 */
object XboxInputMap {
    const val KC_DPAD_LEFT = 0
    const val KC_DPAD_UP = 1
    const val KC_DPAD_RIGHT = 2
    const val KC_DPAD_DOWN = 3
    const val KC_A = 4
    const val KC_B = 5
    const val KC_X = 6
    const val KC_Y = 7
    const val KC_BACK = 8
    const val KC_START = 9
    const val KC_LB = 10
    const val KC_RB = 11
    const val KC_L3 = 12
    const val KC_R3 = 13
    const val KC_LT = 14
    const val KC_RT = 15
    const val KC_LSTICK_LEFT = 16
    const val KC_LSTICK_UP = 17
    const val KC_LSTICK_RIGHT = 18
    const val KC_LSTICK_DOWN = 19
    const val KC_RSTICK_LEFT = 20
    const val KC_RSTICK_UP = 21
    const val KC_RSTICK_RIGHT = 22
    const val KC_RSTICK_DOWN = 23

    private const val TRIGGER_DEADZONE = 0.02f
    private const val STICK_DEADZONE = 0.08f
    private const val KEY_VALUE_UNUSED = -1

    private val androidKeyToXbox = mapOf(
        KeyEvent.KEYCODE_DPAD_LEFT to KC_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_UP to KC_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_RIGHT to KC_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_DOWN to KC_DPAD_DOWN,
        KeyEvent.KEYCODE_BUTTON_A to KC_A,
        KeyEvent.KEYCODE_BUTTON_B to KC_B,
        KeyEvent.KEYCODE_BUTTON_X to KC_X,
        KeyEvent.KEYCODE_BUTTON_Y to KC_Y,
        KeyEvent.KEYCODE_BUTTON_SELECT to KC_BACK,
        KeyEvent.KEYCODE_BACK to KC_BACK,
        KeyEvent.KEYCODE_BUTTON_START to KC_START,
        KeyEvent.KEYCODE_BUTTON_L1 to KC_LB,
        KeyEvent.KEYCODE_BUTTON_R1 to KC_RB,
        KeyEvent.KEYCODE_BUTTON_THUMBL to KC_L3,
        KeyEvent.KEYCODE_BUTTON_THUMBR to KC_R3,
        KeyEvent.KEYCODE_BUTTON_L2 to KC_LT,
        KeyEvent.KEYCODE_BUTTON_R2 to KC_RT,
    )

    fun isGamepadDevice(device: InputDevice?): Boolean {
        device ?: return false
        val src = device.sources
        val isPad = (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
        val isStick = (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        return isPad || isStick
    }

    /** On-screen controls yield to the menu, system dialogs, and any attached physical gamepad. */
    fun shouldShowTouchControls(
        showTouchControls: Boolean,
        menuOpen: Boolean,
        systemDialogOpen: Boolean,
        hardwareControllerConnected: Boolean,
    ): Boolean = showTouchControls && !menuOpen && !systemDialogOpen && !hardwareControllerConnected

    fun handleKeyEvent(
        event: KeyEvent,
        emit: (keyCode: Int, pressed: Boolean, value: Int) -> Unit,
    ): Boolean {
        val mapped = androidKeyToXbox[event.keyCode] ?: return false
        if (event.repeatCount > 0) return true
        val pressed = event.action == KeyEvent.ACTION_DOWN
        val value = when (mapped) {
            KC_LT, KC_RT -> if (pressed) 255 else 0
            else -> KEY_VALUE_UNUSED
        }
        emit(mapped, pressed, value)
        return true
    }

    fun handleMotionEvent(
        event: MotionEvent,
        emit: (keyCode: Int, pressed: Boolean, value: Int) -> Unit,
    ): Boolean {
        if ((event.source and InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK) {
            return false
        }
        val device = event.device
        val zRange = device?.getMotionRange(MotionEvent.AXIS_Z, event.source)
        val rzRange = device?.getMotionRange(MotionEvent.AXIS_RZ, event.source)
        val hasTriggerAxes = device?.getMotionRange(MotionEvent.AXIS_LTRIGGER, event.source) != null ||
            device?.getMotionRange(MotionEvent.AXIS_BRAKE, event.source) != null

        val rxSigned = zRange != null && zRange.min < -0.5f && zRange.max > 0.5f
        val rySigned = rzRange != null && rzRange.min < -0.5f && rzRange.max > 0.5f

        val lx = event.getAxisValue(MotionEvent.AXIS_X)
        val ly = event.getAxisValue(MotionEvent.AXIS_Y)
        val rx = if (rxSigned || zRange == null) event.getAxisValue(MotionEvent.AXIS_Z)
        else event.getAxisValue(MotionEvent.AXIS_RX)
        val ry = if (rySigned || rzRange == null) event.getAxisValue(MotionEvent.AXIS_RZ)
        else event.getAxisValue(MotionEvent.AXIS_RY)

        val lt = maxOf(
            event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
            event.getAxisValue(MotionEvent.AXIS_BRAKE),
            if (!hasTriggerAxes && zRange != null && !rxSigned) event.getAxisValue(MotionEvent.AXIS_Z) else 0f,
        )
        val rt = maxOf(
            event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
            event.getAxisValue(MotionEvent.AXIS_GAS),
            if (!hasTriggerAxes && rzRange != null && !rySigned) event.getAxisValue(MotionEvent.AXIS_RZ) else 0f,
        )

        emitStickAxis(lx, KC_LSTICK_LEFT, KC_LSTICK_RIGHT, invert = false, emit = emit)
        emitStickAxis(ly, KC_LSTICK_UP, KC_LSTICK_DOWN, invert = true, emit = emit)
        emitStickAxis(rx, KC_RSTICK_LEFT, KC_RSTICK_RIGHT, invert = false, emit = emit)
        emitStickAxis(ry, KC_RSTICK_UP, KC_RSTICK_DOWN, invert = true, emit = emit)
        emitTrigger(KC_LT, lt, emit)
        emitTrigger(KC_RT, rt, emit)

        val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        emit(KC_DPAD_LEFT, hatX < -0.5f, KEY_VALUE_UNUSED)
        emit(KC_DPAD_RIGHT, hatX > 0.5f, KEY_VALUE_UNUSED)
        emit(KC_DPAD_UP, hatY < -0.5f, KEY_VALUE_UNUSED)
        emit(KC_DPAD_DOWN, hatY > 0.5f, KEY_VALUE_UNUSED)
        return true
    }

    fun emitStickAxis(
        rawAxis: Float,
        negKey: Int,
        posKey: Int,
        invert: Boolean,
        emit: (keyCode: Int, pressed: Boolean, value: Int) -> Unit,
    ) {
        val axis = if (!rawAxis.isFinite()) 0f else (if (invert) -rawAxis else rawAxis).coerceIn(-1f, 1f)
        if (abs(axis) < STICK_DEADZONE) {
            emit(negKey, false, 0)
            emit(posKey, false, 0)
            return
        }
        val signedShort = if (axis >= 0f) {
            (axis * 32767f).roundToInt().coerceIn(0, 32767)
        } else {
            (axis * 32768f).roundToInt().coerceIn(-32768, -1)
        }
        if (signedShort >= 0) {
            emit(negKey, false, 0)
            emit(posKey, true, signedShort)
        } else {
            emit(posKey, false, 0)
            emit(negKey, true, signedShort)
        }
    }

    private fun emitTrigger(
        keyCode: Int,
        rawAxis: Float,
        emit: (keyCode: Int, pressed: Boolean, value: Int) -> Unit,
    ) {
        val byteVal = if (!rawAxis.isFinite() || rawAxis < TRIGGER_DEADZONE) 0
        else (rawAxis * 255f).roundToInt().coerceIn(0, 255)
        emit(keyCode, byteVal > 0x1F, byteVal)
    }
}

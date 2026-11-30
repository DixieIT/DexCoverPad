package com.example.dex_touchpad.services

/**
 * JNI bindings for libdextouchpad.so. The class name and package must stay exactly
 * `com.example.dex_touchpad.services.MouseNative`, because the native symbols are
 * `Java_com_example_dex_1touchpad_services_MouseNative_*`.
 *
 * Signatures recovered from the prebuilt library:
 *  - nativeCreateUHid / nativeCloseUHid: open/close /dev/uhid, return success
 *  - nativeUHidEvent(dx, dy): relative move, each axis clamped to [-127, 127]
 *  - nativeUHidPressL/R/M(pressed): button state
 *  - nativeUHidScroll(wheel): wheel ticks, low byte only (signed)
 */
object MouseNative {
    @JvmStatic external fun nativeCreateUHid(): Boolean
    @JvmStatic external fun nativeCloseUHid(): Boolean
    @JvmStatic external fun nativeUHidEvent(dx: Int, dy: Int)
    @JvmStatic external fun nativeUHidPressL(pressed: Boolean)
    @JvmStatic external fun nativeUHidPressR(pressed: Boolean)
    @JvmStatic external fun nativeUHidPressM(pressed: Boolean)
    @JvmStatic external fun nativeUHidScroll(wheel: Int)
}

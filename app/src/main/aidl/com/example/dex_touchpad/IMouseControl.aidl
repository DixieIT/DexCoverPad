package com.example.dex_touchpad;

interface IMouseControl {
    // Returns true if the virtual UHid mouse exists (created on service start).
    boolean isReady() = 1;
    void moveCursor(float deltaX, float deltaY) = 2;
    void sendClick(int buttonCode) = 3;
    void sendScroll(float verticalDelta, float horizontalDelta) = 4;
    // Human-readable diagnostics (uid, library/uhid state, last error).
    String getStatus() = 5;
    // Shizuku calls this transaction code when the user service is unbound/destroyed.
    void destroy() = 16777114;
}

// Shizuku user-service interface. The implementation runs inside the Shizuku
// process (shell/root UID), which is permitted to inject input events into
// other apps' windows — something a normal app process cannot do.
package com.mdhv.horizkeeb;

interface IShizukuInput {
    // Lifecycle (required by Shizuku.bindUserService).
    void destroy();

    // Show / move the system mouse pointer by a relative delta (screen px).
    // The first call materialises Android's pointer (as on real mouse connect).
    void moveBy(float dx, float dy);

    // Primary or secondary mouse-button click at the current pointer position.
    void click(boolean secondary);

    // Vertical / horizontal scroll wheel at the current pointer position.
    void scroll(float dx, float dy);

    // Two-finger pinch centred on the current pointer position.
    // factor > 1 zooms in, < 1 zooms out.
    void pinch(float factor);

    // Current screen size so the service can clamp the pointer.
    void setScreenSize(int w, int h);
}

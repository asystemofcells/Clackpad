// Shizuku user-service interface — runs inside Shizuku process (shell/root UID).
package com.clackpad.ime;

interface IShizukuInput {
    void destroy();
    void moveBy(float dx, float dy);
    void click(boolean secondary);
    void scroll(float dx, float dy);
    void pinch(float factor);
    void setScreenSize(int w, int h);
}

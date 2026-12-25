package app.eclipse.host;

/**
 * Serviço do usuário do Shizuku: roda no processo shell (uid 2000, ADB
 * sem root) e injeta eventos de gamepad de verdade no host
 * (KeyEvent SOURCE_GAMEPAD + MotionEvent SOURCE_JOYSTICK), que os
 * jogos enxergam como controle físico — sem posicionar botão sobre a
 * tela e sem precisar de Bluetooth por perto.
 */
interface IShizukuGamepad {
    // Código exigido pelo Shizuku para encerrar o serviço do usuário.
    void destroy() = 16777114;
    void exit() = 1;
    /** Diagnóstico: uid do processo, injeção ok?, /dev/uinput acessível? */
    String diag() = 2;
    void key(int keyCode, boolean down) = 3;
    void axes(float lx, float ly, float rx, float ry,
              float hatX, float hatY, float l2, float r2) = 4;
    void releaseAll() = 5;
}

package app.eclipse.host;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.util.Log;

import rikka.shizuku.Shizuku;

/**
 * Cliente do modo "Gamepad via Shizuku" (opcional, autorizado pelo
 * usuário): com o Shizuku instalado e ativado (ADB sem root, via
 * depuração sem fio/pareamento), o Eclipse liga um serviço no
 * processo shell que injeta eventos de gamepad de verdade no host.
 * Sem Shizuku, nada muda: modo toque/Bluetooth continuam valendo.
 *
 * Limites honestos: o Shizuku precisa ser reativado após reiniciar o
 * aparelho (sem root ele não sobe sozinho no boot); a ativação usa a
 * depuração sem fio do Android.
 */
final class ShizukuPad {

    private static final String TAG = "EclipseShizuku";
    static final String SHIZUKU_PACKAGE = "moe.shizuku.privileged.api";
    private static final int REQUEST_CODE = 8790;

    enum State {
        OFF,            // interruptor desligado
        NOT_INSTALLED,  // app Shizuku não instalado
        NOT_RUNNING,    // instalado, mas não ativado (binder morto)
        NO_PERMISSION,  // rodando, falta autorizar o Eclipse nele
        CONNECTING,     // ligando o serviço do usuário
        READY,          // gamepad de verdade ativo
        ERROR
    }

    interface Listener {
        void onState(State state, String detail);
    }

    private static State state = State.OFF;
    private static String detail = "";
    private static IShizukuGamepad service;
    private static Listener listener;
    private static boolean listenersInstalled;
    private static Context appContext;

    // Eixos combinados (analógicos + hat do D-pad + gatilhos).
    private static float lx, ly, rx, ry, hatX, hatY, l2, r2;

    private ShizukuPad() {}

    static State state() {
        return state;
    }

    static String detail() {
        return detail;
    }

    static boolean isReady() {
        return state == State.READY && service != null;
    }

    static void setListener(Listener l) {
        listener = l;
    }

    private static void setState(State s, String d) {
        state = s;
        detail = d == null ? "" : d;
        Listener l = listener;
        if (l != null) l.onState(s, detail);
    }

    private static final ServiceConnection connection =
            new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name,
                                               IBinder binder) {
                    try {
                        service = IShizukuGamepad.Stub.asInterface(binder);
                        String diag = service != null ? service.diag() : "";
                        setState(State.READY, diag);
                        Log.i(TAG, "gamepad Shizuku pronto: " + diag);
                    } catch (Throwable t) {
                        service = null;
                        setState(State.ERROR,
                                "serviço ligou, mas não respondeu: "
                                        + t.getClass().getSimpleName());
                    }
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    service = null;
                    if (state != State.OFF) {
                        setState(State.NOT_RUNNING,
                                "o serviço do Shizuku caiu (aparelho "
                                        + "reiniciou? reative o Shizuku)");
                    }
                }
            };

    private static Shizuku.UserServiceArgs userServiceArgs(Context c) {
        return new Shizuku.UserServiceArgs(new ComponentName(
                c.getPackageName(), ShizukuGamepadService.class.getName()))
                .daemon(false)
                .processNameSuffix("shizuku-pad")
                .debuggable(true)
                .version(1);
    }

    private static void installListeners(Context c) {
        if (listenersInstalled) return;
        listenersInstalled = true;
        try {
            Shizuku.addBinderReceivedListenerSticky(() -> {
                // Shizuku ativou depois: se o modo estiver ligado,
                // tenta conectar sozinho.
                if (appContext != null && Prefs.shizukuGamepad(appContext)
                        && state != State.READY
                        && state != State.CONNECTING) {
                    refresh(appContext);
                }
            });
            Shizuku.addBinderDeadListener(() -> {
                service = null;
                if (state != State.OFF) {
                    setState(State.NOT_RUNNING,
                            "Shizuku parou (reiniciou o aparelho? "
                                    + "reative pela depuração sem fio)");
                }
            });
            Shizuku.addRequestPermissionResultListener(
                    (requestCode, grantResult) -> {
                        if (requestCode != REQUEST_CODE) return;
                        if (grantResult
                                == PackageManager.PERMISSION_GRANTED) {
                            if (appContext != null) refresh(appContext);
                        } else {
                            setState(State.NO_PERMISSION,
                                    "permissão negada no Shizuku");
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "listeners do Shizuku", t);
        }
    }

    /**
     * Reavalia o estado e, se o modo estiver ligado e tudo liberado,
     * liga o serviço do usuário. Seguro chamar a qualquer momento.
     */
    static synchronized void refresh(Context context) {
        appContext = context.getApplicationContext();
        installListeners(appContext);
        if (!Prefs.shizukuGamepad(appContext)) {
            if (state == State.READY || state == State.CONNECTING) {
                unbind();
            }
            setState(State.OFF, "");
            return;
        }
        if (!isShizukuInstalled(appContext)) {
            service = null;
            setState(State.NOT_INSTALLED,
                    "instale o app Shizuku (grátis, código aberto) "
                            + "neste aparelho");
            return;
        }
        boolean running;
        try {
            running = Shizuku.pingBinder();
        } catch (Throwable t) {
            running = false;
        }
        if (!running) {
            service = null;
            setState(State.NOT_RUNNING,
                    "abra o Shizuku e ative pela depuração sem fio "
                            + "(precisa reativar após reiniciar o aparelho)");
            return;
        }
        int permission;
        try {
            permission = Shizuku.checkSelfPermission();
        } catch (Throwable t) {
            permission = PackageManager.PERMISSION_DENIED;
        }
        if (permission != PackageManager.PERMISSION_GRANTED) {
            service = null;
            setState(State.NO_PERMISSION,
                    "autorize o Eclipse dentro do Shizuku");
            return;
        }
        if (state == State.READY && service != null) return;
        if (state == State.CONNECTING) return;
        setState(State.CONNECTING, "ligando o serviço no shell…");
        try {
            Shizuku.bindUserService(userServiceArgs(appContext), connection);
        } catch (Throwable t) {
            setState(State.ERROR, "não consegui ligar o serviço: "
                    + t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    static void requestPermission() {
        try {
            if (Shizuku.pingBinder()) {
                Shizuku.requestPermission(REQUEST_CODE);
            }
        } catch (Throwable t) {
            Log.w(TAG, "requestPermission", t);
        }
    }

    private static void unbind() {
        try {
            if (appContext != null) {
                Shizuku.unbindUserService(userServiceArgs(appContext),
                        connection, true);
            }
        } catch (Throwable ignored) {}
        service = null;
    }

    static boolean isShizukuInstalled(Context c) {
        try {
            c.getPackageManager().getPackageInfo(SHIZUKU_PACKAGE, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------ comandos

    /** IDs iguais aos do GamepadView do Luar. */
    static synchronized void button(int controlId, boolean down) {
        IShizukuGamepad svc = service;
        if (svc == null) return;
        try {
            switch (controlId) {
                case 8: hatY = down ? -1f : 0f; break;   // D-pad cima
                case 9: hatY = down ? 1f : 0f; break;    // D-pad baixo
                case 10: hatX = down ? -1f : 0f; break;  // D-pad esquerda
                case 11: hatX = down ? 1f : 0f; break;   // D-pad direita
                case 6: l2 = down ? 1f : 0f; break;      // L2 analógico
                case 7: r2 = down ? 1f : 0f; break;      // R2 analógico
                default: break;
            }
            int keyCode = keyCodeOf(controlId);
            if (keyCode != 0) svc.key(keyCode, down);
            svc.axes(lx, ly, rx, ry, hatX, hatY, l2, r2);
        } catch (Throwable t) {
            onServiceError(t);
        }
    }

    /** stickId: 20 = esquerdo, 21 = direito (IDs do Luar). */
    static synchronized void stick(int stickId, float x, float y) {
        IShizukuGamepad svc = service;
        if (svc == null) return;
        if (stickId == 20) {
            lx = x;
            ly = y;
        } else if (stickId == 21) {
            rx = x;
            ry = y;
        } else {
            return;
        }
        try {
            svc.axes(lx, ly, rx, ry, hatX, hatY, l2, r2);
        } catch (Throwable t) {
            onServiceError(t);
        }
    }

    static synchronized void releaseAll() {
        lx = ly = rx = ry = hatX = hatY = l2 = r2 = 0f;
        IShizukuGamepad svc = service;
        if (svc == null) return;
        try {
            svc.releaseAll();
        } catch (Throwable ignored) {}
    }

    private static void onServiceError(Throwable t) {
        Log.w(TAG, "comando de gamepad falhou", t);
        service = null;
        setState(State.NOT_RUNNING,
                "o serviço do Shizuku não respondeu (reative o Shizuku)");
    }

    private static int keyCodeOf(int controlId) {
        switch (controlId) {
            case 0: return android.view.KeyEvent.KEYCODE_BUTTON_A;
            case 1: return android.view.KeyEvent.KEYCODE_BUTTON_B;
            case 2: return android.view.KeyEvent.KEYCODE_BUTTON_X;
            case 3: return android.view.KeyEvent.KEYCODE_BUTTON_Y;
            case 4: return android.view.KeyEvent.KEYCODE_BUTTON_L1;
            case 5: return android.view.KeyEvent.KEYCODE_BUTTON_R1;
            case 6: return android.view.KeyEvent.KEYCODE_BUTTON_L2;
            case 7: return android.view.KeyEvent.KEYCODE_BUTTON_R2;
            case 8: return android.view.KeyEvent.KEYCODE_DPAD_UP;
            case 9: return android.view.KeyEvent.KEYCODE_DPAD_DOWN;
            case 10: return android.view.KeyEvent.KEYCODE_DPAD_LEFT;
            case 11: return android.view.KeyEvent.KEYCODE_DPAD_RIGHT;
            case 12: return android.view.KeyEvent.KEYCODE_BUTTON_START;
            case 13: return android.view.KeyEvent.KEYCODE_BUTTON_SELECT;
            default: return 0;
        }
    }
}

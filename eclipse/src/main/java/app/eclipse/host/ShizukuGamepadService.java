package app.eclipse.host;

import android.content.Context;
import android.os.IBinder;
import android.os.Process;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.io.File;
import java.lang.reflect.Method;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Roda no processo shell via Shizuku (uid 2000, ADB sem root).
 *
 * Injeta eventos de gamepad de verdade pelo IInputManager do sistema:
 * KeyEvent com SOURCE_GAMEPAD (botões A/B/X/Y, L1/R1/L2/R2, D-pad,
 * Start/Select) e MotionEvent com SOURCE_JOYSTICK (analógicos,
 * hat do D-pad e gatilhos analógicos). Os jogos que suportam controle
 * recebem como se fosse um gamepad físico — sem posicionar botão
 * sobre a tela (modo toque) e sem Bluetooth por perto (modo HID).
 *
 * Limite honesto: não é um InputDevice registrado no sistema (isso
 * exigiria /dev/uinput, que o shell não acessa — ver diag()); é
 * injeção de eventos com origem de gamepad. A imensa maioria dos
 * jogos/emuladores responde; algum que exija um dispositivo listado
 * pode não enxergar.
 */
public class ShizukuGamepadService extends IShizukuGamepad.Stub {

    private static final int INJECT_ASYNC = 0; // INJECT_INPUT_EVENT_MODE_ASYNC

    private Object inputManager;
    private Method injectMethod;
    private String injectError = "";

    private volatile float lx, ly, rx, ry, hatX, hatY, l2, r2;
    private volatile long lastAxesMs;
    private ScheduledExecutorService heartbeat;

    public ShizukuGamepadService() {
        initInputManager();
        startHeartbeat();
    }

    // O Shizuku pode instanciar com Context.
    public ShizukuGamepadService(Context context) {
        initInputManager();
        startHeartbeat();
    }

    private void initInputManager() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) sm
                    .getMethod("getService", String.class)
                    .invoke(null, "input");
            Class<?> stub = Class.forName(
                    "android.hardware.input.IInputManager$Stub");
            inputManager = stub.getMethod("asInterface", IBinder.class)
                    .invoke(null, binder);
            injectMethod = inputManager.getClass().getMethod(
                    "injectInputEvent", InputEvent.class, int.class);
        } catch (Throwable t) {
            injectError = t.getClass().getSimpleName() + ": "
                    + t.getMessage();
        }
    }

    private boolean inject(InputEvent event) {
        if (inputManager == null || injectMethod == null) return false;
        try {
            Object ok = injectMethod.invoke(inputManager, event, INJECT_ASYNC);
            return Boolean.TRUE.equals(ok);
        } catch (Throwable t) {
            injectError = t.getClass().getSimpleName() + ": "
                    + t.getMessage();
            return false;
        }
    }

    @Override
    public void destroy() {
        exit();
    }

    @Override
    public void exit() {
        releaseAll();
        if (heartbeat != null) heartbeat.shutdownNow();
        System.exit(0);
    }

    @Override
    public String diag() {
        StringBuilder sb = new StringBuilder();
        sb.append("uid ").append(Process.myUid());
        sb.append(injectMethod != null
                ? " · injeção de eventos disponível"
                : " · injeção indisponível (" + injectError + ")");
        // /dev/uinput criaria um gamepad registrado de verdade, mas o
        // shell normalmente não tem acesso (root:input). Confere aqui
        // para o diagnóstico mostrar a verdade no aparelho do usuário.
        File uinput = new File("/dev/uinput");
        sb.append(" · /dev/uinput ")
                .append(!uinput.exists() ? "não existe"
                        : uinput.canWrite() ? "gravável"
                        : "sem acesso para o shell");
        return sb.toString();
    }

    @Override
    public void key(int keyCode, boolean down) {
        long now = SystemClock.uptimeMillis();
        KeyEvent event = new KeyEvent(now, now,
                down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP,
                keyCode, 0, 0, -1, 0, 0,
                InputDevice.SOURCE_GAMEPAD);
        inject(event);
    }

    @Override
    public synchronized void axes(float lx, float ly, float rx, float ry,
                                  float hatX, float hatY,
                                  float l2, float r2) {
        this.lx = clamp(lx);
        this.ly = clamp(ly);
        this.rx = clamp(rx);
        this.ry = clamp(ry);
        this.hatX = clamp(hatX);
        this.hatY = clamp(hatY);
        this.l2 = Math.max(0f, Math.min(1f, l2));
        this.r2 = Math.max(0f, Math.min(1f, r2));
        lastAxesMs = System.currentTimeMillis();
        injectAxes();
    }

    @Override
    public synchronized void releaseAll() {
        lx = ly = rx = ry = hatX = hatY = l2 = r2 = 0f;
        injectAxes();
    }

    private static float clamp(float v) {
        return Math.max(-1f, Math.min(1f, v));
    }

    private boolean axesNeutral() {
        return lx == 0 && ly == 0 && rx == 0 && ry == 0
                && hatX == 0 && hatY == 0 && l2 == 0 && r2 == 0;
    }

    /**
     * Enquanto um analógico estiver fora do centro, repete o evento a
     * cada 50 ms: jogos que amostram o eixo por quadro continuam
     * recebendo o valor mesmo sem o dedo se mexer no Luar. Se o Luar
     * sumir (sem axes novos por 2 s), volta ao centro sozinho para o
     * personagem não ficar andando para sempre.
     */
    private void startHeartbeat() {
        heartbeat = Executors.newSingleThreadScheduledExecutor();
        heartbeat.scheduleWithFixedDelay(() -> {
            try {
                synchronized (ShizukuGamepadService.this) {
                    if (axesNeutral()) return;
                    if (System.currentTimeMillis() - lastAxesMs > 2_000) {
                        lx = ly = rx = ry = hatX = hatY = l2 = r2 = 0f;
                    }
                    injectAxes();
                }
            } catch (Throwable ignored) {}
        }, 50, 50, TimeUnit.MILLISECONDS);
    }

    private void injectAxes() {
        long now = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties[] props =
                {new MotionEvent.PointerProperties()};
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_UNKNOWN;
        MotionEvent.PointerCoords[] coords =
                {new MotionEvent.PointerCoords()};
        coords[0].setAxisValue(MotionEvent.AXIS_X, lx);
        coords[0].setAxisValue(MotionEvent.AXIS_Y, ly);
        coords[0].setAxisValue(MotionEvent.AXIS_Z, rx);
        coords[0].setAxisValue(MotionEvent.AXIS_RZ, ry);
        coords[0].setAxisValue(MotionEvent.AXIS_HAT_X, hatX);
        coords[0].setAxisValue(MotionEvent.AXIS_HAT_Y, hatY);
        coords[0].setAxisValue(MotionEvent.AXIS_LTRIGGER, l2);
        coords[0].setAxisValue(MotionEvent.AXIS_RTRIGGER, r2);
        coords[0].setAxisValue(MotionEvent.AXIS_BRAKE, l2);
        coords[0].setAxisValue(MotionEvent.AXIS_GAS, r2);
        MotionEvent event = MotionEvent.obtain(now, now,
                MotionEvent.ACTION_MOVE, 1, props, coords,
                0, 0, 1f, 1f, -1, 0,
                InputDevice.SOURCE_JOYSTICK, 0);
        inject(event);
        event.recycle();
    }
}

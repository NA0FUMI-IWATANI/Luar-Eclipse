package app.luar.controle;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothHidDeviceAppQosSettings;
import android.bluetooth.BluetoothHidDeviceAppSdpSettings;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;

/**
 * Gamepad Bluetooth HID: o aparelho do Luar se apresenta como um
 * controle de verdade (perfil HID, subclasse gamepad) para o host.
 * Os jogos no Eclipse que suportam gamepad reconhecem como controle
 * físico (InputDevice SOURCE_GAMEPAD) — é o equivalente Android do
 * "XInput" que o Naofumi pediu. Sem root: BluetoothHidDevice é API
 * pública desde o Android 9.
 *
 * Limites honestos:
 * - Precisa parear pelo Bluetooth do host uma vez (o Luar fica
 *   visível e o Eclipse pareia com ele, como com um controle comum).
 * - Alguns aparelhos/fabricantes desativam o perfil HID de
 *   dispositivo; nesses, o registro falha e o modo toque continua.
 * - Botões vão como HID 1..10 (A/B/X/Y/L1/R1/L2/R2/Select/Start):
 *   jogos/emuladores que mapeiam controle genérico funcionam; quem só
 *   aceita controle "de marca" pode mostrar botões numerados.
 * - Vídeo continua pelo Wi-Fi/WebRTC; só o controle vai por Bluetooth
 *   (latência típica de controle sem fio, menor que a do toque injetado).
 */
public class BtGamepad {

    private static final String TAG = "BtGamepad";
    private static final int REPORT_ID = 1;

    public interface Listener {
        /** registered: app HID registrado; connected: host conectado. */
        void onBtStatus(boolean registered, boolean connected, String detail);
    }

    /**
     * Descritor HID de gamepad: 16 botões, hat switch (D-pad) e 4 eixos
     * de 8 bits (X/Y = analógico esquerdo, Z/Rz = direito).
     * Relatório (7 bytes): botões(2) + hat(1) + X + Y + Z + Rz.
     */
    private static final byte[] DESCRIPTOR = new byte[]{
            0x05, 0x01,        // Usage Page (Generic Desktop)
            0x09, 0x05,        // Usage (Game Pad)
            (byte) 0xA1, 0x01, // Collection (Application)
            (byte) 0x85, (byte) REPORT_ID, // Report ID (1)
            0x05, 0x09,        // Usage Page (Button)
            0x19, 0x01,        // Usage Minimum (1)
            0x29, 0x10,        // Usage Maximum (16)
            0x15, 0x00,        // Logical Minimum (0)
            0x25, 0x01,        // Logical Maximum (1)
            0x75, 0x01,        // Report Size (1)
            (byte) 0x95, 0x10, // Report Count (16)
            (byte) 0x81, 0x02, // Input (Data,Var,Abs)
            0x05, 0x01,        // Usage Page (Generic Desktop)
            0x09, 0x39,        // Usage (Hat Switch)
            0x15, 0x00,        // Logical Minimum (0)
            0x25, 0x07,        // Logical Maximum (7)
            0x35, 0x00,        // Physical Minimum (0)
            0x46, 0x3B, 0x01,  // Physical Maximum (315)
            0x65, 0x14,        // Unit (Degrees)
            0x75, 0x04,        // Report Size (4)
            (byte) 0x95, 0x01, // Report Count (1)
            (byte) 0x81, 0x42, // Input (Data,Var,Abs,Null State)
            0x65, 0x00,        // Unit (None)
            (byte) 0x95, 0x01, // Report Count (1)
            0x75, 0x04,        // Report Size (4)
            (byte) 0x81, 0x01, // Input (Const) — padding
            0x09, 0x30,        // Usage (X)
            0x09, 0x31,        // Usage (Y)
            0x09, 0x32,        // Usage (Z)
            0x09, 0x35,        // Usage (Rz)
            0x15, (byte) 0x81, // Logical Minimum (-127)
            0x25, 0x7F,        // Logical Maximum (127)
            0x75, 0x08,        // Report Size (8)
            (byte) 0x95, 0x04, // Report Count (4)
            (byte) 0x81, 0x02, // Input (Data,Var,Abs)
            (byte) 0xC0        // End Collection
    };

    private final Context context;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private BluetoothAdapter adapter;
    private BluetoothHidDevice hid;
    private BluetoothDevice hostDevice;
    private volatile boolean registered;
    private volatile boolean connected;
    private volatile boolean started;

    // Estado atual do controle.
    private int buttons;                 // bits HID 1..16
    private final Set<Integer> dpad = new HashSet<>();
    private float lx, ly, rx, ry;
    private byte[] lastReport;
    private long lastSentMs;
    private boolean flushPosted;

    public BtGamepad(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public boolean isConnected() { return connected; }
    public boolean isRegistered() { return registered; }
    public boolean isStarted() { return started; }

    /** Bluetooth existe e está ligado? (permissão é do chamador) */
    public boolean bluetoothOn() {
        try {
            BluetoothManager bm = (BluetoothManager)
                    context.getSystemService(Context.BLUETOOTH_SERVICE);
            adapter = bm != null ? bm.getAdapter() : null;
            return adapter != null && adapter.isEnabled();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Aparelhos já pareados (para reconectar sem parear de novo). */
    public List<BluetoothDevice> bondedDevices() {
        List<BluetoothDevice> out = new ArrayList<>();
        try {
            if (adapter == null) bluetoothOn();
            if (adapter != null) out.addAll(adapter.getBondedDevices());
        } catch (Throwable ignored) {}
        return out;
    }

    public void start() {
        if (started) return;
        started = true;
        try {
            if (!bluetoothOn()) {
                notifyStatus("Bluetooth desligado neste aparelho");
                return;
            }
            boolean ok = adapter.getProfileProxy(context,
                    new BluetoothProfile.ServiceListener() {
                        @Override
                        public void onServiceConnected(int profile, BluetoothProfile proxy) {
                            if (profile != BluetoothProfile.HID_DEVICE) return;
                            hid = (BluetoothHidDevice) proxy;
                            registerApp();
                        }

                        @Override
                        public void onServiceDisconnected(int profile) {
                            if (profile != BluetoothProfile.HID_DEVICE) return;
                            hid = null;
                            registered = false;
                            connected = false;
                            notifyStatus("perfil HID desconectado");
                        }
                    }, BluetoothProfile.HID_DEVICE);
            if (!ok) {
                started = false;
                notifyStatus("este aparelho não oferece o perfil HID de controle");
            }
        } catch (Throwable t) {
            started = false;
            Log.w(TAG, "start", t);
            notifyStatus("não foi possível iniciar o gamepad Bluetooth");
        }
    }

    private void registerApp() {
        try {
            BluetoothHidDeviceAppSdpSettings sdp =
                    new BluetoothHidDeviceAppSdpSettings(
                            "Luar Gamepad",
                            "Controle do Luar (BESTZONE)",
                            "BESTZONE",
                            BluetoothHidDevice.SUBCLASS2_GAMEPAD,
                            DESCRIPTOR);
            BluetoothHidDeviceAppQosSettings qos =
                    new BluetoothHidDeviceAppQosSettings(
                            BluetoothHidDeviceAppQosSettings.SERVICE_BEST_EFFORT,
                            800, 9, 0, 11250, 11250);
            boolean ok = hid.registerApp(sdp, qos, qos,
                    Executors.newSingleThreadExecutor(),
                    new BluetoothHidDevice.Callback() {
                        @Override
                        public void onAppStatusChanged(BluetoothDevice device,
                                                       boolean registeredNow) {
                            registered = registeredNow;
                            Log.i(TAG, "HID registrado=" + registeredNow);
                            notifyStatus(registeredNow
                                    ? "registrado, aguardando o host parear/conectar"
                                    : "registro HID removido");
                        }

                        @Override
                        public void onConnectionStateChanged(BluetoothDevice device,
                                                             int state) {
                            Log.i(TAG, "HID conexão=" + state);
                            if (state == BluetoothProfile.STATE_CONNECTED) {
                                hostDevice = device;
                                connected = true;
                                lastReport = null;
                                sendReportNow();
                                notifyStatus("conectado ao host");
                            } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                                connected = false;
                                hostDevice = null;
                                notifyStatus("host desconectou");
                            }
                        }

                        @Override
                        public void onGetReport(BluetoothDevice device, byte type,
                                                byte id, int bufferSize) {
                            try {
                                if (hid != null) {
                                    hid.replyReport(device, type, id, buildReport());
                                }
                            } catch (Throwable ignored) {}
                        }

                        @Override
                        public void onSetProtocol(BluetoothDevice device, byte protocol) {
                            // Report mode é o nosso; boot mode não se aplica
                            // a gamepad. Nada a fazer.
                        }

                        @Override
                        public void onVirtualCableUnplug(BluetoothDevice device) {
                            connected = false;
                            hostDevice = null;
                            notifyStatus("host removeu o controle");
                        }
                    });
            if (!ok) notifyStatus("o sistema recusou registrar o controle HID");
        } catch (Throwable t) {
            Log.w(TAG, "registerApp", t);
            notifyStatus("falha ao registrar o controle HID neste aparelho");
        }
    }

    /** Conecta num aparelho já pareado (o host, depois do 1º pareamento). */
    public void connectBonded(BluetoothDevice device) {
        try {
            if (hid != null && device != null) hid.connect(device);
        } catch (Throwable t) {
            Log.w(TAG, "connect", t);
        }
    }

    public void stop() {
        started = false;
        try {
            if (hid != null) {
                if (hostDevice != null) hid.disconnect(hostDevice);
                hid.unregisterApp();
            }
            if (adapter != null && hid != null) {
                adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid);
            }
        } catch (Throwable ignored) {}
        hid = null;
        hostDevice = null;
        registered = false;
        connected = false;
        buttons = 0;
        dpad.clear();
        lx = ly = rx = ry = 0f;
        lastReport = null;
    }

    // ------------------------------------------------------------ entrada

    /** Botão do GamepadView (A/B/X/Y/L1/R1/L2/R2/Start/Select/D-pad). */
    public synchronized void setButton(int controlId, boolean down) {
        switch (controlId) {
            case GamepadView.BTN_UP:
            case GamepadView.BTN_DOWN:
            case GamepadView.BTN_LEFT:
            case GamepadView.BTN_RIGHT:
                if (down) dpad.add(controlId); else dpad.remove(controlId);
                break;
            default:
                int bit = buttonBit(controlId);
                if (bit < 0) return;
                if (down) buttons |= (1 << bit);
                else buttons &= ~(1 << bit);
                break;
        }
        scheduleSend();
    }

    public synchronized void setStick(int controlId, float dx, float dy) {
        if (controlId == GamepadView.STICK_L) {
            lx = dx;
            ly = dy;
        } else if (controlId == GamepadView.STICK_R) {
            rx = dx;
            ry = dy;
        } else {
            return;
        }
        scheduleSend();
    }

    /** Ordem convencional: 1=A 2=B 3=X 4=Y 5=L1 6=R1 7=L2 8=R2 9=Select 10=Start. */
    private static int buttonBit(int controlId) {
        switch (controlId) {
            case GamepadView.BTN_A: return 0;
            case GamepadView.BTN_B: return 1;
            case GamepadView.BTN_X: return 2;
            case GamepadView.BTN_Y: return 3;
            case GamepadView.BTN_L1: return 4;
            case GamepadView.BTN_R1: return 5;
            case GamepadView.BTN_L2: return 6;
            case GamepadView.BTN_R2: return 7;
            case GamepadView.BTN_SELECT: return 8;
            case GamepadView.BTN_START: return 9;
            default: return -1;
        }
    }

    private int hatValue() {
        boolean up = dpad.contains(GamepadView.BTN_UP);
        boolean down = dpad.contains(GamepadView.BTN_DOWN);
        boolean left = dpad.contains(GamepadView.BTN_LEFT);
        boolean right = dpad.contains(GamepadView.BTN_RIGHT);
        if (up && right) return 1;
        if (right && down) return 3;
        if (down && left) return 5;
        if (left && up) return 7;
        if (up) return 0;
        if (right) return 2;
        if (down) return 4;
        if (left) return 6;
        return 8; // neutro (null state)
    }

    private static byte axis(float v) {
        int scaled = Math.round(Math.max(-1f, Math.min(1f, v)) * 127f);
        return (byte) scaled;
    }

    private synchronized byte[] buildReport() {
        return new byte[]{
                (byte) (buttons & 0xFF),
                (byte) ((buttons >> 8) & 0xFF),
                (byte) hatValue(),
                axis(lx), axis(ly), axis(rx), axis(ry)
        };
    }

    /** Envia no máximo a cada ~8 ms, sempre com o estado mais novo. */
    private void scheduleSend() {
        if (!connected) return;
        long now = System.currentTimeMillis();
        if (now - lastSentMs >= 8) {
            sendReportNow();
        } else if (!flushPosted) {
            flushPosted = true;
            mainHandler.postDelayed(() -> {
                flushPosted = false;
                sendReportNow();
            }, 8);
        }
    }

    private synchronized void sendReportNow() {
        if (!connected || hid == null || hostDevice == null) return;
        byte[] report = buildReport();
        if (lastReport != null
                && java.util.Arrays.equals(report, lastReport)) return;
        try {
            if (hid.sendReport(hostDevice, REPORT_ID, report)) {
                lastReport = report;
                lastSentMs = System.currentTimeMillis();
            }
        } catch (Throwable t) {
            Log.w(TAG, "sendReport", t);
        }
    }

    private void notifyStatus(String detail) {
        if (listener == null) return;
        mainHandler.post(() -> listener.onBtStatus(registered, connected, detail));
    }
}

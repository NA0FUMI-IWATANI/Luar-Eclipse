package app.eclipse.host;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.content.ComponentName;
import android.content.Context;
import android.provider.Settings;
import android.view.accessibility.AccessibilityManager;
import android.graphics.Path;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Injeta toques/gestos recebidos do Luar via dispatchGesture (sem root).
 *
 * Sem root não existe gamepad virtual de sistema no Android: cada botão
 * do Luar vira um toque injetado aqui, na posição onde o botão está
 * sobre o vídeo. Para isso se comportar como gamepad de verdade:
 *
 * - Multi-toque simultâneo real: TODOS os ponteiros ativos vão juntos
 *   em cada lote (um GestureDescription com vários strokes, cada um
 *   continuado via continueStroke). Segurar o analógico e apertar A ao
 *   mesmo tempo mantém os dois toques pressionados, sem um cancelar o
 *   outro.
 * - Segmentos curtos (12 ms) encadeados pelo callback: o toque fica
 *   pressionado e acompanha o dedo/analógico com o menor atraso que a
 *   API de acessibilidade permite.
 * - Duração mínima de pressão (~70 ms): toque rápido demais pode cair
 *   entre dois frames do jogo e não registrar; aqui o up espera o
 *   mínimo antes de soltar.
 * - Moves velhos não ressuscitam toque: cada comando tem sequência;
 *   move de ponteiro desconhecido (chegou depois do up, pelo canal
 *   rápido sem retransmissão) é ignorado, nunca repressiona.
 * - Falha de dispatch não mata o toque segurado: se dispatchGesture
 *   recusar ou o sistema cancelar, o lote é tentado de novo em seguida
 *   (antes, o toque morria e só voltava no próximo comando — botão
 *   segurado sem movimento ficava morto para sempre).
 * - Contadores (recebidos/injetados/cancelados) para o diagnóstico: o
 *   print mostra se o comando chega e se injeta.
 */
public class ControlAccessibilityService extends AccessibilityService {

    private static volatile ControlAccessibilityService instance;

    public static ControlAccessibilityService get() {
        return instance;
    }

    /** Instância viva e conectada: é isto que injeta os toques. */
    public static boolean isLive() {
        return instance != null;
    }

    /** Compatibilidade: "habilitada" para injetar = instância viva. */
    public static boolean isEnabled() {
        return instance != null;
    }

    /**
     * Estado real em três casos. O falso aviso relatado era o do meio:
     * a acessibilidade aparece LIGADA nas configurações, mas a
     * instância do serviço não está conectada (acontece ao atualizar
     * o APK: o Android derruba o serviço e nem sempre religa sozinho;
     * desligar e religar uma vez resolve). Detectar só pela instância
     * fazia o Luar dizer "ative a acessibilidade" para quem já tinha
     * ativado; detectar só pelas configurações esconderia o problema.
     */
    public enum State { LIVE, ENABLED_NOT_CONNECTED, DISABLED }

    public static State state(Context context) {
        if (instance != null) return State.LIVE;
        return isEnabledInSettings(context)
                ? State.ENABLED_NOT_CONNECTED : State.DISABLED;
    }

    /** Ligada nas configurações do Android (mesmo sem instância viva)? */
    public static boolean isEnabledInSettings(Context context) {
        if (context == null) return false;
        String pkg = context.getPackageName();
        String cls = ControlAccessibilityService.class.getName();
        try {
            AccessibilityManager am = (AccessibilityManager)
                    context.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am != null) {
                for (AccessibilityServiceInfo info :
                        am.getEnabledAccessibilityServiceList(
                                AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
                    if (info.getResolveInfo() != null
                            && info.getResolveInfo().serviceInfo != null
                            && pkg.equals(info.getResolveInfo().serviceInfo.packageName)
                            && cls.equals(info.getResolveInfo().serviceInfo.name)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        try {
            String enabled = Settings.Secure.getString(
                    context.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled != null) {
                ComponentName mine = new ComponentName(pkg, cls);
                for (String part : enabled.split(":")) {
                    ComponentName cn = ComponentName.unflattenFromString(part);
                    if (cn != null && mine.equals(cn)) return true;
                    // Forma curta "pacote/.Classe" também aparece.
                    if (part.equals(pkg + "/." + cls.substring(pkg.length() + 1))
                            || part.equals(pkg + "/" + cls)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** Avisado quando o serviço conecta/desconecta (HostService usa
     *  para atualizar o Luar na hora, sem esperar o próximo ciclo). */
    private static volatile Runnable stateListener;

    public static void setStateListener(Runnable listener) {
        stateListener = listener;
    }

    private static void notifyStateChanged() {
        Runnable l = stateListener;
        if (l != null) {
            try { l.run(); } catch (Throwable ignored) {}
        }
    }

    // Contadores de diagnóstico (sobrevivem à troca de sessão).
    private static final AtomicLong received = new AtomicLong();
    private static final AtomicLong injectedBatches = new AtomicLong();
    private static final AtomicLong cancelled = new AtomicLong();
    private static final AtomicLong dispatchFailed = new AtomicLong();
    private static final AtomicLong ignored = new AtomicLong();

    public static long receivedCount() { return received.get(); }
    public static long injectedCount() { return injectedBatches.get(); }
    public static long cancelledCount() { return cancelled.get(); }
    public static long failedCount() { return dispatchFailed.get(); }
    public static long ignoredCount() { return ignored.get(); }

    private static final long SEGMENT_MS = 12;
    private static final long MIN_PRESS_MS = 70;
    private static final long TAP_MS = 45;
    private static final int MAX_POINTERS = 10;

    private static final class Pointer {
        float nx, ny;          // posição atual normalizada 0..1
        float lastNx, lastNy;  // última posição despachada
        boolean ended;
        long downAtMs;
        GestureDescription.StrokeDescription stroke;
    }

    private final Map<Integer, Pointer> pointers = new HashMap<>();
    /** Maior sequência já vista por ponteiro: descarta move atrasado. */
    private final Map<Integer, Long> lastSeq = new HashMap<>();
    private HandlerThread thread;
    private Handler handler;
    private boolean dispatching; // só na thread de gestos
    private final AtomicBoolean pumpPosted = new AtomicBoolean();

    // Métricas da tela em cache: getRealMetrics() é IPC e era chamado a
    // cada comando (até 120/s com analógico) na thread de gestos,
    // atrasando a injeção. Atualiza no máximo 2x/s (rotação inclusa).
    private int dispW = 1, dispH = 1;
    private long metricsAtMs;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        thread = new HandlerThread("eclipse-gesture");
        thread.start();
        handler = new Handler(thread.getLooper());
        notifyStateChanged();
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        notifyStateChanged();
        super.onDestroy();
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        if (instance == this) instance = null;
        if (thread != null) thread.quitSafely();
        notifyStateChanged();
        return super.onUnbind(intent);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Não precisamos de eventos; só gestos e ações globais.
    }

    @Override
    public void onInterrupt() {
    }

    public int activePointers() {
        synchronized (pointers) {
            return pointers.size();
        }
    }

    /** action: "down" | "move" | "up"; x/y normalizados 0..1 sobre a tela. */
    public void injectTouch(int id, String action, float nx, float ny) {
        injectTouch(id, action, nx, ny, 0);
    }

    /**
     * Como acima, com número de sequência do Luar (crescente na sessão).
     * Move com sequência velha (canal rápido sem retransmissão pode
     * entregar fora de ordem) é descartado em vez de voltar o toque
     * para uma posição antiga ou repressionar após o up.
     */
    public void injectTouch(int id, String action, float nx, float ny, long seq) {
        received.incrementAndGet();
        long now = SystemClock.elapsedRealtime();
        synchronized (pointers) {
            Pointer p = pointers.get(id);
            switch (action) {
                case "down": {
                    if (seq > 0) lastSeq.put(id, seq);
                    if (p != null && !p.ended) {
                        // Down duplicado do mesmo ponteiro: só reposiciona,
                        // sem soltar e repressionar (o jogo veria um up).
                        p.nx = clamp01(nx);
                        p.ny = clamp01(ny);
                    } else if (p == null && pointers.size() >= MAX_POINTERS) {
                        ignored.incrementAndGet();
                        return;
                    } else {
                        p = new Pointer();
                        p.nx = p.lastNx = clamp01(nx);
                        p.ny = p.lastNy = clamp01(ny);
                        p.downAtMs = now;
                        pointers.put(id, p);
                    }
                    break;
                }
                case "move": {
                    if (p == null || p.ended) {
                        // Move sem down (atrasado, depois do up, ou serviço
                        // reiniciou no meio): ignorar. Antes isto criava
                        // um toque novo que ficava pressionado sozinho.
                        ignored.incrementAndGet();
                        return;
                    }
                    if (seq > 0) {
                        Long seen = lastSeq.get(id);
                        if (seen != null && seq <= seen) {
                            ignored.incrementAndGet();
                            return;
                        }
                        lastSeq.put(id, seq);
                    }
                    p.nx = clamp01(nx);
                    p.ny = clamp01(ny);
                    break;
                }
                case "up": {
                    if (seq > 0) lastSeq.put(id, seq);
                    if (p == null) {
                        ignored.incrementAndGet();
                        return;
                    }
                    p.nx = clamp01(nx);
                    p.ny = clamp01(ny);
                    p.ended = true;
                    break;
                }
                default:
                    ignored.incrementAndGet();
                    return;
            }
        }
        postPump();
    }

    public void releaseAll() {
        synchronized (pointers) {
            for (Pointer p : pointers.values()) {
                p.ended = true;
                p.downAtMs = 0; // solta já, sem esperar a duração mínima
            }
            lastSeq.clear();
        }
        postPump();
    }

    public boolean global(String action) {
        switch (action) {
            case "back": return performGlobalAction(GLOBAL_ACTION_BACK);
            case "home": return performGlobalAction(GLOBAL_ACTION_HOME);
            case "recents": return performGlobalAction(GLOBAL_ACTION_RECENTS);
            case "notifications": return performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
            default: return false;
        }
    }

    /** Agenda um lote na thread de gestos (no máximo um agendado). */
    private void postPump() {
        Handler h = handler;
        if (h == null) return;
        if (pumpPosted.compareAndSet(false, true)) {
            h.post(() -> {
                pumpPosted.set(false);
                dispatchBatch();
            });
        }
    }

    private void postPumpDelayed(long delayMs) {
        Handler h = handler;
        if (h == null) return;
        h.postDelayed(this::dispatchBatch, delayMs);
    }

    private void refreshMetricsIfStale(long now) {
        if (now - metricsAtMs < 500 && dispW > 1) return;
        metricsAtMs = now;
        try {
            DisplayMetrics dm = new DisplayMetrics();
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (wm != null) wm.getDefaultDisplay().getRealMetrics(dm);
            if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                dispW = dm.widthPixels;
                dispH = dm.heightPixels;
            }
        } catch (Throwable ignoredErr) {}
    }

    /** Só na thread de gestos. */
    private void dispatchBatch() {
        if (dispatching) return;
        long now = SystemClock.elapsedRealtime();
        refreshMetricsIfStale(now);
        GestureDescription.Builder builder = new GestureDescription.Builder();
        boolean any = false;
        synchronized (pointers) {
            Iterator<Map.Entry<Integer, Pointer>> it = pointers.entrySet().iterator();
            while (it.hasNext()) {
                Pointer p = it.next().getValue();
                long heldMs = now - p.downAtMs;
                // Up só sai depois da duração mínima de pressão, para o
                // jogo registrar mesmo em toque bem rápido.
                boolean endNow = p.ended
                        && (p.stroke == null || heldMs >= MIN_PRESS_MS);
                float x0 = p.lastNx * (dispW - 1);
                float y0 = p.lastNy * (dispH - 1);
                float x1 = p.nx * (dispW - 1);
                float y1 = p.ny * (dispH - 1);
                Path path = new Path();
                path.moveTo(x0, y0);
                // Segmento mínimo para o sistema registrar o ponto.
                path.lineTo(x1 == x0 ? x1 + 0.1f : x1,
                            y1 == y0 ? y1 + 0.1f : y1);
                long duration = endNow && p.stroke == null ? TAP_MS : SEGMENT_MS;
                GestureDescription.StrokeDescription next;
                if (p.stroke == null) {
                    next = new GestureDescription.StrokeDescription(
                            path, 0, duration, !endNow);
                } else {
                    next = p.stroke.continueStroke(path, 0, duration, !endNow);
                }
                builder.addStroke(next);
                p.stroke = next;
                p.lastNx = p.nx;
                p.lastNy = p.ny;
                any = true;
                if (endNow) it.remove();
            }
        }
        if (!any) return;
        dispatching = true;
        boolean ok;
        try {
            ok = dispatchGesture(builder.build(), new GestureResultCallback() {
                @Override
                public void onCompleted(GestureDescription gestureDescription) {
                    injectedBatches.incrementAndGet();
                    dispatching = false;
                    // Continua enquanto houver ponteiro pressionado:
                    // é isto que mantém analógico/botão segurados.
                    synchronized (pointers) {
                        if (!pointers.isEmpty()) dispatchBatch();
                    }
                }

                @Override
                public void onCancelled(GestureDescription gestureDescription) {
                    cancelled.incrementAndGet();
                    dispatching = false;
                    synchronized (pointers) {
                        // Traço cancelado pelo sistema (ex.: toque físico
                        // na tela do host): recomeça os ponteiros vivos,
                        // com uma pausa curta para não girar em falso.
                        for (Pointer p : pointers.values()) p.stroke = null;
                        if (!pointers.isEmpty()) postPumpDelayed(25);
                    }
                }
            }, handler);
        } catch (Throwable t) {
            ok = false;
        }
        if (!ok) {
            // dispatchGesture recusou (serviço ainda subindo, sistema
            // ocupado): tenta de novo em seguida. Antes o toque segurado
            // morria aqui e nunca voltava sem um novo comando.
            dispatchFailed.incrementAndGet();
            dispatching = false;
            synchronized (pointers) {
                for (Pointer p : pointers.values()) p.stroke = null;
                if (!pointers.isEmpty()) postPumpDelayed(30);
            }
        }
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }
}

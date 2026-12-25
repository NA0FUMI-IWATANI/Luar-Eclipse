package app.eclipse.host;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.media.projection.MediaProjection;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;

import org.json.JSONObject;
import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RTCStats;
import org.webrtc.RTCStatsReport;
import org.webrtc.RtpCapabilities;
import org.webrtc.RtpParameters;
import org.webrtc.RtpReceiver;
import org.webrtc.RtpSender;
import org.webrtc.RtpTransceiver;
import org.webrtc.ScreenCapturerAndroid;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Eclipse (host): serviço em primeiro plano que captura a tela
 * (MediaProjection), transmite via WebRTC e injeta comandos do Luar.
 * Sinalização local em TCP com JSON por linha (porta 8790) + anúncio mDNS.
 * Um cliente por vez; pareamento por PIN de 4 dígitos (opcional: o
 * usuário pode desligar a exigência de PIN na tela inicial).
 * Mensagem "probe" identifica o Eclipse (nome + exige PIN?) sem parear —
 * é o que a varredura de sub-rede do Luar usa quando o mDNS não responde.
 *
 * Modo de espera (iniciar com o sistema): o serviço pode subir sem
 * captura autorizada — anuncia na rede, abre a sinalização e fica
 * aguardando. A captura (MediaProjection) exige aceite do usuário a
 * cada sessão e o token não sobrevive ao reboot, então o vídeo só
 * começa depois que o usuário aceita o pedido de captura no host
 * (notificação ou quando o Luar conecta com o PIN).
 */
public class HostService extends Service {

    private static final String TAG = "EclipseHost";
    static final int PORT = 8790;
    static final String SERVICE_TYPE = "_eclipse._tcp";
    static final String CHANNEL_ID = "eclipse";
    private static final String CHANNEL_ALERT_ID = "eclipse-alert";
    private static final String ACTION_STOP = "app.eclipse.host.STOP";
    static final String ACTION_STANDBY = "app.eclipse.host.STANDBY";
    static final String ACTION_CAPTURE = "app.eclipse.host.CAPTURE";
    /** Reanuncia o mDNS (ex.: PIN ligado/desligado) e atualiza a notificação. */
    static final String ACTION_REFRESH = "app.eclipse.host.REFRESH";
    private static final int NOTIF_ID = 42;
    private static final int NOTIF_ALERT_ID = 44;

    /** STOPPED: parado. STANDBY: no ar sem captura autorizada.
     *  WAITING: captura autorizada, aguardando o Luar. CONNECTED: transmitindo. */
    public enum State { STOPPED, STANDBY, WAITING, CONNECTED }

    public interface Listener {
        void onState(State state, String detail);
    }

    private static volatile State state = State.STOPPED;
    private static volatile String pin = "";
    private static volatile String clientName = "";
    /** Luar pareado aguardando o aceite da captura no host. A tela
     *  inicial do Eclipse usa isto para mostrar o botão grande
     *  "Autorizar captura agora" (não depender só da notificação). */
    private static volatile boolean clientWaiting;
    private static Listener listener;

    public static State getState() { return state; }
    public static String getPin() { return pin; }
    public static String getClientName() { return clientName; }
    public static boolean isClientWaiting() { return clientWaiting; }

    /** Último marco da conexão, para diagnóstico visível na tela
     *  inicial (print do usuário mostra onde parou). */
    private static volatile String diag = "—";
    private static volatile Context lastContext;
    private static volatile String audioStatus = "";
    // Contadores ICE para o diagnóstico: o print mostra se o problema é
    // troca de candidatos (env/rec zerados) ou roteamento (trocou, mas
    // o ICE não fecha).
    private static volatile int iceLocalSent;
    private static volatile int iceRemoteReceived;
    private static volatile int iceRemoteApplied;
    private static volatile int iceRewritten;
    /** Estado ICE persistente no diagnóstico (o marco "resposta
     *  aplicada" escondia se estava em checking/failed). */
    private static volatile String iceStateStr = "—";
    /** Candidatos host 100.x (TUN do Tailscale) enviados/recebidos e
     *  descartados pelo filtro do modo Tailscale: o print mostra se o
     *  candidato da TUN existe — sem ele o ICE não fecha de fora. */
    private static volatile int iceLocalTailscale;
    private static volatile int iceRemoteTailscale;
    /** Filtrados no ANÚNCIO (candidatos locais fora da TUN) x filtrados
     *  na RECEPÇÃO (candidatos do Luar fora da TUN): o rótulo único
     *  "descartados" misturava os dois e o print de 24/12 23:15
     *  (env 2 rec 0 descartados 2) parecia descarte do parceiro,
     *  quando era filtro local — do Luar não chegou NADA. */
    private static volatile int iceDroppedLocal;
    private static volatile int iceDroppedRemote;
    private static volatile String iceGatheringStr = "—";
    /** Versão do Luar (vem no hello): prova no print se o outro
     *  aparelho está atualizado. Vazia = Luar antigo, sem o campo. */
    private static volatile String peerVersion = "";
    private static volatile boolean iceFallbackLocal;
    private static volatile boolean iceFallbackRemote;
    /** Relay UDP da TUN (candidato sintético host100) quando o WebRTC
     *  não coleta a TUN neste aparelho — ver TunUdpRelay. */
    private static final TunUdpRelay tunRelay = new TunUdpRelay();
    private static volatile boolean iceRelayActive;
    /** Anúncio garantido no modo Tailscale (print de 24/12 23:50:
     *  rec 0 — nenhum candidato do Luar chegou). Espelho do Luar:
     *  ensureAnnounced() no poll de estatísticas, relay assim que há
     *  molde, re-anúncio do sintético a cada 8s, retidos como último
     *  recurso, contadores só com envio confirmado, dedupe na
     *  recepção e candidato tardio aceito em qualquer momento. */
    private static volatile int iceLocalRelay;
    private static volatile int iceReannounced;
    private static volatile int iceSendFailures;
    private static volatile int iceRemoteDup;
    private static volatile long lastRemoteCandidateMs;
    private static volatile long lastAnnounceMs;
    private static volatile long lastAnnounceAttemptMs;
    private static volatile long roundStartMs;
    private static volatile boolean bufferedFlushed;
    private static volatile String relayAnnouncedCandidate;
    private static volatile IceCandidate relayAnnouncedMolde;
    private static volatile String tunIpSource = "—";
    private static volatile String relayFailReason = "";
    private static volatile long lastLateRestartMs;
    private final Set<String> seenRemoteCandidates = new HashSet<>();
    /** Último candidato host local coletado (qualquer interface):
     *  dele saem endereço:porta do socket ICE real para o relay e o
     *  molde (ufrag/prioridade) do candidato sintético. */
    private volatile IceCandidate lastLocalCandidate;
    /** Estatísticas do vídeo enviado (fps/bitrate/limitação), para o
     *  print mostrar se o gargalo é rede, CPU do encoder ou nenhum. */
    private static volatile String videoStats = "";
    public static String getDiag() {
        String d = diag;
        if (iceLocalSent > 0 || iceRemoteReceived > 0
                || iceDroppedLocal > 0 || iceDroppedRemote > 0) {
            d += " · Eclipse v" + ownVersion(lastContext)
                    + (peerVersion.isEmpty()
                            ? " · Luar sem versão (app antigo? atualize o Luar)"
                            : " · Luar v" + peerVersion)
                    + " · cand env " + iceLocalSent
                    + " rec " + iceRemoteReceived
                    + " aplic " + iceRemoteApplied
                    + (iceRewritten > 0 ? " (.local→IP " + iceRewritten + ")" : "")
                    + " · ICE " + iceStateStr
                    + " · coleta " + iceGatheringStr
                    + " · host100 env " + iceLocalTailscale
                    + " rec " + iceRemoteTailscale
                    + (iceDroppedLocal > 0
                            ? " · filtrados no anúncio " + iceDroppedLocal : "")
                    + (iceDroppedRemote > 0
                            ? " · filtrados do Luar " + iceDroppedRemote : "")
                    + (iceFallbackLocal
                            ? " · ⚠️ fallback: anunciei candidatos fora da TUN"
                                    + " (WebRTC não coletou host100 aqui)"
                            : "")
                    + (iceFallbackRemote
                            ? " · ⚠️ fallback: apliquei candidatos do Luar"
                                    + " fora da TUN (nenhum host100 dele)"
                            : "")
                    + " · env por tipo host100 " + iceLocalTailscale
                    + " (relay " + iceLocalRelay + ") outros "
                    + Math.max(0, iceLocalSent - iceLocalTailscale)
                    + " · rec host100 " + iceRemoteTailscale
                    + " outros "
                    + Math.max(0, iceRemoteReceived
                            - iceRemoteTailscale - iceRemoteDup)
                    + (iceRemoteDup > 0 ? " dup " + iceRemoteDup : "")
                    + (lastRemoteCandidateMs > 0
                            ? " · último cand do Luar há "
                                    + ((System.currentTimeMillis()
                                            - lastRemoteCandidateMs)
                                            / 1000) + "s"
                            : " · nenhum cand do Luar ainda")
                    + (iceSendFailures > 0
                            ? " · ⚠️ falhas de envio " + iceSendFailures
                            : "")
                    + (iceReannounced > 0
                            ? " · re-anúncios " + iceReannounced : "")
                    + " · TUN via " + tunIpSource
                    + " · VPN visível "
                    + (lastContext != null
                            && TunUdpRelay.findVpnNetwork(lastContext)
                                    != null ? "✓" : "—")
                    + (iceRelayActive
                            ? " · relay TUN ✓ porta " + tunRelay.port()
                                    + " modo " + tunRelay.mode
                                    + " pacotes ↓" + tunRelay.fromPeer
                                    + " ↑" + tunRelay.fromLocal
                            : !relayFailReason.isEmpty()
                                    ? " · relay TUN — ("
                                            + relayFailReason + ")"
                                    : "");
        }
        if (!captureInfo.isEmpty()) d += " · captura " + captureInfo;
        if (!videoStats.isEmpty()) d += " · " + videoStats;
        // Contadores de comandos: o print mostra se o toque do Luar
        // chega (rec), se injeta (inj) e se a acessibilidade está de pé.
        long rec = ControlAccessibilityService.receivedCount();
        if (rec > 0 || cmdDroppedNoSvc > 0) {
            d += " · comandos rec " + rec
                    + " inj " + ControlAccessibilityService.injectedCount()
                    + " canc " + ControlAccessibilityService.cancelledCount();
        }
        if (!ControlAccessibilityService.isLive()) {
            d += ControlAccessibilityService.isEnabledInSettings(lastContext)
                    ? " · ⚠️ acessibilidade ligada nas configurações, mas o "
                            + "serviço não conectou (desligue e religue uma vez)"
                    : " · ⚠️ acessibilidade desligada (controles não injetam)";
        }
        if (!audioStatus.isEmpty() && !"off".equals(audioStatus)) {
            d += " · som " + audioStatus;
        }
        return d;
    }
    public static void setListener(Listener l) { listener = l; }

    private Intent projectionData;
    private volatile boolean captureReady;
    private volatile boolean pendingClient;
    /** Geração do alerta de captura: invalida repetições agendadas
     *  quando o Luar desconecta ou a captura é autorizada. */
    private volatile int promptGeneration;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    /** Atalho escolhido no Luar antes da captura ser autorizada:
     *  abre assim que o aceite chegar (attachCapture). */
    private volatile String pendingLaunchPkg;
    private volatile String pendingLaunchName;
    private int qualityCap = 1600;
    private int fpsCap = 60;
    private int bitrateMode = 0; // 0 auto | 1 baixo | 2 médio | 3 alto | 4 máximo (15 Mbps)
    private volatile boolean audioWanted = true;
    private AudioCapture audioCapture;
    private RtpSender videoSender;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.MulticastLock multicastLock;
    private WifiManager.WifiLock wifiLock;
    private ConnectivityManager.NetworkCallback networkCallback;
    private long lastBytesSent;
    private long lastStatsMs;
    // Guarda de latência do vídeo: o toque chega instantâneo, então
    // atraso de segundos é fila no pipeline de vídeo (pacer/encoder).
    // Se a fila crescer, baixa bitrate/fps/resolução automaticamente
    // em vez de acumular backlog; recupera quando folgar.
    private volatile int latencyGuardLevel;
    private double lastPacketSendDelay;
    private long lastPacketsSent;
    private double lastEncodeTime;
    private long lastFramesEncoded;
    private long lastGuardChangeMs;
    private int guardCalmPolls;
    private int guardOverloadPolls;
    private volatile String guardReason = "";
    private volatile String limitationReason = "none";
    private volatile String pacerInfo = "";
    /** Últimas medições de encode/fila (ms), para o Luar estimar o
     *  input lag total no overlay. -1 = ainda sem medição. */
    private volatile double lastEncodeMs = -1;
    private volatile double lastPacerMs = -1;
    private int[] lastAppliedProfile;

    private EglBase eglBase;
    private PeerConnectionFactory factory;
    private ScreenCapturerAndroid capturer;
    /** Formato atual da captura; acompanha a rotação do host. */
    private volatile int captureW, captureH;
    private static volatile String captureInfo = "";
    private DisplayManager.DisplayListener displayListener;
    private SurfaceTextureHelper surfaceHelper;
    private VideoSource videoSource;
    /**
     * Sessão de captura viva e reutilizável: autorizou uma vez, o
     * mesmo VirtualDisplay serve os próximos clientes enquanto o
     * serviço estiver no ar — sem novo aceite a cada reconexão.
     * (Android 14+: o token é de uso único para CRIAR a projeção;
     * manter a projeção criada viva é o caminho legítimo.)
     */
    private volatile boolean captureRunning;
    /** Último cliente que saiu (para reconhecer a reconexão). */
    private volatile String lastClientIp;
    private volatile long lastClientGoneMs;
    private PeerConnection peerConnection;
    private DataChannel dataChannel;
    /** Canal rápido (sem ordem, sem retransmissão) só para os moves do
     *  analógico/toque: move perdido é substituído pelo próximo em
     *  ~16 ms; o que não pode é ele atrasar down/up no canal confiável
     *  (head-of-line blocking fazia o gamepad parecer travado). */
    private DataChannel fastChannel;
    private static volatile long cmdDroppedNoSvc;
    private volatile long lastNoSvcDiagMs;
    private volatile boolean remoteDescriptionSet;
    private final List<IceCandidate> pendingIce = new ArrayList<>();
    /** Candidatos fora da TUN retidos pelo filtro do modo Tailscale.
     *  O filtro é preferência, não parede: se nenhum host100 aparecer,
     *  os retidos são anunciados/aplicados mesmo assim (fallback) —
     *  nunca pior que não filtrar, e o diagnóstico marca o fallback. */
    private final List<IceCandidate> bufferedLocalIce = new ArrayList<>();
    private final List<IceCandidate> bufferedRemoteIce = new ArrayList<>();
    private volatile int iceSession;
    private volatile boolean remoteFlushScheduled;

    private ServerSocket serverSocket;
    private Thread serverThread;
    private volatile boolean running;
    private Socket clientSocket;
    private BufferedWriter clientOut;
    /** IP do Luar na sinalização: é o endereço real dele na rede.
     *  Serve para reescrever candidatos ICE mascarados via mDNS
     *  (endereço "xxxx.local"), que o outro lado nem sempre resolve. */
    private volatile String clientIp;

    private NsdManager nsdManager;
    private NsdManager.RegistrationListener nsdListener;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        lastContext = getApplicationContext();
        // Acessibilidade ligou/desligou: avisa o Luar na hora (o aviso
        // falso persistia porque o estado só ia no ciclo de estatísticas
        // e sem distinguir "ligada mas não conectada").
        ControlAccessibilityService.setStateListener(() -> {
            sendHostStatus();
            sendSignalingHostStatus();
            Listener l = listener;
            if (l != null) l.onState(state, diag);
        });
        // Gamepad via Shizuku ligou/desligou: avisa o Luar na hora para
        // ele trocar entre toques e eventos de gamepad de verdade.
        ShizukuPad.setListener((padState, padDetail) -> {
            sendHostStatus();
            sendSignalingHostStatus();
            Listener l = listener;
            if (l != null) l.onState(state, diag);
        });
        ShizukuPad.refresh(this);
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            stopEverything();
            return START_NOT_STICKY;
        }
        if (running) {
            // Já no ar (ex.: modo de espera pós-boot): o aceite da captura
            // chega por aqui e promove o serviço para transmissão.
            if (ACTION_CAPTURE.equals(action) && intent != null) {
                Intent data = intent.getParcelableExtra("projectionData");
                qualityCap = intent.getIntExtra("qualityCap", qualityCap);
                if (data != null) attachCapture(data);
            } else if (ACTION_REFRESH.equals(action)) {
                // PIN ligado/desligado: o anúncio mDNS carrega esse
                // atributo, então reanuncia e atualiza a notificação.
                registerNsd();
                updateNotification();
            }
            return START_STICKY;
        }
        if (intent == null) {
            // Reinício pelo sistema sem intent: só volta se o usuário
            // pediu início com o sistema; e volta em modo de espera,
            // porque a captura precisa de novo aceite.
            if (!Prefs.startWithSystem(this)) {
                stopSelf();
                return START_NOT_STICKY;
            }
            action = ACTION_STANDBY;
        }
        projectionData = intent != null ? intent.getParcelableExtra("projectionData") : null;
        qualityCap = intent != null
                ? intent.getIntExtra("qualityCap", Prefs.qualityCap(this))
                : Prefs.qualityCap(this);
        pin = String.format("%04d", new SecureRandom().nextInt(10000));
        running = true;

        acquireLocks();
        initWebRtcFactory();
        if (projectionData != null) {
            createCapturer(projectionData);
            captureReady = true;
        }
        startForegroundForState();
        registerNsd();
        watchNetworkChanges();
        startSignalingServer();
        setState(captureReady ? State.WAITING : State.STANDBY,
                captureReady ? "Aguardando o Luar conectar"
                        : "Pronto — aguardando autorização de captura");
        updateNotification();
        return START_STICKY;
    }

    /**
     * Recebe o aceite de captura com o serviço já no ar (modo de espera):
     * promove o serviço em primeiro plano para mediaProjection, prepara
     * o capturador e, se um Luar já estiver pareado aguardando, começa
     * a transmissão na hora.
     */
    private synchronized void attachCapture(Intent data) {
        if (captureReady) return;
        clientWaiting = false;
        promptGeneration++;
        cancelCaptureAlert();
        try {
            projectionData = data;
            createCapturer(data);
            captureReady = true;
            // Promove o FGS para mediaProjection ANTES de qualquer
            // getMediaProjection (que só acontece no startCapture).
            startForegroundForState();
        } catch (Throwable t) {
            // Nunca derrubar o serviço nem deixar o Luar esperando sem
            // resposta: registra no diagnóstico e avisa o Luar.
            Log.e(TAG, "attachCapture", t);
            captureReady = false;
            setDiag("erro ao autorizar captura: " + t.getClass().getSimpleName());
            setState(State.STANDBY, "Erro ao iniciar a captura — tente de novo");
            try {
                send(new JSONObject().put("t", "error").put("message",
                        "Eclipse não conseguiu iniciar a captura ("
                                + t.getClass().getSimpleName() + "). Tente de novo."));
            } catch (Throwable ignored) {}
            updateNotification();
            return;
        }
        setDiag("captura autorizada");
        setState(State.WAITING, "Aguardando o Luar conectar");
        updateNotification();
        if (pendingClient) {
            // Avisa o Luar na hora: ele sai do "autorize a captura"
            // mesmo se a oferta demorar/falhar depois.
            try {
                send(new JSONObject().put("t", "capture-authorized"));
            } catch (Throwable ignored) {}
        }
        if (pendingLaunchPkg != null) {
            // O Luar já escolheu um atalho na grade: abre o jogo agora,
            // com a captura autorizada, para o vídeo mostrar ele abrindo.
            String pkg = pendingLaunchPkg;
            String name = pendingLaunchName;
            pendingLaunchPkg = null;
            pendingLaunchName = null;
            String error = Shortcuts.launch(this, pkg);
            replyLaunch(name, error);
        }
        if (pendingClient) {
            pendingClient = false;
            startPeerConnection();
        }
    }

    /** Resposta ao comando "launch" do Luar (grade de atalhos). */
    private void replyLaunch(String name, String error) {
        try {
            if (error == null) {
                send(new JSONObject().put("t", "launch-ok")
                        .put("name", name != null ? name : ""));
            } else {
                send(new JSONObject().put("t", "launch-error")
                        .put("name", name != null ? name : "")
                        .put("message", error));
            }
        } catch (Throwable ignored) {}
    }

    /**
     * Comando "abrir atalho" vindo do Luar. Só abre o que está
     * cadastrado nos atalhos do Eclipse. Com a captura autorizada,
     * abre na hora e o vídeo mostra o jogo abrindo; em modo de espera,
     * guarda o pedido e dispara a autorização de captura — o jogo
     * abre assim que o usuário aceitar (attachCapture).
     */
    private void handleLaunch(String pkg) {
        String name = pkg;
        for (Shortcuts.Item item : Shortcuts.load(this)) {
            if (item.pkg.equals(pkg)) { name = item.name; break; }
        }
        if (!Shortcuts.contains(this, pkg)) {
            replyLaunch(name, "Este atalho não está cadastrado no Eclipse.");
            return;
        }
        if (captureReady) {
            replyLaunch(name, Shortcuts.launch(this, pkg));
        } else {
            pendingLaunchPkg = pkg;
            pendingLaunchName = name;
            pendingClient = true;
            clientWaiting = true;
            try {
                send(new JSONObject().put("t", "need-capture"));
            } catch (Throwable ignored) {}
            setState(State.STANDBY, "Luar aguardando — autorize a captura");
            promptCaptureAuthorization();
            replyLaunch(name, null);
        }
    }

    // ------------------------------------------------------------------ setup

    private void ensureChannels() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(new NotificationChannel(
                    CHANNEL_ID, "Transmissão Eclipse", NotificationManager.IMPORTANCE_LOW));
        }
        if (nm.getNotificationChannel(CHANNEL_ALERT_ID) == null) {
            NotificationChannel alert = new NotificationChannel(
                    CHANNEL_ALERT_ID, "Pedido de captura Eclipse",
                    NotificationManager.IMPORTANCE_HIGH);
            alert.setDescription("Avisa quando o Luar conecta e a captura "
                    + "de tela precisa da sua autorização.");
            nm.createNotificationChannel(alert);
        }
    }

    private PendingIntent openAppIntent(boolean requestCapture, int requestCode) {
        Intent open = new Intent(this, MainActivity.class)
                .putExtra(MainActivity.EXTRA_REQUEST_CAPTURE, requestCapture)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, requestCode, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification buildNotification() {
        Intent stopIntent = new Intent(this, HostService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setOngoing(true);
        boolean requirePin = Prefs.requirePin(this);
        if (captureReady) {
            builder.setContentTitle(state == State.CONNECTED
                            ? "Eclipse transmitindo para " + clientName
                            : "Eclipse transmitindo")
                    .setContentText(requirePin
                            ? "PIN de pareamento: " + pin
                            : "Sem PIN — conexão direta na rede local")
                    .setContentIntent(openAppIntent(false, 2));
        } else {
            // Modo de espera: toque abre o Eclipse já pedindo a captura.
            builder.setContentTitle(clientWaiting
                            ? "Eclipse — o Luar está aguardando!"
                            : "Eclipse pronto")
                    .setContentText(clientWaiting
                            ? "Toque para autorizar a captura e transmitir"
                            : (requirePin ? "PIN " + pin + " · " : "Sem PIN · ")
                                    + "Toque para autorizar a captura")
                    .setContentIntent(openAppIntent(true, 3))
                    .addAction(new Notification.Action.Builder(
                            null, "Autorizar captura", openAppIntent(true, 4)).build());
        }
        builder.addAction(new Notification.Action.Builder(null, "Parar", stopPi).build());
        return builder.build();
    }

    /**
     * Sobe/atualiza o serviço em primeiro plano com o tipo certo:
     * mediaProjection só depois do aceite da captura (exigência do
     * Android 14+); antes disso, specialUse (modo de espera, inclusive
     * a partir do BOOT_COMPLETED).
     */
    private void startForegroundForState() {
        ensureChannels();
        Notification notification = buildNotification();
        if (Build.VERSION.SDK_INT >= 34) {
            int type = captureReady
                    ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    : ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
            startForeground(NOTIF_ID, notification, type);
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIF_ID, notification);
        }
    }

    private void updateNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && running) {
            try {
                nm.notify(NOTIF_ID, buildNotification());
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * O Luar conectou com o PIN mas a captura ainda não foi autorizada
     * (ex.: aparelho acabou de ligar): chama o usuário no host com uma
     * notificação de alta prioridade / tela cheia que abre o pedido de
     * captura. Sem root não há como aceitar pelo usuário.
     */
    private void promptCaptureAuthorization() {
        promptCaptureAuthorization(0);
    }

    private void promptCaptureAuthorization(int repeat) {
        ensureChannels();
        updateNotification();
        PendingIntent pi = openAppIntent(true, 5);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ALERT_ID)
                .setContentTitle("O Luar quer conectar")
                .setContentText("Toque para autorizar a captura de tela e começar a transmitir.")
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setContentIntent(pi)
                .setCategory(Notification.CATEGORY_CALL)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setAutoCancel(true);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        boolean fullScreenAllowed = Build.VERSION.SDK_INT < 34
                || (nm != null && nm.canUseFullScreenIntent());
        if (fullScreenAllowed) {
            builder.setFullScreenIntent(pi, true);
        }
        if (nm != null) {
            try {
                nm.notify(NOTIF_ALERT_ID, builder.build());
            } catch (Exception e) {
                Log.w(TAG, "prompt de captura", e);
            }
        }
        // Se ninguém autorizar, repete o alerta algumas vezes (a
        // notificação pode ter sido silenciada/bloqueada pelo sistema;
        // a tela inicial do Eclipse também mostra o botão grande).
        if (repeat < 3) {
            final int generation = promptGeneration;
            mainHandler.postDelayed(() -> {
                if (running && clientWaiting && !captureReady
                        && generation == promptGeneration) {
                    promptCaptureAuthorization(repeat + 1);
                }
            }, 20_000);
        }
    }

    private void cancelCaptureAlert() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            try { nm.cancel(NOTIF_ALERT_ID); } catch (Exception ignored) {}
        }
    }

    /** Atualiza o diagnóstico visível e avisa a tela inicial. */
    private void setDiag(String message) {
        diag = message;
        Log.i(TAG, "diag: " + message);
        Listener l = listener;
        if (l != null) l.onState(state, message);
    }

    private void acquireLocks() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "eclipse:host");
            wakeLock.acquire();
        }
        WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (wifi != null) {
            // Sem MulticastLock o Android filtra o mDNS e o Luar não
            // acha o Eclipse na descoberta automática.
            multicastLock = wifi.createMulticastLock("eclipse-nsd");
            multicastLock.setReferenceCounted(false);
            multicastLock.acquire();
            try {
                // Wi-Fi de baixa latência: sem isto a economia de energia
                // do rádio adiciona jitter e o vídeo engasga.
                wifiLock = wifi.createWifiLock(
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "eclipse:host");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            } catch (Throwable t) {
                Log.w(TAG, "wifi lock", t);
            }
        }
    }

    // initialize() carrega a lib nativa: uma vez por processo, mesmo que o
    // serviço pare e volte (ex.: início com o sistema + parada manual).
    private static boolean webRtcInitialized;

    private void initWebRtcFactory() {
        synchronized (HostService.class) {
            if (!webRtcInitialized) {
                PeerConnectionFactory.initialize(
                        PeerConnectionFactory.InitializationOptions
                                .builder(getApplicationContext())
                                // O monitor de rede do WebRTC só lista
                                // redes com NET_CAPABILITY_INTERNET (cache
                                // filtrado pelo NetworkRequest); a VPN do
                                // Tailscale sem exit node não tem essa
                                // capability, então a TUN (100.x) ficava
                                // fora e nenhum candidato host 100.x era
                                // coletado — sinalização ok, ICE preso.
                                // Sem o cache, ele enumera TODAS as redes.
                                // Latência: pacing_factor 4 (padrão 2,5)
                                // esvazia a fila do pacer mais rápido —
                                // o quadro sai em rajada curta em vez de
                                // pingar na rede, cortando a espera na
                                // fila de envio. O teto do buffer de
                                // jitter fica no Luar (receptor), via
                                // WebRTC-ForcePlayoutDelay.
                                // Ordem importa: pares nome/valor por
                                // "/"; getAllNetworksFromCache é busca
                                // por substring e entra como último par.
                                .setFieldTrials(
                                        "WebRTC-Video-Pacing/"
                                                + "pacing_factor:4/"
                                                + "getAllNetworksFromCache:false/")
                                .createInitializationOptions());
                webRtcInitialized = true;
            }
        }
        eglBase = EglBase.create();
        // Encoder por hardware (MediaCodec). H.264 High Profile
        // DESLIGADO: força o Constrained Baseline — sem B-frames,
        // decodifica mais leve no Luar e engasga menos em jogo.
        // NÃO ignorar interfaces VPN: o Tailscale mora numa TUN
        // (100.64.0.0/10) e é por ela que o Luar conecta de fora de
        // casa. Ignorar só o loopback garante candidato host da TUN.
        PeerConnectionFactory.Options options =
                new PeerConnectionFactory.Options();
        options.networkIgnoreMask =
                PeerConnectionFactory.Options.ADAPTER_TYPE_LOOPBACK;
        factory = PeerConnectionFactory.builder()
                .setOptions(options)
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(
                        eglBase.getEglBaseContext(), true, false))
                .createPeerConnectionFactory();
        surfaceHelper = SurfaceTextureHelper.create("EclipseCapture", eglBase.getEglBaseContext());
    }

    private void createCapturer(Intent data) {
        if (capturer != null) {
            try { capturer.stopCapture(); } catch (Exception ignored) {}
            capturer.dispose();
            capturer = null;
        }
        captureRunning = false;
        capturer = new ScreenCapturerAndroid(data, new MediaProjection.Callback() {
            @Override
            public void onStop() {
                Log.i(TAG, "MediaProjection encerrada pelo sistema");
                onProjectionStopped();
            }
        });
    }

    /**
     * O sistema encerrou a captura (ex.: usuário tocou em parar na
     * notificação do Android). Se o início com o sistema está ligado,
     * volta ao modo de espera aguardando nova autorização; senão, para.
     */
    private void onProjectionStopped() {
        captureReady = false;
        captureRunning = false;
        projectionData = null;
        closePeerConnection(false);
        if (running && Prefs.startWithSystem(this)) {
            startForegroundForState();
            setState(State.STANDBY, "Pronto — aguardando autorização de captura");
            updateNotification();
        } else {
            stopEverything();
        }
    }

    /**
     * Anúncio mDNS/NSD para o Luar achar o Eclipse sozinho. Carrega o
     * atributo "pin" (1 = exige PIN, 0 = conexão direta) para o Luar
     * saber se pede o PIN ou conecta direto. Reanuncia ao mudar de
     * rede/IP, ao ligar/desligar o PIN e periodicamente (o NSD do
     * Android às vezes perde o anúncio em silêncio).
     */
    private synchronized void registerNsd() {
        if (nsdManager == null) {
            nsdManager = (NsdManager) getSystemService(NSD_SERVICE);
        }
        if (nsdManager == null) return;
        if (nsdListener != null) {
            try { nsdManager.unregisterService(nsdListener); } catch (Exception ignored) {}
            nsdListener = null;
        }
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName("Eclipse " + Build.MODEL);
        info.setServiceType(SERVICE_TYPE);
        info.setPort(PORT);
        try {
            info.setAttribute("pin", Prefs.requirePin(this) ? "1" : "0");
            info.setAttribute("model", Build.MODEL);
        } catch (Throwable ignored) {}
        nsdListener = new NsdManager.RegistrationListener() {
            @Override public void onServiceRegistered(NsdServiceInfo i) {
                Log.i(TAG, "mDNS anunciado: " + i.getServiceName());
            }
            @Override public void onRegistrationFailed(NsdServiceInfo i, int e) {
                Log.w(TAG, "mDNS falhou: " + e);
                // Tenta de novo em seguida: sem anúncio, o Luar só acha
                // o Eclipse pela varredura de sub-rede ou IP manual.
                mainHandler.postDelayed(() -> {
                    if (running) registerNsd();
                }, 5_000);
            }
            @Override public void onServiceUnregistered(NsdServiceInfo i) {}
            @Override public void onUnregistrationFailed(NsdServiceInfo i, int e) {}
        };
        try {
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, nsdListener);
        } catch (Exception e) {
            Log.w(TAG, "registerService", e);
        }
        // Reanúncio periódico de segurança.
        mainHandler.removeCallbacks(nsdReannounce);
        mainHandler.postDelayed(nsdReannounce, 180_000);
    }

    private final Runnable nsdReannounce = () -> {
        if (running) registerNsd();
    };

    /** Mudou de Wi-Fi/IP: reanuncia o mDNS com o endereço novo. */
    private void watchNetworkChanges() {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    getSystemService(CONNECTIVITY_SERVICE);
            if (cm == null || networkCallback != null) return;
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    reannounceSoon();
                }
                @Override public void onCapabilitiesChanged(Network network,
                        NetworkCapabilities caps) {
                    reannounceSoon();
                }
                @Override public void onLinkPropertiesChanged(Network network,
                        android.net.LinkProperties props) {
                    reannounceSoon();
                }
            };
            cm.registerNetworkCallback(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build(), networkCallback);
        } catch (Throwable t) {
            Log.w(TAG, "network callback", t);
        }
    }

    private void reannounceSoon() {
        // Pequeno atraso e debounce: a troca de rede gera vários eventos.
        mainHandler.removeCallbacks(nsdReannounce);
        mainHandler.postDelayed(nsdReannounce, 2_000);
    }

    // ------------------------------------------------------------- sinalização

    private void startSignalingServer() {
        serverThread = new Thread(() -> {
            try {
                // 0.0.0.0 explícito: escuta em TODAS as interfaces —
                // Wi-Fi, cabo USB e a TUN do Tailscale (100.x), para o
                // Luar conectar de fora de casa pelo IP do Tailscale.
                serverSocket = new ServerSocket();
                serverSocket.setReuseAddress(true);
                serverSocket.bind(new InetSocketAddress("0.0.0.0", PORT));
                while (running) {
                    Socket socket = serverSocket.accept();
                    // Uma thread por conexão: "probe" (descoberta) e
                    // tentativas recusadas não podem travar nem derrubar
                    // o Luar que já está conectado.
                    new Thread(() -> handleClient(socket),
                            "eclipse-client").start();
                }
            } catch (Exception e) {
                if (running) Log.w(TAG, "servidor de sinalização", e);
            }
        }, "eclipse-signaling");
        serverThread.start();
    }

    private static void writeLine(BufferedWriter out, JSONObject msg) {
        try {
            out.write(msg.toString());
            out.write("\n");
            out.flush();
        } catch (Exception ignored) {}
    }

    private void handleClient(Socket socket) {
        boolean paired = false;
        try {
            socket.setTcpNoDelay(true);
            // Até parear (ou responder um probe) há prazo: conexão
            // pendurada não segura thread para sempre.
            socket.setSoTimeout(15_000);
            BufferedReader in = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.UTF_8));
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(
                    socket.getOutputStream(), StandardCharsets.UTF_8));
            String line;
            while (running && (line = in.readLine()) != null) {
                JSONObject msg = new JSONObject(line);
                String type = msg.optString("t");
                if (!paired) {
                    if ("probe".equals(type)) {
                        // Descoberta (varredura de sub-rede do Luar):
                        // identifica o Eclipse sem parear e sem tocar
                        // numa sessão que já esteja acontecendo.
                        writeLine(out, new JSONObject()
                                .put("t", "eclipse")
                                .put("name", "Eclipse " + Build.MODEL)
                                .put("pin", Prefs.requirePin(this))
                                .put("busy", clientSocket != null));
                        return;
                    }
                    if ("hello".equals(type)) {
                        boolean requirePin = Prefs.requirePin(this);
                        String offeredPin = msg.optString("pin");
                        if (requirePin && !pin.equals(offeredPin)) {
                            // Motivo separado: sem PIN o Luar pede o PIN
                            // e tenta de novo; PIN errado ele avisa.
                            writeLine(out, new JSONObject()
                                    .put("t", "hello-denied")
                                    .put("reason", offeredPin.isEmpty()
                                            ? "pin-required" : "pin-wrong"));
                            return;
                        }
                        // Configurações escolhidas no Luar (resolução/
                        // fps/bitrate/som) valem já nesta sessão.
                        JSONObject helloSettings = msg.optJSONObject("settings");
                        if (helloSettings != null) {
                            applySettings(helloSettings, false);
                        }
                        paired = true;
                        socket.setSoTimeout(0);
                        boolean reconnected = lastClientIp != null
                                && lastClientIp.equals(socket.getInetAddress()
                                        != null ? socket.getInetAddress()
                                                .getHostAddress() : null)
                                && System.currentTimeMillis()
                                        - lastClientGoneMs < 10 * 60_000;
                        synchronized (this) {
                            // Novo pareamento assume a sessão (um
                            // cliente por vez, como antes).
                            closeClient();
                            clientSocket = socket;
                            clientOut = out;
                            clientIp = socket.getInetAddress() != null
                                    ? socket.getInetAddress().getHostAddress()
                                    : null;
                            clientName = msg.optString("name", "Luar");
                            peerVersion = msg.optString("v", "");
                        }
                        iceLocalSent = 0;
                        iceRemoteReceived = 0;
                        iceRemoteApplied = 0;
                        iceRewritten = 0;
                        iceStateStr = "—";
                        iceLocalTailscale = 0;
                        iceRemoteTailscale = 0;
                        iceDroppedLocal = 0;
                        iceDroppedRemote = 0;
                        iceGatheringStr = "—";
                        iceFallbackLocal = false;
                        iceFallbackRemote = false;
                        iceRelayActive = false;
                        tunRelay.stop();
                        lastLocalCandidate = null;
                        iceLocalRelay = 0;
                        iceReannounced = 0;
                        iceSendFailures = 0;
                        iceRemoteDup = 0;
                        lastRemoteCandidateMs = 0;
                        lastAnnounceMs = 0;
                        lastAnnounceAttemptMs = 0;
                        roundStartMs = 0;
                        bufferedFlushed = false;
                        relayAnnouncedCandidate = null;
                        relayAnnouncedMolde = null;
                        relayFailReason = "";
                        synchronized (seenRemoteCandidates) {
                            seenRemoteCandidates.clear();
                        }
                        iceSession++;
                        remoteFlushScheduled = false;
                        synchronized (bufferedLocalIce) {
                            bufferedLocalIce.clear();
                        }
                        synchronized (bufferedRemoteIce) {
                            bufferedRemoteIce.clear();
                        }
                        DisplayMetrics dm = realMetrics();
                        // Atalhos estilo Sunshine vão junto do hello-ok
                        // (nome + pacote + ícone PNG 96×96 em base64):
                        // o Luar monta a grade estilo Moonlight. Lista
                        // vazia = Luar vai direto para a transmissão.
                        send(new JSONObject()
                                .put("t", "hello-ok")
                                .put("v", ownVersion(this))
                                .put("name", Build.MODEL)
                                .put("w", dm.widthPixels)
                                .put("h", dm.heightPixels)
                                .put("shortcuts", Shortcuts.clientJson(this))
                                .put("acc", ControlAccessibilityService.isLive())
                                .put("accSettings",
                                        ControlAccessibilityService
                                                .isEnabledInSettings(this))
                                .put("pad", ShizukuPad.isReady())
                                .put("audio", audioStatus));
                        // Origem da conexão no diagnóstico: mostra se
                        // veio pela rede local ou pelo Tailscale.
                        String via = isTailscaleIp(clientIp)
                                ? " via 🌐 Tailscale (" + clientIp + ")"
                                : " via rede local (" + clientIp + ")";
                        if (captureReady) {
                            setDiag(reconnected
                                    ? "Luar reconectou ✓" + via
                                            + " (captura mantida, "
                                            + "sem novo aceite)"
                                    : "Luar pareado" + via
                                            + ", captura já autorizada");
                            if (reconnected) {
                                setState(State.WAITING,
                                        "Luar reconectou ✓ — retomando…");
                            }
                            startPeerConnection();
                        } else {
                            // Modo de espera (ex.: pós-boot): segura o Luar
                            // conectado e pede a captura no host. O Luar
                            // aguarda "capture-authorized" + oferta.
                            pendingClient = true;
                            clientWaiting = true;
                            setDiag("Luar pareado" + via
                                    + ", aguardando autorização de captura");
                            send(new JSONObject().put("t", "need-capture"));
                            setState(State.STANDBY,
                                    "Luar aguardando — autorize a captura");
                            promptCaptureAuthorization();
                        }
                    } else {
                        writeLine(out, new JSONObject()
                                .put("t", "hello-denied")
                                .put("reason", "protocol"));
                        return;
                    }
                    continue;
                }
                switch (type) {
                    case "launch":
                        handleLaunch(msg.optString("pkg"));
                        break;
                    case "settings":
                        applySettings(msg, true);
                        break;
                    case "answer":
                        if (peerConnection != null) {
                            setDiag("resposta do Luar recebida, aplicando…");
                            peerConnection.setRemoteDescription(new SdpObserver() {
                                @Override public void onCreateSuccess(SessionDescription s) {}
                                @Override public void onSetSuccess() {
                                    remoteDescriptionSet = true;
                                    synchronized (pendingIce) {
                                        for (IceCandidate c : pendingIce) {
                                            if (peerConnection != null) {
                                                peerConnection.addIceCandidate(c);
                                                iceRemoteApplied++;
                                            }
                                        }
                                        pendingIce.clear();
                                    }
                                    setDiag("resposta aplicada, aguardando ICE");
                                }
                                @Override public void onCreateFailure(String error) {}
                                @Override public void onSetFailure(String error) {
                                    Log.e(TAG, "setRemoteDescription(answer): " + error);
                                    setDiag("erro ao aplicar resposta: " + error);
                                    try {
                                        send(new JSONObject().put("t", "error")
                                                .put("message", "Eclipse não conseguiu "
                                                        + "fechar a negociação do vídeo."));
                                    } catch (Throwable ignored) {}
                                }
                            }, new SessionDescription(SessionDescription.Type.ANSWER,
                                    msg.getString("sdp")));
                        }
                        break;
                    case "ice":
                    case "tun-candidate":
                        // tun-candidate é o sintético do relay do
                        // Luar por mensagem própria (além do trickle):
                        // se um caminho falhar, o outro entrega.
                        // Dedupe pelo texto; aceito em qualquer
                        // momento da sessão, inclusive tardio.
                        handleRemoteCandidate(msg);
                        break;
                    case "ice-restart":
                        // Luar pediu nova tentativa: o ICE não fechou.
                        // Nova oferta com IceRestart (novos ufrag/candidatos).
                        if (peerConnection != null && captureReady) {
                            setDiag("Luar pediu ICE restart, nova oferta…");
                            resetIceRound();
                            createAndSendOffer(true);
                        }
                        break;
                    case "bye":
                        return;
                    default:
                        break;
                }
            }
        } catch (Exception e) {
            Log.i(TAG, "cliente desconectou: " + e.getMessage());
        } finally {
            if (!paired || socket != clientSocket) {
                // Probe, tentativa recusada ou sessão substituída por
                // outro pareamento: fecha só este socket.
                try { socket.close(); } catch (Exception ignored) {}
                return;
            }
            boolean wasStreaming = peerConnection != null;
            lastClientIp = clientIp;
            lastClientGoneMs = System.currentTimeMillis();
            pendingClient = false;
            clientWaiting = false;
            promptGeneration++;
            cancelCaptureAlert();
            pendingLaunchPkg = null;
            pendingLaunchName = null;
            videoStats = "";
            closePeerConnection();
            closeClient();
            if (running) {
                // A sessão de captura autorizada continua viva: o
                // próximo Luar reconecta SEM novo aceite, enquanto
                // o Eclipse estiver no ar. Novo aceite só após
                // parar a transmissão, reiniciar o aparelho ou o
                // sistema encerrar a projeção.
                setState(captureReady ? State.WAITING : State.STANDBY,
                        captureReady
                                ? "Captura autorizada — aguardando o Luar "
                                        + "(reconecta sem novo aceite)"
                                : "Pronto — aguardando autorização de captura");
                if (wasStreaming && captureReady) {
                    setDiag("cliente saiu; captura mantida para reconexão");
                }
                updateNotification();
            }
        }
    }

    /** Envia pela sinalização; devolve false se não havia cliente
     *  ou a escrita falhou (antes era silencioso e o contador de
     *  anúncio subia mesmo sem nada chegar ao Luar). */
    private synchronized boolean send(JSONObject msg) {
        try {
            if (clientOut == null) {
                iceSendFailures++;
                return false;
            }
            clientOut.write(msg.toString());
            clientOut.write("\n");
            clientOut.flush();
            return true;
        } catch (Exception e) {
            iceSendFailures++;
            Log.w(TAG, "send", e);
            return false;
        }
    }

    /** Zera os contadores/estado da rodada ICE (ICE restart): sem
     *  isso, iceLocalTailscale>0 da rodada anterior bloqueava o
     *  anúncio do relay na nova rodada. */
    private void resetIceRound() {
        remoteDescriptionSet = false;
        synchronized (pendingIce) { pendingIce.clear(); }
        synchronized (bufferedLocalIce) { bufferedLocalIce.clear(); }
        synchronized (bufferedRemoteIce) { bufferedRemoteIce.clear(); }
        remoteFlushScheduled = false;
        iceLocalSent = 0;
        iceRemoteReceived = 0;
        iceRemoteApplied = 0;
        iceLocalTailscale = 0;
        iceRemoteTailscale = 0;
        iceDroppedLocal = 0;
        iceDroppedRemote = 0;
        iceLocalRelay = 0;
        iceRemoteDup = 0;
        iceFallbackLocal = false;
        iceFallbackRemote = false;
        bufferedFlushed = false;
        relayAnnouncedCandidate = null;
        relayAnnouncedMolde = null;
        lastLocalCandidate = null;
        synchronized (seenRemoteCandidates) {
            seenRemoteCandidates.clear();
        }
    }

    /** Candidato remoto (trickle "ice" ou sintético
     *  "tun-candidate"): dedupe, contadores por tipo, aplicação em
     *  qualquer momento; se o ICE já falhou e chega candidato novo,
     *  pede uma nova rodada (throttle de 10s). */
    private void handleRemoteCandidate(JSONObject msg) throws Exception {
        iceRemoteReceived++;
        lastRemoteCandidateMs = System.currentTimeMillis();
        String candSdp = rewriteLocalCandidate(
                msg.getString("candidate"), clientIp);
        synchronized (seenRemoteCandidates) {
            if (!seenRemoteCandidates.add(candSdp)) {
                iceRemoteDup++;
                return;
            }
        }
        if (isTailscaleIp(clientIp)) {
            if (isTailscaleHostCandidate(candSdp)) {
                iceRemoteTailscale++;
            } else {
                iceDroppedRemote++;
                synchronized (bufferedRemoteIce) {
                    bufferedRemoteIce.add(new IceCandidate(
                            msg.getString("sdpMid"),
                            msg.getInt("sdpMLineIndex"),
                            candSdp));
                }
                scheduleRemoteIceFlush();
                maybeRestartForLateCandidate();
                return;
            }
        }
        IceCandidate candidate = new IceCandidate(
                msg.getString("sdpMid"),
                msg.getInt("sdpMLineIndex"),
                candSdp);
        if (peerConnection == null || !remoteDescriptionSet) {
            synchronized (pendingIce) {
                pendingIce.add(candidate);
            }
        } else {
            peerConnection.addIceCandidate(candidate);
            iceRemoteApplied++;
        }
        maybeRestartForLateCandidate();
    }

    private void maybeRestartForLateCandidate() {
        long now = System.currentTimeMillis();
        if ("failed".equals(iceStateStr) && peerConnection != null
                && captureReady && now - lastLateRestartMs > 10_000) {
            lastLateRestartMs = now;
            setDiag("candidato tardio após ICE failed — nova oferta…");
            resetIceRound();
            createAndSendOffer(true);
        }
    }

    private void closeClient() {
        try { if (clientSocket != null) clientSocket.close(); } catch (Exception ignored) {}
        clientSocket = null;
        clientOut = null;
        clientName = "";
    }

    // ----------------------------------------------------------------- WebRTC

    private void startPeerConnection() {
        try {
            setDiag("iniciando captura e negociação WebRTC…");
            startPeerConnectionLocked();
        } catch (Throwable t) {
            Log.e(TAG, "startPeerConnection", t);
            setDiag("erro ao iniciar vídeo: " + t.getClass().getSimpleName()
                    + (t.getMessage() != null ? " " + t.getMessage() : ""));
            try {
                send(new JSONObject().put("t", "error")
                        .put("message", "Eclipse não conseguiu iniciar o vídeo."));
            } catch (Throwable ignored) {}
            closePeerConnection();
        }
    }

    private void startPeerConnectionLocked() {
        closePeerConnection();
        // Rede local: candidatos host bastam. Um STUN público entra só
        // como reserva (candidato srflx) para redes que isolam os
        // aparelhos entre si; a coleta é trickle, então STUN lento ou
        // sem internet não trava os candidatos locais.
        // Sessão nova começa sem punição da anterior: a guarda só
        // volta a agir com sobrecarga sustentada nesta conexão.
        latencyGuardLevel = 0;
        guardCalmPolls = 0;
        guardOverloadPolls = 0;
        guardReason = "";
        lastPacketsSent = 0;
        lastFramesEncoded = 0;
        lastAppliedProfile = null;
        boolean viaTailscale = isTailscaleIp(clientIp);
        // Via Tailscale o caminho é um só: UDP direto entre os 100.x
        // pela TUN. STUN (srflx atrás de CGNAT) e candidatos TCP só
        // poluem a lista de pares; fora, eles continuam como reserva.
        PeerConnection.RTCConfiguration config =
                new PeerConnection.RTCConfiguration(viaTailscale
                        ? new ArrayList<>()
                        : Arrays.asList(
                                PeerConnection.IceServer
                                        .builder("stun:stun.l.google.com:19302")
                                        .createIceServer()));
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        config.iceTransportsType = PeerConnection.IceTransportsType.ALL;
        config.candidateNetworkPolicy =
                PeerConnection.CandidateNetworkPolicy.ALL;
        if (viaTailscale) {
            config.tcpCandidatePolicy =
                    PeerConnection.TcpCandidatePolicy.DISABLED;
            config.networkPreference = PeerConnection.AdapterType.VPN;
        }
        // Marca DSCP nos pacotes: roteadores que respeitam QoS
        // priorizam o vídeo sobre o resto do tráfego da casa.
        config.enableDscp = true;
        // Latência: não suspender o vídeo quando o bitrate estimado
        // cai (suspender vira congelamento/atraso acumulado) e piso
        // de screencast baixo para o controle de congestionamento
        // reagir rápido em vez de enfileirar quadros.
        config.suspendBelowMinBitrate = false;
        config.screencastMinBitrate = 1_000_000;
        config.audioJitterBufferFastAccelerate = true;
        config.audioJitterBufferMaxPackets = 20;
        peerConnection = factory.createPeerConnection(config, new PeerConnection.Observer() {
            @Override public void onIceCandidate(IceCandidate candidate) {
                if (candidate.sdp != null
                        && candidate.sdp.contains(" typ host ")) {
                    lastLocalCandidate = candidate;
                }
                // Modo Tailscale: anuncia só host 100.x (ou .local, que
                // o Luar reescreve para o nosso 100.x); o resto é par
                // impossível de fora de casa.
                if (isTailscaleIp(clientIp)
                        && !isTailscaleHostCandidate(candidate.sdp)
                        && !isLocalHostCandidate(candidate.sdp)) {
                    iceDroppedLocal++;
                    synchronized (bufferedLocalIce) {
                        bufferedLocalIce.add(candidate);
                    }
                    // Já há molde para o relay: não espera o fim da
                    // coleta para anunciar.
                    final int session = iceSession;
                    mainHandler.postDelayed(() -> {
                        if (session == iceSession) {
                            ensureAnnounced(false);
                        }
                    }, 1_200);
                    return;
                }
                boolean sentOk = false;
                try {
                    sentOk = send(new JSONObject()
                            .put("t", "ice")
                            .put("sdpMid", candidate.sdpMid)
                            .put("sdpMLineIndex", candidate.sdpMLineIndex)
                            .put("candidate", candidate.sdp));
                } catch (Exception ignored) {}
                if (sentOk) {
                    if (isTailscaleHostCandidate(candidate.sdp)) {
                        iceLocalTailscale++;
                    }
                    iceLocalSent++;
                    lastAnnounceMs = System.currentTimeMillis();
                }
            }
            @Override public void onIceConnectionChange(PeerConnection.IceConnectionState s) {
                Log.i(TAG, "ICE: " + s);
                iceStateStr = s.name().toLowerCase();
                setDiag("ICE " + s.name().toLowerCase());
                if (s == PeerConnection.IceConnectionState.CONNECTED
                        || s == PeerConnection.IceConnectionState.COMPLETED) {
                    setState(State.CONNECTED, "Conectado: " + clientName);
                    updateNotification();
                } else if (s == PeerConnection.IceConnectionState.DISCONNECTED
                        || s == PeerConnection.IceConnectionState.FAILED) {
                    if (s == PeerConnection.IceConnectionState.FAILED) {
                        setDiag("ICE falhou — mesma Wi-Fi nos dois, ou "
                                + "Tailscale ligado nos dois na mesma conta");
                    }
                    ControlAccessibilityService svc = ControlAccessibilityService.get();
                    if (svc != null) svc.releaseAll();
                }
            }
            @Override public void onSignalingChange(PeerConnection.SignalingState s) {}
            @Override public void onIceConnectionReceivingChange(boolean b) {}
            @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) {
                Log.i(TAG, "coleta ICE: " + s + " (env " + iceLocalSent + ")");
                iceGatheringStr = s.name().toLowerCase();
                if (s == PeerConnection.IceGatheringState.COMPLETE) {
                    setDiag("coleta ICE completa, aguardando conexão");
                    flushBufferedLocalIce();
                }
            }
            @Override public void onIceCandidatesRemoved(IceCandidate[] c) {}
            @Override public void onAddStream(MediaStream stream) {}
            @Override public void onRemoveStream(MediaStream stream) {}
            @Override public void onDataChannel(DataChannel channel) {}
            @Override public void onRenegotiationNeeded() {}
            @Override public void onAddTrack(RtpReceiver r, MediaStream[] s) {}
        });
        if (peerConnection == null) {
            Log.e(TAG, "createPeerConnection retornou null");
            return;
        }

        // Canais de comandos (host cria; Luar recebe em onDataChannel):
        // "control" confiável e ordenado para down/up/global/volume;
        // "control-fast" sem ordem e sem retransmissão só para moves.
        dataChannel = peerConnection.createDataChannel("control", new DataChannel.Init());
        dataChannel.registerObserver(commandObserver("control"));
        DataChannel.Init fastInit = new DataChannel.Init();
        fastInit.ordered = false;
        fastInit.maxRetransmits = 0;
        fastChannel = peerConnection.createDataChannel("control-fast", fastInit);
        fastChannel.registerObserver(commandObserver("control-fast"));

        // Vídeo da tela.
        // NÃO screencast: em modo screencast o WebRTC prioriza manter
        // resolução/quadros e pode enfileirar; para jogar, quadro
        // velho tem que ser DESCARTADO (modo câmera), nunca virar fila.
        boolean reuseCapture = captureRunning && videoSource != null;
        if (!reuseCapture) {
            videoSource = factory.createVideoSource(false);
            capturer.initialize(surfaceHelper, this,
                    videoSource.getCapturerObserver());
        }
        int[] size = captureSize();
        // Captura casada com o envio: resolução igual à de transmissão
        // e teto de 60 fps na fonte (tela de 120 Hz não inunda o
        // encoder com quadros que seriam descartados depois).
        videoSource.adaptOutputFormat(size[0], size[1], effectiveFps());
        if (reuseCapture) {
            // Mesma projeção já autorizada: só ajusta o formato.
            capturer.changeCaptureFormat(size[0], size[1], effectiveFps());
            setDiag("captura reutilizada (sem novo aceite)");
        } else {
            capturer.startCapture(size[0], size[1], effectiveFps());
            captureRunning = true;
        }
        captureW = size[0];
        captureH = size[1];
        captureInfo = size[0] + "×" + size[1]
                + (size[1] > size[0] ? " (retrato)" : " (paisagem)");
        watchDisplayRotation();
        VideoTrack track = factory.createVideoTrack("screen", videoSource);
        track.setEnabled(true);
        RtpTransceiver transceiver = peerConnection.addTransceiver(track,
                new RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY));
        preferH264(transceiver);
        videoSender = transceiver.getSender();
        tuneVideoSender(videoSender);
        maybeStartAudio();
        startStatsPolling();

        createAndSendOffer(false);
        roundStartMs = System.currentTimeMillis();
        // Prazos do anúncio garantido (o poll de estatísticas também
        // chama ensureAnnounced a cada 2s).
        final int session = iceSession;
        mainHandler.postDelayed(() -> {
            if (session == iceSession) ensureAnnounced(false);
        }, 2_000);
        mainHandler.postDelayed(() -> {
            if (session == iceSession) ensureAnnounced(true);
        }, 6_000);
    }

    /** Cria e envia a oferta. restart=true pede ICE restart ao WebRTC
     *  (novos ufrag/senha e nova coleta de candidatos). */
    private void createAndSendOffer(boolean restart) {
        if (peerConnection == null) return;
        if (restart) {
            roundStartMs = System.currentTimeMillis();
            final int session = iceSession;
            mainHandler.postDelayed(() -> {
                if (session == iceSession) ensureAnnounced(false);
            }, 2_000);
            mainHandler.postDelayed(() -> {
                if (session == iceSession) ensureAnnounced(true);
            }, 6_000);
        }
        MediaConstraints constraints = new MediaConstraints();
        if (restart) {
            constraints.mandatory.add(
                    new MediaConstraints.KeyValuePair("IceRestart", "true"));
        }
        peerConnection.createOffer(new SdpObserver() {
            @Override public void onCreateSuccess(SessionDescription sdp) {
                peerConnection.setLocalDescription(new SdpObserver() {
                    @Override public void onCreateSuccess(SessionDescription s) {}
                    @Override public void onSetSuccess() {}
                    @Override public void onCreateFailure(String error) {}
                    @Override public void onSetFailure(String error) {
                        Log.e(TAG, "setLocalDescription(offer): " + error);
                        setDiag("erro na oferta local: " + error);
                        try {
                            send(new JSONObject().put("t", "error").put("message",
                                    "Eclipse não conseguiu preparar o vídeo."));
                        } catch (Throwable ignored) {}
                    }
                }, sdp);
                try {
                    send(new JSONObject().put("t", "offer")
                            .put("sdp", tuneSdpForLatency(sdp.description)));
                    setDiag("oferta enviada, aguardando resposta do Luar");
                } catch (Exception e) {
                    setDiag("erro ao enviar oferta: " + e.getMessage());
                }
            }
            @Override public void onSetSuccess() {}
            @Override public void onCreateFailure(String error) {
                // Antes isto era silencioso e o Luar ficava preso na
                // tela preta: agora avisa os dois lados.
                Log.e(TAG, "createOffer: " + error);
                setDiag("erro ao criar oferta: " + error);
                try {
                    send(new JSONObject().put("t", "error").put("message",
                            "Eclipse não conseguiu criar a oferta de vídeo."));
                } catch (Throwable ignored) {}
            }
            @Override public void onSetFailure(String error) {
                Log.e(TAG, "setLocalDescription: " + error);
                setDiag("erro na oferta local: " + error);
            }
        }, constraints);
    }

    /**
     * O libwebrtc novo mascara o IP local nos candidatos host com um
     * nome mDNS ("xxxx.local"). Resolver esse nome exige multicast,
     * que o Android filtra sem MulticastLock — resultado: ICE preso
     * em "checking" mesmo na mesma Wi-Fi. Como a sinalização já diz
     * o IP real do parceiro, trocamos o nome .local por esse IP.
     */
    /**
     * SDP de baixa latência: remove o NACK de vídeo (retransmissão de
     * pacote perdido faz o receptor SEGURAR os quadros seguintes no
     * jitter buffer esperando o reenvio — em jogo local isso vira
     * atraso de segundos; sem NACK, perda vira artefato breve e o
     * PLI pede quadro-chave). Mantém PLI/FIR. Também fixa bitrate
     * inicial/teto do H.264 no fmtp.
     */
    private String tuneSdpForLatency(String sdp) {
        try {
            int[] profile = bitrateProfile();
            StringBuilder out = new StringBuilder();
            for (String line : sdp.split("\r\n|\n")) {
                if (line.matches("a=rtcp-fb:\\d+ nack")) {
                    continue;
                }
                if (line.startsWith("a=fmtp:")
                        && line.contains("profile-level-id")
                        && !line.contains("x-google-start-bitrate")) {
                    line = line + ";x-google-start-bitrate="
                            + (profile[1] / 1000)
                            + ";x-google-min-bitrate=" + (profile[0] / 1000)
                            + ";x-google-max-bitrate=" + (profile[2] / 1000);
                }
                out.append(line).append("\r\n");
            }
            return out.toString();
        } catch (Throwable t) {
            return sdp;
        }
    }

    private static volatile String cachedOwnVersion;

    static String ownVersion(Context ctx) {
        if (cachedOwnVersion != null) return cachedOwnVersion;
        String v = "?";
        try {
            if (ctx != null) {
                v = ctx.getPackageManager()
                        .getPackageInfo(ctx.getPackageName(), 0).versionName;
            }
        } catch (Exception ignored) {}
        if (!"?".equals(v)) cachedOwnVersion = v;
        return v;
    }

    /** Anúncio garantido no modo Tailscale, em tempo bounded e sem
     *  depender do fim da coleta: (1) relay sintético assim que há
     *  molde; (2) re-anúncio a cada 8s enquanto o ICE não fecha;
     *  (3) retidos fora da TUN como último recurso. */
    private void ensureAnnounced(boolean force) {
        if (!isTailscaleIp(clientIp) || peerConnection == null) return;
        long now = System.currentTimeMillis();
        if (iceLocalTailscale == 0) {
            if (now - lastAnnounceAttemptMs < 1_500 && !force) return;
            lastAnnounceAttemptMs = now;
            if (announceTunRelayCandidate()) return;
        } else if (relayAnnouncedCandidate != null
                && now - lastAnnounceMs > 8_000) {
            IceCandidate molde = relayAnnouncedMolde;
            if (molde != null) {
                try {
                    if (send(new JSONObject()
                            .put("t", "tun-candidate")
                            .put("sdpMid", molde.sdpMid)
                            .put("sdpMLineIndex", molde.sdpMLineIndex)
                            .put("candidate", relayAnnouncedCandidate))) {
                        iceReannounced++;
                        lastAnnounceMs = now;
                    }
                } catch (Exception ignored) {}
            }
            if (roundStartMs == 0 || now - roundStartMs <= 12_000) {
                return;
            }
        } else {
            return;
        }
        boolean nothingSent = iceLocalSent == 0;
        long roundAge = roundStartMs > 0 ? now - roundStartMs : 0;
        if (bufferedFlushed) return;
        if (!force && !(nothingSent && roundAge > 6_000)
                && roundAge <= 12_000) {
            return;
        }
        List<IceCandidate> flush;
        synchronized (bufferedLocalIce) {
            if (bufferedLocalIce.isEmpty()) return;
            flush = new ArrayList<>(bufferedLocalIce);
            bufferedLocalIce.clear();
        }
        bufferedFlushed = true;
        iceFallbackLocal = true;
        int sent = 0;
        for (IceCandidate c : flush) {
            try {
                if (send(new JSONObject()
                        .put("t", "ice")
                        .put("sdpMid", c.sdpMid)
                        .put("sdpMLineIndex", c.sdpMLineIndex)
                        .put("candidate", c.sdp))) {
                    iceLocalSent++;
                    sent++;
                }
            } catch (Exception ignored) {}
        }
        if (sent > 0) {
            lastAnnounceMs = now;
            setDiag("⚠️ nenhum candidato host100 coletado aqui — "
                    + "anunciei " + sent
                    + " candidato(s) fora da TUN (fallback)");
        }
    }

    private void flushBufferedLocalIce() {
        ensureAnnounced(true);
    }

    /** Fallback da recepção: se em 5s nenhum host100 do Luar chegar,
     *  aplica os retidos fora da TUN em vez de ficar sem candidato
     *  remoto nenhum. */
    private void scheduleRemoteIceFlush() {
        if (remoteFlushScheduled) return;
        remoteFlushScheduled = true;
        final int session = iceSession;
        mainHandler.postDelayed(() -> {
            if (session != iceSession || iceRemoteTailscale > 0) return;
            List<IceCandidate> flush;
            synchronized (bufferedRemoteIce) {
                if (bufferedRemoteIce.isEmpty()) return;
                flush = new ArrayList<>(bufferedRemoteIce);
                bufferedRemoteIce.clear();
            }
            iceFallbackRemote = true;
            for (IceCandidate c : flush) {
                if (peerConnection == null || !remoteDescriptionSet) {
                    synchronized (pendingIce) {
                        pendingIce.add(c);
                    }
                } else {
                    peerConnection.addIceCandidate(c);
                    iceRemoteApplied++;
                }
            }
            setDiag("⚠️ nenhum host100 do Luar — apliquei "
                    + flush.size() + " candidato(s) fora da TUN (fallback)");
        }, 5_000);
    }

    /** IP 100.x da nossa TUN, ou null. Fontes: interface (localIps),
     *  LinkProperties da rede VPN e endereço local do socket do
     *  cliente (sinalização pelo 100.x prova nosso endereço TUN). */
    private String ownTailscaleIp() {
        for (String[] e : localIps()) {
            if (e[0].startsWith("🌐")) {
                tunIpSource = "interface";
                return e[1];
            }
        }
        String ip = TunUdpRelay.vpnTunIp(this);
        if (ip != null) {
            tunIpSource = "linkprops";
            return ip;
        }
        try {
            Socket s = clientSocket;
            if (s != null && s.getLocalAddress() != null) {
                String local = s.getLocalAddress().getHostAddress();
                if (isTailscaleIp(local)) {
                    tunIpSource = "sinalização";
                    return local;
                }
            }
        } catch (Throwable ignored) {}
        tunIpSource = "—";
        return null;
    }

    /**
     * Sobe o relay da TUN (bindNetwork na rede VPN + socket local) e
     * anuncia o candidato sintético por DOIS caminhos: trickle "ice"
     * e mensagem própria "tun-candidate". True só com envio
     * confirmado; motivo da falha fica no diagnóstico.
     */
    private boolean announceTunRelayCandidate() {
        try {
            String tunIp = ownTailscaleIp();
            IceCandidate molde = lastLocalCandidate;
            if (tunIp == null) {
                relayFailReason = "sem IP 100.x (interface/linkprops/"
                        + "sinalização) — Tailscale desligado ou "
                        + "Eclipse excluído da VPN?";
                return false;
            }
            if (molde == null || molde.sdp == null) {
                relayFailReason = "aguardando candidato local de molde "
                        + "(coleta ainda não produziu nenhum)";
                return false;
            }
            String[] p = molde.sdp.split(" ");
            if (p.length <= 7 || !"host".equals(p[7])) {
                relayFailReason = "molde não é host";
                return false;
            }
            int icePort = Integer.parseInt(p[5]);
            List<InetSocketAddress> targets = new ArrayList<>();
            if (isIpv4(p[4]) && !isTailscaleIp(p[4])) {
                targets.add(new InetSocketAddress(
                        InetAddress.getByName(p[4]), icePort));
            } else {
                for (String ip : ownNonTunIpv4s()) {
                    targets.add(new InetSocketAddress(
                            InetAddress.getByName(ip), icePort));
                }
            }
            if (targets.isEmpty()) {
                relayFailReason = "sem IPv4 local para a perna do relay";
                return false;
            }
            int relayPort = tunRelay.start(this, tunIp, targets);
            if (relayPort < 0) {
                relayFailReason = "relay não subiu: " + tunRelay.lastError;
                return false;
            }
            p[0] = "candidate:relay100";
            p[4] = tunIp;
            p[5] = String.valueOf(relayPort);
            String synthetic = String.join(" ", p);
            boolean okIce = false;
            boolean okTun = false;
            try {
                okIce = send(new JSONObject()
                        .put("t", "ice")
                        .put("sdpMid", molde.sdpMid)
                        .put("sdpMLineIndex", molde.sdpMLineIndex)
                        .put("candidate", synthetic));
                okTun = send(new JSONObject()
                        .put("t", "tun-candidate")
                        .put("sdpMid", molde.sdpMid)
                        .put("sdpMLineIndex", molde.sdpMLineIndex)
                        .put("candidate", synthetic));
            } catch (Exception ignored) {}
            if (!okIce && !okTun) {
                relayFailReason = "relay no ar mas envio pela "
                        + "sinalização falhou";
                return false;
            }
            iceRelayActive = true;
            iceLocalTailscale++;
            iceLocalRelay++;
            iceLocalSent++;
            relayAnnouncedCandidate = synthetic;
            relayAnnouncedMolde = molde;
            relayFailReason = "";
            lastAnnounceMs = System.currentTimeMillis();
            setDiag("relay TUN no ar: candidato host100 sintético "
                    + tunIp + ":" + relayPort + " (" + tunRelay.mode
                    + ", WebRTC não coletou a TUN aqui)");
            return true;
        } catch (Throwable t) {
            relayFailReason = "relay: " + t.getClass().getSimpleName();
            Log.w(TAG, "relay TUN", t);
            return false;
        }
    }

    private static boolean isIpv4(String ip) {
        if (ip == null) return false;
        String[] parts = ip.split("\\.");
        if (parts.length != 4) return false;
        for (String part : parts) {
            try {
                int v = Integer.parseInt(part);
                if (v < 0 || v > 255) return false;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    /** Nossos IPv4 fora da TUN (Wi-Fi/celular/cabo). */
    private static List<String> ownNonTunIpv4s() {
        List<String> out = new ArrayList<>();
        for (String[] e : localIps()) {
            if (!e[0].startsWith("🌐") && !out.contains(e[1])) {
                out.add(e[1]);
            }
        }
        return out;
    }

    /** Candidato SDP é host com endereço 100.64/10 (TUN Tailscale)? */
    private static boolean isTailscaleHostCandidate(String sdp) {
        String[] p = sdp == null ? new String[0] : sdp.split(" ");
        return p.length > 7 && "host".equals(p[7]) && isTailscaleIp(p[4]);
    }

    /** Candidato SDP é host mascarado via mDNS ("xxxx.local")? */
    private static boolean isLocalHostCandidate(String sdp) {
        String[] p = sdp == null ? new String[0] : sdp.split(" ");
        return p.length > 7 && "host".equals(p[7])
                && p[4].endsWith(".local");
    }

    private static String rewriteLocalCandidate(String sdp, String peerIp) {
        if (sdp == null || peerIp == null || peerIp.isEmpty()) return sdp;
        String[] parts = sdp.split(" ");
        boolean changed = false;
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].endsWith(".local")) {
                parts[i] = peerIp;
                changed = true;
            }
        }
        if (!changed) return sdp;
        iceRewritten++;
        return String.join(" ", parts);
    }

    private void preferH264(RtpTransceiver transceiver) {
        try {
            RtpCapabilities caps = factory.getRtpSenderCapabilities(
                    org.webrtc.MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO);
            List<RtpCapabilities.CodecCapability> ordered = new ArrayList<>();
            // H.264 Constrained Baseline primeiro (profile-level-id
            // 42xxxx): decode mais leve no Luar, sem B-frames. Depois
            // os outros H.264 e os demais codecs como reserva.
            for (RtpCapabilities.CodecCapability codec : caps.codecs) {
                if (codec.name.equalsIgnoreCase("H264")
                        && isConstrainedBaseline(codec)) {
                    ordered.add(codec);
                }
            }
            String[] prefs = {"H264", "H265", "VP9", "VP8", "AV1"};
            for (String pref : prefs) {
                for (RtpCapabilities.CodecCapability codec : caps.codecs) {
                    if (codec.name.equalsIgnoreCase(pref) && !ordered.contains(codec)) {
                        ordered.add(codec);
                    }
                }
            }
            for (RtpCapabilities.CodecCapability codec : caps.codecs) {
                if (!ordered.contains(codec)) ordered.add(codec);
            }
            if (!ordered.isEmpty()) transceiver.setCodecPreferences(ordered);
        } catch (Exception e) {
            Log.w(TAG, "preferH264", e);
        }
    }

    private static boolean isConstrainedBaseline(
            RtpCapabilities.CodecCapability codec) {
        if (codec.parameters == null) return false;
        String profile = codec.parameters.get("profile-level-id");
        return profile != null && profile.toLowerCase().startsWith("42");
    }

    /** Bitrate por qualidade/modo: {mínimo, inicial, máximo} em bps.
     *  Valores sãos para rede local: "baixo" continua jogável
     *  (2–3 Mbps de teto em 960p), nunca os 0,4 Mbps do relato de
     *  24/12 — aquilo era baixo (teto 1,5) × guarda nível 3 (×0,3).
     *  O automático começa perto do teto e o GCC sonda para cima;
     *  quem limita em rede boa é a estimativa do WebRTC, não um
     *  teto artificial nosso. */
    private int[] bitrateProfile() {
        // [qualidade 960/1600/2400][modo auto/baixo/médio/alto/máximo]
        // "Máximo" (pedido de 24/12): teto de 15 Mbps em qualquer
        // resolução — em 960p é mais que o necessário (acima de
        // ~6 Mbps não melhora a imagem), mas se ele escolheu, o
        // alvo é 15 e quem limita é a rede/GCC, não um teto nosso.
        int[][][] table = {
                {{1_000_000, 3_000_000, 5_000_000},
                 {800_000, 2_000_000, 3_000_000},
                 {1_000_000, 3_000_000, 4_500_000},
                 {1_200_000, 4_000_000, 6_000_000},
                 {1_500_000, 6_000_000, 15_000_000}},
                {{1_500_000, 5_000_000, 8_000_000},
                 {1_000_000, 2_500_000, 4_000_000},
                 {1_500_000, 4_500_000, 6_500_000},
                 {2_000_000, 6_000_000, 10_000_000},
                 {2_500_000, 10_000_000, 15_000_000}},
                {{2_000_000, 7_000_000, 12_000_000},
                 {1_200_000, 3_000_000, 5_000_000},
                 {2_000_000, 6_000_000, 9_000_000},
                 {2_500_000, 8_000_000, 14_000_000},
                 {3_000_000, 12_000_000, 15_000_000}}};
        int tier = qualityCap <= 960 ? 0 : qualityCap <= 1600 ? 1 : 2;
        int mode = Math.max(0, Math.min(4, bitrateMode));
        int[] profile = table[tier][mode].clone();
        // Guarda recalibrada: só corta o TETO, pouco, e com piso —
        // em rede local boa ela nem deveria sair do nível 0, e se
        // sair, nunca prende a sessão abaixo de um piso jogável.
        float[] guardScale = {1f, 0.85f, 0.7f, 0.55f};
        int[] guardFloor = {2_000_000, 2_500_000, 3_000_000};
        float scale = guardScale[Math.min(3, latencyGuardLevel)];
        if (scale < 1f) {
            profile[2] = Math.min(profile[2], Math.max(
                    Math.round(profile[2] * scale), guardFloor[tier]));
            profile[1] = Math.min(profile[1], profile[2]);
        }
        return profile;
    }

    private int effectiveFps() {
        return latencyGuardLevel >= 3 ? Math.min(fpsCap, 30) : fpsCap;
    }

    private int effectiveQualityCap() {
        float[] guardScale = {1f, 1f, 0.85f, 0.75f};
        return Math.max(720, Math.round(qualityCap
                * guardScale[Math.min(3, latencyGuardLevel)]));
    }

    /** Reaplica formato de captura/encoder com os valores efetivos. */
    private void applyEffectiveCapture() {
        try {
            if (capturer != null && videoSource != null && captureW > 0) {
                int[] size = captureSize();
                videoSource.adaptOutputFormat(size[0], size[1], effectiveFps());
                capturer.changeCaptureFormat(size[0], size[1], effectiveFps());
                captureW = size[0];
                captureH = size[1];
                captureInfo = size[0] + "×" + size[1]
                        + (size[1] > size[0] ? " (retrato)" : " (paisagem)")
                        + " " + effectiveFps() + "fps";
            }
            if (videoSender != null) tuneVideoSender(videoSender);
        } catch (Throwable t) {
            Log.w(TAG, "aplicar guarda de latência", t);
        }
    }

    /**
     * Guarda de latência RECALIBRADA (relato de 24/12: rede perfeita
     * — ping 7 ms, 0 perdas — e vídeo preso em 0,4 Mbps/324×720).
     * A versão anterior subia de nível num único poll de 2 s
     * (encode > ~21 ms bastava) e descia devagar (3 polls calmos
     * por nível), então qualquer pico prendia a sessão no mínimo.
     * Agora: só age com sobrecarga SUSTENTADA (3 polls seguidos =
     * ~6 s de fila grande de verdade), distingue o motivo
     * (bandwidth = fila do pacer; cpu = encode lento) e recupera
     * rápido (2 polls calmos descem um nível, com o bitrate
     * inicial alto servindo de sonda para o GCC voltar a subir).
     */
    private void updateLatencyGuard(Map<String, Object> m) {
        double sendDelay = doubleMember(m, "totalPacketSendDelay");
        long packets = longMember(m, "packetsSent");
        double encodeTime = doubleMember(m, "totalEncodeTime");
        long frames = longMember(m, "framesEncoded");
        double pacerMs = -1;
        double encodeMs = -1;
        if (lastPacketsSent > 0 && packets > lastPacketsSent) {
            pacerMs = (sendDelay - lastPacketSendDelay) * 1000
                    / (packets - lastPacketsSent);
        }
        if (lastFramesEncoded > 0 && frames > lastFramesEncoded) {
            encodeMs = (encodeTime - lastEncodeTime) * 1000
                    / (frames - lastFramesEncoded);
        }
        lastPacketSendDelay = sendDelay;
        lastPacketsSent = packets;
        lastEncodeTime = encodeTime;
        lastFramesEncoded = frames;
        if (pacerMs < 0 && encodeMs < 0) return;
        if (encodeMs >= 0) lastEncodeMs = encodeMs;
        if (pacerMs >= 0) lastPacerMs = pacerMs;
        int[] profile = bitrateProfile();
        pacerInfo = "fila envio " + (pacerMs >= 0
                ? Math.round(pacerMs) + " ms" : "—")
                + " · encode " + (encodeMs >= 0
                        ? Math.round(encodeMs) + " ms/quadro" : "—")
                + " · alvo até " + String.format(java.util.Locale.US,
                        "%.1f Mbps", profile[2] / 1_000_000.0)
                + " · guarda nível " + latencyGuardLevel
                + (latencyGuardLevel > 0 && !guardReason.isEmpty()
                        ? " (" + guardReason + ")" : "");
        long now = System.currentTimeMillis();
        // Sobrecarga de verdade: fila do pacer grande (rede) ou
        // encode muito acima do ritmo do quadro (CPU), sustentada.
        boolean bandwidthOver = pacerMs > 250;
        boolean cpuOver = encodeMs > 40;
        boolean overloaded = bandwidthOver || cpuOver;
        boolean calm = (pacerMs < 0 || pacerMs < 120)
                && (encodeMs < 0 || encodeMs < 25);
        if (overloaded) {
            guardCalmPolls = 0;
            if (++guardOverloadPolls >= 3
                    && latencyGuardLevel < 3
                    && now - lastGuardChangeMs >= 10_000) {
                latencyGuardLevel++;
                guardReason = bandwidthOver ? "bandwidth" : "cpu";
                lastGuardChangeMs = now;
                guardOverloadPolls = 0;
                Log.i(TAG, "guarda de latência sobe para "
                        + latencyGuardLevel + " (" + guardReason
                        + ", pacer " + pacerMs + " ms, encode "
                        + encodeMs + " ms)");
                setDiag("vídeo atrasando (" + guardReason
                        + ") — guarda nível " + latencyGuardLevel);
                applyEffectiveCapture();
            }
        } else {
            guardOverloadPolls = 0;
            if (calm && latencyGuardLevel > 0
                    && now - lastGuardChangeMs >= 4_000) {
                if (++guardCalmPolls >= 2) {
                    latencyGuardLevel--;
                    if (latencyGuardLevel == 0) guardReason = "";
                    lastGuardChangeMs = now;
                    guardCalmPolls = 0;
                    Log.i(TAG, "guarda de latência desce para "
                            + latencyGuardLevel);
                    applyEffectiveCapture();
                }
            } else if (!calm) {
                guardCalmPolls = 0;
            }
        }
    }

    private static double doubleMember(Map<String, Object> members, String key) {
        Object value = members.get(key);
        return value instanceof Number ? ((Number) value).doubleValue() : 0;
    }

    private void tuneVideoSender(RtpSender sender) {
        int[] profile = bitrateProfile();
        try {
            RtpParameters params = sender.getParameters();
            // Rede apertou? Baixa a resolução antes de derrubar o fps:
            // em jogo, fluidez vale mais que nitidez.
            params.degradationPreference =
                    RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE;
            for (RtpParameters.Encoding encoding : params.encodings) {
                encoding.minBitrateBps = profile[0];
                encoding.maxBitrateBps = profile[2];
                encoding.maxFramerate = effectiveFps();
                // Sem redução interna de resolução por padrão: quem
                // manda no tamanho é a captura (qualidade escolhida).
                encoding.scaleResolutionDownBy = 1.0;
                encoding.networkPriority = 3; // alta (DSCP)
                encoding.bitratePriority = 1.0;
            }
            sender.setParameters(params);
        } catch (Exception e) {
            Log.w(TAG, "tuneVideoSender", e);
        }
        // setBitrate reinicia a estimativa no valor inicial: só
        // chamar quando o perfil muda de verdade (configuração ou
        // guarda), nunca a cada poll — senão o GCC nunca sobe.
        try {
            if (peerConnection != null
                    && !java.util.Arrays.equals(profile, lastAppliedProfile)) {
                peerConnection.setBitrate(profile[0], profile[1], profile[2]);
                lastAppliedProfile = profile.clone();
            }
        } catch (Exception e) {
            Log.w(TAG, "setBitrate", e);
        }
    }

    /** Estatísticas do envio a cada 2 s para a linha de diagnóstico:
     *  fps, Mbps e o motivo da limitação (cpu/bandwidth/none) — o
     *  print mostra se o gargalo é rede ou encoder. */
    private void startStatsPolling() {
        lastBytesSent = 0;
        lastStatsMs = 0;
        mainHandler.removeCallbacks(statsPoll);
        mainHandler.postDelayed(statsPoll, 2_000);
    }

    private final Runnable statsPoll = new Runnable() {
        @Override public void run() {
            PeerConnection pc = peerConnection;
            if (!running || pc == null) return;
            try {
                pc.getStats(report -> {
                    try {
                        updateVideoStats(report);
                    } catch (Throwable ignored) {}
                });
            } catch (Throwable ignored) {}
            // Wi-Fi de baixa latência pode cair (troca de rede,
            // economia do sistema): confere e reacende.
            ensureWifiLock();
            // Som pedido mas ainda não subiu (permissão liberada no
            // meio da sessão, por exemplo): tenta de novo.
            maybeStartAudio();
            // Rede de segurança da proporção: se o DisplayListener
            // perder a rotação (ou as métricas assentarem depois do
            // debounce), confere a cada 2 s se o formato da captura
            // ainda bate com a tela atual e corrige. Sem mudança,
            // é no-op. É o que garante retrato sem esticar mesmo
            // girando no meio da sessão.
            maybeResizeCapture();
            // Anúncio garantido no modo Tailscale enquanto o ICE não
            // fecha (relay/re-anúncio/retidos, sem depender da coleta).
            if (isTailscaleIp(clientIp)
                    && !"connected".equals(iceStateStr)
                    && !"completed".equals(iceStateStr)) {
                ensureAnnounced(false);
            }
            // Estado dos controles para o Luar (acessibilidade/contadores).
            sendHostStatus();
            sendSignalingHostStatus();
            mainHandler.postDelayed(this, 2_000);
        }
    };

    private void updateVideoStats(RTCStatsReport report) {
        for (RTCStats stats : report.getStatsMap().values()) {
            if (!"outbound-rtp".equals(stats.getType())) continue;
            Map<String, Object> m = stats.getMembers();
            if (!"video".equals(String.valueOf(m.get("kind")))
                    && !"video".equals(String.valueOf(m.get("mediaType")))) {
                continue;
            }
            long now = System.currentTimeMillis();
            long bytes = longMember(m, "bytesSent");
            String mbps = "";
            if (lastStatsMs > 0 && bytes >= lastBytesSent && now > lastStatsMs) {
                double rate = (bytes - lastBytesSent) * 8.0
                        / (now - lastStatsMs) / 1000.0;
                mbps = String.format(java.util.Locale.US, "%.1f Mbps", rate);
            }
            lastBytesSent = bytes;
            lastStatsMs = now;
            updateLatencyGuard(m);
            Object fps = m.get("framesPerSecond");
            Object limitation = m.get("qualityLimitationReason");
            limitationReason = limitation != null
                    ? String.valueOf(limitation) : "none";
            Object encoder = m.get("encoderImplementation");
            videoStats = "vídeo env "
                    + (fps != null ? Math.round(((Number) fps).doubleValue())
                            + " fps" : "— fps")
                    + (mbps.isEmpty() ? "" : " · " + mbps)
                    + " · limitação: " + limitationReason
                    + (encoder != null ? " · " + encoder : "")
                    + (pacerInfo.isEmpty() ? "" : " · " + pacerInfo);
            Listener l = listener;
            if (l != null) l.onState(state, diag);
            return;
        }
    }

    private static long longMember(Map<String, Object> members, String key) {
        Object value = members.get(key);
        return value instanceof Number ? ((Number) value).longValue() : 0;
    }

    private DataChannel.Observer commandObserver(final String label) {
        return new DataChannel.Observer() {
            @Override public void onBufferedAmountChange(long amount) {}
            @Override public void onStateChange() {
                DataChannel ch = "control-fast".equals(label) ? fastChannel : dataChannel;
                Log.i(TAG, "DataChannel " + label + ": "
                        + (ch != null ? ch.state() : "?"));
                if ("control".equals(label) && ch != null
                        && ch.state() == DataChannel.State.OPEN) {
                    setDiag("conectado (vídeo + comandos)");
                    sendHostStatus();
                }
            }
            @Override public void onMessage(DataChannel.Buffer buffer) {
                byte[] bytes = new byte[buffer.data.remaining()];
                buffer.data.get(bytes);
                handleCommand(new String(bytes, StandardCharsets.UTF_8));
            }
        };
    }

    /**
     * Avisa o Luar do estado dos controles (acessibilidade de pé?
     * quantos comandos chegaram/injetaram). Sem isto, acessibilidade
     * desligada = vídeo perfeito e controles mortos em silêncio.
     */
    private JSONObject hostStatusJson() throws Exception {
        return new JSONObject()
                .put("t", "host-status")
                .put("acc", ControlAccessibilityService.isLive())
                .put("accSettings",
                        ControlAccessibilityService.isEnabledInSettings(this))
                .put("rec", ControlAccessibilityService.receivedCount())
                .put("inj", ControlAccessibilityService.injectedCount())
                .put("canc", ControlAccessibilityService.cancelledCount())
                .put("pad", ShizukuPad.isReady())
                .put("audio", audioStatus)
                .put("wifiLowLatency",
                        wifiLock != null && wifiLock.isHeld())
                .put("guard", latencyGuardLevel)
                .put("guardReason", guardReason)
                .put("limitation", limitationReason)
                .put("targetMbps", bitrateProfile()[2] / 1_000_000.0)
                .put("encodeMs", lastEncodeMs)
                .put("pacerMs", lastPacerMs)
                .put("capture", captureInfo);
    }

    private void sendHostStatus() {
        DataChannel ch = dataChannel;
        if (ch == null || ch.state() != DataChannel.State.OPEN) return;
        try {
            byte[] bytes = hostStatusJson().toString()
                    .getBytes(StandardCharsets.UTF_8);
            ch.send(new DataChannel.Buffer(ByteBuffer.wrap(bytes), false));
        } catch (Throwable ignored) {}
    }

    /** Mesmo estado também pela sinalização: chega mesmo se o canal
     *  de dados ainda não abriu ou caiu. */
    private void sendSignalingHostStatus() {
        if (clientSocket == null) return;
        try {
            send(hostStatusJson());
        } catch (Throwable ignored) {}
    }

    /**
     * Configurações vindas do Luar (menu ⋮): resolução, fps, bitrate
     * e som, aplicadas na hora sem reconectar — muda o formato da
     * captura e os parâmetros do encoder; o WebRTC renegocia os
     * tamanhos sozinho.
     */
    private void applySettings(JSONObject msg, boolean reply) {
        try {
            latencyGuardLevel = 0;
            guardCalmPolls = 0;
            guardOverloadPolls = 0;
            guardReason = "";
            lastPacketsSent = 0;
            lastFramesEncoded = 0;
            int oldQuality = qualityCap, oldFps = fpsCap;
            int oldMode = bitrateMode;
            int quality = msg.optInt("quality", qualityCap);
            if (quality == 960 || quality == 1600 || quality == 2400) {
                qualityCap = quality;
                Prefs.setQualityCap(this, quality);
            }
            int fps = msg.optInt("fps", fpsCap);
            if (fps == 30 || fps == 60) fpsCap = fps;
            int mode = msg.optInt("bitrate", bitrateMode);
            if (mode >= 0 && mode <= 4) bitrateMode = mode;
            if (msg.has("audio")) audioWanted = msg.optBoolean("audio", true);

            if ((qualityCap != oldQuality || fpsCap != oldFps)
                    && capturer != null && videoSource != null && captureW > 0) {
                int[] size = captureSize();
                videoSource.adaptOutputFormat(size[0], size[1], effectiveFps());
                capturer.changeCaptureFormat(size[0], size[1], effectiveFps());
                captureW = size[0];
                captureH = size[1];
                captureInfo = size[0] + "×" + size[1]
                        + (size[1] > size[0] ? " (retrato)" : " (paisagem)")
                        + " " + fpsCap + "fps";
            }
            if (videoSender != null && (qualityCap != oldQuality
                    || fpsCap != oldFps || bitrateMode != oldMode)) {
                tuneVideoSender(videoSender);
            }
            if (audioWanted) {
                maybeStartAudio();
            } else {
                stopAudio();
                audioStatus = "off";
            }
            setDiag("configurações aplicadas: " + qualityCap + "p "
                    + fpsCap + "fps bitrate modo " + bitrateMode
                    + " som " + audioStatus);
            if (reply) {
                send(new JSONObject()
                        .put("t", "settings-applied")
                        .put("quality", qualityCap)
                        .put("fps", fpsCap)
                        .put("bitrate", bitrateMode)
                        .put("audio", audioStatus)
                        .put("acc", ControlAccessibilityService.isLive())
                        .put("accSettings", ControlAccessibilityService
                                .isEnabledInSettings(this)));
            }
        } catch (Throwable t) {
            Log.w(TAG, "aplicar configurações", t);
        }
    }

    /** Sobe o áudio interno se pedido, com captura e conexão ativas. */
    private synchronized void maybeStartAudio() {
        if (!audioWanted || !captureReady || peerConnection == null
                || capturer == null) {
            return;
        }
        if (audioCapture == null) {
            audioCapture = new AudioCapture(this, packet -> {
                DataChannel ch = fastChannel;
                if (ch == null || ch.state() != DataChannel.State.OPEN) {
                    return false;
                }
                // Fila grande = atraso: descarta o quadro de som em
                // vez de enfileirar (e de atrasar os moves do gamepad).
                if (ch.bufferedAmount() > 32_768) return false;
                try {
                    return ch.send(new DataChannel.Buffer(
                            ByteBuffer.wrap(packet), true));
                } catch (Throwable t) {
                    return false;
                }
            });
        }
        if (!audioCapture.isRunning()) {
            MediaProjection projection = null;
            try {
                projection = capturer.getMediaProjection();
            } catch (Throwable ignored) {}
            audioCapture.start(projection);
            audioStatus = audioCapture.status();
        }
    }

    private synchronized void stopAudio() {
        if (audioCapture != null) audioCapture.stop();
    }

    private void ensureWifiLock() {
        try {
            if (wifiLock != null && !wifiLock.isHeld()) wifiLock.acquire();
            if (multicastLock != null && !multicastLock.isHeld()) {
                multicastLock.acquire();
            }
        } catch (Throwable ignored) {}
    }

    private void handleCommand(String json) {
        try {
            JSONObject cmd = new JSONObject(json);
            String type = cmd.optString("t");
            ControlAccessibilityService svc = ControlAccessibilityService.get();
            switch (type) {
                case "touch":
                    if (svc != null) {
                        svc.injectTouch(cmd.optInt("id"), cmd.optString("a"),
                                (float) cmd.optDouble("x"), (float) cmd.optDouble("y"),
                                cmd.optLong("seq", 0));
                    } else {
                        // Comando chegando sem serviço de acessibilidade:
                        // conta e avisa no diagnóstico (antes sumia calado).
                        cmdDroppedNoSvc++;
                        long nowMs = System.currentTimeMillis();
                        if (nowMs - lastNoSvcDiagMs > 10_000) {
                            lastNoSvcDiagMs = nowMs;
                            setDiag("⚠️ comandos do Luar chegando, mas a "
                                    + "acessibilidade do Eclipse está desligada");
                        }
                    }
                    break;
                case "global":
                    if (svc != null) svc.global(cmd.optString("a"));
                    break;
                case "pad":
                    // Botão de gamepad de verdade via Shizuku (o Luar só
                    // manda isto quando o host-status diz pad=true).
                    ShizukuPad.button(cmd.optInt("b"),
                            cmd.optBoolean("d"));
                    break;
                case "pad-axis":
                    ShizukuPad.stick(cmd.optInt("s"),
                            (float) cmd.optDouble("x"),
                            (float) cmd.optDouble("y"));
                    break;
                case "volume": {
                    AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                    if (am != null) {
                        am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                                "up".equals(cmd.optString("a"))
                                        ? AudioManager.ADJUST_RAISE
                                        : AudioManager.ADJUST_LOWER,
                                AudioManager.FLAG_SHOW_UI);
                    }
                    break;
                }
                default:
                    break;
            }
        } catch (Exception e) {
            Log.w(TAG, "comando inválido", e);
        }
    }

    private void closePeerConnection() {
        closePeerConnection(true);
    }

    /**
     * Fecha a conexão com o cliente. keepCapture=true mantém a
     * sessão de captura autorizada viva para o próximo Luar
     * reconectar sem novo aceite (o indicador de captura do
     * Android continua visível; parar de verdade é no botão
     * principal/notificação). Só stopEverything e a morte da
     * projeção derrubam a captura.
     */
    private void closePeerConnection(boolean keepCapture) {
        tunRelay.stop();
        iceRelayActive = false;
        stopAudio();
        videoSender = null;
        if (!keepCapture) {
            unwatchDisplayRotation();
            captureW = 0;
            captureH = 0;
            captureInfo = "";
        }
        remoteDescriptionSet = false;
        synchronized (pendingIce) {
            pendingIce.clear();
        }
        ControlAccessibilityService svc = ControlAccessibilityService.get();
        if (svc != null) svc.releaseAll();
        ShizukuPad.releaseAll();
        if (!keepCapture) {
            try { if (capturer != null) capturer.stopCapture(); } catch (Exception ignored) {}
            captureRunning = false;
        }
        if (fastChannel != null) {
            fastChannel.close();
            fastChannel.dispose();
            fastChannel = null;
        }
        if (dataChannel != null) {
            dataChannel.close();
            dataChannel.dispose();
            dataChannel = null;
        }
        if (peerConnection != null) {
            peerConnection.close();
            peerConnection.dispose();
            peerConnection = null;
        }
        if (!keepCapture && videoSource != null) {
            videoSource.dispose();
            videoSource = null;
        }
    }

    // ------------------------------------------------------------------- misc

    private DisplayMetrics realMetrics() {
        DisplayMetrics dm = new DisplayMetrics();
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm != null) wm.getDefaultDisplay().getRealMetrics(dm);
        return dm;
    }

    /**
     * A captura nasce no formato da tela e PRECISA acompanhar a
     * rotação do host: o VirtualDisplay do MediaProjection tem tamanho
     * fixo — se o host gira para retrato e a captura continua paisagem,
     * o sistema espreme/estica o conteúdo no formato antigo e o Luar
     * mostra a imagem toda esticada. Ao girar, muda o formato da
     * captura (changeCaptureFormat) sem reconectar: o WebRTC entrega
     * as novas dimensões e o Luar se ajusta (gira junto ou letterbox).
     */
    private void watchDisplayRotation() {
        try {
            DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
            if (dm == null || displayListener != null) return;
            displayListener = new DisplayManager.DisplayListener() {
                @Override public void onDisplayAdded(int id) {}
                @Override public void onDisplayRemoved(int id) {}
                @Override public void onDisplayChanged(int id) {
                    if (id != Display.DEFAULT_DISPLAY) return;
                    // Debounce: a rotação dispara vários eventos e as
                    // métricas só assentam no fim da animação.
                    mainHandler.removeCallbacks(displayResize);
                    mainHandler.postDelayed(displayResize, 350);
                }
            };
            dm.registerDisplayListener(displayListener, mainHandler);
        } catch (Throwable t) {
            Log.w(TAG, "ouvir rotação do host", t);
        }
    }

    private final Runnable displayResize = this::maybeResizeCapture;

    private void unwatchDisplayRotation() {
        mainHandler.removeCallbacks(displayResize);
        if (displayListener != null) {
            try {
                DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
                if (dm != null) dm.unregisterDisplayListener(displayListener);
            } catch (Throwable ignored) {}
            displayListener = null;
        }
    }

    private void maybeResizeCapture() {
        try {
            if (capturer == null || videoSource == null || captureW == 0) return;
            int[] size = captureSize();
            if (size[0] == captureW && size[1] == captureH) return;
            Log.i(TAG, "host girou: captura " + captureW + "×" + captureH
                    + " → " + size[0] + "×" + size[1]);
            videoSource.adaptOutputFormat(size[0], size[1], effectiveFps());
            capturer.changeCaptureFormat(size[0], size[1], effectiveFps());
            captureW = size[0];
            captureH = size[1];
            captureInfo = size[0] + "×" + size[1]
                    + (size[1] > size[0] ? " (retrato)" : " (paisagem)");
            setDiag("host girou — captura agora " + captureInfo);
        } catch (Throwable t) {
            Log.w(TAG, "mudar formato da captura", t);
        }
    }

    private int[] captureSize() {
        // Tamanho ATUAL da tela, já na rotação vigente (retrato =
        // largura < altura), lido direto do Display a cada chamada.
        // NÃO usar getCurrentWindowMetrics aqui: a partir de um
        // serviço (contexto sem janela), os bounds vêm da
        // configuração do contexto e NÃO acompanham a rotação real
        // do aparelho — a captura ficava no formato da orientação
        // em que o serviço nasceu (ex.: paisagem) e o conteúdo em
        // retrato era espremido/esticado nesse formato antigo,
        // mesmo com o DisplayListener disparando (o tamanho
        // calculado nunca mudava, então nenhum resize acontecia).
        // Display.getRealMetrics() consulta o estado atual do
        // display e já vem na rotação vigente.
        int w = 0, h = 0;
        try {
            DisplayManager dmgr =
                    (DisplayManager) getSystemService(DISPLAY_SERVICE);
            Display display = dmgr != null
                    ? dmgr.getDisplay(Display.DEFAULT_DISPLAY) : null;
            if (display != null) {
                DisplayMetrics dm = new DisplayMetrics();
                display.getRealMetrics(dm);
                w = dm.widthPixels;
                h = dm.heightPixels;
            }
        } catch (Throwable ignored) {}
        if (w <= 0 || h <= 0) {
            DisplayMetrics dm = realMetrics();
            w = dm.widthPixels;
            h = dm.heightPixels;
        }
        // A resolução configurada (960/1600/2400p) limita o LADO
        // MAIOR: em retrato o lado maior é a altura, em paisagem é a
        // largura — a proporção da tela é sempre preservada, nunca
        // força formato paisagem sobre tela em pé.
        int longest = Math.max(w, h);
        int cap = effectiveQualityCap();
        if (longest > cap) {
            float scale = (float) cap / longest;
            w = Math.round(w * scale);
            h = Math.round(h * scale);
        }
        // Dimensões pares para o codificador.
        w = Math.max(2, w - (w % 2));
        h = Math.max(2, h - (h % 2));
        return new int[]{w, h};
    }

    /**
     * IPs úteis deste aparelho, classificados pela interface:
     * [rótulo, ip]. Inclui Wi-Fi, a rede cabeada do tethering USB
     * (rndis/usb) e Ethernet — o modo "controle por cabo" — e o
     * Tailscale: a TUN com IP 100.64.0.0/10, que é o caminho de
     * fora de casa. Atenção: 100.64/10 NÃO é site-local para o
     * Java (isSiteLocalAddress só cobre 10/8, 172.16/12 e
     * 192.168/16), então filtrar só por site-local escondia o IP
     * do Tailscale e a tela dizia "sem rede local" com a VPN
     * ligada. IP 100.64/10 fora de TUN é CGNAT da operadora
     * (rmnet) e não serve para conectar: fica de fora.
     */
    static List<String[]> localIps() {
        List<String[]> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces =
                    NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface ni = interfaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() == null
                        ? "" : ni.getName().toLowerCase();
                boolean tun = name.startsWith("tun")
                        || name.contains("tailscale");
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (!(addr instanceof Inet4Address)) continue;
                    String ip = addr.getHostAddress();
                    String label;
                    if (tun && isTailscaleIp(ip)) {
                        label = "🌐 Tailscale";
                    } else if (addr.isSiteLocalAddress()) {
                        label = interfaceLabel(ni.getName());
                    } else {
                        continue;
                    }
                    boolean dup = false;
                    for (String[] e : out) {
                        if (e[1].equals(ip)) { dup = true; break; }
                    }
                    if (!dup) out.add(new String[]{label, ip});
                }
            }
        } catch (Exception ignored) {}
        // Cabo primeiro (menor latência), Wi-Fi, Tailscale, resto.
        Collections.sort(out, (a, b) ->
                Integer.compare(ipRank(a[0]), ipRank(b[0])));
        return out;
    }

    /** Faixa do Tailscale: 100.64.0.0/10 (100.64.x.x a 100.127.x.x). */
    static boolean isTailscaleIp(String ip) {
        if (ip == null) return false;
        String[] parts = ip.split("\\.");
        if (parts.length != 4) return false;
        try {
            int first = Integer.parseInt(parts[0]);
            int second = Integer.parseInt(parts[1]);
            return first == 100 && second >= 64 && second <= 127;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static int ipRank(String label) {
        if (label.startsWith("🔌")) return 0;
        if (label.startsWith("Wi-Fi")) return 1;
        if (label.startsWith("🌐")) return 2;
        if (label.startsWith("Ponto")) return 3;
        return 4;
    }

    static String interfaceLabel(String name) {
        String n = name == null ? "" : name.toLowerCase();
        if (n.startsWith("rndis") || n.startsWith("usb")) {
            return "🔌 USB (cabo)";
        }
        if (n.startsWith("eth")) return "🔌 Ethernet (cabo)";
        if (n.startsWith("wlan")) return "Wi-Fi";
        if (n.startsWith("ap") || n.startsWith("swlan")) {
            return "Ponto de acesso";
        }
        if (n.startsWith("tun") || n.contains("tailscale")) {
            return "VPN";
        }
        return name == null ? "Rede" : name;
    }

    /** IP da rede cabeada (tethering USB/Ethernet), ou null. */
    static String wiredIp() {
        for (String[] e : localIps()) {
            if (e[0].startsWith("🔌")) return e[1];
        }
        return null;
    }

    static String localIp() {
        List<String[]> ips = localIps();
        return ips.isEmpty() ? "—" : ips.get(0)[1];
    }

    private void setState(State newState, String detail) {
        state = newState;
        Listener l = listener;
        if (l != null) l.onState(newState, detail);
    }

    private synchronized void stopEverything() {
        if (!running && state == State.STOPPED) {
            stopSelf();
            return;
        }
        running = false;
        ControlAccessibilityService.setStateListener(null);
        captureReady = false;
        pendingClient = false;
        clientWaiting = false;
        promptGeneration++;
        cancelCaptureAlert();
        pendingLaunchPkg = null;
        pendingLaunchName = null;
        projectionData = null;
        closePeerConnection(false);
        closeClient();
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        serverSocket = null;
        mainHandler.removeCallbacks(nsdReannounce);
        mainHandler.removeCallbacks(statsPoll);
        videoStats = "";
        if (networkCallback != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager)
                        getSystemService(CONNECTIVITY_SERVICE);
                if (cm != null) cm.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {}
            networkCallback = null;
        }
        if (nsdManager != null && nsdListener != null) {
            try { nsdManager.unregisterService(nsdListener); } catch (Exception ignored) {}
            nsdListener = null;
        }
        if (surfaceHelper != null) {
            surfaceHelper.dispose();
            surfaceHelper = null;
        }
        if (capturer != null) {
            capturer.dispose();
            capturer = null;
        }
        if (factory != null) {
            factory.dispose();
            factory = null;
        }
        if (eglBase != null) {
            eglBase.release();
            eglBase = null;
        }
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (multicastLock != null && multicastLock.isHeld()) multicastLock.release();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        pin = "";
        setState(State.STOPPED, "Transmissão parada");
        stopForeground(true);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        stopEverything();
        super.onDestroy();
    }

    private static class SimpleSdpObserver implements SdpObserver {
        @Override public void onCreateSuccess(SessionDescription sdp) {}
        @Override public void onSetSuccess() {}
        @Override public void onCreateFailure(String error) {
            Log.e(TAG, "SDP create: " + error);
        }
        @Override public void onSetFailure(String error) {
            Log.e(TAG, "SDP set: " + error);
        }
    }
}

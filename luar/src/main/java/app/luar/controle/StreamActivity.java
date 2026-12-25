package app.luar.controle;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.util.Base64;
import android.os.Build;
import android.os.Bundle;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RTCStats;
import org.webrtc.RTCStatsReport;
import org.webrtc.RendererCommon;
import org.webrtc.RtpReceiver;
import org.webrtc.RtpTransceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceViewRenderer;
import org.webrtc.VideoTrack;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Luar (controle): tela de transmissão em tela cheia landscape.
 * Sinalização TCP/JSON com o Eclipse, vídeo WebRTC, gamepad virtual,
 * toque direto e gamepad físico.
 */
public class StreamActivity extends Activity {

    private static final String TAG = "LuarStream";

    // PeerConnectionFactory.initialize() carrega a biblioteca nativa e deve
    // rodar UMA vez por processo. Chamar de novo a cada tentativa de
    // conexão (nova StreamActivity no mesmo processo) pode derrubar o app.
    private static boolean webRtcInitialized;
    /** Teto do buffer de jitter aplicado neste processo (ms) e modo
     *  de latência escolhido; o overlay mostra os dois para o print
     *  provar qual teto está valendo. */
    private static int appliedBufferCapMs = -1;
    private static int appliedLatencyMode = 0;

    private static synchronized void ensureWebRtcInitialized(Context context) {
        if (webRtcInitialized) return;
        // Latência (input lag): o buffer de jitter do receptor era o
        // maior pedaço do atraso (181 ms medidos via Tailscale, com
        // jitter de 40 ms). A API Java não expõe jitterBufferTarget;
        // o caminho é o field trial WebRTC-ForcePlayoutDelay, que
        // limita o atraso de reprodução entre min_ms e max_ms. É
        // teto, não valor fixo: com rede calma o estimador fica
        // abaixo dele sozinho (adaptativo); com jitter alto, corta
        // o excesso em vez de acumular atraso. Equilibrada = teto
        // 120 ms; mínima = 60 ms (mais descartes/congelamentos em
        // rede instável). Trial é lido uma vez por processo, então
        // trocar o modo nas configurações vale ao reabrir o Luar.
        int latencyMode = 0;
        try {
            latencyMode = Math.max(0, Math.min(1, context
                    .getSharedPreferences(StreamSettings.PREFS,
                            Context.MODE_PRIVATE)
                    .getInt("set-latency", 0)));
        } catch (Throwable ignored) {}
        appliedLatencyMode = latencyMode;
        appliedBufferCapMs = latencyMode == 1 ? 60 : 120;
        PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions
                        .builder(context.getApplicationContext())
                        // O monitor de rede do WebRTC só lista redes com
                        // NET_CAPABILITY_INTERNET (cache filtrado); a VPN
                        // do Tailscale sem exit node não tem essa
                        // capability e a TUN (100.x) ficava fora — nenhum
                        // candidato host 100.x, ICE preso em checking.
                        // Sem o cache, enumera TODAS as redes.
                        // Ordem importa: a string é parseada em pares
                        // nome/valor separados por "/"; o
                        // getAllNetworksFromCache é busca por substring
                        // no monitor de rede e entra como último par.
                        .setFieldTrials("WebRTC-ForcePlayoutDelay/"
                                + "min_ms:0,max_ms:" + appliedBufferCapMs
                                + "/getAllNetworksFromCache:false/")
                        .createInitializationOptions());
        webRtcInitialized = true;
    }

    private String host;
    private int port;
    private String pin;

    private FrameLayout rootLayout;
    private SurfaceViewRenderer renderer;
    private GamepadView gamepad;
    private TextView statusText;
    private View shortcutsOverlay;
    private boolean firstFrameRendered;
    private String lastStatus = "Conectando ao Eclipse…";
    private LinearLayout editPanel;
    private LinearLayout menuPanel;
    private Button padToggleItem;
    private Button editMenuItem;
    private Button statsItem;
    private Button btItem;
    private Button shizukuPadItem;
    private Button orientItem;
    private Button fillItem;
    /** Preencher a tela em paisagem (aspect-fill, corte mínimo nas
     *  bordas, zero deformação). Desligado = barras pretas (fit). */
    private boolean fillScreen = true;
    /** Orientação da tela: 0 = gira com o host (padrão),
     *  1 = travado horizontal, 2 = travado vertical. */
    private int orientMode;
    private int lastRequestedOrientation = -1;
    // Gamepad Bluetooth HID (opcional): botões/analógicos como controle
    // de verdade; vídeo continua pelo Wi-Fi.
    private BtGamepad btGamepad;
    private volatile boolean btWanted;
    private volatile String btDetail = "";
    // Contadores de comandos (diagnóstico no print) e estado do host.
    private long touchSeq;
    private long sentDown, sentMove, sentUp, sentDropped;
    private volatile boolean hostAccKnown;
    private volatile boolean hostAcc;
    private volatile boolean hostAccSettings;
    /** Eclipse com gamepad de verdade via Shizuku ativo: botões e
     *  analógicos vão como eventos de gamepad, não como toques. */
    private volatile boolean hostPad;
    private volatile String hostAudioStatus = "";
    private StreamSettings settings;
    private AudioPlayer audioPlayer;
    private Button settingsItem;
    // Atalhos rápidos fixos no topo do menu ⋮ (qualidade/fps/som),
    // aplicados na hora sem desconectar.
    private final Button[] qualityChips = new Button[3];
    private final Button[] fpsChips = new Button[2];
    private final Button[] bitrateChips = new Button[5];
    private Button soundChip;
    private Button menuButton;
    private int appliedThemeMode = -1;
    private long lastMenuTouchMs;
    private String lastSentSettings = "";
    private double lastJitterDelay;
    private double lastJitterEmitted;
    private double lastDecodeTime;
    private double lastFramesDecoded;
    private volatile long hostCmdRec, hostCmdInj, hostCmdCanc;
    // Diagnóstico do limitador do host (guarda de latência/alvo):
    // o print mostra se quem limita é a guarda, a CPU ou a rede.
    private volatile int hostGuardLevel = -1;
    private volatile String hostGuardReason = "";
    private volatile String hostLimitation = "";
    private volatile double hostTargetMbps = -1;
    /** Encode e fila de envio medidos no Eclipse (host-status):
     *  entram na estimativa de input lag total do overlay. */
    private volatile double hostEncodeMs = -1;
    private volatile double hostPacerMs = -1;
    private boolean accWarningShowing;
    private final java.util.Map<Integer, Long> lastMoveMs = new java.util.HashMap<>();
    private final java.util.Map<Integer, float[]> pendingMove = new java.util.HashMap<>();
    private boolean moveFlushPosted;
    private TextView statsText;
    private boolean statsVisible;
    private long lastBytesReceived;
    private long lastStatsMs;
    private View pinOverlay;
    private WifiManager.WifiLock wifiLock;
    private volatile int signalingGeneration;
    private Button profileButton;
    private SeekBar alphaBar;
    private TextView diagText;

    // Diagnóstico visível: onde a conexão parou (para print).
    private final Handler diagHandler = new Handler(Looper.getMainLooper());
    private long connectStartMs;
    private volatile boolean paired;
    private volatile boolean needCapture;
    private volatile boolean captureAuthorized;
    private volatile boolean offerReceived;
    private volatile boolean answerSent;
    private volatile String iceState = "—";
    private volatile String pcState = "—";
    private volatile String dcState = "—";
    private volatile boolean failed;
    // Contadores ICE: o print mostra se o problema é troca de
    // candidatos (env/rec zerados) ou roteamento (trocou, não fecha).
    private volatile int iceLocalSent;
    private volatile int iceRemoteReceived;
    private volatile int iceRemoteApplied;
    private volatile int iceRewritten;
    /** Candidatos host 100.x (TUN do Tailscale) enviados/recebidos e
     *  descartados pelo filtro do modo Tailscale: sem candidato da
     *  TUN o ICE não fecha de fora de casa. */
    private volatile int iceLocalTailscale;
    private volatile int iceRemoteTailscale;
    /** Filtrados no ANÚNCIO (locais fora da TUN) x na RECEPÇÃO (do
     *  Eclipse fora da TUN): rótulo único misturava os dois no print. */
    private volatile int iceDroppedLocal;
    private volatile int iceDroppedRemote;
    private volatile String iceGatheringStr = "—";
    /** Versão do Eclipse (vem no hello-ok): prova se o host está
     *  atualizado. Vazia = Eclipse antigo, sem o campo. */
    private volatile String peerVersion = "";
    private volatile boolean iceFallbackLocal;
    private volatile boolean iceFallbackRemote;
    /** Relay UDP da TUN (candidato sintético host100) quando o WebRTC
     *  não coleta a TUN neste aparelho — ver TunUdpRelay. Foi o caso
     *  do teste de 24/12 23:33: Eclipse anunciou host100, o Luar só
     *  candidatos fora da TUN e o ICE ficou em checking. */
    private final TunUdpRelay tunRelay = new TunUdpRelay();
    private volatile boolean iceRelayActive;
    /** Último candidato host local coletado: molde do sintético e
     *  endereço:porta do socket ICE real para o relay. */
    private volatile IceCandidate lastLocalCandidate;
    /** Retidos pelo filtro do modo Tailscale: se nenhum host100
     *  aparecer, são anunciados/aplicados mesmo assim (fallback) —
     *  o filtro é preferência, não parede que deixa o ICE sem
     *  candidato nenhum (print de 24/12 23:15: rec 0 no Eclipse). */
    private final List<IceCandidate> bufferedLocalIce = new ArrayList<>();
    private final List<IceCandidate> bufferedRemoteIce = new ArrayList<>();
    private volatile boolean remoteFlushScheduled;
    /** Anúncio garantido no modo Tailscale (print de 24/12 23:50:
     *  Eclipse rec 0 — nenhum candidato nosso chegou). O anúncio não
     *  pode depender só do fim da coleta nem de um timer único:
     *  ensureAnnounced() roda no tick de diagnóstico, anuncia o
     *  relay assim que há molde, re-anuncia o sintético a cada 8s
     *  enquanto o ICE não fecha e solta os retidos como último
     *  recurso. Contadores só sobem com envio confirmado. */
    private volatile int iceLocalRelay;
    private volatile int iceReannounced;
    private volatile int iceSendFailures;
    private volatile int iceRemoteDup;
    private volatile long lastRemoteCandidateMs;
    private volatile long lastAnnounceMs;
    private volatile long lastAnnounceAttemptMs;
    private volatile long roundStartMs;
    private volatile boolean bufferedFlushed;
    private volatile String relayAnnouncedCandidate;
    private volatile IceCandidate relayAnnouncedMolde;
    private volatile String tunIpSource = "—";
    private volatile String relayFailReason = "";
    private final Set<String> seenRemoteCandidates = new HashSet<>();
    /** IP real do Eclipse (do socket de sinalização), para reescrever
     *  candidatos mascarados via mDNS ("xxxx.local"). */
    private volatile String peerIp;
    private WifiManager.MulticastLock multicastLock;
    private volatile boolean iceRestartUsed;
    // Reconexão automática: caiu (Wi-Fi oscilou, host reiniciou,
    // ICE falhou), volta sozinho ao mesmo host com o PIN da sessão,
    // espera crescente, sem voltar à lista. Sair no menu desiste.
    private volatile boolean everPaired;
    /** Entrou pelo auto-conectar ao abrir: se o host não responder
     *  rápido, volta para a lista em vez de insistir. */
    private boolean autoConnect;
    private Button cancelButton;
    private volatile boolean shortcutsShown;
    private volatile int reconnectAttempt;
    private volatile boolean reconnectScheduled;
    private static final int MAX_RECONNECT = 8;
    private static final long[] RECONNECT_DELAYS_MS =
            {2_000, 5_000, 10_000, 15_000, 20_000, 30_000, 30_000, 30_000};
    private volatile long iceWaitStartMs;

    private EglBase eglBase;
    private PeerConnectionFactory factory;
    private PeerConnection peerConnection;
    private DataChannel dataChannel;
    /** Canal rápido (sem ordem/retransmissão) só para moves. */
    private DataChannel fastChannel;
    private VideoTrack remoteTrack;
    private boolean remoteDescriptionSet;
    private final List<IceCandidate> pendingIce = new ArrayList<>();

    private Socket socket;
    private BufferedWriter out;
    private volatile boolean running = true;
    private int frameWidth, frameHeight;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        appliedThemeMode = Ui.themeMode(this);
        settings = StreamSettings.load(this);
        statsVisible = settings.statsOverlay;
        android.content.Intent intent = getIntent();
        host = intent != null ? intent.getStringExtra("host") : null;
        port = intent != null ? intent.getIntExtra("port", MainActivity.PORT)
                : MainActivity.PORT;
        pin = intent != null ? intent.getStringExtra("pin") : null;
        autoConnect = intent != null && intent.getBooleanExtra("auto", false);
        // PIN é opcional: vazio conecta direto; se o Eclipse exigir,
        // esta tela pede o PIN e tenta de novo.
        if (pin == null) pin = "";
        if (host == null || host.trim().isEmpty()
                || (!pin.isEmpty() && pin.length() != 4)) {
            Toast.makeText(this, "IP ou PIN inválido. Volte e tente de novo.",
                    Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        if (getWindow() != null) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        // NÃO esconder as barras aqui: antes do setContentView o DecorView
        // ainda é nulo em alguns aparelhos (ex.: POCO/HyperOS) e
        // getInsetsController() derruba a activity com NullPointerException.
        // O modo imersivo é aplicado após o setContentView e ao ganhar foco.

        // WebRTC primeiro (carrega a lib nativa), só depois EglBase/renderer.
        // Qualquer falha aqui vira mensagem na tela, nunca fecha o app.
        try {
            ensureWebRtcInitialized(this);
        } catch (Throwable t) {
            Log.e(TAG, "inicializar WebRTC", t);
            showFatalError("Não foi possível iniciar o vídeo neste aparelho.\n"
                    + detail(t));
            return;
        }

        FrameLayout root = new FrameLayout(this);
        rootLayout = root;
        root.setBackgroundColor(Color.BLACK);

        try {
            eglBase = EglBase.create();
            renderer = new SurfaceViewRenderer(this);
            renderer.init(eglBase.getEglBaseContext(), new RendererCommon.RendererEvents() {
            @Override public void onFirstFrameRendered() {
                runOnUiThread(() -> {
                    firstFrameRendered = true;
                    if (cancelButton != null) {
                        cancelButton.setVisibility(View.GONE);
                    }
                    if (statusText != null && !overlayVisible()) {
                        statusText.setVisibility(View.GONE);
                    }
                    if (diagText != null) diagText.setVisibility(View.GONE);
                    startStatsPolling();
                });
            }
            @Override public void onFrameResolutionChanged(int w, int h, int rotation) {
                // O WebRTC já entrega w/h ROTACIONADOS (getRotatedWidth/
                // Height): trocar de novo aqui invertia retrato/paisagem
                // e a área de toque não batia com a imagem.
                if (w <= 0 || h <= 0) return;
                frameWidth = w;
                frameHeight = h;
                runOnUiThread(() -> {
                    updateVideoRect();
                    applyOrientation();
                });
            }
            });
        } catch (Throwable t) {
            Log.e(TAG, "criar renderer", t);
            showFatalError("Não foi possível preparar a tela de vídeo.\n" + detail(t));
            return;
        }
        renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT);
        renderer.setEnableHardwareScaler(true);
        // Sem redução de fps na renderização: mostra tudo que chega.
        renderer.disableFpsReduction();
        // Aspect-fit de verdade: o renderer se mede na proporção do
        // vídeo (barras pretas, nunca estica) e fica CENTRADO — sem a
        // gravidade ele ancorava no canto superior esquerdo.
        FrameLayout.LayoutParams rendererLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        rendererLp.gravity = Gravity.CENTER;
        root.addView(renderer, rendererLp);

        gamepad = new GamepadView(this);
        gamepad.setCommandListener(this::routeTouchCommand);
        gamepad.setStateListener(new GamepadView.StateListener() {
            @Override public void onButton(int controlId, boolean down) {
                BtGamepad bt = btGamepad;
                if (bt != null && bt.isConnected()) {
                    bt.setButton(controlId, down);
                } else if (hostPad) {
                    // Gamepad via Shizuku no host: botão pelo canal
                    // confiável (down/up não podem se perder).
                    try {
                        sendCommand(new JSONObject()
                                .put("t", "pad").put("b", controlId)
                                .put("d", down));
                    } catch (Throwable ignored) {}
                }
            }
            @Override public void onStick(int controlId, float dx, float dy) {
                BtGamepad bt = btGamepad;
                if (bt != null && bt.isConnected()) {
                    bt.setStick(controlId, dx, dy);
                } else if (hostPad) {
                    // Analógico pelo canal rápido (valor novo substitui
                    // o perdido, igual aos moves de toque).
                    try {
                        JSONObject cmd = new JSONObject()
                                .put("t", "pad-axis").put("s", controlId)
                                .put("x", dx).put("y", dy);
                        DataChannel channel = fastChannel != null
                                && fastChannel.state()
                                        == DataChannel.State.OPEN
                                ? fastChannel : dataChannel;
                        sendJson(channel, cmd);
                    } catch (Throwable ignored) {}
                }
            }
        });
        root.addView(gamepad, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        // Modo touch salvo: botões virtuais ocultos, tela inteira de toque.
        boolean padVisible = getSharedPreferences("luar-stream", MODE_PRIVATE)
                .getBoolean("pad-visible", true);
        gamepad.setPadVisible(padVisible);
        // Gamepad Bluetooth ficou ligado da última vez: religa sozinho
        // (o host pareado costuma reconectar sem parear de novo).
        if (getSharedPreferences("luar-stream", MODE_PRIVATE)
                .getBoolean("bt-gamepad", false)) {
            btWanted = true;
            diagHandler.post(() -> enableBtGamepad(false));
        }

        statusText = Ui.text(this, "Conectando ao Eclipse…", 18, Color.WHITE, true);
        statusText.setGravity(Gravity.CENTER);
        statusText.setBackground(Ui.rounded(Color.argb(170, 13, 59, 36), 0, 16, this));
        statusText.setPadding(Ui.dp(this, 24), Ui.dp(this, 16), Ui.dp(this, 24), Ui.dp(this, 16));
        FrameLayout.LayoutParams statusLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        statusLp.gravity = Gravity.CENTER;
        root.addView(statusText, statusLp);
        if (autoConnect) {
            statusText.setText("Conectando automaticamente ao Eclipse…");
        }
        // Cancelar visível durante a tentativa (principalmente no
        // auto-conectar): volta para a lista de aparelhos.
        cancelButton = Ui.ghostButton(this, "✕  Cancelar e voltar à lista");
        FrameLayout.LayoutParams cancelLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT);
        cancelLp.gravity = Gravity.TOP | Gravity.START;
        cancelLp.leftMargin = Ui.dp(this, 14);
        cancelLp.topMargin = Ui.dp(this, 14);
        cancelButton.setLayoutParams(cancelLp);
        cancelButton.setOnClickListener(v -> finish());
        root.addView(cancelButton);

        // Só o botão ⋮ no canto fica sobre o jogo; o resto é menu.
        root.addView(buildMenuButton());
        menuPanel = buildMenuPanel();
        menuPanel.setVisibility(View.GONE);
        root.addView(menuPanel);
        editPanel = buildEditPanel();
        editPanel.setVisibility(View.GONE);
        root.addView(editPanel);

        diagText = Ui.text(this, "", 11, Color.WHITE, false);
        diagText.setBackground(Ui.rounded(Color.argb(160, 0, 0, 0), 0, 10, this));
        diagText.setPadding(Ui.dp(this, 10), Ui.dp(this, 6),
                Ui.dp(this, 10), Ui.dp(this, 6));
        diagText.setClickable(false);
        diagText.setVisibility(View.GONE);
        FrameLayout.LayoutParams diagLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT);
        diagLp.gravity = Gravity.BOTTOM | Gravity.START;
        diagLp.leftMargin = Ui.dp(this, 10);
        diagLp.bottomMargin = Ui.dp(this, 10);
        root.addView(diagText, diagLp);

        // Estatísticas do vídeo (menu ⋮): fps, Mbps, descartados etc.
        statsText = Ui.text(this, "", 12, Color.WHITE, false);
        statsText.setBackground(Ui.rounded(Color.argb(170, 0, 0, 0), 0, 10, this));
        statsText.setPadding(Ui.dp(this, 10), Ui.dp(this, 6),
                Ui.dp(this, 10), Ui.dp(this, 6));
        statsText.setClickable(false);
        statsText.setVisibility(statsVisible ? View.VISIBLE : View.GONE);
        if (statsVisible) statsText.setText("📊 Coletando estatísticas…");
        FrameLayout.LayoutParams statsLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT);
        statsLp.gravity = Gravity.BOTTOM | Gravity.START;
        statsLp.leftMargin = Ui.dp(this, 10);
        statsLp.bottomMargin = Ui.dp(this, 10);
        root.addView(statsText, statsLp);

        setContentView(root);
        hideSystemBars();
        // Sem MulticastLock o Android filtra o multicast e nomes mDNS
        // (candidatos ICE ".local") não resolvem nesta tela.
        try {
            WifiManager wifi = (WifiManager) getApplicationContext()
                    .getSystemService(WIFI_SERVICE);
            if (wifi != null) {
                multicastLock = wifi.createMulticastLock("luar-stream");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
                // Wi-Fi de baixa latência: a economia de energia do
                // rádio é causa clássica de engasgo em streaming.
                wifiLock = wifi.createWifiLock(
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "luar:stream");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            }
        } catch (Throwable t) {
            Log.w(TAG, "multicast lock", t);
        }
        // Girar o Luar (automático ou travado) muda o tamanho da tela:
        // a área do vídeo/toque precisa ser recalculada a cada layout.
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> {
            if (r - l != orr - ol || b - t != ob - ot) updateVideoRect();
        });
        applyStatsOverlay();
        applyPadAlphaQuick();
        if (settings.audioOn) startAudioPlayer();
        scheduleMenuAutoHide();
        orientMode = getSharedPreferences("luar-stream", MODE_PRIVATE)
                .getInt("orient-mode", 0);
        fillScreen = getSharedPreferences("luar-stream", MODE_PRIVATE)
                .getBoolean("fill-screen", true);
        applyOrientation();
        root.post(this::updateVideoRect);
        connectStartMs = System.currentTimeMillis();
        startDiagTimer();
        connectSignaling();
    }

    private static String detail(Throwable t) {
        String m = t.getMessage();
        return "(" + t.getClass().getSimpleName()
                + (m != null && !m.isEmpty() ? ": " + m : "") + ")";
    }

    /** Erro grave de inicialização: mostra a causa e um botão para voltar. */
    private void showFatalError(String message) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Ui.BG);
        root.setPadding(Ui.dp(this, 28), Ui.dp(this, 28), Ui.dp(this, 28), Ui.dp(this, 28));
        TextView text = Ui.text(this, message, 17, Ui.TEXT, true);
        text.setGravity(Gravity.CENTER);
        root.addView(text);
        Button back = Ui.primaryButton(this, "Voltar");
        back.setOnClickListener(v -> finish());
        root.addView(back);
        setContentView(root);
    }

    // ------------------------------------------------------------------- UI

    /** Único elemento sobre o jogo: botão ⋮ no canto superior. */
    private View buildMenuButton() {
        Button button = new Button(this);
        menuButton = button;
        button.setText("⋮");
        button.setTextSize(22);
        button.setTextColor(Ui.PRIMARY_DARK);
        button.setAllCaps(false);
        button.setBackground(Ui.rounded(Ui.withAlpha(Ui.SURFACE, 205), Ui.BORDER, 999, this));
        button.setPadding(Ui.dp(this, 14), Ui.dp(this, 2),
                Ui.dp(this, 14), Ui.dp(this, 6));
        button.setOnClickListener(v -> {
            lastMenuTouchMs = System.currentTimeMillis();
            boolean show = menuPanel.getVisibility() != View.VISIBLE;
            if (show) refreshMenuLabels();
            menuPanel.setVisibility(show ? View.VISIBLE : View.GONE);
            scheduleMenuAutoHide();
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.topMargin = Ui.dp(this, 8);
        lp.rightMargin = Ui.dp(this, 8);
        button.setLayoutParams(lp);
        return button;
    }

    /**
     * Menu ⋮ da transmissão. Configurações e os atalhos rápidos
     * (qualidade/fps/som) ficam FIXOS no topo — antes o painel tinha
     * 11 itens sem rolagem e, em paisagem, os últimos (justamente
     * Configurações e Sair) caíam fora da tela: parecia que só dava
     * para mexer na resolução desconectando. O restante rola.
     */
    private LinearLayout buildMenuPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(Ui.rounded(Ui.withAlpha(Ui.SURFACE, 242), Ui.BORDER, 20, this));
        panel.setPadding(Ui.dp(this, 8), Ui.dp(this, 8),
                Ui.dp(this, 8), Ui.dp(this, 8));

        // Entrada direta e óbvia, sem desconectar: o diálogo abre
        // sobre a transmissão e fechar volta ao vídeo.
        settingsItem = menuItem("⚙️  Configurações (resolução, som, overlay…)",
                v -> StreamSettings.showDialog(this, settings,
                        this::onSettingsChanged));
        settingsItem.setTextColor(Ui.isDark() ? Color.BLACK : Color.WHITE);
        settingsItem.setBackground(Ui.rounded(Ui.PRIMARY, 0, 14, this));
        panel.addView(settingsItem);

        // Atalhos rápidos: qualidade, fps e som, sem abrir a tela
        // cheia de configurações e sem fechar o menu.
        panel.addView(quickLabel("Qualidade do vídeo (aplica na hora)"));
        LinearLayout qualityRow = quickRow();
        int[] qualities = {960, 1600, 2400};
        for (int i = 0; i < qualities.length; i++) {
            final int q = qualities[i];
            qualityChips[i] = quickChip(q + "p", v -> {
                if (settings == null) return;
                settings.quality = q;
                settings.save(this);
                onSettingsChanged(settings);
            });
            qualityRow.addView(qualityChips[i]);
        }
        panel.addView(qualityRow);

        LinearLayout fpsSoundRow = quickRow();
        int[] fpsOptions = {30, 60};
        for (int i = 0; i < fpsOptions.length; i++) {
            final int f = fpsOptions[i];
            fpsChips[i] = quickChip(f + " fps", v -> {
                if (settings == null) return;
                settings.fps = f;
                settings.save(this);
                onSettingsChanged(settings);
            });
            fpsSoundRow.addView(fpsChips[i]);
        }
        soundChip = quickChip("", v -> {
            if (settings == null) return;
            settings.audioOn = !settings.audioOn;
            settings.save(this);
            onSettingsChanged(settings);
        });
        fpsSoundRow.addView(soundChip);
        panel.addView(fpsSoundRow);

        // Atalho rápido de bitrate, incluindo o Máximo de 15 Mbps:
        // aplica na hora, sem desconectar e sem fechar o menu.
        panel.addView(quickLabel("Bitrate máximo (aplica na hora)"));
        LinearLayout bitrateRow = quickRow();
        String[] bitrateLabels = {"Auto", "Baixo", "Médio", "Alto", "15 Mbps"};
        for (int i = 0; i < bitrateLabels.length; i++) {
            final int mode = i;
            bitrateChips[i] = quickChip(bitrateLabels[i], v -> {
                if (settings == null) return;
                settings.bitrateMode = mode;
                settings.save(this);
                onSettingsChanged(settings);
                if (mode == 4 && settings.quality <= 960) {
                    Toast.makeText(this,
                            "15 Mbps em 960p: acima de ~6 Mbps não "
                                    + "melhora a imagem e pode aumentar "
                                    + "a latência em Wi-Fi fraco.",
                            Toast.LENGTH_LONG).show();
                }
            });
            bitrateChips[i].setTextSize(12);
            bitrateRow.addView(bitrateChips[i]);
        }
        panel.addView(bitrateRow);

        // Restante do menu rolável, com altura máxima da tela: nada
        // fica fora do alcance em paisagem nem em retrato.
        LinearLayout rest = new LinearLayout(this);
        rest.setOrientation(LinearLayout.VERTICAL);
        rest.addView(menuItem("←  Voltar", v -> globalAction("back")));
        rest.addView(menuItem("⌂  Início", v -> globalAction("home")));
        rest.addView(menuItem("▦  Recentes", v -> globalAction("recents")));
        padToggleItem = menuItem("", v -> togglePad());
        rest.addView(padToggleItem);
        editMenuItem = menuItem("✏️  Editar controle",
                v -> setEditMode(!gamepad.isEditMode()));
        rest.addView(editMenuItem);
        statsItem = menuItem("", v -> toggleStats());
        rest.addView(statsItem);
        btItem = menuItem("", v -> toggleBtGamepad());
        rest.addView(btItem);
        shizukuPadItem = menuItem("", v -> Toast.makeText(this,
                hostPad
                        ? "🕹️ Gamepad via Shizuku ativo no Eclipse: os "
                                + "botões vão direto para o jogo, sem "
                                + "posicionar sobre a tela."
                        : "🕹️ Gamepad via Shizuku desligado. No Eclipse, "
                                + "ligue o interruptor no cartão Shizuku "
                                + "(precisa do app Shizuku ativado lá).",
                Toast.LENGTH_LONG).show());
        rest.addView(shizukuPadItem);
        orientItem = menuItem("", v -> cycleOrientation());
        rest.addView(orientItem);
        fillItem = menuItem("", v -> toggleFill());
        rest.addView(fillItem);
        rest.addView(menuItem("✕  Sair", v -> finish()));

        ScrollView scroll = new ScrollView(this) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                // Nunca mais alto que a tela (menos o botão ⋮ e as
                // margens): o excedente rola em vez de sumir.
                int maxH = getResources().getDisplayMetrics().heightPixels
                        - Ui.dp(StreamActivity.this, 262);
                int capped = MeasureSpec.makeMeasureSpec(
                        Math.max(Ui.dp(StreamActivity.this, 96), maxH),
                        MeasureSpec.AT_MOST);
                super.onMeasure(widthSpec,
                        MeasureSpec.getSize(heightSpec) > 0
                                && MeasureSpec.getSize(heightSpec)
                                        < MeasureSpec.getSize(capped)
                                ? heightSpec : capped);
            }
        };
        scroll.setVerticalScrollBarEnabled(true);
        scroll.addView(rest);
        panel.addView(scroll);
        refreshMenuLabels();

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.topMargin = Ui.dp(this, 60);
        lp.rightMargin = Ui.dp(this, 8);
        panel.setLayoutParams(lp);
        return panel;
    }

    private TextView quickLabel(String label) {
        TextView t = Ui.text(this, label, 13, Ui.MUTED, true);
        t.setPadding(Ui.dp(this, 6), Ui.dp(this, 8), 0, Ui.dp(this, 2));
        return t;
    }

    private LinearLayout quickRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Ui.dp(this, 290), LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(this, 3), 0, Ui.dp(this, 3));
        row.setLayoutParams(lp);
        return row;
    }

    /** Chip de atalho rápido: aplica sem fechar o menu. */
    private Button quickChip(String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setPadding(Ui.dp(this, 4), Ui.dp(this, 6),
                Ui.dp(this, 4), Ui.dp(this, 6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(Ui.dp(this, 3), 0, Ui.dp(this, 3), 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> {
            lastMenuTouchMs = System.currentTimeMillis();
            listener.onClick(v);
            refreshMenuLabels();
            scheduleMenuAutoHide();
        });
        return b;
    }

    private void styleQuickChip(Button chip, boolean selected) {
        if (chip == null) return;
        chip.setTextColor(selected
                ? (Ui.isDark() ? Color.BLACK : Color.WHITE)
                : Ui.PRIMARY_DARK);
        chip.setBackground(Ui.rounded(
                selected ? Ui.PRIMARY : Ui.CHIP, 0, 14, this));
    }

    private Button menuItem(String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(15);
        b.setTextColor(Ui.PRIMARY_DARK);
        b.setAllCaps(false);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setBackground(Ui.rounded(Ui.CHIP, 0, 14, this));
        b.setPadding(Ui.dp(this, 16), Ui.dp(this, 8),
                Ui.dp(this, 16), Ui.dp(this, 8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Ui.dp(this, 290), LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(this, 3), 0, Ui.dp(this, 3));
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> {
            menuPanel.setVisibility(View.GONE);
            listener.onClick(v);
        });
        return b;
    }

    private void refreshMenuLabels() {
        if (settings != null) {
            int[] qualities = {960, 1600, 2400};
            for (int i = 0; i < qualityChips.length; i++) {
                styleQuickChip(qualityChips[i],
                        settings.quality == qualities[i]);
            }
            int[] fpsOptions = {30, 60};
            for (int i = 0; i < fpsChips.length; i++) {
                styleQuickChip(fpsChips[i], settings.fps == fpsOptions[i]);
            }
            for (int i = 0; i < bitrateChips.length; i++) {
                styleQuickChip(bitrateChips[i], settings.bitrateMode == i);
            }
            if (soundChip != null) {
                soundChip.setText(settings.audioOn
                        ? "🔊 Som ligado" : "🔇 Som desligado");
                styleQuickChip(soundChip, settings.audioOn);
            }
        }
        if (padToggleItem != null && gamepad != null) {
            padToggleItem.setText(gamepad.isPadVisible()
                    ? "🎮  Ocultar botões (modo touch)"
                    : "🎮  Mostrar botões virtuais");
        }
        if (editMenuItem != null && gamepad != null) {
            editMenuItem.setText(gamepad.isEditMode()
                    ? "✏️  Editando controle…"
                    : "✏️  Editar controle");
        }
        if (statsItem != null) {
            statsItem.setText(statsVisible
                    ? "📊  Ocultar estatísticas"
                    : "📊  Estatísticas do vídeo");
        }
        if (orientItem != null) {
            orientItem.setText(orientMode == 1
                    ? "🔄  Orientação: horizontal (travado)"
                    : orientMode == 2
                            ? "🔄  Orientação: vertical (travado)"
                            : "🔄  Orientação: gira com o host");
        }
        if (fillItem != null) {
            fillItem.setText(fillScreen
                    ? "🖼️  Preencher tela (paisagem): ligado"
                    : "🖼️  Preencher tela (paisagem): desligado");
        }
        if (btItem != null) {
            btItem.setText(btWanted
                    ? "🕹️  Gamepad Bluetooth: ligado"
                            + (btGamepad != null && btGamepad.isConnected()
                                    ? " (conectado)" : " (aguardando host)")
                    : "🕹️  Gamepad Bluetooth: desligado");
        }
        if (shizukuPadItem != null) {
            shizukuPadItem.setText(hostPad
                    ? "🕹️  Gamepad via Shizuku (host): ativo ✓"
                    : "🕹️  Gamepad via Shizuku (host): desligado");
        }
    }

    /**
     * Modo de estado (botões/analógicos como gamepad, não como toque):
     * ligado quando o Bluetooth HID está conectado OU quando o Eclipse
     * tem o gamepad via Shizuku ativo. Fora isso, toque sobre a tela.
     */
    private void updatePadMode() {
        boolean btConnected = btGamepad != null && btGamepad.isConnected();
        if (gamepad != null) gamepad.setBtMode(btConnected || hostPad);
        refreshMenuLabels();
    }

    // ------------------------------------------------------- orientação

    /**
     * Host em retrato não pode virar imagem esticada no Luar horizontal:
     * no modo automático a tela do Luar gira junto com o host (retrato
     * → retrato, paisagem → paisagem), usando a proporção real do
     * quadro recebido. Travado, mantém a orientação escolhida e o
     * vídeo entra com barras pretas (aspect-fit), sem esticar.
     */
    private void applyOrientation() {
        int wanted;
        if (orientMode == 1) {
            wanted = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
        } else if (orientMode == 2) {
            wanted = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
        } else if (frameWidth > 0 && frameHeight > frameWidth) {
            wanted = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
        } else {
            wanted = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
        }
        if (wanted != lastRequestedOrientation) {
            lastRequestedOrientation = wanted;
            try { setRequestedOrientation(wanted); } catch (Throwable ignored) {}
        }
    }

    private void cycleOrientation() {
        orientMode = (orientMode + 1) % 3;
        getSharedPreferences("luar-stream", MODE_PRIVATE)
                .edit().putInt("orient-mode", orientMode).apply();
        applyOrientation();
        refreshMenuLabels();
        Toast.makeText(this, orientMode == 1
                        ? "Orientação travada na horizontal (barras pretas se o host estiver em pé)"
                        : orientMode == 2
                                ? "Orientação travada na vertical"
                                : "Orientação automática — gira junto com o host",
                Toast.LENGTH_LONG).show();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean wasDark = Ui.isDark();
        Ui.applyTheme(this);
        if (wasDark != Ui.isDark()) rebuildMenuChrome();
        // configChanges no manifest: girar não recria a tela nem
        // reconecta; só recalcula a área do vídeo/toque.
        hideSystemBars();
        if (rootLayout != null) rootLayout.post(this::updateVideoRect);
    }

    // ------------------------------------------------- gamepad Bluetooth

    /**
     * Modo opcional: o Luar vira um controle Bluetooth HID de verdade
     * para o host (o "XInput" do Android, sem root). Vídeo continua
     * pelo Wi-Fi; botões/analógicos vão por Bluetooth e os jogos que
     * suportam gamepad reconhecem como controle físico. Desligado, tudo
     * volta a ser toque injetado sobre a tela (padrão).
     */
    private void toggleBtGamepad() {
        if (btWanted) {
            btWanted = false;
            getSharedPreferences("luar-stream", MODE_PRIVATE)
                    .edit().putBoolean("bt-gamepad", false).apply();
            if (btGamepad != null) btGamepad.stop();
            updatePadMode();
            btDetail = "";
            refreshMenuLabels();
            Toast.makeText(this, "Gamepad Bluetooth desligado — "
                    + "controles voltam a ser toque na tela",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        btWanted = true;
        getSharedPreferences("luar-stream", MODE_PRIVATE)
                .edit().putBoolean("bt-gamepad", true).apply();
        enableBtGamepad(true);
        refreshMenuLabels();
    }

    private void enableBtGamepad(boolean interactive) {
        try {
            if (Build.VERSION.SDK_INT >= 31
                    && (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                            != PackageManager.PERMISSION_GRANTED
                        || checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE)
                            != PackageManager.PERMISSION_GRANTED)) {
                if (interactive) {
                    requestPermissions(new String[]{
                            Manifest.permission.BLUETOOTH_CONNECT,
                            Manifest.permission.BLUETOOTH_ADVERTISE}, 77);
                }
                return;
            }
            if (btGamepad == null) {
                btGamepad = new BtGamepad(this, (registered, connected, detail) -> {
                    btDetail = detail;
                    updatePadMode();
                    if (connected) {
                        Toast.makeText(this, "🕹️ Gamepad Bluetooth conectado — "
                                + "os jogos veem um controle de verdade",
                                Toast.LENGTH_LONG).show();
                    } else if (interactive && registered) {
                        Toast.makeText(this, "🕹️ No Eclipse: Configurações > "
                                + "Bluetooth > parear com este aparelho. "
                                + "Depois os jogos reconhecem o controle.",
                                Toast.LENGTH_LONG).show();
                    }
                });
            }
            if (!btGamepad.bluetoothOn()) {
                if (interactive) {
                    startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
                    Toast.makeText(this, "Ligue o Bluetooth e toque de novo "
                            + "em Gamepad Bluetooth", Toast.LENGTH_LONG).show();
                }
                return;
            }
            btGamepad.start();
            if (interactive) {
                // Visível para o host achar e parear (5 min).
                try {
                    Intent discoverable = new Intent(
                            BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
                    discoverable.putExtra(
                            BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300);
                    startActivity(discoverable);
                } catch (Throwable ignored) {}
                offerBondedHost();
            }
        } catch (Throwable t) {
            Log.w(TAG, "gamepad Bluetooth", t);
            Toast.makeText(this, "Não foi possível iniciar o gamepad "
                    + "Bluetooth neste aparelho", Toast.LENGTH_LONG).show();
        }
    }

    /** Já pareou antes? Oferece reconectar direto no host conhecido. */
    private void offerBondedHost() {
        try {
            if (btGamepad == null) return;
            java.util.List<BluetoothDevice> bonded = btGamepad.bondedDevices();
            if (bonded.isEmpty()) return;
            String[] names = new String[bonded.size() + 1];
            for (int i = 0; i < bonded.size(); i++) {
                String name = null;
                try { name = bonded.get(i).getName(); } catch (Throwable ignored) {}
                names[i] = name != null ? name : bonded.get(i).getAddress();
            }
            names[bonded.size()] = "Parear um aparelho novo (pelo Eclipse)";
            new AlertDialog.Builder(this, Ui.dialogTheme())
                    .setTitle("🕹️ Conectar o controle a qual aparelho?")
                    .setItems(names, (dialog, which) -> {
                        if (which < bonded.size() && btGamepad != null) {
                            btGamepad.connectBonded(bonded.get(which));
                        }
                    })
                    .setNegativeButton("Agora não", null)
                    .show();
        } catch (Throwable t) {
            Log.w(TAG, "oferecer host pareado", t);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
                                           String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 77 && btWanted) {
            boolean granted = grantResults.length > 0;
            for (int r : grantResults) {
                if (r != PackageManager.PERMISSION_GRANTED) granted = false;
            }
            if (granted) {
                enableBtGamepad(true);
            } else {
                btWanted = false;
                getSharedPreferences("luar-stream", MODE_PRIVATE)
                        .edit().putBoolean("bt-gamepad", false).apply();
                refreshMenuLabels();
                Toast.makeText(this, "Sem permissão de Bluetooth, o "
                        + "gamepad Bluetooth não liga", Toast.LENGTH_LONG).show();
            }
        }
    }

    /** Oculta/mostra os botões virtuais; oculto = tela inteira de toque
     *  direto. Preferência salva para as próximas sessões. */
    private void togglePad() {
        boolean visible = !gamepad.isPadVisible();
        gamepad.setPadVisible(visible);
        getSharedPreferences("luar-stream", MODE_PRIVATE)
                .edit().putBoolean("pad-visible", visible).apply();
        refreshMenuLabels();
        Toast.makeText(this, visible
                        ? "Botões virtuais visíveis"
                        : "Botões ocultos — mexa só com o toque na tela",
                Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------- PIN sob demanda

    private boolean pinPromptVisible() {
        return pinOverlay != null && pinOverlay.getVisibility() == View.VISIBLE;
    }

    /**
     * O Eclipse exige PIN (tentamos sem, ou o PIN estava errado): pede
     * aqui mesmo e reconecta com o PIN digitado, sem voltar à lista.
     */
    private void showPinPrompt(boolean wrongPin) {
        try {
            if (!running || rootLayout == null) return;
            if (pinOverlay != null) rootLayout.removeView(pinOverlay);
            if (statusText != null) statusText.setVisibility(View.GONE);

            FrameLayout dim = new FrameLayout(this);
            dim.setBackgroundColor(Color.argb(180, 0, 0, 0));
            LinearLayout card = Ui.card(this);
            card.addView(Ui.text(this, wrongPin
                    ? "PIN incorreto" : "Este Eclipse exige PIN",
                    20, Ui.TEXT, true));
            TextView info = Ui.text(this,
                    "Digite o PIN de 4 dígitos mostrado no Eclipse.",
                    15, Ui.MUTED, false);
            info.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 4));
            card.addView(info);
            EditText pinInput = new EditText(this);
            pinInput.setHint("PIN");
            pinInput.setInputType(InputType.TYPE_CLASS_NUMBER
                    | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
            pinInput.setTextSize(22);
            pinInput.setGravity(Gravity.CENTER);
            pinInput.setTextColor(Ui.TEXT);
            pinInput.setHintTextColor(Ui.MUTED);
            pinInput.setBackground(Ui.rounded(Ui.BG, Ui.BORDER, 14, this));
            pinInput.setPadding(Ui.dp(this, 16), Ui.dp(this, 12),
                    Ui.dp(this, 16), Ui.dp(this, 12));
            LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            inputLp.topMargin = Ui.dp(this, 10);
            pinInput.setLayoutParams(inputLp);
            card.addView(pinInput);
            Button connectButton = Ui.primaryButton(this, "Conectar");
            connectButton.setOnClickListener(v -> {
                String entered = pinInput.getText().toString().trim();
                if (entered.length() != 4) {
                    Toast.makeText(this, "PIN tem 4 dígitos.",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                pin = entered;
                pinOverlay.setVisibility(View.GONE);
                setStatus("Conectando ao Eclipse…");
                reconnectSignaling();
            });
            card.addView(connectButton);
            Button backButton = Ui.ghostButton(this, "Voltar");
            backButton.setOnClickListener(v -> finish());
            card.addView(backButton);

            FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                    Ui.dp(this, 420), FrameLayout.LayoutParams.WRAP_CONTENT);
            cardLp.gravity = Gravity.CENTER;
            dim.addView(card, cardLp);
            pinOverlay = dim;
            rootLayout.addView(dim, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            pinInput.requestFocus();
        } catch (Throwable t) {
            Log.w(TAG, "pedido de PIN", t);
            fail("Este Eclipse exige PIN. Volte e digite o PIN na tela inicial.");
        }
    }

    /**
     * Agenda reconexão automática ao mesmo host (IP + PIN da
     * sessão), com espera crescente. Mostra o estado sobre o
     * último quadro. Desiste após MAX_RECONNECT tentativas ou
     * quando ele toca em Sair (onDestroy limpa os callbacks).
     */
    private void scheduleReconnect(String reason) {
        if (!running || failed || pinPromptVisible()) return;
        runOnUiThread(() -> {
            if (!running || failed || reconnectScheduled) return;
            if (autoConnect && !everPaired && reconnectAttempt >= 1) {
                // Auto-conectar sem resposta: volta para a lista de
                // aparelhos (descoberta rodando), sem travar aqui.
                Toast.makeText(this, "O último Eclipse não respondeu — "
                        + "escolha um aparelho na lista.",
                        Toast.LENGTH_LONG).show();
                finish();
                return;
            }
            if (reconnectAttempt >= MAX_RECONNECT) {
                fail("Não consegui reconectar ao Eclipse após "
                        + MAX_RECONNECT + " tentativas.\nConfira se ele "
                        + "está transmitindo, na mesma rede Wi-Fi, e tente "
                        + "de novo pela lista de aparelhos.");
                return;
            }
            long delay = RECONNECT_DELAYS_MS[Math.min(reconnectAttempt,
                    RECONNECT_DELAYS_MS.length - 1)];
            reconnectAttempt++;
            reconnectScheduled = true;
            if (gamepad != null) {
                try { gamepad.releaseAll(); } catch (Throwable ignored) {}
            }
            String msg = "🔄 Reconectando ao Eclipse… tentativa "
                    + reconnectAttempt + "/" + MAX_RECONNECT
                    + " em " + (delay / 1000) + "s"
                    + (reason != null && !reason.isEmpty()
                            ? "\n(" + reason + ")" : "")
                    + "\nMenu ⋮ → Sair para desistir.";
            lastStatus = msg;
            if (statusText != null) {
                statusText.setText(msg);
                statusText.setVisibility(View.VISIBLE);
            }
            diagHandler.postDelayed(() -> {
                reconnectScheduled = false;
                if (running && !failed) reconnectSignaling();
            }, delay);
        });
    }

    /** Fecha a PeerConnection morta para a reconexão criar outra. */
    private synchronized void resetPeerConnection() {
        try {
            if (remoteTrack != null && renderer != null) {
                remoteTrack.removeSink(renderer);
            }
        } catch (Throwable ignored) {}
        remoteTrack = null;
        try { if (fastChannel != null) fastChannel.close(); } catch (Throwable ignored) {}
        try { if (fastChannel != null) fastChannel.dispose(); } catch (Throwable ignored) {}
        fastChannel = null;
        try { if (dataChannel != null) dataChannel.close(); } catch (Throwable ignored) {}
        try { if (dataChannel != null) dataChannel.dispose(); } catch (Throwable ignored) {}
        dataChannel = null;
        try { if (peerConnection != null) peerConnection.close(); } catch (Throwable ignored) {}
        try { if (peerConnection != null) peerConnection.dispose(); } catch (Throwable ignored) {}
        peerConnection = null;
        remoteDescriptionSet = false;
        synchronized (pendingIce) { pendingIce.clear(); }
        iceLocalSent = 0;
        iceRemoteReceived = 0;
        iceRemoteApplied = 0;
        iceRewritten = 0;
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
        synchronized (seenRemoteCandidates) { seenRemoteCandidates.clear(); }
        remoteFlushScheduled = false;
        synchronized (bufferedLocalIce) { bufferedLocalIce.clear(); }
        synchronized (bufferedRemoteIce) { bufferedRemoteIce.clear(); }
        // Factory nova a cada conexão re-enumera as redes (a TUN do
        // Tailscale pode ter subido depois); descartar a antiga para
        // o monitor de rede não acumular observadores mortos.
        try { if (factory != null) factory.dispose(); } catch (Throwable ignored) {}
        factory = null;
        iceState = "—";
        pcState = "—";
        dcState = "—";
    }

    /** Nova tentativa de sinalização (PIN ou reconexão automática). */
    private void reconnectSignaling() {
        resetPeerConnection();
        paired = false;
        needCapture = false;
        captureAuthorized = false;
        offerReceived = false;
        answerSent = false;
        failed = false;
        iceRestartUsed = false;
        iceWaitStartMs = 0;
        connectStartMs = System.currentTimeMillis();
        try { if (socket != null) socket.close(); } catch (Throwable ignored) {}
        socket = null;
        out = null;
        connectSignaling();
    }

    // ---------------------------------------------------- estatísticas do vídeo

    private void toggleStats() {
        statsVisible = !statsVisible;
        settings.statsOverlay = statsVisible;
        settings.save(this);
        if (statsText != null) {
            statsText.setVisibility(statsVisible ? View.VISIBLE : View.GONE);
            if (statsVisible && statsText.getText().length() == 0) {
                statsText.setText("📊 Coletando estatísticas…");
            }
        }
        lastBytesReceived = 0;
        lastStatsMs = 0;
        refreshMenuLabels();
    }

    private void startStatsPolling() {
        diagHandler.removeCallbacks(statsPoll);
        diagHandler.postDelayed(statsPoll, 1_000);
    }

    private final Runnable statsPoll = new Runnable() {
        @Override public void run() {
            if (!running) return;
            try {
                if (wifiLock != null && !wifiLock.isHeld()) wifiLock.acquire();
                if (multicastLock != null && !multicastLock.isHeld()) {
                    multicastLock.acquire();
                }
            } catch (Throwable ignored) {}
            PeerConnection pc = peerConnection;
            if (pc != null && statsVisible) {
                try {
                    pc.getStats(report -> {
                        try {
                            updateStats(report);
                        } catch (Throwable ignored) {}
                    });
                } catch (Throwable ignored) {}
            }
            diagHandler.postDelayed(this, 1_000);
        }
    };

    /**
     * Linha de estatísticas para o print mostrar o gargalo: fps e Mbps
     * baixos com muitos descartados/perdidos = rede; fps baixo com rede
     * folgada = encode/decode. Inclui codec/decoder, jitter, NACK/PLI
     * e congelamentos.
     */
    /** Estado do limitador de vídeo do Eclipse (host-status). */
    private void applyHostVideoStatus(JSONObject msg) {
        if (msg.has("guard")) hostGuardLevel = msg.optInt("guard", 0);
        hostGuardReason = msg.optString("guardReason", "");
        hostLimitation = msg.optString("limitation", "");
        if (msg.has("targetMbps")) {
            hostTargetMbps = msg.optDouble("targetMbps", -1);
        }
        if (msg.has("encodeMs")) {
            hostEncodeMs = msg.optDouble("encodeMs", -1);
        }
        if (msg.has("pacerMs")) {
            hostPacerMs = msg.optDouble("pacerMs", -1);
        }
    }

    private void updateStats(RTCStatsReport report) {
        Map<String, Object> inbound = null;
        String codec = null;
        Double rttMs = null;
        for (RTCStats stats : report.getStatsMap().values()) {
            Map<String, Object> m = stats.getMembers();
            switch (stats.getType()) {
                case "inbound-rtp":
                    if ("video".equals(String.valueOf(m.get("kind")))
                            || "video".equals(String.valueOf(m.get("mediaType")))) {
                        inbound = m;
                    }
                    break;
                case "codec":
                    if (String.valueOf(m.get("mimeType")).startsWith("video/")) {
                        codec = String.valueOf(m.get("mimeType")).substring(6);
                    }
                    break;
                case "candidate-pair":
                    if ("succeeded".equals(String.valueOf(m.get("state")))
                            && m.get("currentRoundTripTime") instanceof Number) {
                        rttMs = ((Number) m.get("currentRoundTripTime"))
                                .doubleValue() * 1000;
                    }
                    break;
                default:
                    break;
            }
        }
        if (inbound == null) return;
        long now = System.currentTimeMillis();
        long bytes = longMember(inbound, "bytesReceived");
        String mbps = "—";
        if (lastStatsMs > 0 && bytes >= lastBytesReceived && now > lastStatsMs) {
            mbps = String.format(Locale.US, "%.1f",
                    (bytes - lastBytesReceived) * 8.0 / (now - lastStatsMs) / 1000.0);
        }
        lastBytesReceived = bytes;
        lastStatsMs = now;
        Object fps = inbound.get("framesPerSecond");
        Object jitter = inbound.get("jitter");
        String text = "📊 "
                + (fps != null ? Math.round(((Number) fps).doubleValue()) : "—")
                + " fps · " + mbps + " Mbps"
                + " · " + longMember(inbound, "frameWidth") + "×"
                + longMember(inbound, "frameHeight")
                + (codec != null ? " · " + codec : "")
                + "\ndescartados " + longMember(inbound, "framesDropped")
                + " · perdidos " + longMember(inbound, "packetsLost")
                + " · jitter " + (jitter instanceof Number
                        ? Math.round(((Number) jitter).doubleValue() * 1000)
                                + " ms" : "—")
                + (rttMs != null ? " · ping " + Math.round(rttMs) + " ms" : "")
                + " · conexão " + connectionTypeLabel()
                + latencyLine(inbound, rttMs)
                + (hostTargetMbps > 0
                        ? "\n🎯 alvo host até " + String.format(Locale.US,
                                "%.1f", hostTargetMbps) + " Mbps"
                                + " · guarda nível " + hostGuardLevel
                                + (hostGuardLevel > 0
                                        && !hostGuardReason.isEmpty()
                                        ? " (" + hostGuardReason + ")" : "")
                                + " · limitação "
                                + (hostLimitation.isEmpty()
                                        ? "?" : hostLimitation)
                        : "")
                + "\nNACK " + longMember(inbound, "nackCount")
                + " · PLI " + longMember(inbound, "pliCount")
                + " · congelamentos " + longMember(inbound, "freezeCount")
                + (inbound.get("decoderImplementation") != null
                        ? " · " + inbound.get("decoderImplementation") : "")
                // Contadores de comandos: env (Luar) x rec/inj (Eclipse)
                // mostram se o comando sai, chega e injeta.
                + "\n🎮 comandos env ↓" + sentDown + " ↔" + sentMove
                + " ↑" + sentUp
                + (sentDropped > 0 ? " · descartados " + sentDropped : "")
                + " · host rec " + hostCmdRec + " inj " + hostCmdInj
                + " canc " + hostCmdCanc
                + "\nacessibilidade no Eclipse: "
                + (hostAccKnown
                        ? (hostAcc ? "ligada ✓"
                                : hostAccSettings
                                        ? "ligada, serviço não conectou ⚠️"
                                        : "DESLIGADA ⚠️")
                        : "?")
                + " · canal rápido "
                + (fastChannel != null
                        && fastChannel.state() == DataChannel.State.OPEN
                        ? "✓" : "—")
                + " · gamepad Bluetooth "
                + (btGamepad != null && btGamepad.isConnected()
                        ? "conectado ✓"
                        : btWanted ? "aguardando host" : "desligado")
                + "\n🔊 som " + (settings.audioOn
                        ? (hostAudioStatus.isEmpty() ? "aguardando"
                                : hostAudioStatus)
                                + (audioPlayer != null
                                        ? " · pacotes " + audioPlayer.received()
                                                + " · buffer "
                                                + audioPlayer.bufferedMs() + " ms"
                                        : "")
                        : "desligado")
                + " · Wi-Fi baixa latência "
                + (wifiLock != null && wifiLock.isHeld() ? "✓" : "—")
                + " · " + settings.summary();
        runOnUiThread(() -> {
            if (statsText != null && statsVisible) statsText.setText(text);
        });
    }

    private static long longMember(Map<String, Object> members, String key) {
        Object value = members.get(key);
        return value instanceof Number ? ((Number) value).longValue() : 0;
    }

    // ------------------------------------------------------------ diagnóstico

    private void startDiagTimer() {
        diagHandler.postDelayed(new Runnable() {
            @Override public void run() {
                if (!running || firstFrameRendered) return;
                long elapsedSec =
                        (System.currentTimeMillis() - connectStartMs) / 1000;
                if (elapsedSec >= 8 && diagText != null) {
                    diagText.setVisibility(View.VISIBLE);
                    diagText.setText("Diagnóstico: Luar v" + ownVersion()
                            + (peerVersion.isEmpty()
                                    ? " · Eclipse sem versão (app antigo? "
                                            + "atualize o Eclipse)"
                                    : " · Eclipse v" + peerVersion)
                            + " · pareado " + mark(paired)
                            + " · captura " + (captureAuthorized ? "autorizada ✓"
                                    : needCapture ? "aguardando aceite no Eclipse"
                                    : "—")
                            + " · oferta " + mark(offerReceived)
                            + " · resposta " + mark(answerSent)
                            + " · ICE " + iceState
                            + " · conexão " + pcState
                            + " · comandos " + dcState
                            + " · cand env " + iceLocalSent
                            + " rec " + iceRemoteReceived
                            + " aplic " + iceRemoteApplied
                            + (iceRewritten > 0
                                    ? " (.local→IP " + iceRewritten + ")" : "")
                            + " · coleta " + iceGatheringStr
                            + " · host100 env " + iceLocalTailscale
                            + " rec " + iceRemoteTailscale
                            + (iceDroppedLocal > 0
                                    ? " · filtrados no anúncio "
                                            + iceDroppedLocal : "")
                            + (iceDroppedRemote > 0
                                    ? " · filtrados do Eclipse "
                                            + iceDroppedRemote : "")
                            + (isTailscaleIp(host)
                                    ? " · minha TUN "
                                            + (ownTailscaleIp() != null
                                                    ? ownTailscaleIp() + " ✓"
                                                    : "— (Tailscale desligado "
                                                            + "ou Luar excluído "
                                                            + "da VPN?)")
                                    : "")
                            + (iceFallbackLocal
                                    ? " · ⚠️ fallback: anunciei candidatos "
                                            + "fora da TUN (WebRTC não "
                                            + "coletou host100 aqui)"
                                    : "")
                            + (iceFallbackRemote
                                    ? " · ⚠️ fallback: apliquei candidatos "
                                            + "do Eclipse fora da TUN"
                                    : "")
                            + " · env por tipo host100 " + iceLocalTailscale
                            + " (relay " + iceLocalRelay + ") outros "
                            + Math.max(0, iceLocalSent - iceLocalTailscale)
                            + " · rec host100 " + iceRemoteTailscale
                            + " outros "
                            + Math.max(0, iceRemoteReceived
                                    - iceRemoteTailscale - iceRemoteDup)
                            + (iceRemoteDup > 0
                                    ? " dup " + iceRemoteDup : "")
                            + (lastRemoteCandidateMs > 0
                                    ? " · último cand do Eclipse há "
                                            + ((System.currentTimeMillis()
                                                    - lastRemoteCandidateMs)
                                                    / 1000) + "s"
                                    : " · nenhum cand do Eclipse ainda")
                            + (iceSendFailures > 0
                                    ? " · ⚠️ falhas de envio "
                                            + iceSendFailures : "")
                            + (iceReannounced > 0
                                    ? " · re-anúncios " + iceReannounced
                                    : "")
                            + (isTailscaleIp(host)
                                    ? " · TUN via " + tunIpSource
                                            + " · VPN visível "
                                            + (TunUdpRelay.findVpnNetwork(
                                                    StreamActivity.this)
                                                    != null
                                                    ? "✓" : "—")
                                    : "")
                            + (iceRelayActive
                                    ? " · relay TUN ✓ porta "
                                            + tunRelay.port()
                                            + " modo " + tunRelay.mode
                                            + " pacotes ↓" + tunRelay.fromPeer
                                            + " ↑" + tunRelay.fromLocal
                                    : isTailscaleIp(host)
                                            && !relayFailReason.isEmpty()
                                            ? " · relay TUN — ("
                                                    + relayFailReason + ")"
                                            : "")
                            + " · " + elapsedSec + "s sem vídeo");
                }
                // Anúncio garantido: enquanto a resposta foi enviada e
                // o ICE não fechou, garante candidato anunciado (relay
                // sintético e/ou retidos) sem depender da coleta.
                if (answerSent && !failed && isTailscaleIp(host)
                        && !"connected".equals(iceState)
                        && !"completed".equals(iceState)) {
                    ensureAnnounced(false);
                }
                // ICE preso em "checking": uma nova tentativa automática
                // (ICE restart) e, se ainda assim não fechar, erro visível
                // com orientação — nunca esperar para sempre.
                if (answerSent && !failed && iceWaitStartMs > 0
                        && System.currentTimeMillis() - iceWaitStartMs > 25_000) {
                    if (!iceRestartUsed) {
                        requestIceRestart();
                    } else {
                        failIceGuidance();
                    }
                }
                if (!failed) diagHandler.postDelayed(this, 1000);
            }
        }, 1000);
    }

    private static String mark(boolean ok) {
        return ok ? "✓" : "—";
    }

    private Button barButton(String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(14);
        b.setTextColor(Ui.PRIMARY_DARK);
        b.setAllCaps(false);
        b.setBackground(Ui.rounded(Ui.CHIP, 0, 999, this));
        b.setPadding(Ui.dp(this, 14), Ui.dp(this, 6), Ui.dp(this, 14), Ui.dp(this, 6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(Ui.dp(this, 3), 0, Ui.dp(this, 3), 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(listener);
        return b;
    }

    private LinearLayout buildEditPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.HORIZONTAL);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        panel.setBackground(Ui.rounded(Ui.withAlpha(Ui.SURFACE, 235), Ui.BORDER, 20, this));
        panel.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8));

        profileButton = barButton(gamepad.profileDisplayName(), v -> {
            int next = (gamepad.getProfile() + 1) % 3;
            gamepad.setProfile(next);
            profileButton.setText(gamepad.profileDisplayName());
            if (alphaBar != null) {
                alphaBar.setProgress(Math.round(gamepad.getPadAlpha() * 100));
            }
        });
        panel.addView(profileButton);
        panel.addView(barButton("Tamanho −", v -> gamepad.resizeSelected(0.9f)));
        panel.addView(barButton("Tamanho +", v -> gamepad.resizeSelected(1.1f)));

        TextView alphaLabel = Ui.text(this, "Transparência", 13, Ui.MUTED, true);
        alphaLabel.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 4), 0);
        panel.addView(alphaLabel);
        alphaBar = new SeekBar(this);
        alphaBar.setMax(100);
        alphaBar.setProgress(Math.round(gamepad.getPadAlpha() * 100));
        alphaBar.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 140),
                LinearLayout.LayoutParams.WRAP_CONTENT));
        alphaBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) gamepad.setPadAlpha(p / 100f);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        panel.addView(alphaBar);

        panel.addView(barButton("Restaurar", v -> gamepad.resetLayout()));
        panel.addView(barButton("Concluir", v -> setEditMode(false)));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        lp.bottomMargin = Ui.dp(this, 10);
        panel.setLayoutParams(lp);
        return panel;
    }

    private void setEditMode(boolean edit) {
        gamepad.setEditMode(edit);
        editPanel.setVisibility(edit ? View.VISIBLE : View.GONE);
        if (edit && !gamepad.isPadVisible()) {
            gamepad.setPadVisible(true);
            getSharedPreferences("luar-stream", MODE_PRIVATE)
                    .edit().putBoolean("pad-visible", true).apply();
        }
        refreshMenuLabels();
    }

    /**
     * Área do vídeo na tela, sempre na proporção original do host
     * (nunca estica):
     * - Host e Luar em paisagem + "Preencher tela" ligado: aspect-fill
     *   — ocupa a tela inteira, com corte mínimo e simétrico nas
     *   bordas quando as proporções diferem (ex.: host 20:9 numa tela
     *   16:9 corta um pouco dos lados). Zero deformação.
     * - Host em retrato (ou preenchimento desligado): aspect-fit com
     *   barras pretas, imagem inteira e touch preciso.
     * O renderer recebe exatamente esse retângulo (pode passar da tela
     * no fill, centrado) e o gamepad usa o MESMO retângulo para mapear
     * toque/botões — inclusive a parte cortada: tocar na borda da tela
     * acerta o ponto visível correspondente do host.
     */
    private void updateVideoRect() {
        if (gamepad == null) return;
        int vw = gamepad.getWidth();
        int vh = gamepad.getHeight();
        if (vw == 0 || vh == 0 || frameWidth == 0 || frameHeight == 0) return;
        boolean fill = fillScreen
                && frameWidth > frameHeight   // host em paisagem
                && vw > vh;                   // Luar em paisagem
        float scale = fill
                ? Math.max((float) vw / frameWidth, (float) vh / frameHeight)
                : Math.min((float) vw / frameWidth, (float) vh / frameHeight);
        float w = frameWidth * scale;
        float h = frameHeight * scale;
        float left = (vw - w) / 2f;
        float top = (vh - h) / 2f;
        gamepad.setVideoRect(new android.graphics.RectF(left, top, left + w, top + h));
        if (renderer != null) {
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) renderer.getLayoutParams();
            int rw = Math.round(w);
            int rh = Math.round(h);
            if (lp != null && (lp.width != rw || lp.height != rh)) {
                lp.width = rw;
                lp.height = rh;
                lp.gravity = Gravity.CENTER;
                renderer.setLayoutParams(lp);
                // Força remedir já: sem isso a SurfaceView pode
                // manter a medida antiga (ex.: retângulo paisagem)
                // por um ciclo e desenhar o quadro retrato
                // esticado dentro dela.
                renderer.requestLayout();
            }
        }
    }

    private void toggleFill() {
        fillScreen = !fillScreen;
        getSharedPreferences("luar-stream", MODE_PRIVATE)
                .edit().putBoolean("fill-screen", fillScreen).apply();
        updateVideoRect();
        refreshMenuLabels();
        Toast.makeText(this, fillScreen
                        ? "Preencher tela ligado — paisagem ocupa a tela toda, sem deformar"
                        : "Preencher tela desligado — imagem inteira com barras pretas",
                Toast.LENGTH_LONG).show();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    /**
     * Modo imersivo. Falha de UI nunca pode derrubar a transmissão:
     * tudo com verificação de nulo, guarda de versão (WindowInsetsController
     * é API 30+; minSdk é 29) e try/catch. Só chamar após setContentView —
     * antes disso o DecorView pode ser nulo (crash visto no POCO F5).
     */
    private void hideSystemBars() {
        try {
            if (getWindow() == null) return;
            View decor = getWindow().getDecorView();
            if (decor == null) return;
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController controller = getWindow().getInsetsController();
                if (controller != null) {
                    controller.hide(WindowInsets.Type.statusBars()
                            | WindowInsets.Type.navigationBars());
                    controller.setSystemBarsBehavior(
                            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    return;
                }
            }
            // Android 10 (API 29) ou controller indisponível: caminho antigo.
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        } catch (Throwable t) {
            Log.w(TAG, "hideSystemBars ignorado", t);
        }
    }

    // ------------------------------------------------------------- sinalização

    private void connectSignaling() {
        final int generation = ++signalingGeneration;
        new Thread(() -> {
            try {
                socket = new Socket();
                // Tailscale pode ir por relay (DERP) e demorar mais
                // para abrir o TCP: prazo maior para IP 100.x.
                socket.connect(new InetSocketAddress(host, port),
                        autoConnect && !everPaired ? 3500
                                : isTailscaleIp(host) ? 15_000 : 8000);
                socket.setTcpNoDelay(true);
                if (socket.getInetAddress() != null) {
                    peerIp = socket.getInetAddress().getHostAddress();
                }
                out = new BufferedWriter(new OutputStreamWriter(
                        socket.getOutputStream(), StandardCharsets.UTF_8));
                BufferedReader in = new BufferedReader(new InputStreamReader(
                        socket.getInputStream(), StandardCharsets.UTF_8));
                sendSignal(new JSONObject()
                        .put("t", "hello")
                        .put("v", ownVersion())
                        .put("pin", pin)
                        .put("name", Build.MODEL)
                        .put("settings", settings.toJson()));
                String line;
                while (running && (line = in.readLine()) != null) {
                    // Uma mensagem ruim não pode derrubar o app: trata cada
                    // uma isolada e segue ouvindo as próximas.
                    try {
                        JSONObject msg = new JSONObject(line);
                        switch (msg.optString("t")) {
                            case "hello-ok": {
                                peerVersion = msg.optString("v", "");
                                boolean reconnected = everPaired;
                                paired = true;
                                everPaired = true;
                                reconnectAttempt = 0;
                                reconnectScheduled = false;
                                if (msg.has("acc")) {
                                    hostAccKnown = true;
                                    hostAcc = msg.optBoolean("acc");
                                    hostAccSettings =
                                            msg.optBoolean("accSettings");
                                }
                                if (msg.has("pad")) {
                                    hostPad = msg.optBoolean("pad");
                                    runOnUiThread(this::updatePadMode);
                                }
                                if (msg.has("pad")) {
                                    hostPad = msg.optBoolean("pad");
                                    runOnUiThread(this::updatePadMode);
                                }
                                hostAudioStatus = msg.optString("audio", "");
                                String hostName = msg.optString("name", "Eclipse");
                                // Último host para o auto-conectar ao abrir.
                                getSharedPreferences(StreamSettings.PREFS,
                                        MODE_PRIVATE).edit()
                                        .putString("last-host", host)
                                        .putInt("last-port", port)
                                        .putString("last-pin", pin)
                                        .putString("last-name", hostName)
                                        .apply();
                                setStatus(reconnected
                                        ? "Reconectado ao " + hostName
                                                + " ✓ — retomando o vídeo…"
                                        : "Pareado com " + hostName
                                                + " — iniciando vídeo…");
                                if (reconnected && firstFrameRendered
                                        && statusText != null) {
                                    runOnUiThread(() -> {
                                        statusText.setVisibility(View.VISIBLE);
                                        diagHandler.postDelayed(() -> {
                                            if (statusText != null
                                                    && firstFrameRendered
                                                    && !reconnectScheduled) {
                                                statusText.setVisibility(
                                                        View.GONE);
                                            }
                                        }, 2_500);
                                    });
                                }
                                createPeerConnection();
                                JSONArray shortcuts = msg.optJSONArray("shortcuts");
                                if (!shortcutsShown && shortcuts != null
                                        && shortcuts.length() > 0) {
                                    shortcutsShown = true;
                                    runOnUiThread(() ->
                                            showShortcutsGrid(hostName, shortcuts));
                                }
                                break;
                            }
                            case "host-status":
                                hostAccKnown = true;
                                hostAcc = msg.optBoolean("acc");
                                hostAccSettings = msg.optBoolean("accSettings");
                                if (msg.has("pad")) {
                                    hostPad = msg.optBoolean("pad");
                                    runOnUiThread(this::updatePadMode);
                                }
                                hostCmdRec = msg.optLong("rec");
                                hostCmdInj = msg.optLong("inj");
                                hostCmdCanc = msg.optLong("canc");
                                applyHostVideoStatus(msg);
                                if (msg.has("audio")) {
                                    hostAudioStatus = msg.optString("audio", "");
                                }
                                runOnUiThread(StreamActivity.this::updateAccWarning);
                                break;
                            case "settings-applied": {
                                hostAudioStatus = msg.optString("audio", "");
                                if (msg.has("acc")) {
                                    hostAccKnown = true;
                                    hostAcc = msg.optBoolean("acc");
                                    hostAccSettings =
                                            msg.optBoolean("accSettings");
                                }
                                int appliedQuality = msg.optInt("quality", 0);
                                int appliedFps = msg.optInt("fps", 0);
                                runOnUiThread(() -> {
                                    updateAccWarning();
                                    if (appliedQuality > 0) {
                                        Toast.makeText(this,
                                                "✓ Aplicado sem desconectar: "
                                                        + appliedQuality + "p · "
                                                        + appliedFps + " fps",
                                                Toast.LENGTH_SHORT).show();
                                    }
                                    if (settings.audioOn
                                            && "sem-permissao".equals(hostAudioStatus)) {
                                        Toast.makeText(this,
                                                "Sem som: libere a permissão "
                                                        + "de áudio na tela inicial "
                                                        + "do Eclipse.",
                                                Toast.LENGTH_LONG).show();
                                    }
                                });
                                break;
                            }
                            case "launch-ok": {
                                String name = msg.optString("name");
                                runOnUiThread(() -> Toast.makeText(this,
                                        "Abrindo " + name + "…",
                                        Toast.LENGTH_SHORT).show());
                                break;
                            }
                            case "launch-error": {
                                String message = msg.optString("message",
                                        "Não foi possível abrir o atalho.");
                                runOnUiThread(() -> {
                                    Toast.makeText(this, message,
                                            Toast.LENGTH_LONG).show();
                                    // Volta para a grade: dá para escolher
                                    // outro jogo ou a tela inicial.
                                    if (shortcutsOverlay != null && running) {
                                        shortcutsOverlay.setVisibility(View.VISIBLE);
                                        if (statusText != null) {
                                            statusText.setVisibility(View.GONE);
                                        }
                                    }
                                });
                                break;
                            }
                            case "need-capture":
                                needCapture = true;
                                setStatus("Conectado! No Eclipse, toque em "
                                        + "\"Autorizar captura agora\" "
                                        + "(notificação ou tela inicial do app)…");
                                break;
                            case "capture-authorized":
                                needCapture = false;
                                captureAuthorized = true;
                                setStatus("Captura autorizada no Eclipse — "
                                        + "iniciando o vídeo…");
                                break;
                            case "error": {
                                String message = msg.optString("message",
                                        "O Eclipse relatou um erro.");
                                if (everPaired) {
                                    scheduleReconnect(message);
                                } else {
                                    runOnUiThread(() -> fail(message));
                                }
                                return;
                            }
                            case "hello-denied": {
                                String reason = msg.optString("reason");
                                if ("pin-required".equals(reason)
                                        || "pin-wrong".equals(reason)
                                        || reason.isEmpty()) {
                                    // Eclipse exige PIN (ou PIN errado):
                                    // pede aqui e tenta de novo, sem
                                    // voltar para a lista.
                                    runOnUiThread(() -> showPinPrompt(
                                            "pin-wrong".equals(reason)));
                                } else {
                                    runOnUiThread(() -> fail(
                                            "O Eclipse recusou a conexão."));
                                }
                                return;
                            }
                            case "offer":
                                offerReceived = true;
                                needCapture = false;
                                captureAuthorized = true;
                                setStatus("Oferta de vídeo recebida — negociando…");
                                onOffer(msg.getString("sdp"));
                                break;
                            case "ice":
                            case "tun-candidate":
                                // tun-candidate é o sintético do relay
                                // do Eclipse por mensagem própria (além
                                // do trickle): se um caminho falhar, o
                                // outro entrega. Dedupe pelo texto.
                                handleRemoteCandidate(msg);
                                break;
                            default:
                                break;
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "mensagem de sinalização ignorada", t);
                    }
                }
                if (running && generation == signalingGeneration
                        && !pinPromptVisible()) {
                    scheduleReconnect("conexão encerrada pelo Eclipse");
                }
            } catch (Throwable e) {
                Log.w(TAG, "sinalização", e);
                if (running && generation == signalingGeneration
                        && !pinPromptVisible()) {
                    scheduleReconnect(isTailscaleIp(host)
                            ? "sem resposta do Eclipse pelo Tailscale — "
                                    + "confira Tailscale ligado nos dois, "
                                    + "mesma conta, IP 100.x certo e "
                                    + "Eclipse/Luar fora da exclusão da VPN"
                            : "sem resposta do Eclipse — "
                                    + "confira IP e Wi-Fi");
                }
            }
        }, "luar-signaling").start();
    }

    /** Envia pela sinalização; devolve false se não havia socket ou
     *  a escrita falhou (antes era silencioso e o contador de
     *  anúncio subia mesmo sem nada chegar ao Eclipse). */
    private synchronized boolean sendSignal(JSONObject msg) {
        try {
            if (out == null) {
                iceSendFailures++;
                return false;
            }
            out.write(msg.toString());
            out.write("\n");
            out.flush();
            return true;
        } catch (Exception e) {
            iceSendFailures++;
            Log.w(TAG, "sendSignal", e);
            return false;
        }
    }

    private boolean overlayVisible() {
        return shortcutsOverlay != null
                && shortcutsOverlay.getVisibility() == View.VISIBLE;
    }

    /** Atualiza o texto de status se ele existir (pode ser nulo no erro fatal).
     *  Com a grade de atalhos aberta, o status fica guardado e volta ao fechar. */
    private void setStatus(String message) {
        lastStatus = message;
        runOnUiThread(() -> {
            if (statusText == null) return;
            statusText.setText(message);
            if (!overlayVisible() && !firstFrameRendered) {
                statusText.setVisibility(View.VISIBLE);
            }
        });
    }


    // ------------------------------------------------------- grade de atalhos

    /**
     * Grade de jogos estilo Moonlight, sobre a transmissão: aparece ao
     * parear quando o Eclipse tem atalhos cadastrados. Tocar num jogo
     * manda o comando "launch" e entra na transmissão (o vídeo já está
     * negociando por trás); "Tela inicial" só entra sem abrir nada.
     * Sem atalhos, esta tela nem aparece. Qualquer falha aqui só fecha
     * a grade — nunca derruba a conexão.
     */
    private void showShortcutsGrid(String hostName, JSONArray shortcuts) {
        try {
            if (!running || rootLayout == null) return;
            if (shortcutsOverlay != null) {
                rootLayout.removeView(shortcutsOverlay);
            }

            ScrollView scroll = new ScrollView(this);
            scroll.setBackgroundColor(Ui.BG);
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(Ui.dp(this, 28), Ui.dp(this, 22),
                    Ui.dp(this, 28), Ui.dp(this, 22));
            scroll.addView(box);

            box.addView(Ui.text(this, "🎮  Biblioteca de jogos", 30, Ui.TEXT, true));
            TextView subtitle = Ui.text(this,
                    "Atalhos do Eclipse em " + hostName
                            + " — toque para abrir direto, ou entre na tela inicial.",
                    15, Ui.MUTED, false);
            subtitle.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 16));
            box.addView(subtitle);

            final int columns = 3; // capas grandes
            LinearLayout row = null;
            int total = shortcuts.length() + 1; // +1 = tela inicial
            for (int i = 0; i < total; i++) {
                if (i % columns == 0) {
                    row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    box.addView(row);
                }
                if (i == 0) {
                    row.addView(shortcutCell(null, "🖥️", "Tela inicial",
                            v -> chooseDesktop()));
                } else {
                    JSONObject item = shortcuts.optJSONObject(i - 1);
                    if (item == null) continue;
                    final String pkg = item.optString("pkg");
                    final String name = item.optString("name", pkg);
                    Bitmap icon = decodeIcon(item.optString("icon"));
                    row.addView(shortcutCell(icon, "🎮", name,
                            v -> chooseShortcut(pkg, name)));
                }
            }
            // Completa a última linha para as células não esticarem.
            if (row != null) {
                int missing = columns - (total % columns);
                if (missing < columns) {
                    for (int i = 0; i < missing; i++) {
                        View spacer = new View(this);
                        spacer.setLayoutParams(new LinearLayout.LayoutParams(
                                0, 1, 1f));
                        row.addView(spacer);
                    }
                }
            }

            shortcutsOverlay = scroll;
            rootLayout.addView(scroll, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            if (statusText != null) statusText.setVisibility(View.GONE);
        } catch (Throwable t) {
            Log.w(TAG, "grade de atalhos ignorada", t);
            if (shortcutsOverlay != null) {
                shortcutsOverlay.setVisibility(View.GONE);
            }
            restoreStatus();
        }
    }

    private View shortcutCell(Bitmap icon, String emoji, String name,
                              View.OnClickListener listener) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.setBackground(Ui.rounded(Ui.SURFACE,
                Ui.withAlpha(Ui.PRIMARY, 150), 22, this));
        cell.setPadding(Ui.dp(this, 12), Ui.dp(this, 20),
                Ui.dp(this, 12), Ui.dp(this, 16));
        cell.setElevation(Ui.dp(this, 6));
        cell.setOutlineSpotShadowColor(Ui.withAlpha(Ui.PRIMARY, 200));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(Ui.dp(this, 6), Ui.dp(this, 6),
                Ui.dp(this, 6), Ui.dp(this, 6));
        cell.setLayoutParams(lp);
        cell.setClickable(true);
        cell.setFocusable(true);
        cell.setOnClickListener(listener);

        if (icon != null) {
            ImageView image = new ImageView(this);
            image.setImageBitmap(icon);
            image.setLayoutParams(new LinearLayout.LayoutParams(
                    Ui.dp(this, 108), Ui.dp(this, 108)));
            cell.addView(image);
        } else {
            TextView fallback = Ui.text(this, emoji, 44, Ui.TEXT, false);
            fallback.setGravity(Gravity.CENTER);
            fallback.setLayoutParams(new LinearLayout.LayoutParams(
                    Ui.dp(this, 108), Ui.dp(this, 108)));
            cell.addView(fallback);
        }

        TextView label = Ui.text(this, name, 17, Ui.TEXT, true);
        label.setGravity(Gravity.CENTER);
        label.setMaxLines(2);
        label.setPadding(0, Ui.dp(this, 10), 0, 0);
        cell.addView(label);
        return cell;
    }

    private Bitmap decodeIcon(String base64) {
        if (base64 == null || base64.isEmpty()) return null;
        try {
            byte[] bytes = Base64.decode(base64, Base64.DEFAULT);
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        } catch (Throwable t) {
            return null;
        }
    }

    private void chooseDesktop() {
        hideShortcutsGrid();
        restoreStatus();
    }

    private void chooseShortcut(String pkg, String name) {
        hideShortcutsGrid();
        setStatus("Abrindo " + name + "…");
        try {
            sendSignal(new JSONObject().put("t", "launch").put("pkg", pkg));
        } catch (Throwable t) {
            Log.w(TAG, "enviar launch", t);
            Toast.makeText(this, "Não foi possível pedir a abertura de "
                    + name + ".", Toast.LENGTH_LONG).show();
        }
    }

    private void hideShortcutsGrid() {
        if (shortcutsOverlay != null) {
            shortcutsOverlay.setVisibility(View.GONE);
        }
    }

    private void restoreStatus() {
        if (statusText == null || firstFrameRendered) return;
        statusText.setText(lastStatus);
        statusText.setVisibility(View.VISIBLE);
    }

    private void fail(String message) {
        failed = true;
        if (pinOverlay != null) pinOverlay.setVisibility(View.GONE);
        if (shortcutsOverlay != null) shortcutsOverlay.setVisibility(View.GONE);
        if (statusText == null) return;
        statusText.setVisibility(View.VISIBLE);
        statusText.setText("Não foi possível conectar.\n" + message
                + "\nToque aqui para voltar.");
        statusText.setOnClickListener(v -> finish());
    }

    // ----------------------------------------------------------------- WebRTC

    private synchronized void createPeerConnection() {
        if (peerConnection != null) return;
        try {
            ensureWebRtcInitialized(this);
            createPeerConnectionLocked();
        } catch (Throwable t) {
            Log.e(TAG, "createPeerConnection", t);
            runOnUiThread(() -> fail("Erro ao iniciar o vídeo. " + detail(t)));
        }
    }

    private void createPeerConnectionLocked() {
        // NÃO ignorar interfaces VPN: pelo Tailscale, o candidato
        // host válido é o da TUN (100.64.0.0/10). Ignorar só o
        // loopback garante que ele seja coletado.
        PeerConnectionFactory.Options options =
                new PeerConnectionFactory.Options();
        options.networkIgnoreMask =
                PeerConnectionFactory.Options.ADAPTER_TYPE_LOOPBACK;
        factory = PeerConnectionFactory.builder()
                .setOptions(options)
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(eglBase.getEglBaseContext()))
                .createPeerConnectionFactory();
        // Rede local: candidatos host bastam. Um STUN público entra só
        // como reserva (candidato srflx) para redes que isolam os
        // aparelhos entre si; a coleta é trickle, então STUN lento ou
        // sem internet não trava os candidatos locais.
        boolean viaTailscale = isTailscaleIp(host);
        // Via Tailscale o caminho é UDP direto entre os 100.x pela
        // TUN: sem STUN (srflx atrás de CGNAT) e sem candidatos TCP,
        // que só geram pares impossíveis. Na rede local, como antes.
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
        config.enableDscp = true;
        config.audioJitterBufferFastAccelerate = true;
        config.audioJitterBufferMaxPackets = 20;
        peerConnection = factory.createPeerConnection(config, new PeerConnection.Observer() {
            @Override public void onIceCandidate(IceCandidate candidate) {
                if (candidate.sdp != null
                        && candidate.sdp.contains(" typ host ")) {
                    lastLocalCandidate = candidate;
                }
                // Modo Tailscale: anuncia só host 100.x (ou .local, que
                // o Eclipse reescreve para o nosso 100.x).
                if (isTailscaleIp(host)
                        && !isTailscaleHostCandidate(candidate.sdp)
                        && !isLocalHostCandidate(candidate.sdp)) {
                    iceDroppedLocal++;
                    synchronized (bufferedLocalIce) {
                        bufferedLocalIce.add(candidate);
                    }
                    // Já há molde para o relay: não espera o fim da
                    // coleta (que pode nunca vir) para anunciar.
                    final int generation = signalingGeneration;
                    diagHandler.postDelayed(() -> {
                        if (generation == signalingGeneration) {
                            ensureAnnounced(false);
                        }
                    }, 1_200);
                    return;
                }
                boolean sentOk = false;
                try {
                    sentOk = sendSignal(new JSONObject()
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
                iceState = s.name().toLowerCase();
                if (s == PeerConnection.IceConnectionState.CONNECTED
                        || s == PeerConnection.IceConnectionState.COMPLETED) {
                    if (!firstFrameRendered) {
                        setStatus("Conectado — aguardando o primeiro quadro…");
                    }
                } else if (s == PeerConnection.IceConnectionState.FAILED) {
                    if (!failed) {
                        if (!firstFrameRendered && !iceRestartUsed) {
                            requestIceRestart();
                        } else {
                            scheduleReconnect("o vídeo caiu (ICE)");
                        }
                    }
                } else if (s == PeerConnection.IceConnectionState.DISCONNECTED) {
                    runOnUiThread(() -> {
                        if (running && statusText != null) {
                            statusText.setVisibility(View.VISIBLE);
                            statusText.setText("Conexão instável… "
                                    + "se não voltar, reconecto sozinho.");
                        }
                    });
                    // Instável por 8s sem recuperar = reconexão completa.
                    diagHandler.postDelayed(() -> {
                        if (running && !failed
                                && "disconnected".equals(iceState)) {
                            scheduleReconnect("conexão perdida");
                        }
                    }, 8_000);
                }
            }
            @Override public void onConnectionChange(PeerConnection.PeerConnectionState s) {
                pcState = s.name().toLowerCase();
            }
            @Override public void onSignalingChange(PeerConnection.SignalingState s) {}
            @Override public void onIceConnectionReceivingChange(boolean b) {}
            @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) {
                Log.i(TAG, "coleta ICE: " + s + " (env " + iceLocalSent + ")");
                iceGatheringStr = s.name().toLowerCase();
                if (s == PeerConnection.IceGatheringState.COMPLETE) {
                    flushBufferedLocalIce();
                }
            }
            @Override public void onIceCandidatesRemoved(IceCandidate[] c) {}
            @Override public void onAddStream(MediaStream stream) {}
            @Override public void onRemoveStream(MediaStream stream) {}
            @Override public void onDataChannel(DataChannel channel) {
                if (!running) return;
                boolean fast = "control-fast".equals(channel.label());
                if (fast) {
                    fastChannel = channel;
                } else {
                    dataChannel = channel;
                }
                channel.registerObserver(new DataChannel.Observer() {
                    @Override public void onBufferedAmountChange(long amount) {}
                    @Override public void onStateChange() {
                        Log.i(TAG, "DataChannel " + channel.label()
                                + ": " + channel.state());
                        if (!fast) {
                            dcState = channel.state().name().toLowerCase();
                        }
                    }
                    @Override public void onMessage(DataChannel.Buffer buffer) {
                        byte[] bytes = new byte[buffer.data.remaining()];
                        buffer.data.get(bytes);
                        if (buffer.binary) {
                            // Pacote de som interno do Eclipse.
                            AudioPlayer player = audioPlayer;
                            if (player != null && settings.audioOn) {
                                player.onPacket(bytes);
                            }
                            return;
                        }
                        // Estado dos controles vindo do Eclipse
                        // (acessibilidade/contadores) para diagnóstico.
                        try {
                            JSONObject msg = new JSONObject(
                                    new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
                            if ("host-status".equals(msg.optString("t"))) {
                                hostAccKnown = true;
                                hostAcc = msg.optBoolean("acc");
                                hostAccSettings = msg.optBoolean("accSettings");
                                if (msg.has("pad")) {
                                    hostPad = msg.optBoolean("pad");
                                    runOnUiThread(StreamActivity.this::updatePadMode);
                                }
                                if (msg.has("audio")) {
                                    hostAudioStatus = msg.optString("audio", "");
                                }
                                hostCmdRec = msg.optLong("rec");
                                hostCmdInj = msg.optLong("inj");
                                hostCmdCanc = msg.optLong("canc");
                                applyHostVideoStatus(msg);
                                runOnUiThread(StreamActivity.this::updateAccWarning);
                            }
                        } catch (Throwable ignored) {}
                    }
                });
            }
            @Override public void onRenegotiationNeeded() {}
            @Override public void onAddTrack(RtpReceiver receiver, MediaStream[] streams) {
                try {
                    if (running && receiver.track() instanceof VideoTrack) {
                        remoteTrack = (VideoTrack) receiver.track();
                        remoteTrack.setEnabled(true);
                        if (renderer != null) remoteTrack.addSink(renderer);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "onAddTrack", t);
                }
            }
        });
        if (peerConnection != null) {
            // Recebe vídeo; não envia mídia.
            peerConnection.addTransceiver(
                    org.webrtc.MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                    new RtpTransceiver.RtpTransceiverInit(
                            RtpTransceiver.RtpTransceiverDirection.RECV_ONLY));
        }
    }

    private void onOffer(String sdp) {
        try {
            onOfferLocked(sdp);
        } catch (Throwable t) {
            Log.e(TAG, "onOffer", t);
            runOnUiThread(() -> fail("Erro ao negociar o vídeo. " + detail(t)));
        }
    }

    private void onOfferLocked(String sdp) {
        if (peerConnection == null) createPeerConnection();
        if (peerConnection == null) return;
        if (answerSent) {
            // Nova oferta = ICE restart pedido: candidatos antigos têm
            // outro ufrag e não servem mais. Os contadores da rodada
            // zeram também — antes iceLocalTailscale>0 da rodada
            // anterior bloqueava o anúncio do relay na nova rodada e
            // o Eclipse ficava sem candidato nenhum nosso.
            remoteDescriptionSet = false;
            synchronized (pendingIce) {
                pendingIce.clear();
            }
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
            setStatus("Nova tentativa de conexão do vídeo…");
        }
        peerConnection.setRemoteDescription(new SdpObserver() {
            @Override public void onCreateSuccess(SessionDescription s) {}
            @Override public void onSetSuccess() {
                remoteDescriptionSet = true;
                synchronized (pendingIce) {
                    for (IceCandidate c : pendingIce) {
                        peerConnection.addIceCandidate(c);
                        iceRemoteApplied++;
                    }
                    pendingIce.clear();
                }
                peerConnection.createAnswer(new SdpObserver() {
                    @Override public void onCreateSuccess(SessionDescription answer) {
                        peerConnection.setLocalDescription(new SdpObserver() {
                            @Override public void onCreateSuccess(SessionDescription s) {}
                            @Override public void onSetSuccess() {}
                            @Override public void onCreateFailure(String error) {}
                            @Override public void onSetFailure(String error) {
                                Log.e(TAG, "setLocalDescription(answer): " + error);
                                runOnUiThread(() -> fail(
                                        "Erro ao preparar a resposta do vídeo."));
                            }
                        }, answer);
                        try {
                            sendSignal(new JSONObject()
                                    .put("t", "answer")
                                    .put("sdp", stripNack(answer.description)));
                            answerSent = true;
                            iceWaitStartMs = System.currentTimeMillis();
                            roundStartMs = iceWaitStartMs;
                            // Prazos do anúncio garantido (coleta que
                            // não completa não pode travar o ICE): o
                            // tick de diagnóstico também chama, estes
                            // são os primeiros disparos.
                            final int generation = signalingGeneration;
                            diagHandler.postDelayed(() -> {
                                if (generation == signalingGeneration) {
                                    ensureAnnounced(false);
                                }
                            }, 2_000);
                            diagHandler.postDelayed(() -> {
                                if (generation == signalingGeneration) {
                                    ensureAnnounced(true);
                                }
                            }, 6_000);
                            setStatus("Resposta enviada — conectando o vídeo…");
                        } catch (Exception e) {
                            runOnUiThread(() -> fail(
                                    "Erro ao enviar a resposta do vídeo."));
                        }
                    }
                    @Override public void onSetSuccess() {}
                    @Override public void onCreateFailure(String error) {
                        Log.e(TAG, "createAnswer: " + error);
                        runOnUiThread(() -> fail(
                                "Erro ao criar a resposta do vídeo: " + error));
                    }
                    @Override public void onSetFailure(String error) {
                        Log.e(TAG, "setLocalDescription: " + error);
                    }
                }, new MediaConstraints());
            }
            @Override public void onCreateFailure(String error) {}
            @Override public void onSetFailure(String error) {
                Log.e(TAG, "setRemoteDescription: " + error);
                runOnUiThread(() -> fail(
                        "Erro ao aceitar a oferta de vídeo: " + error));
            }
        }, new SessionDescription(SessionDescription.Type.OFFER, sdp));
    }

    private void onRemoteIce(IceCandidate candidate) {
        try {
            onRemoteIceLocked(candidate);
        } catch (Throwable t) {
            Log.w(TAG, "onRemoteIce", t);
        }
    }

    private void onRemoteIceLocked(IceCandidate candidate) {
        if (peerConnection == null || !remoteDescriptionSet) {
            synchronized (pendingIce) {
                pendingIce.add(candidate);
            }
        } else {
            peerConnection.addIceCandidate(candidate);
            iceRemoteApplied++;
        }
    }

    /** Pede ao Eclipse uma nova oferta com ICE restart (uma vez). */
    private void requestIceRestart() {
        if (iceRestartUsed || failed || firstFrameRendered) return;
        iceRestartUsed = true;
        iceWaitStartMs = System.currentTimeMillis();
        setStatus("O vídeo não conectou — tentando de novo…");
        try {
            sendSignal(new JSONObject().put("t", "ice-restart"));
        } catch (Throwable t) {
            Log.w(TAG, "pedir ICE restart", t);
        }
    }

    private void failIceGuidance() {
        runOnUiThread(StreamActivity.this::failIceGuidanceUi);
    }

    private void failIceGuidanceUi() {
        if (failed) return;
        // Antes de desistir: reconexão automática completa (nova
        // sinalização + nova negociação), com espera crescente.
        if (reconnectAttempt < MAX_RECONNECT) {
            scheduleReconnect("o vídeo não conectou (ICE) — "
                    + "mesma Wi-Fi? VPN desligada nos dois?");
            return;
        }
        if (isTailscaleIp(host)) {
            fail("O vídeo não conectou (ICE) mesmo após reconectar.\n"
                    + "Confira: Tailscale ligado nos dois aparelhos, "
                    + "na mesma conta/tailnet, e se o IP 100.x digitado "
                    + "é o do Eclipse (aparece na tela dele como "
                    + "🌐 Tailscale).");
        } else {
            fail("O vídeo não conectou (ICE) mesmo após reconectar.\n"
                    + "Confira: os dois aparelhos na mesma rede Wi-Fi "
                    + "e se o roteador não isola os aparelhos entre si "
                    + "(isolamento AP/clientes). De fora de casa, use "
                    + "o IP 100.x do Tailscale no campo manual.");
        }
    }

    /**
     * O libwebrtc novo mascara o IP local nos candidatos host com um
     * nome mDNS ("xxxx.local"). Resolver esse nome exige multicast,
     * que o Android filtra sem MulticastLock — resultado: ICE preso
     * em "checking" mesmo na mesma Wi-Fi. Como a sinalização já diz
     * o IP real do Eclipse, trocamos o nome .local por esse IP.
     */
    /**
     * Sem NACK de vídeo na resposta: retransmissão faz o jitter
     * buffer segurar quadros esperando reenvio e o vídeo atrasa
     * segundos mesmo com o toque instantâneo. Perda vira artefato
     * breve; PLI (mantido) pede quadro-chave.
     */
    private static String stripNack(String sdp) {
        try {
            StringBuilder out = new StringBuilder();
            for (String line : sdp.split("\r\n|\n")) {
                if (line.matches("a=rtcp-fb:\\d+ nack")) continue;
                out.append(line).append("\r\n");
            }
            return out.toString();
        } catch (Throwable t) {
            return sdp;
        }
    }

    private String cachedOwnVersion;

    private String ownVersion() {
        if (cachedOwnVersion != null) return cachedOwnVersion;
        String v = "?";
        try {
            v = getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {}
        if (!"?".equals(v)) cachedOwnVersion = v;
        return v;
    }

    /** IP 100.x da TUN deste aparelho, ou null. Fontes, nesta ordem:
     *  interface tun* (NetworkInterface), LinkProperties da rede VPN
     *  e endereço local do socket de sinalização (se a sinalização
     *  chegou ao Eclipse pelo 100.x, nosso endereço local É o 100.x
     *  da TUN — prova direta, mesmo se a interface estiver oculta).
     *  IP 100.64/10 fora de TUN é CGNAT da operadora e não conta. */
    private String ownTailscaleIp() {
        String ip = ownTailscaleIpFromInterface();
        if (ip != null) { tunIpSource = "interface"; return ip; }
        ip = TunUdpRelay.vpnTunIp(this);
        if (ip != null) { tunIpSource = "linkprops"; return ip; }
        try {
            Socket s = socket;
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

    private static String ownTailscaleIpFromInterface() {
        try {
            Enumeration<NetworkInterface> interfaces =
                    NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface ni = interfaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() == null
                        ? "" : ni.getName().toLowerCase();
                if (!name.startsWith("tun") && !name.contains("tailscale")) {
                    continue;
                }
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address
                            && isTailscaleIp(addr.getHostAddress())) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    /** Anúncio garantido no modo Tailscale, em tempo bounded e sem
     *  depender do fim da coleta: (1) relay sintético assim que há
     *  molde; (2) re-anúncio do sintético a cada 8s enquanto o ICE
     *  não fecha (se o primeiro envio se perdeu, o próximo chega —
     *  o Eclipse deduplica); (3) retidos fora da TUN como último
     *  recurso. force=true solta os retidos já (fim da coleta ou
     *  prazo de 6s sem nada anunciado). */
    private void ensureAnnounced(boolean force) {
        if (!isTailscaleIp(host)) return;
        long now = System.currentTimeMillis();
        if (iceLocalTailscale == 0) {
            if (now - lastAnnounceAttemptMs < 1_500 && !force) return;
            lastAnnounceAttemptMs = now;
            if (announceTunRelayCandidate()) return;
        } else if (relayAnnouncedCandidate != null
                && now - lastAnnounceMs > 8_000) {
            // Re-anuncia o sintético por mensagem própria: cobre
            // envio perdido e candidato tardio após ICE checking.
            IceCandidate molde = relayAnnouncedMolde;
            if (molde != null) {
                try {
                    if (sendSignal(new JSONObject()
                            .put("t", "tun-candidate")
                            .put("sdpMid", molde.sdpMid)
                            .put("sdpMLineIndex", molde.sdpMLineIndex)
                            .put("candidate", relayAnnouncedCandidate))) {
                        iceReannounced++;
                        lastAnnounceMs = now;
                    }
                } catch (Exception ignored) {}
            }
            // ICE preso há mais de 12s mesmo com relay: cai para o
            // estágio dos retidos (pares extras) abaixo.
            if (roundStartMs == 0
                    || now - roundStartMs <= 12_000) {
                return;
            }
        } else {
            return;
        }
        // Sem host100/relay: solta os retidos se forçado, se nada foi
        // anunciado em 6s de rodada, ou se já passaram 12s (relay
        // anunciado mas ICE preso: os retidos viram pares extras).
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
                if (sendSignal(new JSONObject()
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
            setStatus("⚠️ Nenhum candidato host100 coletado aqui — "
                    + "anunciei " + sent
                    + " candidato(s) fora da TUN (fallback)…");
        }
    }

    private void flushBufferedLocalIce() {
        ensureAnnounced(true);
    }

    /** Candidato remoto (trickle "ice" ou sintético "tun-candidate"):
     *  dedupe pelo texto, contadores por tipo e aplicação em qualquer
     *  momento da sessão (antes da resposta vai para a fila). */
    private void handleRemoteCandidate(JSONObject msg) throws Exception {
        iceRemoteReceived++;
        lastRemoteCandidateMs = System.currentTimeMillis();
        String candSdp = rewriteLocalCandidate(
                msg.getString("candidate"), peerIp);
        synchronized (seenRemoteCandidates) {
            if (!seenRemoteCandidates.add(candSdp)) {
                iceRemoteDup++;
                return;
            }
        }
        // Modo Tailscale: só host 100.x fecha (.local já reescrito
        // para o 100.x do Eclipse); o resto é par impossível, mas
        // fica retido para o fallback da recepção.
        if (isTailscaleIp(host)) {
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
                return;
            }
        }
        onRemoteIce(new IceCandidate(
                msg.getString("sdpMid"),
                msg.getInt("sdpMLineIndex"),
                candSdp));
    }

    /** Fallback da recepção: 5s sem host100 do Eclipse, aplica os
     *  retidos fora da TUN. */
    private void scheduleRemoteIceFlush() {
        if (remoteFlushScheduled) return;
        remoteFlushScheduled = true;
        final int generation = signalingGeneration;
        diagHandler.postDelayed(() -> {
            if (generation != signalingGeneration
                    || iceRemoteTailscale > 0) return;
            List<IceCandidate> flush;
            synchronized (bufferedRemoteIce) {
                if (bufferedRemoteIce.isEmpty()) return;
                flush = new ArrayList<>(bufferedRemoteIce);
                bufferedRemoteIce.clear();
            }
            iceFallbackRemote = true;
            for (IceCandidate c : flush) onRemoteIce(c);
        }, 5_000);
    }

    /** Faixa do Tailscale: 100.64.0.0/10 (100.64.x.x a 100.127.x.x). */
    static boolean isTailscaleIp(String ip) {
        if (ip == null) return false;
        String[] parts = ip.trim().split("\\.");
        if (parts.length != 4) return false;
        try {
            int first = Integer.parseInt(parts[0]);
            int second = Integer.parseInt(parts[1]);
            return first == 100 && second >= 64 && second <= 127;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** Tipo de conexão pelo IP do host, para as estatísticas. */
    private String connectionTypeLabel() {
        if (isTailscaleIp(host)) return "🌐 Tailscale (" + host + ")";
        return "rede local (" + host + ")";
    }

    /**
     * Sobe o relay da TUN (bindNetwork na rede VPN + socket local) e
     * anuncia o candidato host sintético (nosso IP 100.x + porta do
     * relay, molde do candidato real) por DOIS caminhos: trickle
     * "ice" e mensagem própria "tun-candidate". Devolve true só com
     * envio confirmado; o motivo da falha fica no diagnóstico.
     */
    private boolean announceTunRelayCandidate() {
        try {
            String tunIp = ownTailscaleIp();
            IceCandidate molde = lastLocalCandidate;
            if (tunIp == null) {
                relayFailReason = "sem IP 100.x (interface/linkprops/"
                        + "sinalização) — Tailscale desligado ou Luar "
                        + "excluído da VPN?";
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
                // Molde mascarado (.local)/IPv6/100.x: o socket ICE
                // real mora num IPv4 local nosso — entrega em todos
                // e aprende o certo pela resposta.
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
                okIce = sendSignal(new JSONObject()
                        .put("t", "ice")
                        .put("sdpMid", molde.sdpMid)
                        .put("sdpMLineIndex", molde.sdpMLineIndex)
                        .put("candidate", synthetic));
                okTun = sendSignal(new JSONObject()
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
            setStatus("Relay TUN no ar (" + tunIp + ":" + relayPort
                    + ", " + tunRelay.mode
                    + ") — aguardando o Eclipse fechar o ICE…");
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
        try {
            Enumeration<NetworkInterface> interfaces =
                    NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface ni = interfaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() == null
                        ? "" : ni.getName().toLowerCase();
                if (name.startsWith("tun") || name.contains("tailscale")) {
                    continue;
                }
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address
                            && !isTailscaleIp(addr.getHostAddress())
                            && !out.contains(addr.getHostAddress())) {
                        out.add(addr.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {}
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

    private String rewriteLocalCandidate(String sdp, String ip) {
        if (sdp == null || ip == null || ip.isEmpty()) return sdp;
        String[] parts = sdp.split(" ");
        boolean changed = false;
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].endsWith(".local")) {
                parts[i] = ip;
                changed = true;
            }
        }
        if (!changed) return sdp;
        iceRewritten++;
        return String.join(" ", parts);
    }

    private boolean sendJson(DataChannel channel, JSONObject cmd) {
        if (channel == null || channel.state() != DataChannel.State.OPEN) {
            return false;
        }
        try {
            byte[] bytes = cmd.toString().getBytes(StandardCharsets.UTF_8);
            return channel.send(new DataChannel.Buffer(ByteBuffer.wrap(bytes), false));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void sendCommand(JSONObject cmd) {
        sendJson(dataChannel, cmd);
    }

    /**
     * Roteia comando de toque: down/up pelo canal confiável (não podem
     * perder), move pelo canal rápido sem retransmissão (move perdido é
     * substituído pelo próximo; o que não pode é atrasar o down/up —
     * era isso que fazia o gamepad parecer travado). Moves são
     * coalescidos a no máximo ~100/s por ponteiro, sempre o mais novo.
     */
    private void routeTouchCommand(int id, String action, float nx, float ny) {
        try {
            if ("move".equals(action)) {
                long now = System.currentTimeMillis();
                Long last = lastMoveMs.get(id);
                if (last != null && now - last < 10) {
                    pendingMove.put(id, new float[]{nx, ny});
                    if (!moveFlushPosted) {
                        moveFlushPosted = true;
                        diagHandler.postDelayed(this::flushPendingMoves, 10);
                    }
                    return;
                }
                sendMove(id, nx, ny);
            } else {
                pendingMove.remove(id);
                JSONObject cmd = new JSONObject()
                        .put("t", "touch").put("id", id).put("a", action)
                        .put("x", nx).put("y", ny).put("seq", ++touchSeq);
                if (sendJson(dataChannel, cmd)) {
                    if ("down".equals(action)) sentDown++; else sentUp++;
                } else {
                    sentDropped++;
                }
            }
        } catch (Throwable ignored) {}
    }

    private void flushPendingMoves() {
        moveFlushPosted = false;
        if (pendingMove.isEmpty()) return;
        java.util.Map<Integer, float[]> copy =
                new java.util.HashMap<>(pendingMove);
        pendingMove.clear();
        for (java.util.Map.Entry<Integer, float[]> e : copy.entrySet()) {
            sendMove(e.getKey(), e.getValue()[0], e.getValue()[1]);
        }
    }

    private void sendMove(int id, float nx, float ny) {
        try {
            lastMoveMs.put(id, System.currentTimeMillis());
            JSONObject cmd = new JSONObject()
                    .put("t", "touch").put("id", id).put("a", "move")
                    .put("x", nx).put("y", ny).put("seq", ++touchSeq);
            DataChannel channel = fastChannel != null
                    && fastChannel.state() == DataChannel.State.OPEN
                    ? fastChannel : dataChannel;
            if (sendJson(channel, cmd)) sentMove++;
            else sentDropped++;
        } catch (Throwable ignored) {}
    }

    /** Acessibilidade desligada no Eclipse = controles mortos; avisa. */
    private void updateAccWarning() {
        if (statusText == null || !firstFrameRendered || overlayVisible()) return;
        boolean btCovering = (btGamepad != null && btGamepad.isConnected())
                || hostPad;
        if (hostAccKnown && !hostAcc && !btCovering) {
            accWarningShowing = true;
            statusText.setText(hostAccSettings
                    ? "⚠️ Acessibilidade ligada no Eclipse, mas o serviço "
                            + "não conectou\n"
                            + "No Eclipse, desligue e religue a acessibilidade "
                            + "uma vez (comum após atualizar o app)"
                    : "⚠️ Ative a acessibilidade no Eclipse "
                            + "para os controles funcionarem\n"
                            + "(ou ligue o Gamepad Bluetooth no menu ⋮)");
            statusText.setVisibility(View.VISIBLE);
        } else if (accWarningShowing) {
            accWarningShowing = false;
            statusText.setVisibility(View.GONE);
        }
    }

    // ------------------------------------------------- configurações/overlay

    /** Mudança nas configurações: aplica local e manda ao Eclipse. */
    private void onSettingsChanged(StreamSettings s) {
        settings = s;
        // Tema mudou: repinta menu/painéis sem reconectar.
        if (Ui.themeMode(this) != appliedThemeMode) {
            appliedThemeMode = Ui.themeMode(this);
            Ui.applyTheme(this);
            rebuildMenuChrome();
        }
        statsVisible = s.statsOverlay;
        applyStatsOverlay();
        applyPadAlphaQuick();
        if (s.audioOn) {
            startAudioPlayer();
        } else if (audioPlayer != null) {
            audioPlayer.stop();
        }
        if (audioPlayer != null) {
            audioPlayer.setVolume(s.audioVolume / 100f);
        }
        refreshMenuLabels();
        scheduleMenuAutoHide();
        try {
            // Volume/overlay/tema são locais: só manda ao Eclipse
            // quando resolução/fps/bitrate/som mudam de verdade.
            String json = s.toJson().toString();
            if (!json.equals(lastSentSettings)) {
                lastSentSettings = json;
                JSONObject msg = s.toJson();
                msg.put("t", "settings");
                sendSignal(msg);
            }
        } catch (Throwable ignored) {}
    }

    private void rebuildMenuChrome() {
        try {
            if (menuButton != null) {
                menuButton.setTextColor(Ui.PRIMARY_DARK);
                menuButton.setBackground(Ui.rounded(
                        Ui.withAlpha(Ui.SURFACE, 205), Ui.BORDER, 999, this));
            }
            if (menuPanel != null && rootLayout != null) {
                boolean visible = menuPanel.getVisibility() == View.VISIBLE;
                rootLayout.removeView(menuPanel);
                menuPanel = buildMenuPanel();
                menuPanel.setVisibility(visible ? View.VISIBLE : View.GONE);
                rootLayout.addView(menuPanel);
            }
            if (editPanel != null) {
                editPanel.setBackground(Ui.rounded(
                        Ui.withAlpha(Ui.SURFACE, 235), Ui.BORDER, 20, this));
            }
        } catch (Throwable t) {
            Log.w(TAG, "repintar menu no tema novo", t);
        }
    }

    /** Overlay de estatísticas: canto, tamanho e opacidade salvos. */
    private void applyStatsOverlay() {
        if (statsText == null || settings == null) return;
        statsText.setTextSize(settings.statsSize);
        statsText.setBackground(Ui.rounded(
                Color.argb(settings.statsAlpha, 0, 0, 0), 0, 10, this));
        FrameLayout.LayoutParams lp =
                (FrameLayout.LayoutParams) statsText.getLayoutParams();
        if (lp != null) {
            int gravity;
            switch (settings.statsCorner) {
                case 0: gravity = Gravity.TOP | Gravity.START; break;
                case 1: gravity = Gravity.TOP | Gravity.END; break;
                case 3: gravity = Gravity.BOTTOM | Gravity.END; break;
                default: gravity = Gravity.BOTTOM | Gravity.START; break;
            }
            lp.gravity = gravity;
            lp.leftMargin = Ui.dp(this, 10);
            lp.rightMargin = Ui.dp(this, 10);
            // Não ficar embaixo do botão ⋮ no canto superior direito.
            lp.topMargin = Ui.dp(this,
                    settings.statsCorner == 1 ? 64 : 10);
            lp.bottomMargin = Ui.dp(this, 10);
            statsText.setLayoutParams(lp);
        }
        statsText.setVisibility(statsVisible ? View.VISIBLE : View.GONE);
        if (statsVisible) {
            if (statsText.getText().length() == 0) {
                statsText.setText("📊 Coletando estatísticas…");
            }
            startStatsPolling();
        }
    }

    private void applyPadAlphaQuick() {
        if (gamepad != null && settings != null
                && settings.padAlphaQuick >= 0) {
            gamepad.setPadAlpha(settings.padAlphaQuick / 100f);
        }
    }

    private void startAudioPlayer() {
        if (audioPlayer == null) audioPlayer = new AudioPlayer();
        audioPlayer.setVolume(settings.audioVolume / 100f);
        audioPlayer.start();
    }

    /**
     * Botão ⋮ some após alguns segundos (opcional); tocar no canto
     * superior direito traz de volta, sem roubar o toque do jogo
     * fora dessa área.
     */
    private final Runnable hideMenuButton = () -> {
        if (settings != null && settings.autoHideMenu
                && menuButton != null
                && (menuPanel == null
                        || menuPanel.getVisibility() != View.VISIBLE)
                && System.currentTimeMillis() - lastMenuTouchMs >= 4_000) {
            menuButton.setVisibility(View.INVISIBLE);
        }
    };

    private void scheduleMenuAutoHide() {
        diagHandler.removeCallbacks(hideMenuButton);
        if (menuButton != null) menuButton.setVisibility(View.VISIBLE);
        lastMenuTouchMs = System.currentTimeMillis();
        if (settings != null && settings.autoHideMenu) {
            diagHandler.postDelayed(hideMenuButton, 4_500);
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        try {
            if (settings != null && settings.autoHideMenu
                    && menuButton != null
                    && menuButton.getVisibility() != View.VISIBLE
                    && event.getActionMasked() == MotionEvent.ACTION_DOWN
                    && rootLayout != null
                    && event.getX() > rootLayout.getWidth() - Ui.dp(this, 90)
                    && event.getY() < Ui.dp(this, 90)) {
                scheduleMenuAutoHide();
                return true; // toque no canto só acorda o ⋮
            }
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                lastMenuTouchMs = System.currentTimeMillis();
                if (settings != null && settings.autoHideMenu
                        && menuButton != null
                        && menuButton.getVisibility() == View.VISIBLE) {
                    diagHandler.removeCallbacks(hideMenuButton);
                    diagHandler.postDelayed(hideMenuButton, 4_500);
                }
            }
        } catch (Throwable ignored) {}
        return super.dispatchTouchEvent(event);
    }

    /**
     * Latência estimada do vídeo: metade do RTT (rede) + buffer de
     * jitter médio + tempo médio de decodificação, das estatísticas
     * do WebRTC. É estimativa (não inclui captura/encode no host),
     * mas mostra onde o atraso mora.
     */
    private String latencyLine(Map<String, Object> inbound, Double rttMs) {
        // Média do INTERVALO (não da sessão toda): mostra o atraso
        // de agora e o efeito do guarda de latência do Eclipse.
        double jitterBufferMs = -1;
        Object delay = inbound.get("jitterBufferDelay");
        Object emitted = inbound.get("jitterBufferEmittedCount");
        if (delay instanceof Number && emitted instanceof Number) {
            double d = ((Number) delay).doubleValue();
            double e = ((Number) emitted).doubleValue();
            if (lastJitterEmitted > 0 && e > lastJitterEmitted) {
                jitterBufferMs = (d - lastJitterDelay) * 1000
                        / (e - lastJitterEmitted);
            } else if (e > 0) {
                jitterBufferMs = d * 1000 / e;
            }
            lastJitterDelay = d;
            lastJitterEmitted = e;
        }
        double decodeMs = -1;
        Object totalDecode = inbound.get("totalDecodeTime");
        Object framesDecoded = inbound.get("framesDecoded");
        if (totalDecode instanceof Number && framesDecoded instanceof Number) {
            double d = ((Number) totalDecode).doubleValue();
            double f = ((Number) framesDecoded).doubleValue();
            if (lastFramesDecoded > 0 && f > lastFramesDecoded) {
                decodeMs = (d - lastDecodeTime) * 1000
                        / (f - lastFramesDecoded);
            } else if (f > 0) {
                decodeMs = d * 1000 / f;
            }
            lastDecodeTime = d;
            lastFramesDecoded = f;
        }
        double estimated = (rttMs != null ? rttMs / 2 : 0)
                + Math.max(0, jitterBufferMs) + Math.max(0, decodeMs);
        // Input lag percebido (toque → ver o resultado): RTT inteiro
        // (toque vai, vídeo volta) + encode/fila no Eclipse +
        // buffer + decode. Captura/render somam ~1 quadro a mais,
        // fora da conta — é estimativa para comparar antes/depois.
        double inputLag = (rttMs != null ? rttMs : 0)
                + Math.max(0, hostEncodeMs) + Math.max(0, hostPacerMs)
                + Math.max(0, jitterBufferMs) + Math.max(0, decodeMs);
        return "\n⏱️ latência estimada ~" + Math.round(estimated) + " ms"
                + " (rede " + (rttMs != null
                        ? Math.round(rttMs / 2) + " ms" : "—")
                + " · buffer " + (jitterBufferMs >= 0
                        ? Math.round(jitterBufferMs) + " ms" : "—")
                + (appliedBufferCapMs > 0
                        ? " teto " + appliedBufferCapMs + " "
                                + (appliedLatencyMode == 1
                                        ? "mínima" : "equilibrada")
                        : "")
                + " · decode " + (decodeMs >= 0
                        ? Math.round(decodeMs) + " ms" : "—") + ")"
                + "\n🎮 input lag estimado ~" + Math.round(inputLag)
                + " ms (ping " + (rttMs != null
                        ? Math.round(rttMs) : "—")
                + " + encode " + (hostEncodeMs >= 0
                        ? Math.round(hostEncodeMs) : "—")
                + " + fila " + (hostPacerMs >= 0
                        ? Math.round(hostPacerMs) : "—")
                + " + buffer " + (jitterBufferMs >= 0
                        ? Math.round(jitterBufferMs) : "—")
                + " + decode " + (decodeMs >= 0
                        ? Math.round(decodeMs) : "—") + ")";
    }

    private void globalAction(String action) {
        try {
            sendCommand(new JSONObject().put("t", "global").put("a", action));
        } catch (Exception ignored) {}
    }

    // ---------------------------------------------------------- gamepad físico

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (gamepad == null) return super.dispatchKeyEvent(event);
        if ((event.getSource() & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (event.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) {
            Integer control = mapButton(event.getKeyCode());
            if (control != null) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    gamepad.physicalButton(control, true);
                } else if (event.getAction() == KeyEvent.ACTION_UP) {
                    gamepad.physicalButton(control, false);
                }
                return true;
            }
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP
                || event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                try {
                    sendCommand(new JSONObject().put("t", "volume")
                            .put("a", event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP
                                    ? "up" : "down"));
                } catch (Exception ignored) {}
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private Integer mapButton(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_A: return GamepadView.BTN_A;
            case KeyEvent.KEYCODE_BUTTON_B: return GamepadView.BTN_B;
            case KeyEvent.KEYCODE_BUTTON_X: return GamepadView.BTN_X;
            case KeyEvent.KEYCODE_BUTTON_Y: return GamepadView.BTN_Y;
            case KeyEvent.KEYCODE_BUTTON_L1: return GamepadView.BTN_L1;
            case KeyEvent.KEYCODE_BUTTON_R1: return GamepadView.BTN_R1;
            case KeyEvent.KEYCODE_BUTTON_L2: return GamepadView.BTN_L2;
            case KeyEvent.KEYCODE_BUTTON_R2: return GamepadView.BTN_R2;
            case KeyEvent.KEYCODE_DPAD_UP: return GamepadView.BTN_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return GamepadView.BTN_DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return GamepadView.BTN_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return GamepadView.BTN_RIGHT;
            case KeyEvent.KEYCODE_BUTTON_START: return GamepadView.BTN_START;
            case KeyEvent.KEYCODE_BUTTON_SELECT: return GamepadView.BTN_SELECT;
            default: return null;
        }
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        if (gamepad == null) return super.onGenericMotionEvent(event);
        if ((event.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                && event.getAction() == MotionEvent.ACTION_MOVE) {
            gamepad.physicalStick(GamepadView.STICK_L,
                    event.getAxisValue(MotionEvent.AXIS_X),
                    event.getAxisValue(MotionEvent.AXIS_Y));
            gamepad.physicalStick(GamepadView.STICK_R,
                    event.getAxisValue(MotionEvent.AXIS_Z),
                    event.getAxisValue(MotionEvent.AXIS_RZ));
            float hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X);
            float hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
            gamepad.physicalButton(GamepadView.BTN_LEFT, hatX < -0.5f);
            gamepad.physicalButton(GamepadView.BTN_RIGHT, hatX > 0.5f);
            gamepad.physicalButton(GamepadView.BTN_UP, hatY < -0.5f);
            gamepad.physicalButton(GamepadView.BTN_DOWN, hatY > 0.5f);
            return true;
        }
        return super.onGenericMotionEvent(event);
    }

    @Override
    protected void onDestroy() {
        running = false;
        tunRelay.stop();
        try {
            if (multicastLock != null && multicastLock.isHeld()) {
                multicastLock.release();
            }
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (Throwable ignored) {}
        diagHandler.removeCallbacksAndMessages(null);
        try {
            sendSignal(new JSONObject().put("t", "bye"));
        } catch (Throwable ignored) {}
        try { if (gamepad != null) gamepad.releaseAll(); } catch (Throwable ignored) {}
        try { if (btGamepad != null) btGamepad.stop(); } catch (Throwable ignored) {}
        try { if (audioPlayer != null) audioPlayer.stop(); } catch (Throwable ignored) {}
        try {
            if (remoteTrack != null && renderer != null) remoteTrack.removeSink(renderer);
        } catch (Throwable ignored) {}
        try { if (fastChannel != null) fastChannel.close(); } catch (Throwable ignored) {}
        try { if (fastChannel != null) fastChannel.dispose(); } catch (Throwable ignored) {}
        try { if (dataChannel != null) dataChannel.close(); } catch (Throwable ignored) {}
        try { if (dataChannel != null) dataChannel.dispose(); } catch (Throwable ignored) {}
        try { if (peerConnection != null) peerConnection.close(); } catch (Throwable ignored) {}
        try { if (peerConnection != null) peerConnection.dispose(); } catch (Throwable ignored) {}
        try { if (factory != null) factory.dispose(); } catch (Throwable ignored) {}
        try { if (renderer != null) renderer.release(); } catch (Throwable ignored) {}
        try { if (eglBase != null) eglBase.release(); } catch (Throwable ignored) {}
        try { if (socket != null) socket.close(); } catch (Throwable ignored) {}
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

package app.luar.controle;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Luar (controle): descoberta automática de hosts Eclipse na rede local
 * (mDNS/NSD + varredura da sub-rede como plano B), entrada manual de IP
 * e PIN de pareamento quando o Eclipse exige.
 * Tema BESTZONE clean verde com branco.
 */
public class MainActivity extends Activity {

    static final int PORT = 8790;
    private static final String SERVICE_TYPE = "_eclipse._tcp";
    private static final String TAG = "LuarMain";

    private LinearLayout hostsLayout;
    private FrameLayout frameLayout;
    private TextView settingsSummary;
    private int appliedThemeMode = -1;
    private TextView searchingText;
    private TextView usbStatusText;
    private EditText ipField;
    private EditText pinField;

    private NsdManager nsdManager;
    private NsdManager.DiscoveryListener discoveryListener;
    private WifiManager.MulticastLock multicastLock;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private boolean resumed;
    private volatile boolean scanning;

    /** Host Eclipse encontrado (por mDNS ou pela varredura). */
    private static class HostInfo {
        String name;
        String ip;
        Boolean pinRequired; // null = desconhecido (Eclipse antigo)
        boolean fromScan;
        boolean wired;       // achado pela rede cabeada (cabo USB/Ethernet)
        long lostSinceMs;    // mDNS avisou que sumiu (0 = presente)
    }

    private final Map<String, HostInfo> hosts = new LinkedHashMap<>(); // ip -> host

    // NSD do Android só resolve um serviço por vez em versões antigas:
    // fila serial de resolução para não perder hosts.
    private final ArrayDeque<NsdServiceInfo> resolveQueue = new ArrayDeque<>();
    private boolean resolving;

    private static boolean crashHandlerInstalled;

    /**
     * Se algo ainda derrubar o app, guarda a causa para mostrar na próxima
     * abertura (diagnóstico sem precisar de cabo/logcat).
     */
    private void installCrashRecorder() {
        if (crashHandlerInstalled) return;
        crashHandlerInstalled = true;
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                StringWriter sw = new StringWriter();
                error.printStackTrace(new PrintWriter(sw));
                try (FileWriter w = new FileWriter(
                        new File(getFilesDir(), "last-crash.txt"))) {
                    w.write(sw.toString());
                }
            } catch (Throwable ignored) {}
            if (previous != null) previous.uncaughtException(thread, error);
        });
    }

    private String lastCrashSummary() {
        try {
            File f = new File(getFilesDir(), "last-crash.txt");
            if (!f.exists()) return null;
            String text = new String(Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
            // Mostra só as primeiras linhas (causa), sem apagar o arquivo.
            String[] lines = text.split("\n");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(lines.length, 4); i++) {
                if (sb.length() > 0) sb.append("\n");
                sb.append(lines[i]);
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        appliedThemeMode = Ui.themeMode(this);
        installCrashRecorder();

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(this, 18), Ui.dp(this, 20), Ui.dp(this, 18), Ui.dp(this, 28));
        scroll.addView(root);

        root.addView(Ui.hero(this, "🌙 Luar",
                "Controle outro celular Android e jogue nele, como um "
                        + "Moonlight para Android.",
                "CONTROLE · BESTZONE"));

        LinearLayout hostsCard = Ui.card(this);
        hostsCard.addView(Ui.chip(this, "CONTROLE"));
        TextView hostsTitle = Ui.sectionTitle(this, "🛰️", "Aparelhos com Eclipse na rede");
        hostsTitle.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 4));
        hostsCard.addView(hostsTitle);
        searchingText = Ui.text(this, "Procurando na rede Wi-Fi…", 14, Ui.MUTED, false);
        hostsCard.addView(searchingText);
        hostsLayout = new LinearLayout(this);
        hostsLayout.setOrientation(LinearLayout.VERTICAL);
        hostsCard.addView(hostsLayout);
        Button searchAgain = Ui.ghostButton(this, "🔍  Procurar novamente");
        searchAgain.setOnClickListener(v -> {
            searchingText.setText("Procurando na rede (mDNS + varredura)…");
            refreshUsbStatus();
            restartDiscovery();
            scanSubnet();
        });
        hostsCard.addView(searchAgain);
        root.addView(hostsCard);

        LinearLayout manualCard = Ui.card(this);
        manualCard.addView(Ui.sectionTitle(this, "⌨️", "Conectar manualmente"));
        TextView manualHint = Ui.text(this,
                "Na mesma rede, o Eclipse aparece sozinho acima. De fora "
                        + "de casa, a busca automática não atravessa o "
                        + "Tailscale: ligue o Tailscale nos dois aparelhos "
                        + "(mesma conta) e digite aqui o IP 🌐 100.x "
                        + "mostrado na tela do Eclipse.",
                14, Ui.MUTED, false);
        manualHint.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 2));
        manualHint.setLineSpacing(0, 1.25f);
        manualCard.addView(manualHint);
        ipField = field("IP do Eclipse (ex.: 192.168.0.10 ou 100.x.x.x)",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        manualCard.addView(ipField);
        pinField = field("PIN de 4 dígitos (só se o Eclipse exigir)",
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        manualCard.addView(pinField);
        Button connect = Ui.primaryButton(this, "Conectar");
        connect.setOnClickListener(v -> connect(
                ipField.getText().toString().trim(),
                pinField.getText().toString().trim()));
        manualCard.addView(connect);
        root.addView(manualCard);

        // Controle por cabo USB (pedido do usuário): sem root, nenhum
        // app vira gamepad USB de verdade — mas o cabo vira uma rede
        // cabeada (tethering USB) e vídeo/comandos vão pelo fio.
        LinearLayout usbCard = Ui.card(this);
        usbCard.addView(Ui.text(this, "🔌 Controle por cabo USB",
                17, Ui.TEXT, true));
        usbStatusText = Ui.text(this, "", 14, Ui.MUTED, false);
        usbStatusText.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 4));
        usbStatusText.setLineSpacing(0, 1.25f);
        usbCard.addView(usbStatusText);
        Button tetherButton = Ui.ghostButton(this,
                "Abrir configurações de tethering USB");
        tetherButton.setOnClickListener(v -> openTetherSettings());
        usbCard.addView(tetherButton);
        root.addView(usbCard);
        refreshUsbStatus();

        LinearLayout gamepadCard = Ui.card(this);
        gamepadCard.addView(Ui.sectionTitle(this, "🎮", "Controle virtual"));
        TextView gamepadInfo = Ui.text(this,
                "Posicione os botões, ajuste tamanho e transparência, escolha "
                        + "o que aparece na tela e monte um perfil para cada jogo — "
                        + "sem precisar conectar.",
                14, Ui.MUTED, false);
        gamepadInfo.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 4));
        gamepadInfo.setLineSpacing(0, 1.25f);
        gamepadCard.addView(gamepadInfo);
        Button configGamepad = Ui.primaryButton(this, "🎮 Configurar controle");
        configGamepad.setOnClickListener(v -> {
            try {
                startActivity(new Intent(this, GamepadConfigActivity.class));
            } catch (Throwable t) {
                Log.e(TAG, "abrir configurar controle", t);
                Toast.makeText(this, "Não foi possível abrir a configuração: "
                        + t.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
            }
        });
        gamepadCard.addView(configGamepad);
        root.addView(gamepadCard);

        // Configurações da transmissão (resolução, som, overlay, tema):
        // valem para a próxima conexão e, durante o jogo, pelo menu ⋮.
        LinearLayout settingsCard = Ui.card(this);
        settingsCard.addView(Ui.text(this, "Configurações da transmissão",
                17, Ui.TEXT, true));
        settingsSummary = Ui.text(this, "", 14, Ui.MUTED, false);
        settingsSummary.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 4));
        settingsSummary.setLineSpacing(0, 1.25f);
        settingsCard.addView(settingsSummary);
        Button settingsButton = Ui.primaryButton(this,
                "⚙️ Resolução, som, overlay e tema");
        settingsButton.setOnClickListener(v -> StreamSettings.showDialog(
                this, StreamSettings.load(this), changed -> {
                    refreshSettingsSummary();
                    if (Ui.themeMode(this) != appliedThemeMode) {
                        recreate();
                    }
                }));
        settingsCard.addView(settingsButton);
        root.addView(settingsCard);
        refreshSettingsSummary();

        LinearLayout infoCard = Ui.card(this);
        infoCard.addView(Ui.sectionTitle(this, "💡", "Como funciona"));
        TextView info = Ui.text(this,
                "1. No outro celular, abra o Eclipse e inicie a transmissão "
                        + "(ou deixe o início com o sistema ligado).\n"
                        + "2. Aqui, o Eclipse aparece sozinho na lista — toque nele. "
                        + "Se ele exigir PIN, digite o PIN; sem PIN, conecta direto.\n"
                        + "3. Se o Eclipse tiver atalhos, escolha o jogo na grade "
                        + "para abrir direto (ou entre na tela inicial).\n\n"
                        + "Mesma rede nos dois aparelhos: Wi-Fi (5 GHz de "
                        + "preferência) ou cabo USB com tethering ligado "
                        + "(veja o cartão do cabo acima). "
                        + "Na tela do jogo: toque direto, gamepad virtual editável e "
                        + "suporte a controle físico Bluetooth/USB. Fora de casa, "
                        + "conecte pelo IP do Tailscale no campo manual.",
                14, Ui.MUTED, false);
        info.setPadding(0, Ui.dp(this, 8), 0, 0);
        info.setLineSpacing(0, 1.25f);
        infoCard.addView(info);
        Button rever = Ui.ghostButton(this, "👋  Rever boas-vindas");
        rever.setOnClickListener(v -> showWelcome());
        infoCard.addView(rever);
        root.addView(infoCard);

        String crash = lastCrashSummary();
        if (crash != null) {
            LinearLayout crashCard = Ui.card(this);
            crashCard.addView(Ui.text(this, "Último erro registrado", 17, Ui.DANGER, true));
            TextView crashText = Ui.text(this, crash
                    + "\n\nSe o app fechar de novo, mande um print desta tela.",
                    13, Ui.MUTED, false);
            crashText.setPadding(0, Ui.dp(this, 8), 0, 0);
            crashCard.addView(crashText);
            Button clear = Ui.ghostButton(this, "Limpar registro");
            clear.setOnClickListener(v -> {
                try {
                    new File(getFilesDir(), "last-crash.txt").delete();
                } catch (Throwable ignored) {}
                crashCard.setVisibility(View.GONE);
            });
            crashCard.addView(clear);
            root.addView(crashCard);
        }

        TextView footer = Ui.text(this, "Luar 1.8.4 · BESTZONE · código aberto",
                12, Ui.MUTED, false);
        footer.setGravity(Gravity.CENTER);
        root.addView(footer);

        frameLayout = new FrameLayout(this);
        frameLayout.addView(scroll);
        setContentView(frameLayout);
        if (!Ui.welcomeSeen(this)) {
            // Primeira abertura: boas-vindas + permissões + primeira
            // conexão manual. Da próxima vez, conecta sozinho.
            showWelcome();
        } else {
            maybeAutoConnect();
        }
    }

    /** Boas-vindas com o mascote (1º uso ou pelo botão no cartão). */
    private void showWelcome() {
        if (frameLayout == null) return;
        final FrameLayout[] ref = new FrameLayout[1];
        ref[0] = Ui.welcome(this, "🌙 Luar",
                "Bem-vindo ao controle BESTZONE! Jogue no outro "
                        + "celular como se ele estivesse na sua mão.",
                new String[]{
                        "No outro celular, abra o Eclipse e inicie a "
                                + "transmissão (mesma rede Wi-Fi).",
                        "Aqui, toque no aparelho que aparecer na lista. "
                                + "Se ele exigir PIN, digite o PIN.",
                        "Escolha o jogo na grade para abrir direto, ou "
                                + "entre na tela inicial do host.",
                        "Monte seu controle em \u201cConfigurar "
                                + "controle\u201d: botões, tamanho e perfis "
                                + "por jogo.",
                },
                v -> {
                    Ui.markWelcomeSeen(this);
                    frameLayout.removeView(ref[0]);
                    requestFirstPermissions();
                });
        frameLayout.addView(ref[0]);
    }

    /**
     * Permissões da primeira vez, de uma vez: Bluetooth (só para o
     * modo Gamepad Bluetooth opcional). O resto do Luar não pede
     * permissão perigosa nenhuma.
     */
    private void requestFirstPermissions() {
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                java.util.List<String> missing = new ArrayList<>();
                if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                        != PackageManager.PERMISSION_GRANTED) {
                    missing.add(Manifest.permission.BLUETOOTH_CONNECT);
                }
                if (checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE)
                        != PackageManager.PERMISSION_GRANTED) {
                    missing.add(Manifest.permission.BLUETOOTH_ADVERTISE);
                }
                if (!missing.isEmpty()) {
                    requestPermissions(
                            missing.toArray(new String[0]), 7001);
                }
            }
        } catch (Throwable ignored) {}
    }

    /**
     * Ao abrir (depois da primeira conexão manual), entra direto no
     * último Eclipse usado — IP, PIN ou sem PIN salvos. Se ele não
     * responder em alguns segundos, a tela de transmissão volta
     * para esta lista com a descoberta rodando.
     */
    private void maybeAutoConnect() {
        try {
            if (!StreamSettings.load(this).autoConnect) return;
            android.content.SharedPreferences p =
                    getSharedPreferences(StreamSettings.PREFS, MODE_PRIVATE);
            String lastHost = p.getString("last-host", "");
            if (lastHost == null || lastHost.isEmpty()) return;
            int lastPort = p.getInt("last-port", PORT);
            String lastPin = p.getString("last-pin", "");
            String lastName = p.getString("last-name", "Eclipse");
            Toast.makeText(this, "Conectando automaticamente ao "
                    + lastName + "…", Toast.LENGTH_SHORT).show();
            Intent intent = new Intent(this, StreamActivity.class);
            intent.putExtra("host", lastHost);
            intent.putExtra("port", lastPort);
            intent.putExtra("pin", lastPin != null ? lastPin : "");
            intent.putExtra("auto", true);
            startActivity(intent);
        } catch (Throwable t) {
            Log.w(TAG, "auto-conectar", t);
        }
    }

    private void refreshSettingsSummary() {
        if (settingsSummary == null) return;
        StreamSettings s = StreamSettings.load(this);
        String theme = Ui.themeMode(this) == Ui.THEME_DARK ? "escuro"
                : Ui.themeMode(this) == Ui.THEME_SYSTEM ? "do sistema"
                : "claro";
        settingsSummary.setText(s.summary() + " · tema " + theme
                + (s.autoConnect ? " · conecta sozinho ao abrir" : "")
                + (s.statsOverlay ? " · overlay de estatísticas ligado" : "")
                + ". Durante o jogo, ajuste tudo pelo menu ⋮, "
                + "sem reconectar.");
    }

    /** Status do modo cabeado: cabo detectado ou como ligar. */
    private void refreshUsbStatus() {
        if (usbStatusText == null) return;
        String wired = null;
        try {
            wired = wiredLocalIp();
        } catch (Throwable ignored) {}
        if (wired != null) {
            usbStatusText.setText("✅ Cabo detectado! Este aparelho está na "
                    + "rede cabeada com o IP " + wired + ". Toque em "
                    + "\"Procurar novamente\" acima: o Eclipse aparece pela "
                    + "rede do cabo (marcado com 🔌) e o vídeo/comandos "
                    + "vão pelo fio, com latência menor que no Wi-Fi.");
            usbStatusText.setTextColor(Ui.PRIMARY_DARK);
        } else {
            usbStatusText.setText("Sem root, nenhum app vira um gamepad "
                    + "USB de verdade (o Android não deixa). Mas dá para "
                    + "jogar pelo fio: conecte o cabo USB entre os dois "
                    + "aparelhos e ligue o \"tethering USB\" (vínculo USB) "
                    + "em um deles. Isso cria uma rede cabeada entre os "
                    + "dois e o Luar encontra o Eclipse por ela "
                    + "automaticamente. Para gamepad de verdade sem fio, "
                    + "use o Gamepad Bluetooth no menu ⋮ durante o jogo; "
                    + "controle físico plugado aqui no USB também funciona.");
            usbStatusText.setTextColor(Ui.MUTED);
        }
    }

    /** Abre as configurações de tethering (vínculo USB) do sistema. */
    private void openTetherSettings() {
        String[] actions = {
                "android.settings.TETHER_SETTINGS",
                android.provider.Settings.ACTION_WIRELESS_SETTINGS,
                android.provider.Settings.ACTION_SETTINGS,
        };
        for (String action : actions) {
            try {
                startActivity(new Intent(action));
                return;
            } catch (Exception ignored) {}
        }
    }

    private EditText field(String hint, int inputType) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(inputType);
        e.setTextSize(16);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.MUTED);
        e.setBackground(Ui.rounded(Ui.BG, Ui.BORDER, 14, this));
        e.setPadding(Ui.dp(this, 16), Ui.dp(this, 13), Ui.dp(this, 16), Ui.dp(this, 13));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 10);
        e.setLayoutParams(lp);
        return e;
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

    private void connect(String ip, String pin) {
        if (ip.isEmpty()) {
            Toast.makeText(this, "Digite ou escolha o IP do Eclipse.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (isTailscaleIp(ip)) {
            Toast.makeText(this, "🌐 Conectando pelo Tailscale — "
                    + "confira se ele está ligado nos dois aparelhos.",
                    Toast.LENGTH_SHORT).show();
        }
        // PIN é opcional: vazio conecta direto e, se o Eclipse exigir,
        // a tela de transmissão pede o PIN então.
        if (!pin.isEmpty() && pin.length() != 4) {
            Toast.makeText(this, "PIN tem 4 dígitos — ou deixe vazio se o "
                    + "Eclipse não exigir.", Toast.LENGTH_SHORT).show();
            pinField.requestFocus();
            return;
        }
        try {
            Intent intent = new Intent(this, StreamActivity.class);
            intent.putExtra("host", ip);
            intent.putExtra("port", PORT);
            intent.putExtra("pin", pin);
            startActivity(intent);
        } catch (Throwable t) {
            Log.e(TAG, "abrir tela de transmissão", t);
            Toast.makeText(this, "Não foi possível abrir a tela de vídeo: "
                    + t.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
        }
    }

    // -------------------------------------------------------------- descoberta

    @Override
    protected void onResume() {
        super.onResume();
        if (Ui.themeMode(this) != appliedThemeMode) {
            recreate();
            return;
        }
        boolean wasDark = Ui.isDark();
        Ui.applyTheme(this);
        if (wasDark != Ui.isDark()) {
            recreate();
            return;
        }
        refreshSettingsSummary();
        refreshUsbStatus();
        resumed = true;
        startDiscovery();
        // mDNS não achou nada em alguns segundos? Varre a sub-rede.
        uiHandler.postDelayed(autoScan, 4_000);
        uiHandler.postDelayed(periodicSearch, 20_000);
    }

    @Override
    protected void onPause() {
        resumed = false;
        uiHandler.removeCallbacks(autoScan);
        uiHandler.removeCallbacks(periodicSearch);
        uiHandler.removeCallbacks(restartDiscoveryLater);
        stopDiscovery();
        super.onPause();
    }

    private final Runnable autoScan = () -> {
        if (resumed && hosts.isEmpty()) scanSubnet();
    };

    /** NSD do Android é frágil: sem host achado, reinicia a busca e
     *  varre a sub-rede de tempos em tempos enquanto a tela estiver aberta. */
    private final Runnable periodicSearch = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            pruneLostHosts();
            if (hosts.isEmpty()) {
                restartDiscovery();
                scanSubnet();
            }
            uiHandler.postDelayed(this, 20_000);
        }
    };

    private final Runnable restartDiscoveryLater = () -> {
        if (resumed) restartDiscovery();
    };

    private void restartDiscovery() {
        stopDiscovery();
        startDiscovery();
    }

    private void startDiscovery() {
        WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (wifi != null && multicastLock == null) {
            multicastLock = wifi.createMulticastLock("luar-nsd");
            multicastLock.setReferenceCounted(false);
        }
        // Sem MulticastLock o Android filtra o mDNS e nada é encontrado.
        if (multicastLock != null && !multicastLock.isHeld()) multicastLock.acquire();

        if (nsdManager == null) {
            nsdManager = (NsdManager) getSystemService(NSD_SERVICE);
        }
        if (nsdManager == null || discoveryListener != null) return;
        discoveryListener = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) {}
            @Override public void onDiscoveryStopped(String type) {
                // Parou sozinha (acontece no Android): reinicia.
                discoveryListener = null;
                if (resumed) uiHandler.postDelayed(restartDiscoveryLater, 2_000);
            }
            @Override public void onStartDiscoveryFailed(String type, int error) {
                discoveryListener = null;
                runOnUiThread(() -> {
                    if (hosts.isEmpty()) {
                        searchingText.setText("Busca automática falhou — "
                                + "varrendo a rede…");
                    }
                });
                scanSubnet();
                if (resumed) uiHandler.postDelayed(restartDiscoveryLater, 5_000);
            }
            @Override public void onStopDiscoveryFailed(String type, int error) {}
            @Override public void onServiceFound(NsdServiceInfo info) {
                if (!info.getServiceType().contains("_eclipse")) return;
                synchronized (resolveQueue) {
                    resolveQueue.add(info);
                }
                processResolveQueue();
            }
            @Override public void onServiceLost(NsdServiceInfo info) {
                runOnUiThread(() -> {
                    // Não remove na hora: o Eclipse reanuncia de tempos
                    // em tempos e o serviço "some e volta". Marca e só
                    // limpa se continuar sumido (pruneLostHosts).
                    for (HostInfo host : hosts.values()) {
                        if (host.name.equals(info.getServiceName())
                                && !host.fromScan) {
                            host.lostSinceMs = System.currentTimeMillis();
                        }
                    }
                });
            }
        };
        try {
            nsdManager.discoverServices(SERVICE_TYPE,
                    NsdManager.PROTOCOL_DNS_SD, discoveryListener);
        } catch (Exception e) {
            discoveryListener = null;
            searchingText.setText("Não consegui procurar na rede. "
                    + "Use \"Procurar novamente\" ou o IP manual abaixo.");
        }
    }

    private void stopDiscovery() {
        if (nsdManager != null && discoveryListener != null) {
            try { nsdManager.stopServiceDiscovery(discoveryListener); } catch (Exception ignored) {}
            discoveryListener = null;
        }
        synchronized (resolveQueue) {
            resolveQueue.clear();
        }
        resolving = false;
        if (multicastLock != null && multicastLock.isHeld()) multicastLock.release();
    }

    private void processResolveQueue() {
        NsdServiceInfo next;
        synchronized (resolveQueue) {
            if (resolving) return;
            next = resolveQueue.poll();
            if (next == null) return;
            resolving = true;
        }
        try {
            nsdManager.resolveService(next, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo i, int error) {
                    resolving = false;
                    processResolveQueue();
                }
                @Override public void onServiceResolved(NsdServiceInfo resolved) {
                    resolving = false;
                    try {
                        InetAddress addr = pickIpv4(resolved);
                        if (addr != null) {
                            Boolean pinRequired = null;
                            Map<String, byte[]> attrs = resolved.getAttributes();
                            if (attrs != null && attrs.containsKey("pin")) {
                                pinRequired = "1".equals(new String(
                                        attrs.get("pin"), StandardCharsets.UTF_8));
                            }
                            addHost(resolved.getServiceName(),
                                    addr.getHostAddress(), pinRequired, false);
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "onServiceResolved", t);
                    }
                    processResolveQueue();
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "resolveService", t);
            resolving = false;
            processResolveQueue();
        }
    }

    /** Prefere IPv4 (a sinalização do Eclipse é IPv4). */
    private InetAddress pickIpv4(NsdServiceInfo resolved) {
        List<InetAddress> addrs;
        if (Build.VERSION.SDK_INT >= 34) {
            addrs = resolved.getHostAddresses();
        } else {
            InetAddress host = resolved.getHost();
            addrs = host != null ? Collections.singletonList(host)
                    : Collections.emptyList();
        }
        InetAddress fallback = null;
        for (InetAddress addr : addrs) {
            if (addr instanceof Inet4Address) return addr;
            if (fallback == null) fallback = addr;
        }
        return fallback;
    }

    private void addHost(String name, String ip, Boolean pinRequired,
                         boolean fromScan) {
        addHost(name, ip, pinRequired, fromScan, false);
    }

    private void addHost(String name, String ip, Boolean pinRequired,
                         boolean fromScan, boolean wired) {
        if (ip == null || ip.isEmpty()) return;
        runOnUiThread(() -> {
            HostInfo host = hosts.get(ip);
            if (host == null) {
                host = new HostInfo();
                host.ip = ip;
                hosts.put(ip, host);
            }
            host.name = name != null && !name.isEmpty() ? name : "Eclipse";
            if (pinRequired != null) host.pinRequired = pinRequired;
            host.fromScan = host.fromScan && fromScan;
            if (wired) host.wired = true;
            host.lostSinceMs = 0;
            renderHosts();
        });
    }

    private void pruneLostHosts() {
        long now = System.currentTimeMillis();
        boolean changed = hosts.values().removeIf(
                h -> h.lostSinceMs > 0 && now - h.lostSinceMs > 45_000);
        if (changed) renderHosts();
    }

    // ------------------------------------------------- varredura da sub-rede

    /**
     * Plano B quando o mDNS não responde: tenta conectar na porta 8790
     * dos endereços das redes locais deste aparelho — Wi-Fi E rede
     * cabeada (tethering USB/Ethernet, o modo "controle por cabo") — e
     * identifica o Eclipse pela resposta ao "probe" (nome + exige PIN).
     * Timeout curto e paralelismo moderado; roda em segundo plano.
     */
    private void scanSubnet() {
        if (scanning) return;
        scanning = true;
        runOnUiThread(this::renderHosts);
        new Thread(() -> {
            try {
                List<long[]> subnets = localSubnets();
                if (subnets.isEmpty()) {
                    runOnUiThread(() -> {
                        if (hosts.isEmpty()) {
                            searchingText.setText("Sem rede local (Wi-Fi "
                                    + "ou cabo USB) para procurar. Pelo "
                                    + "Tailscale, digite o IP 100.x do "
                                    + "Eclipse no campo manual abaixo.");
                        }
                    });
                    return;
                }
                // Alvos: ip -> veio da rede cabeada?
                Map<Long, Boolean> targets = new LinkedHashMap<>();
                for (long[] local : subnets) {
                    long ownIp = local[0];
                    int prefix = (int) local[1];
                    boolean wired = local[2] == 1;
                    if (prefix < 24) prefix = 24; // no máximo um /24
                    if (prefix > 30) prefix = 30;
                    long mask = (0xFFFFFFFFL << (32 - prefix)) & 0xFFFFFFFFL;
                    long base = ownIp & mask;
                    long size = 1L << (32 - prefix);
                    for (long i = 1; i < size - 1; i++) {
                        long ip = base + i;
                        if (ip == ownIp) continue;
                        Boolean prev = targets.get(ip);
                        targets.put(ip, wired || Boolean.TRUE.equals(prev));
                    }
                }
                ExecutorService pool = Executors.newFixedThreadPool(48);
                CountDownLatch done = new CountDownLatch(targets.size());
                for (Map.Entry<Long, Boolean> target : targets.entrySet()) {
                    pool.execute(() -> {
                        try {
                            probeHost(ipToString(target.getKey()),
                                    target.getValue());
                        } finally {
                            done.countDown();
                        }
                    });
                }
                pool.shutdown();
                done.await();
            } catch (Throwable t) {
                Log.w(TAG, "varredura de sub-rede", t);
            } finally {
                scanning = false;
                runOnUiThread(this::renderHosts);
            }
        }, "luar-subnet-scan").start();
    }

    /** Pergunta a um endereço se ele é um Eclipse (mensagem "probe"). */
    private void probeHost(String ip, boolean wired) {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(ip, PORT), 300);
            socket.setSoTimeout(700);
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(
                    socket.getOutputStream(), StandardCharsets.UTF_8));
            out.write(new JSONObject().put("t", "probe").put("name", "Luar")
                    .toString());
            out.write("\n");
            out.flush();
            BufferedReader in = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.UTF_8));
            String line = in.readLine();
            if (line == null) return;
            JSONObject msg = new JSONObject(line);
            if ("eclipse".equals(msg.optString("t"))) {
                addHost(msg.optString("name", "Eclipse"), ip,
                        msg.has("pin") ? msg.optBoolean("pin") : null, true,
                        wired);
            }
        } catch (Throwable ignored) {
            // Endereço sem Eclipse (a imensa maioria): segue a varredura.
        } finally {
            try { socket.close(); } catch (Throwable ignored) {}
        }
    }

    /**
     * Redes locais deste aparelho: [ip, prefixo, cabeada?1:0] do Wi-Fi
     * e da rede cabeada (tethering USB aparece como Ethernet para quem
     * recebe; para quem compartilha, a interface é rndis/usb). É o que
     * faz o modo "controle por cabo USB" ser achado automaticamente.
     */
    private List<long[]> localSubnets() {
        List<long[]> out = new ArrayList<>();
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    getSystemService(CONNECTIVITY_SERVICE);
            if (cm != null) {
                for (Network network : cm.getAllNetworks()) {
                    NetworkCapabilities caps =
                            cm.getNetworkCapabilities(network);
                    if (caps == null) continue;
                    boolean wifi = caps.hasTransport(
                            NetworkCapabilities.TRANSPORT_WIFI);
                    boolean wired = caps.hasTransport(
                            NetworkCapabilities.TRANSPORT_ETHERNET);
                    if (!wifi && !wired) continue;
                    LinkProperties props = cm.getLinkProperties(network);
                    if (props == null) continue;
                    for (LinkAddress link : props.getLinkAddresses()) {
                        InetAddress addr = link.getAddress();
                        if (addr instanceof Inet4Address
                                && addr.isSiteLocalAddress()) {
                            addSubnet(out, ipv4ToLong(addr),
                                    link.getPrefixLength(), wired);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "localSubnets (ConnectivityManager)", t);
        }
        // Interfaces que o ConnectivityManager não expõe como rede
        // (rndis do tethering USB de quem compartilha, ponto de acesso).
        try {
            java.util.Enumeration<java.net.NetworkInterface> ifaces =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (ifaces.hasMoreElements()) {
                java.net.NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String n = ni.getName().toLowerCase();
                boolean wired = n.startsWith("rndis") || n.startsWith("usb")
                        || n.startsWith("eth");
                boolean local = wired || n.startsWith("wlan")
                        || n.startsWith("ap") || n.startsWith("swlan");
                if (!local) continue;
                java.util.Enumeration<InetAddress> addrs =
                        ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address
                            && addr.isSiteLocalAddress()) {
                        addSubnet(out, ipv4ToLong(addr), 24, wired);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "localSubnets (interfaces)", t);
        }
        return out;
    }

    private static void addSubnet(List<long[]> out, long ip, int prefix,
                                  boolean wired) {
        for (long[] e : out) {
            if (e[0] == ip) {
                if (wired) e[2] = 1;
                return;
            }
        }
        out.add(new long[]{ip, prefix, wired ? 1 : 0});
    }

    /** IP deste aparelho na rede cabeada (cabo USB), ou null. */
    private String wiredLocalIp() {
        for (long[] subnet : localSubnets()) {
            if (subnet[2] == 1) return ipToString(subnet[0]);
        }
        return null;
    }

    private static long ipv4ToLong(InetAddress addr) {
        byte[] b = addr.getAddress();
        return ((b[0] & 0xFFL) << 24) | ((b[1] & 0xFFL) << 16)
                | ((b[2] & 0xFFL) << 8) | (b[3] & 0xFFL);
    }

    private static String ipToString(long ip) {
        return ((ip >> 24) & 0xFF) + "." + ((ip >> 16) & 0xFF) + "."
                + ((ip >> 8) & 0xFF) + "." + (ip & 0xFF);
    }

    private void renderHosts() {
        hostsLayout.removeAllViews();
        if (hosts.isEmpty()) {
            searchingText.setText(scanning
                    ? "Procurando na rede (mDNS + varredura)…"
                    : "Procurando na rede Wi-Fi…");
            hostsLayout.addView(Ui.emptyState(this, "🌙",
                    "Nenhum Eclipse por aqui ainda",
                    "Abra o Eclipse no outro celular, na mesma rede "
                            + "Wi-Fi, e ele aparece aqui sozinho."));
            return;
        }
        searchingText.setText(scanning
                ? "Procurando na rede… toque em um aparelho para conectar:"
                : "Toque em um aparelho para conectar:");
        for (HostInfo host : hosts.values()) {
            String pinLabel = host.pinRequired == null ? ""
                    : host.pinRequired ? "  ·  com PIN" : "  ·  sem PIN";
            String wiredLabel = host.wired ? "  ·  🔌 cabo USB" : "";
            LinearLayout b = new LinearLayout(this);
            b.setOrientation(LinearLayout.HORIZONTAL);
            b.setGravity(Gravity.CENTER_VERTICAL);
            b.setBackground(Ui.rounded(Ui.BG,
                    Ui.withAlpha(Ui.PRIMARY, 150), 18, this));
            b.setPadding(Ui.dp(this, 16), Ui.dp(this, 14),
                    Ui.dp(this, 16), Ui.dp(this, 14));
            b.setElevation(Ui.dp(this, 4));
            b.setOutlineSpotShadowColor(Ui.withAlpha(Ui.PRIMARY, 180));
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = Ui.dp(this, 10);
            b.setLayoutParams(rowLp);
            b.setClickable(true);
            b.setFocusable(true);
            TextView icon = Ui.text(this, "☀️", 26, Ui.TEXT, false);
            icon.setGravity(Gravity.CENTER);
            icon.setBackground(Ui.rounded(Ui.CHIP,
                    Ui.withAlpha(Ui.PRIMARY, 140), 999, this));
            icon.setLayoutParams(new LinearLayout.LayoutParams(
                    Ui.dp(this, 52), Ui.dp(this, 52)));
            b.addView(icon);
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 8), 0);
            texts.setLayoutParams(new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            texts.addView(Ui.text(this, host.name, 18, Ui.TEXT, true));
            texts.addView(Ui.text(this,
                    host.ip + pinLabel + wiredLabel, 13, Ui.MUTED, false));
            b.addView(texts);
            TextView chevron = Ui.text(this, "›", 30, Ui.PRIMARY_DARK, true);
            b.addView(chevron);
            b.setOnClickListener(v -> {
                ipField.setText(host.ip);
                String pin = pinField.getText().toString().trim();
                if (Boolean.TRUE.equals(host.pinRequired) && pin.length() != 4) {
                    Toast.makeText(this, "Este Eclipse exige PIN: digite o "
                            + "PIN mostrado nele.", Toast.LENGTH_SHORT).show();
                    pinField.requestFocus();
                } else {
                    // Sem PIN (ou desconhecido): conecta direto; se o
                    // Eclipse exigir, a tela de vídeo pede o PIN.
                    connect(host.ip, pin);
                }
            });
            hostsLayout.addView(b);
        }
    }
}

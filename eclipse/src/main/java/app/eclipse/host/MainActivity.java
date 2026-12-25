package app.eclipse.host;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Eclipse (host): tela inicial com status, PIN, qualidade e iniciar/parar.
 * Tema BESTZONE clean verde com branco.
 */
public class MainActivity extends Activity {

    static final String EXTRA_REQUEST_CAPTURE = "requestCapture";

    private static final int REQ_CAPTURE = 100;
    private static final int REQ_NOTIFICATIONS = 101;

    private TextView statusText;
    private TextView pinText;
    private TextView ipText;
    private TextView diagText;
    private TextView notifWarningText;
    private Button notifButton;
    private LinearLayout captureAlertCard;
    private boolean activityResumed;
    private final android.os.Handler refreshHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable periodicRefresh = new Runnable() {
        @Override public void run() {
            if (!activityResumed) return;
            refresh();
            refreshHandler.postDelayed(this, 2_000);
        }
    };
    private boolean capturePromptedForWait;
    private TextView accessibilityText;
    private TextView batteryText;
    private TextView usbStatusText;
    private TextView shizukuStatusText;
    private Button shizukuButton;
    private Switch shizukuSwitch;
    private Button mainButton;
    private Button fullScreenButton;
    private RadioGroup qualityGroup;
    private Switch bootSwitch;
    private Switch pinSwitch;
    private LinearLayout shortcutsLayout;
    private FrameLayout frameLayout;
    private boolean updatingUi;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(this, 18), Ui.dp(this, 20), Ui.dp(this, 18), Ui.dp(this, 28));
        scroll.addView(root);

        root.addView(Ui.hero(this, "☀️ Eclipse",
                "Este celular vira o host: transmita a tela e seja "
                        + "controlado pelo Luar.",
                "HOST · BESTZONE"));

        // O elemento mais destacado da tela: iniciar/parar a
        // transmissão, gigante e neon, acima de tudo o resto.
        mainButton = Ui.heroButton(this, "▶  Iniciar transmissão");
        mainButton.setOnClickListener(v -> onMainButton());
        root.addView(mainButton);

        // Card de status / PIN
        LinearLayout statusCard = Ui.card(this);
        statusCard.addView(Ui.chip(this, "HOST"));
        statusText = Ui.text(this, "Transmissão parada", 18, Ui.TEXT, true);
        statusText.setPadding(0, Ui.dp(this, 12), 0, 0);
        statusCard.addView(statusText);

        pinText = Ui.text(this, "PIN  — — — —", 30, Ui.PRIMARY_DARK, true);
        pinText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pinText.setPadding(0, Ui.dp(this, 10), 0, 0);
        statusCard.addView(pinText);

        ipText = Ui.text(this, "IP na rede local: " + HostService.localIp(), 14, Ui.MUTED, false);
        ipText.setPadding(0, Ui.dp(this, 6), 0, 0);
        statusCard.addView(ipText);

        diagText = Ui.text(this, "", 12, Ui.MUTED, false);
        diagText.setPadding(0, Ui.dp(this, 8), 0, 0);
        statusCard.addView(diagText);

        notifWarningText = Ui.text(this,
                "⚠️ Notificações do Eclipse desligadas: o alerta de captura "
                        + "não aparece quando o Luar conecta. Libere abaixo "
                        + "ou autorize pelo botão nesta tela.",
                14, Ui.DANGER, true);
        notifWarningText.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 4));
        notifWarningText.setLineSpacing(0, 1.25f);
        statusCard.addView(notifWarningText);
        notifButton = Ui.ghostButton(this, "Liberar notificações do Eclipse");
        notifButton.setOnClickListener(v -> {
            try {
                Intent intent = new Intent(
                        Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                startActivity(intent);
            } catch (Exception ignored) {
            }
        });
        statusCard.addView(notifButton);
        root.addView(statusCard);

        // Card de pareamento: PIN opcional (pedido do usuário).
        LinearLayout pinCard = Ui.card(this);
        LinearLayout pinHeader = new LinearLayout(this);
        pinHeader.setOrientation(LinearLayout.HORIZONTAL);
        pinHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView pinTitle = Ui.sectionTitle(this, "🔐", "Exigir PIN");
        pinTitle.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        pinHeader.addView(pinTitle);
        pinSwitch = new Switch(this);
        pinSwitch.setChecked(Prefs.requirePin(this));
        pinSwitch.setOnCheckedChangeListener((button, isChecked) -> {
            if (updatingUi) return;
            Prefs.setRequirePin(this, isChecked);
            // Reanuncia o mDNS com o atributo novo e atualiza a
            // notificação, se o serviço estiver no ar.
            if (HostService.getState() != HostService.State.STOPPED) {
                Intent service = new Intent(this, HostService.class)
                        .setAction(HostService.ACTION_REFRESH);
                if (Build.VERSION.SDK_INT >= 26) {
                    startForegroundService(service);
                } else {
                    startService(service);
                }
            }
            Toast.makeText(this, isChecked
                            ? "PIN exigido: o Luar pede o PIN ao conectar."
                            : "PIN desligado: o Luar conecta direto.",
                    Toast.LENGTH_LONG).show();
            refresh();
        });
        pinHeader.addView(pinSwitch);
        pinCard.addView(pinHeader);
        TextView pinInfo = Ui.text(this,
                "Ligado: quem conectar pelo Luar precisa digitar o PIN "
                        + "mostrado acima.\n\n"
                        + "Desligado: o Luar conecta direto, sem PIN — mas "
                        + "qualquer aparelho na mesma rede Wi-Fi também "
                        + "consegue conectar e controlar este celular. "
                        + "Desligue só em rede de confiança (a de casa).",
                14, Ui.MUTED, false);
        pinInfo.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 4));
        pinInfo.setLineSpacing(0, 1.25f);
        pinCard.addView(pinInfo);
        root.addView(pinCard);

        // Alerta óbvio quando o Luar já conectou e só falta o aceite:
        // não depender de notificação/tela cheia, que o sistema pode
        // silenciar. Fica no topo, com botão grande.
        captureAlertCard = Ui.card(this);
        captureAlertCard.addView(Ui.text(this,
                "📲 O Luar está aguardando!", 20, Ui.TEXT, true));
        TextView alertInfo = Ui.text(this,
                "Ele já conectou. Toque abaixo e aceite a "
                        + "captura de tela para o vídeo começar.",
                15, Ui.MUTED, false);
        alertInfo.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 4));
        alertInfo.setLineSpacing(0, 1.25f);
        captureAlertCard.addView(alertInfo);
        Button authorizeButton = Ui.primaryButton(this,
                "Autorizar captura agora");
        authorizeButton.setOnClickListener(v -> requestCapture());
        captureAlertCard.addView(authorizeButton);
        captureAlertCard.setVisibility(View.GONE);
        root.addView(captureAlertCard);

        // Card de acessibilidade
        LinearLayout accCard = Ui.card(this);
        accCard.addView(Ui.sectionTitle(this, "👆", "Controle por toque"));
        accessibilityText = Ui.text(this, "", 14, Ui.MUTED, false);
        accessibilityText.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 4));
        accCard.addView(accessibilityText);
        Button accButton = Ui.ghostButton(this, "Abrir configurações de acessibilidade");
        accButton.setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        accCard.addView(accButton);
        TextView audioText = Ui.text(this,
                "Som da transmissão: para o Luar ouvir o som do jogo/app "
                        + "daqui, o Android exige a permissão de áudio "
                        + "(é para capturar o som interno, não o microfone). "
                        + "Alguns apps bloqueiam a captura do próprio som.",
                14, Ui.MUTED, false);
        audioText.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 4));
        audioText.setLineSpacing(0, 1.25f);
        accCard.addView(audioText);
        Button audioButton = Ui.ghostButton(this,
                "Liberar permissão de áudio (som no Luar)");
        audioButton.setOnClickListener(v -> requestPermissions(
                new String[]{Manifest.permission.RECORD_AUDIO}, 102));
        accCard.addView(audioButton);
        root.addView(accCard);

        // Card de tema: claro BESTZONE (padrão) / escuro / sistema.
        LinearLayout themeCard = Ui.card(this);
        themeCard.addView(Ui.sectionTitle(this, "🎨", "Tema"));
        RadioGroup themeGroup = new RadioGroup(this);
        themeGroup.setOrientation(RadioGroup.VERTICAL);
        themeGroup.addView(radio("Claro — verde com branco BESTZONE",
                100 + Ui.THEME_LIGHT));
        themeGroup.addView(radio("Gamer — escuro com neon verde BESTZONE (padrão)",
                100 + Ui.THEME_DARK));
        themeGroup.addView(radio("Seguir o sistema", 100 + Ui.THEME_SYSTEM));
        themeGroup.check(100 + Ui.themeMode(this));
        themeGroup.setOnCheckedChangeListener((group, checkedId) -> {
            int mode = checkedId - 100;
            if (mode == Ui.themeMode(this)) return;
            Ui.setThemeMode(this, mode);
            recreate();
        });
        themeCard.addView(themeGroup);
        root.addView(themeCard);

        // Card de qualidade
        LinearLayout qualityCard = Ui.card(this);
        qualityCard.addView(Ui.sectionTitle(this, "📺", "Qualidade do vídeo"));
        qualityGroup = new RadioGroup(this);
        qualityGroup.setOrientation(RadioGroup.VERTICAL);
        qualityGroup.addView(radio("Econômica — até 960p, menor atraso em rede fraca", 960));
        qualityGroup.addView(radio("Automática — até 1600p (recomendada, baixa latência)", 1600));
        qualityGroup.addView(radio("Alta — até 2400p, pede Wi-Fi 5 GHz forte", 2400));
        int savedCap = Prefs.qualityCap(this);
        qualityGroup.check(savedCap == 960 || savedCap == 2400 ? savedCap : 1600);
        qualityGroup.setOnCheckedChangeListener((group, checkedId) ->
                Prefs.setQualityCap(this, checkedId));
        qualityCard.addView(qualityGroup);
        TextView qualityNote = Ui.text(this,
                "Durante a transmissão, o Luar também ajusta resolução, "
                        + "fps, bitrate (até 15 Mbps) e som no menu ⋮ dele — vale na hora.",
                13, Ui.MUTED, false);
        qualityNote.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        qualityCard.addView(qualityNote);
        root.addView(qualityCard);

        // Card de início com o sistema (só Eclipse)
        LinearLayout bootCard = Ui.card(this);
        LinearLayout bootHeader = new LinearLayout(this);
        bootHeader.setOrientation(LinearLayout.HORIZONTAL);
        bootHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView bootTitle = Ui.sectionTitle(this, "⏰", "Iniciar com o sistema");
        bootTitle.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        bootHeader.addView(bootTitle);
        bootSwitch = new Switch(this);
        bootSwitch.setChecked(Prefs.startWithSystem(this));
        bootSwitch.setOnCheckedChangeListener((button, isChecked) -> {
            if (updatingUi) return;
            Prefs.setStartWithSystem(this, isChecked);
            onBootSwitchChanged(isChecked);
        });
        bootHeader.addView(bootSwitch);
        bootCard.addView(bootHeader);
        TextView bootInfo = Ui.text(this,
                "Ao ligar o aparelho, o Eclipse sobe sozinho, aparece na rede "
                        + "e fica pronto aguardando o Luar.\n\n"
                        + "Limite do Android: a captura de tela sempre pede o seu "
                        + "aceite a cada reinicialização — sem root não há como "
                        + "transmitir vídeo sem esse toque. Quando o Luar conectar, "
                        + "o pedido de captura aparece aqui para você aceitar. "
                        + "O início automático acontece depois do primeiro "
                        + "desbloqueio do aparelho.",
                14, Ui.MUTED, false);
        bootInfo.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 4));
        bootInfo.setLineSpacing(0, 1.25f);
        bootCard.addView(bootInfo);

        batteryText = Ui.text(this, "", 14, Ui.MUTED, false);
        batteryText.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 4));
        bootCard.addView(batteryText);
        Button batteryButton = Ui.ghostButton(this,
                "Permitir execução em segundo plano (bateria)");
        batteryButton.setOnClickListener(v -> requestBatteryExemption());
        bootCard.addView(batteryButton);

        fullScreenButton = Ui.ghostButton(this,
                "Permitir alerta em tela cheia ao conectar");
        fullScreenButton.setOnClickListener(v -> requestFullScreenIntent());
        bootCard.addView(fullScreenButton);
        root.addView(bootCard);


        // Card de atalhos estilo Sunshine: jogos/apps que aparecem na
        // grade do Luar (estilo Moonlight) para abrir direto ao conectar.
        LinearLayout shortcutsCard = Ui.card(this);
        shortcutsCard.addView(Ui.sectionTitle(this, "🎮", "Atalhos"));
        TextView shortcutsInfo = Ui.text(this,
                "Jogos e apps que aparecem no Luar ao conectar, para abrir "
                        + "direto da grade — como no Sunshine/Moonlight. "
                        + "Use ↑ ↓ para ordenar e ✕ para remover.",
                14, Ui.MUTED, false);
        shortcutsInfo.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 4));
        shortcutsInfo.setLineSpacing(0, 1.25f);
        shortcutsCard.addView(shortcutsInfo);
        shortcutsLayout = new LinearLayout(this);
        shortcutsLayout.setOrientation(LinearLayout.VERTICAL);
        shortcutsCard.addView(shortcutsLayout);
        Button addShortcut = Ui.primaryButton(this, "+ Adicionar atalho");
        addShortcut.setOnClickListener(v -> showAppPicker());
        shortcutsCard.addView(addShortcut);
        root.addView(shortcutsCard);
        renderShortcuts();

        // Gamepad via Shizuku (autorizado pelo usuário): eventos de
        // gamepad de verdade injetados via shell/ADB sem root.
        LinearLayout shizukuCard = Ui.card(this);
        LinearLayout.LayoutParams shizukuLp =
                (LinearLayout.LayoutParams) shizukuCard.getLayoutParams();
        shizukuLp.topMargin = Ui.dp(this, 14);
        LinearLayout shizukuHeader = new LinearLayout(this);
        shizukuHeader.setOrientation(LinearLayout.HORIZONTAL);
        shizukuHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView shizukuTitle = Ui.text(this, "🕹️ Gamepad via Shizuku",
                17, Ui.TEXT, true);
        shizukuTitle.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        shizukuHeader.addView(shizukuTitle);
        shizukuSwitch = new Switch(this);
        shizukuSwitch.setChecked(Prefs.shizukuGamepad(this));
        shizukuSwitch.setOnCheckedChangeListener((button, isChecked) -> {
            if (updatingUi) return;
            Prefs.setShizukuGamepad(this, isChecked);
            ShizukuPad.refresh(this);
            refresh();
        });
        shizukuHeader.addView(shizukuSwitch);
        shizukuCard.addView(shizukuHeader);
        shizukuStatusText = Ui.text(this, "", 14, Ui.MUTED, false);
        shizukuStatusText.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 4));
        shizukuStatusText.setLineSpacing(0, 1.25f);
        shizukuCard.addView(shizukuStatusText);
        shizukuButton = Ui.ghostButton(this, "Abrir o Shizuku");
        shizukuButton.setOnClickListener(v -> onShizukuButton());
        shizukuCard.addView(shizukuButton);
        root.addView(shizukuCard);

        // Controle por cabo USB (pedido do usuário): sem root, nenhum
        // app vira gamepad USB de verdade — mas o cabo vira uma rede
        // cabeada entre os aparelhos (tethering USB) e o vídeo/comandos
        // vão pelo fio, com latência menor que no Wi-Fi.
        LinearLayout usbCard = Ui.card(this);
        LinearLayout.LayoutParams usbLp =
                (LinearLayout.LayoutParams) usbCard.getLayoutParams();
        usbLp.topMargin = Ui.dp(this, 14);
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

        // Como funciona / limites honestos
        LinearLayout infoCard = Ui.card(this);
        LinearLayout.LayoutParams infoLp = (LinearLayout.LayoutParams) infoCard.getLayoutParams();
        infoLp.topMargin = Ui.dp(this, 14);
        infoCard.addView(Ui.sectionTitle(this, "💡", "Como funciona"));
        TextView info = Ui.text(this,
                "1. Ative o serviço de acessibilidade do Eclipse (uma vez).\n"
                        + "2. Toque em Iniciar transmissão e aceite a captura de tela.\n"
                        + "3. No outro aparelho, abra o Luar e toque neste celular na lista "
                        + "(ele aparece sozinho; se o PIN estiver ligado, digite o PIN).\n\n"
                        + "Os dois aparelhos precisam estar na mesma rede — "
                        + "Wi-Fi ou cabo USB com tethering ligado (veja o "
                        + "cartão do cabo acima). "
                        + "A captura pede permissão a cada sessão (regra do Android) e "
                        + "apps de banco/DRM aparecem pretos. Sem root, sem conta, sem nuvem.\n\n"
                        + "Com \"Iniciar com o sistema\" ligado, o Eclipse já sobe "
                        + "pronto ao ligar o aparelho; falta só aceitar a captura "
                        + "quando for transmitir. Em aparelhos Xiaomi/Redmi/POCO, "
                        + "libere também o \"início automático\" do Eclipse nas "
                        + "configurações do sistema, senão ele pode não subir.",
                14, Ui.MUTED, false);
        info.setPadding(0, Ui.dp(this, 8), 0, 0);
        info.setLineSpacing(0, 1.25f);
        infoCard.addView(info);
        TextView captureNote = Ui.text(this,
                "🔐 Sobre autorizar a captura: o Android exige o seu "
                        + "aceite para capturar a tela — nenhum app sem "
                        + "root pode pular isso (nem com Shizuku). Mas "
                        + "você aceita UMA vez: enquanto o Eclipse "
                        + "estiver no ar, o Luar pode desconectar e "
                        + "reconectar sem pedir de novo. Novo aceite só "
                        + "ao parar a transmissão ou reiniciar o "
                        + "aparelho.",
                13, Ui.MUTED, false);
        captureNote.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 4));
        captureNote.setLineSpacing(0, 1.25f);
        infoCard.addView(captureNote);
        Button rever = Ui.ghostButton(this, "👋  Rever boas-vindas");
        rever.setOnClickListener(v -> showWelcome());
        infoCard.addView(rever);
        root.addView(infoCard);

        TextView footer = Ui.text(this, "Eclipse 1.7.3 · BESTZONE · código aberto",
                12, Ui.MUTED, false);
        footer.setGravity(Gravity.CENTER);
        root.addView(footer);

        frameLayout = new FrameLayout(this);
        frameLayout.addView(scroll);
        setContentView(frameLayout);
        if (!Ui.welcomeSeen(this)) showWelcome();

        java.util.List<String> wanted = new java.util.ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            wanted.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            wanted.add(Manifest.permission.RECORD_AUDIO);
        }
        if (!wanted.isEmpty()) {
            requestPermissions(wanted.toArray(new String[0]),
                    REQ_NOTIFICATIONS);
        }

        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    /** Toque na notificação "Eclipse pronto" / alerta de conexão. */
    private void handleIntent(Intent intent) {
        if (intent == null || !intent.getBooleanExtra(EXTRA_REQUEST_CAPTURE, false)) return;
        intent.removeExtra(EXTRA_REQUEST_CAPTURE);
        HostService.State state = HostService.getState();
        if (state == HostService.State.STOPPED || state == HostService.State.STANDBY) {
            requestCapture();
        }
    }

    private void onBootSwitchChanged(boolean enabled) {
        HostService.State state = HostService.getState();
        if (enabled && state == HostService.State.STOPPED) {
            // Já deixa o Eclipse de prontidão agora, sem esperar o reboot.
            Intent service = new Intent(this, HostService.class)
                    .setAction(HostService.ACTION_STANDBY);
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(service);
            } else {
                startService(service);
            }
            Toast.makeText(this,
                    "Eclipse pronto aguardando o Luar. Ao ligar o aparelho, sobe sozinho.",
                    Toast.LENGTH_LONG).show();
        } else if (!enabled && state == HostService.State.STANDBY) {
            stopService(new Intent(this, HostService.class));
        }
        refresh();
    }

    private void requestBatteryExemption() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            Toast.makeText(this, "Já está liberado da otimização de bateria.",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
            }
        }
    }

    private void requestFullScreenIntent() {
        if (Build.VERSION.SDK_INT < 34) return;
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception ignored) {
        }
    }


    /** Destaque máximo do botão principal, parado ou ao vivo. */
    private void styleMainButton(boolean active, String label) {
        if (mainButton == null) return;
        mainButton.setText(label);
        mainButton.setBackground(Ui.heroButtonBackground(this, active));
        mainButton.setTextColor(active
                ? android.graphics.Color.WHITE
                : android.graphics.Color.parseColor("#04150B"));
        int glow = active ? Ui.DANGER : Ui.PRIMARY;
        mainButton.setOutlineAmbientShadowColor(Ui.withAlpha(glow, 220));
        mainButton.setOutlineSpotShadowColor(Ui.withAlpha(glow, 255));
    }

    /** Boas-vindas com o mascote (1º uso ou pelo botão no cartão). */
    private void showWelcome() {
        if (frameLayout == null) return;
        final FrameLayout[] ref = new FrameLayout[1];
        ref[0] = Ui.welcome(this, "☀️ Eclipse",
                "Bem-vindo ao host BESTZONE! Este celular vira o "
                        + "console: a tela dele aparece no Luar e você "
                        + "joga de outro aparelho.",
                new String[]{
                        "Toque em \u201cIniciar transmissão\u201d e aceite "
                                + "a captura de tela.",
                        "No Luar, escolha este aparelho na lista. Se o "
                                + "PIN estiver ligado, digite o PIN daqui.",
                        "Cadastre seus jogos em Atalhos: eles aparecem "
                                + "na grade do Luar para abrir direto.",
                        "Gamepad de verdade? Ligue o Shizuku ou pareie "
                                + "o Gamepad Bluetooth do Luar.",
                },
                v -> {
                    Ui.markWelcomeSeen(this);
                    frameLayout.removeView(ref[0]);
                });
        frameLayout.addView(ref[0]);
    }

    // ------------------------------------------------------------- atalhos

    private void renderShortcuts() {
        if (shortcutsLayout == null) return;
        shortcutsLayout.removeAllViews();
        List<Shortcuts.Item> items = Shortcuts.load(this);
        if (items.isEmpty()) {
            shortcutsLayout.addView(Ui.emptyState(this, "🎮",
                    "Nenhum jogo na biblioteca ainda",
                    "Adicione seus jogos para eles aparecerem na grade "
                            + "do Luar, prontos para abrir direto."));
            return;
        }
        for (int i = 0; i < items.size(); i++) {
            final int index = i;
            Shortcuts.Item item = items.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(Ui.rounded(Ui.BG, Ui.BORDER, 14, this));
            row.setPadding(Ui.dp(this, 12), Ui.dp(this, 8),
                    Ui.dp(this, 8), Ui.dp(this, 8));
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = Ui.dp(this, 8);
            row.setLayoutParams(rowLp);

            ImageView icon = new ImageView(this);
            icon.setLayoutParams(new LinearLayout.LayoutParams(
                    Ui.dp(this, 52), Ui.dp(this, 52)));
            try {
                icon.setImageDrawable(
                        getPackageManager().getApplicationIcon(item.pkg));
            } catch (Throwable t) {
                icon.setImageResource(android.R.drawable.sym_def_app_icon);
            }
            row.addView(icon);

            TextView name = Ui.text(this, item.name, 16, Ui.TEXT, true);
            name.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 8), 0);
            name.setMaxLines(2);
            name.setLayoutParams(new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(name);

            row.addView(smallButton("↑", v -> {
                Shortcuts.move(this, index, index - 1);
                renderShortcuts();
            }));
            row.addView(smallButton("↓", v -> {
                Shortcuts.move(this, index, index + 1);
                renderShortcuts();
            }));
            row.addView(smallButton("✕", v -> {
                Shortcuts.remove(this, item.pkg);
                renderShortcuts();
                Toast.makeText(this, "Atalho removido: " + item.name,
                        Toast.LENGTH_SHORT).show();
            }));
            shortcutsLayout.addView(row);
        }
    }

    private Button smallButton(String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(15);
        b.setTextColor(Ui.PRIMARY_DARK);
        b.setAllCaps(false);
        b.setBackground(Ui.rounded(Ui.CHIP, 0, 999, this));
        b.setPadding(Ui.dp(this, 12), Ui.dp(this, 6),
                Ui.dp(this, 12), Ui.dp(this, 6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(this, 6);
        b.setLayoutParams(lp);
        b.setOnClickListener(listener);
        return b;
    }

    /** Seletor com os apps instalados lançáveis, com busca. */
    private void showAppPicker() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 20), Ui.dp(this, 12),
                Ui.dp(this, 20), Ui.dp(this, 8));

        EditText search = new EditText(this);
        search.setHint("Buscar jogo ou app…");
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setTextSize(16);
        search.setTextColor(Ui.TEXT);
        search.setHintTextColor(Ui.MUTED);
        search.setBackground(Ui.rounded(Ui.BG, Ui.BORDER, 14, this));
        search.setPadding(Ui.dp(this, 16), Ui.dp(this, 12),
                Ui.dp(this, 16), Ui.dp(this, 12));
        box.addView(search);

        TextView loading = Ui.text(this, "Carregando apps instalados…",
                14, Ui.MUTED, false);
        loading.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 6));
        box.addView(loading);

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 420)));
        box.addView(list);

        AlertDialog dialog = new AlertDialog.Builder(this, Ui.dialogTheme())
                .setTitle("Adicionar atalho")
                .setView(box)
                .setNegativeButton("Cancelar", null)
                .create();

        final List<Shortcuts.Item> all = new ArrayList<>();
        final List<Shortcuts.Item> shown = new ArrayList<>();
        final Map<String, Drawable> iconCache = new HashMap<>();
        ArrayAdapter<Shortcuts.Item> adapter =
                new ArrayAdapter<Shortcuts.Item>(this, 0, shown) {
                    @Override
                    public View getView(int position, View convertView,
                                        ViewGroup parent) {
                        LinearLayout row;
                        ImageView icon;
                        TextView name;
                        if (convertView instanceof LinearLayout) {
                            row = (LinearLayout) convertView;
                            icon = (ImageView) row.getChildAt(0);
                            name = (TextView) row.getChildAt(1);
                        } else {
                            row = new LinearLayout(MainActivity.this);
                            row.setOrientation(LinearLayout.HORIZONTAL);
                            row.setGravity(Gravity.CENTER_VERTICAL);
                            row.setPadding(Ui.dp(MainActivity.this, 8),
                                    Ui.dp(MainActivity.this, 8),
                                    Ui.dp(MainActivity.this, 8),
                                    Ui.dp(MainActivity.this, 8));
                            icon = new ImageView(MainActivity.this);
                            icon.setLayoutParams(new LinearLayout.LayoutParams(
                                    Ui.dp(MainActivity.this, 40),
                                    Ui.dp(MainActivity.this, 40)));
                            row.addView(icon);
                            name = Ui.text(MainActivity.this, "", 16, Ui.TEXT, false);
                            name.setPadding(Ui.dp(MainActivity.this, 12), 0, 0, 0);
                            name.setMaxLines(2);
                            row.addView(name);
                        }
                        Shortcuts.Item item = shown.get(position);
                        boolean added = Shortcuts.contains(MainActivity.this, item.pkg);
                        name.setText(item.name + (added ? "  ✓ já adicionado" : ""));
                        name.setTextColor(added ? Ui.MUTED : Ui.TEXT);
                        Drawable drawable = iconCache.get(item.pkg);
                        if (drawable == null) {
                            try {
                                drawable = getPackageManager()
                                        .getApplicationIcon(item.pkg);
                                if (drawable != null) drawable = drawable.mutate();
                            } catch (Throwable t) {
                                drawable = getDrawable(
                                        android.R.drawable.sym_def_app_icon);
                            }
                            if (drawable != null) iconCache.put(item.pkg, drawable);
                        }
                        icon.setImageDrawable(drawable);
                        return row;
                    }
                };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            Shortcuts.Item item = shown.get(position);
            if (Shortcuts.contains(this, item.pkg)) {
                Toast.makeText(this, "Já está nos atalhos: " + item.name,
                        Toast.LENGTH_SHORT).show();
                return;
            }
            if (Shortcuts.add(this, item.pkg, item.name)) {
                renderShortcuts();
                adapter.notifyDataSetChanged();
                Toast.makeText(this, "Atalho adicionado: " + item.name,
                        Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this,
                        "Limite de " + Shortcuts.MAX + " atalhos atingido.",
                        Toast.LENGTH_LONG).show();
            }
        });

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                String query = s.toString().trim().toLowerCase();
                shown.clear();
                for (Shortcuts.Item item : all) {
                    if (query.isEmpty()
                            || item.name.toLowerCase().contains(query)) {
                        shown.add(item);
                    }
                }
                adapter.notifyDataSetChanged();
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        dialog.show();
        new Thread(() -> {
            List<Shortcuts.Item> apps = Shortcuts.launchableApps(this);
            runOnUiThread(() -> {
                all.clear();
                all.addAll(apps);
                shown.clear();
                shown.addAll(apps);
                loading.setText(apps.isEmpty()
                        ? "Nenhum app lançável encontrado neste aparelho."
                        : apps.size() + " apps — toque para adicionar.");
                adapter.notifyDataSetChanged();
            });
        }, "eclipse-app-picker").start();
    }

    private RadioButton radio(String label, int cap) {
        RadioButton rb = new RadioButton(this);
        rb.setId(cap);
        rb.setText(label);
        rb.setTextSize(15);
        rb.setTextColor(Ui.TEXT);
        rb.setPadding(Ui.dp(this, 6), Ui.dp(this, 8), 0, Ui.dp(this, 8));
        return rb;
    }

    private void onMainButton() {
        HostService.State state = HostService.getState();
        if (state == HostService.State.WAITING || state == HostService.State.CONNECTED) {
            stopService(new Intent(this, HostService.class));
            return;
        }
        // STOPPED: inicia já transmitindo. STANDBY: só falta o aceite.
        requestCapture();
    }

    private void requestCapture() {
        capturePromptedForWait = true;
        ControlAccessibilityService.State accState =
                ControlAccessibilityService.state(this);
        if (accState == ControlAccessibilityService.State.DISABLED) {
            Toast.makeText(this,
                    "Ative a acessibilidade do Eclipse para o controle por toque funcionar.",
                    Toast.LENGTH_LONG).show();
        } else if (accState
                == ControlAccessibilityService.State.ENABLED_NOT_CONNECTED) {
            Toast.makeText(this,
                    "Acessibilidade ligada, mas o serviço não conectou: "
                            + "desligue e religue uma vez nas configurações "
                            + "(comum após atualizar o Eclipse).",
                    Toast.LENGTH_LONG).show();
        }
        MediaProjectionManager mpm =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_CAPTURE) return;
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "Permissão de captura negada.", Toast.LENGTH_SHORT).show();
            return;
        }
        int cap = qualityGroup.getCheckedRadioButtonId();
        Prefs.setQualityCap(this, cap);
        Intent service = new Intent(this, HostService.class);
        if (HostService.getState() == HostService.State.STANDBY) {
            // Serviço já no ar (modo de espera): entrega o aceite a ele.
            service.setAction(HostService.ACTION_CAPTURE);
        }
        service.putExtra("projectionData", data);
        service.putExtra("qualityCap", cap);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(service);
        } else {
            startService(service);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityResumed = true;
        boolean wasDark = Ui.isDark();
        Ui.applyTheme(this);
        if (wasDark != Ui.isDark() && activityResumed) {
            recreate();
            return;
        }
        HostService.setListener((state, detail) -> runOnUiThread(this::refresh));
        // O listener do ShizukuPad fica no HostService (avisa o Luar e
        // chama o refresh daqui via onState); aqui só reavalia o estado.
        ShizukuPad.refresh(this);
        renderShortcuts();
        refresh();
        refreshHandler.removeCallbacks(periodicRefresh);
        refreshHandler.postDelayed(periodicRefresh, 2_000);
    }

    @Override
    protected void onPause() {
        activityResumed = false;
        refreshHandler.removeCallbacks(periodicRefresh);
        HostService.setListener(null);
        super.onPause();
    }

    private void refresh() {
        HostService.State state = HostService.getState();
        boolean requirePin = Prefs.requirePin(this);
        String pinLabel = !requirePin
                ? "PIN desativado"
                : state == HostService.State.STOPPED
                        ? "PIN  — — — —"
                        : "PIN  " + spaced(HostService.getPin());
        switch (state) {
            case STOPPED:
                statusText.setText("Transmissão parada");
                styleMainButton(false, "▶  Iniciar transmissão");
                break;
            case STANDBY:
                statusText.setText(HostService.isClientWaiting()
                        ? "O Luar conectou — falta autorizar a captura!"
                        : "Pronto — aguardando autorização de captura");
                styleMainButton(false, HostService.isClientWaiting()
                        ? "📲  Autorizar captura agora"
                        : "▶  Autorizar captura e transmitir");
                break;
            case WAITING:
                statusText.setText("Aguardando o Luar conectar…");
                styleMainButton(true, "●  Aguardando — Parar transmissão");
                break;
            case CONNECTED:
                statusText.setText("Conectado: " + HostService.getClientName());
                styleMainButton(true, "●  AO VIVO — Parar transmissão");
                break;
        }
        pinText.setText(pinLabel);
        StringBuilder ips = new StringBuilder("IPs deste aparelho (porta ")
                .append(HostService.PORT).append("):");
        java.util.List<String[]> localIps = HostService.localIps();
        if (localIps.isEmpty()) {
            ips.append("\n• sem rede no momento (Wi-Fi, cabo USB ou "
                    + "Tailscale desligados)");
        }
        boolean hasTailscale = false;
        for (String[] e : localIps) {
            ips.append("\n• ").append(e[0]).append(": ").append(e[1]);
            if (e[0].startsWith("🌐")) hasTailscale = true;
        }
        if (hasTailscale) {
            ips.append("\nDe fora de casa: Tailscale ligado nos dois "
                    + "aparelhos (mesma conta) e digite o IP 🌐 no "
                    + "campo manual do Luar. Se não responder, confira "
                    + "no app do Tailscale se o Eclipse/Luar não estão "
                    + "excluídos da VPN.");
        }
        ipText.setText(ips.toString());
        ipText.setLineSpacing(0, 1.25f);
        if (usbStatusText != null) {
            String wired = HostService.wiredIp();
            if (wired != null) {
                usbStatusText.setText("✅ Cabo detectado! Este aparelho está "
                        + "na rede cabeada com o IP " + wired + ". No Luar, "
                        + "toque em \"Procurar novamente\" — este Eclipse "
                        + "aparece pela rede do cabo — ou digite esse IP no "
                        + "campo manual. Vídeo e comandos vão pelo fio.");
                usbStatusText.setTextColor(Ui.PRIMARY_DARK);
            } else {
                usbStatusText.setText("Sem root, nenhum app vira um "
                        + "gamepad USB de verdade (o Android não deixa). "
                        + "Mas dá para jogar pelo fio: conecte o cabo USB "
                        + "entre os dois aparelhos e ligue o \"tethering USB\" "
                        + "(vínculo USB) em um deles. Isso cria uma rede "
                        + "cabeada entre os dois — o IP do cabo aparece "
                        + "aqui em cima e o Luar encontra este Eclipse por "
                        + "ele, com latência menor que no Wi-Fi. Para "
                        + "gamepad de verdade sem fio, use o Gamepad "
                        + "Bluetooth no menu ⋮ do Luar.");
                usbStatusText.setTextColor(Ui.MUTED);
            }
        }
        if (shizukuStatusText != null) {
            updatingUi = true;
            shizukuSwitch.setChecked(Prefs.shizukuGamepad(this));
            updatingUi = false;
            String base = "Os botões e analógicos do Luar viram um "
                    + "gamepad de verdade neste aparelho (sem posicionar "
                    + "botão sobre a tela, funciona de longe pelo Wi-Fi). "
                    + "Precisa do app Shizuku instalado e ativado pela "
                    + "depuração sem fio — sem root, mas tem que reativar "
                    + "após reiniciar o aparelho.";
            switch (ShizukuPad.state()) {
                case READY:
                    shizukuStatusText.setText("✅ Gamepad de verdade ativo! "
                            + "Conecte pelo Luar e jogue — os botões vão "
                            + "direto para o jogo.\n("
                            + ShizukuPad.detail() + ")");
                    shizukuStatusText.setTextColor(Ui.PRIMARY_DARK);
                    shizukuButton.setVisibility(View.GONE);
                    break;
                case CONNECTING:
                    shizukuStatusText.setText("Ligando o serviço no "
                            + "shell…");
                    shizukuStatusText.setTextColor(Ui.MUTED);
                    shizukuButton.setVisibility(View.GONE);
                    break;
                case NO_PERMISSION:
                    shizukuStatusText.setText(base + "\n\n⚠️ Falta "
                            + "autorizar: " + ShizukuPad.detail() + ".");
                    shizukuStatusText.setTextColor(Ui.DANGER);
                    shizukuButton.setText("Autorizar no Shizuku");
                    shizukuButton.setVisibility(View.VISIBLE);
                    break;
                case NOT_INSTALLED:
                case NOT_RUNNING:
                case ERROR:
                    shizukuStatusText.setText(base + "\n\n⚠️ "
                            + ShizukuPad.detail() + ". Enquanto isso, o "
                            + "modo toque e o Gamepad Bluetooth do Luar "
                            + "continuam funcionando.");
                    shizukuStatusText.setTextColor(Ui.DANGER);
                    shizukuButton.setText("Abrir o Shizuku");
                    shizukuButton.setVisibility(View.VISIBLE);
                    break;
                default: // OFF
                    shizukuStatusText.setText(base);
                    shizukuStatusText.setTextColor(Ui.MUTED);
                    shizukuButton.setVisibility(View.GONE);
                    break;
            }
        }
        diagText.setText("Diagnóstico: " + HostService.getDiag());

        boolean waiting = HostService.isClientWaiting();
        captureAlertCard.setVisibility(waiting ? View.VISIBLE : View.GONE);
        if (!waiting) {
            capturePromptedForWait = false;
        } else if (activityResumed && !capturePromptedForWait) {
            // Eclipse aberto e Luar aguardando: abre o pedido de captura
            // direto, sem depender de notificação. Se ele negar, o botão
            // grande continua aqui (não repete o diálogo sozinho).
            capturePromptedForWait = true;
            statusText.post(this::requestCapture);
        }

        NotificationManager nm =
                (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        boolean notifOk = nm == null || nm.areNotificationsEnabled();
        notifWarningText.setVisibility(notifOk ? View.GONE : View.VISIBLE);
        notifButton.setVisibility(notifOk ? View.GONE : View.VISIBLE);
        ControlAccessibilityService.State accState =
                ControlAccessibilityService.state(this);
        switch (accState) {
            case LIVE:
                accessibilityText.setText("Acessibilidade: ligada ✓ — "
                        + "o Luar consegue tocar e gesticular aqui.");
                accessibilityText.setTextColor(Ui.PRIMARY_DARK);
                break;
            case ENABLED_NOT_CONNECTED:
                accessibilityText.setText("Acessibilidade: ligada nas "
                        + "configurações, mas o serviço não conectou ⚠️\n"
                        + "Isso acontece ao atualizar o Eclipse. Abra as "
                        + "configurações abaixo, desligue a acessibilidade "
                        + "do Eclipse e religue uma vez.");
                accessibilityText.setTextColor(Ui.DANGER);
                break;
            default:
                accessibilityText.setText("Acessibilidade: desligada — "
                        + "sem ela, o Luar vê a tela mas não consegue tocar. "
                        + "Toque abaixo para abrir as configurações.");
                accessibilityText.setTextColor(Ui.DANGER);
                break;
        }

        updatingUi = true;
        bootSwitch.setChecked(Prefs.startWithSystem(this));
        pinSwitch.setChecked(Prefs.requirePin(this));
        updatingUi = false;

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean batteryOk = pm != null
                && pm.isIgnoringBatteryOptimizations(getPackageName());
        batteryText.setText(batteryOk
                ? "Bateria: Eclipse liberado da otimização — o sistema não deve encerrá-lo em segundo plano."
                : "Bateria: a otimização pode encerrar o Eclipse em segundo plano e impedir o início com o sistema. Libere abaixo.");
        batteryText.setTextColor(batteryOk ? Ui.PRIMARY_DARK : Ui.DANGER);

        boolean fullScreenOk = true;
        if (Build.VERSION.SDK_INT >= 34) {
            fullScreenOk = nm != null && nm.canUseFullScreenIntent();
        }
        fullScreenButton.setVisibility(fullScreenOk ? View.GONE : View.VISIBLE);
    }

    /** Botão do cartão Shizuku: autoriza ou abre o app Shizuku. */
    private void onShizukuButton() {
        if (ShizukuPad.state() == ShizukuPad.State.NO_PERMISSION) {
            ShizukuPad.requestPermission();
            return;
        }
        try {
            Intent launch = getPackageManager()
                    .getLaunchIntentForPackage(ShizukuPad.SHIZUKU_PACKAGE);
            if (launch != null) {
                startActivity(launch);
                return;
            }
        } catch (Exception ignored) {}
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    android.net.Uri.parse(
                            "market://details?id="
                                    + ShizukuPad.SHIZUKU_PACKAGE)));
        } catch (Exception ignored) {}
    }

    /** Abre as configurações de tethering (vínculo USB) do sistema. */
    private void openTetherSettings() {
        String[] actions = {
                "android.settings.TETHER_SETTINGS",
                Settings.ACTION_WIRELESS_SETTINGS,
                Settings.ACTION_SETTINGS,
        };
        for (String action : actions) {
            try {
                startActivity(new Intent(action));
                return;
            } catch (Exception ignored) {}
        }
    }

    private static String spaced(String pin) {
        if (pin == null || pin.isEmpty()) return "— — — —";
        StringBuilder sb = new StringBuilder();
        for (char c : pin.toCharArray()) sb.append(c).append(' ');
        return sb.toString().trim();
    }
}

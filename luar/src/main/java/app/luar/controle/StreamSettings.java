package app.luar.controle;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONObject;

/**
 * Configurações da transmissão (resolução, fps, bitrate, som e
 * overlay), salvas em preferências e aplicadas na hora: na tela de
 * transmissão vão pela sinalização para o Eclipse ajustar captura e
 * encoder sem reconectar; na tela inicial ficam prontas para a
 * próxima conexão.
 */
final class StreamSettings {

    static final String PREFS = "luar-stream";

    int quality = 1600;       // 960 | 1600 | 2400 (lado maior)
    int fps = 60;             // 30 | 60
    int bitrateMode = 0;      // 0 auto | 1 baixo | 2 médio | 3 alto | 4 máximo (15 Mbps)
    // Latência (input lag): teto do buffer de jitter do receptor.
    // 0 equilibrada (~120 ms) | 1 mínima (~60 ms). O teto é um
    // field trial do WebRTC, lido na inicialização do processo:
    // trocar vale ao reabrir o Luar (o resto das configurações
    // continua aplicando na hora, sem desconectar).
    int latencyMode = 0;
    boolean audioOn = true;
    int audioVolume = 100;    // 0..100
    // Overlay de estatísticas
    boolean statsOverlay = false;
    int statsCorner = 2;      // 0 sup-esq | 1 sup-dir | 2 inf-esq | 3 inf-dir
    int statsSize = 12;       // tamanho da fonte (sp)
    int statsAlpha = 170;     // opacidade do fundo 40..255
    // Botão ⋮ some sozinho e volta ao tocar no canto
    boolean autoHideMenu = false;
    // Opacidade rápida dos botões virtuais (-1 = usar a do perfil)
    int padAlphaQuick = -1;
    // Conectar sozinho ao último host ao abrir o Luar
    boolean autoConnect = true;

    interface Listener {
        void onChanged(StreamSettings settings);
    }

    static StreamSettings load(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        StreamSettings s = new StreamSettings();
        s.quality = p.getInt("set-quality", 1600);
        s.fps = p.getInt("set-fps", 60);
        s.bitrateMode = Math.max(0, Math.min(4, p.getInt("set-bitrate", 0)));
        s.latencyMode = Math.max(0, Math.min(1, p.getInt("set-latency", 0)));
        s.audioOn = p.getBoolean("set-audio", true);
        s.audioVolume = p.getInt("set-audio-volume", 100);
        s.statsOverlay = p.getBoolean("set-stats-overlay", false);
        s.statsCorner = p.getInt("set-stats-corner", 2);
        s.statsSize = p.getInt("set-stats-size", 12);
        s.statsAlpha = p.getInt("set-stats-alpha", 170);
        s.autoHideMenu = p.getBoolean("set-autohide-menu", false);
        s.padAlphaQuick = p.getInt("set-pad-alpha-quick", -1);
        s.autoConnect = p.getBoolean("set-auto-connect", true);
        return s;
    }

    void save(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("set-quality", quality)
                .putInt("set-fps", fps)
                .putInt("set-bitrate", bitrateMode)
                .putInt("set-latency", latencyMode)
                .putBoolean("set-audio", audioOn)
                .putInt("set-audio-volume", audioVolume)
                .putBoolean("set-stats-overlay", statsOverlay)
                .putInt("set-stats-corner", statsCorner)
                .putInt("set-stats-size", statsSize)
                .putInt("set-stats-alpha", statsAlpha)
                .putBoolean("set-autohide-menu", autoHideMenu)
                .putInt("set-pad-alpha-quick", padAlphaQuick)
                .putBoolean("set-auto-connect", autoConnect)
                .apply();
    }

    JSONObject toJson() {
        try {
            return new JSONObject()
                    .put("quality", quality)
                    .put("fps", fps)
                    .put("bitrate", bitrateMode)
                    .put("audio", audioOn);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    String summary() {
        return quality + "p · " + fps + " fps · bitrate "
                + new String[]{"automático", "baixo", "médio", "alto",
                        "máximo (até 15 Mbps)"}[bitrateMode]
                + " · som " + (audioOn ? "ligado" : "desligado");
    }

    /** Diálogo de configurações; cada mudança salva e avisa na hora. */
    static void showDialog(Activity activity, StreamSettings s, Listener listener) {
        ScrollView scroll = new ScrollView(activity);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(activity, 22), Ui.dp(activity, 8),
                Ui.dp(activity, 22), Ui.dp(activity, 8));
        scroll.addView(box);

        box.addView(section(activity, "Conexão"));
        Switch autoSwitch = new Switch(activity);
        autoSwitch.setText("Conectar automaticamente ao abrir");
        autoSwitch.setTextSize(15);
        autoSwitch.setTextColor(Ui.TEXT);
        autoSwitch.setChecked(s.autoConnect);
        autoSwitch.setOnCheckedChangeListener((b, checked) -> {
            s.autoConnect = checked;
            changed(activity, s, listener);
        });
        box.addView(autoSwitch);
        TextView autoNote = Ui.text(activity,
                "Ao abrir, o Luar entra direto no último Eclipse usado "
                        + "(com o PIN salvo, se houver). Se ele não "
                        + "responder, volta para a lista de aparelhos. "
                        + "Desligue para escolher o host toda vez.",
                13, Ui.MUTED, false);
        autoNote.setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 4));
        box.addView(autoNote);

        box.addView(section(activity, "Tema"));
        box.addView(radioGroup(activity,
                new String[]{"Claro — verde com branco BESTZONE",
                        "Gamer — escuro com neon verde BESTZONE (padrão)",
                        "Seguir o sistema"},
                new int[]{Ui.THEME_LIGHT, Ui.THEME_DARK, Ui.THEME_SYSTEM},
                Ui.themeMode(activity),
                v -> {
                    Ui.setThemeMode(activity, v);
                    changed(activity, s, listener);
                }));

        box.addView(section(activity, "Resolução do vídeo"));
        box.addView(radioGroup(activity,
                new String[]{"960p — menor atraso em rede fraca",
                        "1600p — equilíbrio (recomendado)",
                        "2400p — máxima, pede Wi-Fi 5 GHz forte"},
                new int[]{960, 1600, 2400}, s.quality,
                v -> { s.quality = v; changed(activity, s, listener); }));

        box.addView(section(activity, "Quadros por segundo"));
        box.addView(radioGroup(activity,
                new String[]{"30 fps — menos dados, menos atraso em rede fraca",
                        "60 fps — mais fluido para jogar"},
                new int[]{30, 60}, s.fps,
                v -> { s.fps = v; changed(activity, s, listener); }));

        box.addView(section(activity, "Bitrate máximo"));
        box.addView(radioGroup(activity,
                new String[]{"Automático — até 5/8/12 Mbps conforme a resolução",
                        "Baixo — até 3/4/5 Mbps, rede fraca/congestionada",
                        "Médio — até 4,5/6,5/9 Mbps",
                        "Alto — até 6/10/14 Mbps, imagem mais nítida",
                        "Máximo — até 15 Mbps em qualquer resolução, "
                                + "qualidade máxima (pede Wi-Fi 5 GHz "
                                + "forte; em 960p, acima de ~6 Mbps não "
                                + "melhora a imagem e pode aumentar a "
                                + "latência em Wi-Fi fraco)"},
                new int[]{0, 1, 2, 3, 4}, s.bitrateMode,
                v -> { s.bitrateMode = v; changed(activity, s, listener); }));

        box.addView(section(activity, "Latência (input lag)"));
        box.addView(radioGroup(activity,
                new String[]{
                        "Equilibrada — buffer de vídeo até ~120 ms "
                                + "(padrão; menos congelamentos)",
                        "Mínima — buffer até ~60 ms (resposta mais "
                                + "rápida; em rede instável pode "
                                + "congelar/descartar mais quadros)"},
                new int[]{0, 1}, s.latencyMode,
                v -> { s.latencyMode = v; changed(activity, s, listener); }));
        TextView latencyNote = Ui.text(activity,
                "O buffer é o maior pedaço do atraso do vídeo em "
                        + "relação ao toque. O teto novo vale ao "
                        + "reabrir o Luar; as outras configurações "
                        + "aplicam na hora, sem desconectar.",
                13, Ui.MUTED, false);
        latencyNote.setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 4));
        box.addView(latencyNote);

        box.addView(section(activity, "Som do Eclipse"));
        Switch audioSwitch = new Switch(activity);
        audioSwitch.setText("Ouvir o som do jogo/app do Eclipse");
        audioSwitch.setTextSize(15);
        audioSwitch.setTextColor(Ui.TEXT);
        audioSwitch.setChecked(s.audioOn);
        audioSwitch.setOnCheckedChangeListener((b, checked) -> {
            s.audioOn = checked;
            changed(activity, s, listener);
        });
        box.addView(audioSwitch);
        TextView audioNote = Ui.text(activity,
                "O som interno do Eclipse vem junto da transmissão. "
                        + "Precisa da permissão de áudio liberada no Eclipse "
                        + "(tela inicial dele) e alguns apps bloqueiam a "
                        + "captura do próprio som — nesses, chega silêncio.",
                13, Ui.MUTED, false);
        audioNote.setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 4));
        box.addView(audioNote);
        box.addView(sliderRow(activity, "Volume do som", s.audioVolume, 100,
                v -> { s.audioVolume = v; changed(activity, s, listener); }));

        box.addView(section(activity, "Overlay de estatísticas"));
        Switch statsSwitch = new Switch(activity);
        statsSwitch.setText("Mostrar fps, Mbps e latência sobre o vídeo");
        statsSwitch.setTextSize(15);
        statsSwitch.setTextColor(Ui.TEXT);
        statsSwitch.setChecked(s.statsOverlay);
        statsSwitch.setOnCheckedChangeListener((b, checked) -> {
            s.statsOverlay = checked;
            changed(activity, s, listener);
        });
        box.addView(statsSwitch);
        box.addView(radioGroup(activity,
                new String[]{"Canto superior esquerdo", "Canto superior direito",
                        "Canto inferior esquerdo", "Canto inferior direito"},
                new int[]{0, 1, 2, 3}, s.statsCorner,
                v -> { s.statsCorner = v; changed(activity, s, listener); }));
        box.addView(sliderRow(activity, "Tamanho do texto", s.statsSize - 9, 9,
                v -> { s.statsSize = v + 9; changed(activity, s, listener); }));
        box.addView(sliderRow(activity, "Opacidade do fundo",
                Math.round((s.statsAlpha - 40) * 100f / 215f), 100,
                v -> {
                    s.statsAlpha = 40 + Math.round(v * 215f / 100f);
                    changed(activity, s, listener);
                }));

        box.addView(section(activity, "Botões e menu"));
        box.addView(sliderRow(activity, "Opacidade dos botões virtuais",
                s.padAlphaQuick < 0 ? 100 : s.padAlphaQuick, 100,
                v -> { s.padAlphaQuick = v; changed(activity, s, listener); }));
        TextView alphaNote = Ui.text(activity,
                "Vale na hora sobre o perfil atual; o ajuste fino por "
                        + "perfil continua em Configurar controle.",
                13, Ui.MUTED, false);
        alphaNote.setPadding(0, Ui.dp(activity, 2), 0, Ui.dp(activity, 4));
        box.addView(alphaNote);
        Switch hideSwitch = new Switch(activity);
        hideSwitch.setText("Esconder o botão ⋮ após alguns segundos");
        hideSwitch.setTextSize(15);
        hideSwitch.setTextColor(Ui.TEXT);
        hideSwitch.setChecked(s.autoHideMenu);
        hideSwitch.setOnCheckedChangeListener((b, checked) -> {
            s.autoHideMenu = checked;
            changed(activity, s, listener);
        });
        box.addView(hideSwitch);
        TextView hideNote = Ui.text(activity,
                "Com ele escondido, toque no canto superior direito "
                        + "da tela para o ⋮ reaparecer.",
                13, Ui.MUTED, false);
        hideNote.setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 4));
        box.addView(hideNote);

        new AlertDialog.Builder(activity, Ui.dialogTheme())
                .setTitle("⚙️ Configurações da transmissão")
                .setView(scroll)
                .setPositiveButton("Fechar", null)
                .show();
    }

    private static void changed(Activity a, StreamSettings s, Listener l) {
        s.save(a);
        if (l != null) l.onChanged(s);
    }

    private static TextView section(Activity a, String title) {
        TextView t = Ui.text(a, title, 16, Ui.TEXT, true);
        t.setPadding(0, Ui.dp(a, 16), 0, Ui.dp(a, 4));
        return t;
    }

    private interface IntChoice { void pick(int value); }

    private static RadioGroup radioGroup(Activity a, String[] labels,
                                         int[] values, int current,
                                         IntChoice choice) {
        RadioGroup group = new RadioGroup(a);
        group.setOrientation(RadioGroup.VERTICAL);
        for (int i = 0; i < labels.length; i++) {
            RadioButton rb = new RadioButton(a);
            rb.setId(values[i] + 1000);
            rb.setText(labels[i]);
            rb.setTextSize(15);
            rb.setTextColor(Ui.TEXT);
            rb.setPadding(Ui.dp(a, 6), Ui.dp(a, 6), 0, Ui.dp(a, 6));
            group.addView(rb);
        }
        group.check(current + 1000);
        group.setOnCheckedChangeListener((g, checkedId) ->
                choice.pick(checkedId - 1000));
        return group;
    }

    private static LinearLayout sliderRow(Activity a, String label,
                                          int progress, int max,
                                          IntChoice choice) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView text = Ui.text(a, label, 14, Ui.MUTED, false);
        text.setLayoutParams(new LinearLayout.LayoutParams(
                Ui.dp(a, 150), LinearLayout.LayoutParams.WRAP_CONTENT));
        row.addView(text);
        SeekBar bar = new SeekBar(a);
        bar.setMax(max);
        bar.setProgress(Math.max(0, Math.min(max, progress)));
        bar.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean user) {
                if (user) choice.pick(p);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        row.addView(bar);
        return row;
    }
}

package app.luar.controle;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Configurar controle: editor do gamepad virtual sem precisar conectar.
 * Tela cheia landscape sobre uma grade (tela de exemplo); usa o mesmo
 * GamepadView e as mesmas preferências da transmissão, então o que é
 * ajustado aqui vale lá dentro e vice-versa.
 * Tema BESTZONE clean verde com branco.
 */
public class GamepadConfigActivity extends Activity {

    private static final String TAG = "LuarConfig";

    private GamepadView gamepad;
    private LinearLayout topBar;
    private LinearLayout bottomPanel;
    private final Button[] profileButtons = new Button[3];
    private final Button[] groupButtons = new Button[GamepadView.GROUP_COUNT];
    private Button vibrateButton;
    private SeekBar sizeBar;
    private SeekBar alphaBar;
    private boolean panelsVisible = true;

    private static final String[] GROUP_LABELS = {
            "Analógicos", "A/B/X/Y", "Gatilhos L/R", "D-pad", "Start/Select"
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        // NÃO esconder as barras antes do setContentView: o DecorView pode
        // ser nulo (crash da v1.0.1 no POCO F5). Imersivo só depois e ao
        // ganhar foco, com as mesmas proteções da StreamActivity.

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        root.addView(new GridBackdrop(this), matchParent());

        gamepad = new GamepadView(this);
        gamepad.setLightBackdrop(!Ui.isDark());
        gamepad.setEditMode(true);
        // Sem listener: aqui nada é enviado, é só posicionar e ajustar.
        root.addView(gamepad, matchParent());

        topBar = buildTopBar();
        root.addView(topBar);
        bottomPanel = buildBottomPanel();
        root.addView(bottomPanel);
        root.addView(buildPanelsToggle());

        setContentView(root);
        hideSystemBars();
        refreshControls();
    }

    private static FrameLayout.LayoutParams matchParent() {
        return new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT);
    }

    // ------------------------------------------------------------------- UI

    private LinearLayout buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(Ui.rounded(Ui.withAlpha(Ui.SURFACE, 235), Ui.BORDER, 20, this));
        bar.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));

        bar.addView(chipButton("← Voltar", v -> finish()));
        TextView title = Ui.text(this, "🎮 Configurar controle", 16, Ui.TEXT, true);
        title.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        bar.addView(title);
        for (int i = 0; i < 3; i++) {
            final int index = i;
            profileButtons[i] = chipButton("", v -> {
                gamepad.setProfile(index);
                refreshControls();
            });
            bar.addView(profileButtons[i]);
        }
        bar.addView(chipButton("✏️ Renomear", v -> renameProfile()));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.setMargins(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), 0);
        bar.setLayoutParams(lp);
        return bar;
    }

    private LinearLayout buildBottomPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(Ui.rounded(Ui.withAlpha(Ui.SURFACE, 240), Ui.BORDER, 20, this));
        panel.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 10));

        // Linha 1: tamanho geral, transparência, vibração, restaurar.
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        row1.addView(panelLabel("Tamanho"));
        sizeBar = slider(60, 160, (bar, progress) ->
                gamepad.setSizeScale(progress / 100f));
        row1.addView(sizeBar);
        row1.addView(panelLabel("Transparência"));
        alphaBar = slider(12, 100, (bar, progress) ->
                gamepad.setPadAlpha(progress / 100f));
        row1.addView(alphaBar);
        vibrateButton = chipButton("", v -> {
            gamepad.setVibrate(!gamepad.isVibrate());
            refreshControls();
        });
        row1.addView(vibrateButton);
        row1.addView(chipButton("Botão −", v -> gamepad.resizeSelected(0.9f)));
        row1.addView(chipButton("Botão +", v -> gamepad.resizeSelected(1.1f)));
        row1.addView(chipButton("Restaurar padrão", v -> confirmReset()));
        panel.addView(scrollRow(row1));

        // Linha 2: mostrar/esconder grupos.
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        row2.addView(panelLabel("Mostrar"));
        for (int g = 0; g < GamepadView.GROUP_COUNT; g++) {
            final int group = g;
            groupButtons[g] = chipButton(GROUP_LABELS[g], v -> {
                gamepad.setGroupVisible(group, !gamepad.isGroupVisible(group));
                refreshControls();
            });
            row2.addView(groupButtons[g]);
        }
        panel.addView(scrollRow(row2));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        lp.setMargins(Ui.dp(this, 10), 0, Ui.dp(this, 10), Ui.dp(this, 10));
        panel.setLayoutParams(lp);
        return panel;
    }

    /** Botão flutuante para esconder os painéis e posicionar botões de baixo. */
    private Button buildPanelsToggle() {
        Button toggle = chipButton("⚙️ Ajustes", v -> {
            panelsVisible = !panelsVisible;
            topBar.setVisibility(panelsVisible ? View.VISIBLE : View.GONE);
            bottomPanel.setVisibility(panelsVisible ? View.VISIBLE : View.GONE);
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.setMargins(0, Ui.dp(this, 10), Ui.dp(this, 10), 0);
        toggle.setLayoutParams(lp);
        return toggle;
    }

    private HorizontalScrollView scrollRow(LinearLayout row) {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(row);
        return scroll;
    }

    private TextView panelLabel(String label) {
        TextView t = Ui.text(this, label, 13, Ui.MUTED, true);
        t.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 4), 0);
        return t;
    }

    private interface SliderListener {
        void onChange(SeekBar bar, int progress);
    }

    private SeekBar slider(int min, int max, SliderListener listener) {
        SeekBar bar = new SeekBar(this);
        bar.setMin(min);
        bar.setMax(max);
        bar.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 150),
                LinearLayout.LayoutParams.WRAP_CONTENT));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) listener.onChange(s, p);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        return bar;
    }

    private Button chipButton(String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(14);
        b.setTextColor(Ui.PRIMARY_DARK);
        b.setAllCaps(false);
        b.setBackground(Ui.rounded(Ui.CHIP, 0, 999, this));
        b.setPadding(Ui.dp(this, 14), Ui.dp(this, 6), Ui.dp(this, 14), Ui.dp(this, 6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(Ui.dp(this, 3), Ui.dp(this, 2), Ui.dp(this, 3), Ui.dp(this, 2));
        b.setLayoutParams(lp);
        b.setOnClickListener(listener);
        return b;
    }

    private void styleChip(Button b, boolean active) {
        b.setBackground(Ui.rounded(active ? Ui.PRIMARY : Ui.CHIP, 0, 999, this));
        b.setTextColor(active ? Color.WHITE : Ui.PRIMARY_DARK);
    }

    /** Sincroniza seletores/sliders com o perfil atual do gamepad. */
    private void refreshControls() {
        for (int i = 0; i < 3; i++) {
            profileButtons[i].setText(GamepadView.savedProfileName(this, i));
            styleChip(profileButtons[i], i == gamepad.getProfile());
        }
        sizeBar.setProgress(Math.round(gamepad.getSizeScale() * 100));
        alphaBar.setProgress(Math.round(gamepad.getPadAlpha() * 100));
        vibrateButton.setText(gamepad.isVibrate() ? "Vibração: ligada" : "Vibração: desligada");
        styleChip(vibrateButton, gamepad.isVibrate());
        for (int g = 0; g < GamepadView.GROUP_COUNT; g++) {
            styleChip(groupButtons[g], gamepad.isGroupVisible(g));
        }
    }

    private void renameProfile() {
        EditText field = new EditText(this);
        field.setHint("Nome do perfil (ex.: nome do jogo)");
        field.setText(gamepad.getProfileName());
        field.setSelection(field.getText().length());
        field.setSingleLine(true);
        int pad = Ui.dp(this, 20);
        field.setPadding(pad, Ui.dp(this, 12), pad, Ui.dp(this, 12));
        new AlertDialog.Builder(this, Ui.dialogTheme())
                .setTitle("Renomear " + gamepad.profileDisplayName())
                .setView(field)
                .setPositiveButton("Salvar", (dialog, which) -> {
                    gamepad.setProfileName(field.getText().toString());
                    refreshControls();
                    Toast.makeText(this, "Perfil salvo como "
                            + gamepad.profileDisplayName(), Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void confirmReset() {
        new AlertDialog.Builder(this, Ui.dialogTheme())
                .setTitle("Restaurar padrão?")
                .setMessage("Posições, tamanhos e ajustes de "
                        + gamepad.profileDisplayName()
                        + " voltam ao padrão. O nome do perfil é mantido.")
                .setPositiveButton("Restaurar", (dialog, which) -> {
                    gamepad.resetLayout();
                    refreshControls();
                    Toast.makeText(this, "Perfil restaurado.", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    // -------------------------------------------------------------- imersivo

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    /**
     * Modo imersivo com as mesmas proteções da StreamActivity (correção
     * v1.0.2): só após setContentView, nulo/guarda API 30+/fallback
     * Android 10 e try/catch — falha de UI nunca derruba a tela.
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
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        } catch (Throwable t) {
            Log.w(TAG, "hideSystemBars ignorado", t);
        }
    }

    /** Grade neutra de fundo (tela de exemplo) atrás do gamepad. */
    private static final class GridBackdrop extends View {
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        GridBackdrop(Context context) {
            super(context);
            linePaint.setColor(Ui.BORDER);
            linePaint.setStrokeWidth(1.5f);
            textPaint.setColor(Ui.MUTED);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTextSize(Ui.dp(context, 15));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int step = Ui.dp(getContext(), 56);
            for (int x = step; x < getWidth(); x += step) {
                canvas.drawLine(x, 0, x, getHeight(), linePaint);
            }
            for (int y = step; y < getHeight(); y += step) {
                canvas.drawLine(0, y, getWidth(), y, linePaint);
            }
            canvas.drawText("tela de exemplo — arraste os botões para onde quiser",
                    getWidth() / 2f, getHeight() / 2f, textPaint);
        }
    }
}

package app.luar.controle;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Tema BESTZONE: claro verde com branco (padrão, igual ao Umbra XMR)
 * ou escuro com o mesmo verde de destaque sobre fundo escuro.
 * Opção do usuário: Claro / Escuro / Seguir o sistema, salva em
 * preferências; padrão continua o claro para quem não mudar.
 * As cores são campos mutáveis resolvidos por applyTheme() antes de
 * montar cada tela — trocar o tema recria a tela.
 */
final class Ui {
    static int BG = Color.parseColor("#F2F8F3");
    static int SURFACE = Color.WHITE;
    static int PRIMARY = Color.parseColor("#0E8A4A");
    static int PRIMARY_DARK = Color.parseColor("#0B6B3A");
    static int TEXT = Color.parseColor("#0D3B24");
    static int MUTED = Color.parseColor("#6D8073");
    static int CHIP = Color.parseColor("#D9F2E2");
    static int BORDER = Color.parseColor("#D8E8DC");
    static int DANGER = Color.parseColor("#B3261E");

    static final int THEME_LIGHT = 0;
    static final int THEME_DARK = 1;
    static final int THEME_SYSTEM = 2;
    private static final String PREFS = "bestzone-ui";
    private static boolean dark;

    private Ui() {}

    static int themeMode(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt("theme-mode", THEME_DARK); // padrão: tema gamer
    }

    static void setThemeMode(Context c, int mode) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt("theme-mode", mode).apply();
    }

    static boolean isDark() { return dark; }

    /** Resolve a paleta (chamar no início do onCreate de cada tela). */
    static void applyTheme(Context c) {
        int mode = themeMode(c);
        boolean systemDark = (c.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        dark = mode == THEME_DARK || (mode == THEME_SYSTEM && systemDark);
        if (dark) {
            BG = Color.parseColor("#060F0A");
            SURFACE = Color.parseColor("#0D1D13");
            PRIMARY = Color.parseColor("#22E584");
            PRIMARY_DARK = Color.parseColor("#5CFFA8");
            TEXT = Color.parseColor("#E4F5EA");
            MUTED = Color.parseColor("#9DB8A8");
            CHIP = Color.parseColor("#123524");
            BORDER = Color.parseColor("#1F5C3A");
            DANGER = Color.parseColor("#FF8A80");
        } else {
            BG = Color.parseColor("#F2F8F3");
            SURFACE = Color.WHITE;
            PRIMARY = Color.parseColor("#0E8A4A");
            PRIMARY_DARK = Color.parseColor("#0B6B3A");
            TEXT = Color.parseColor("#0D3B24");
            MUTED = Color.parseColor("#6D8073");
            CHIP = Color.parseColor("#D9F2E2");
            BORDER = Color.parseColor("#D8E8DC");
            DANGER = Color.parseColor("#B3261E");
        }
        if (c instanceof Activity) {
            try {
                Window w = ((Activity) c).getWindow();
                if (w != null) {
                    w.setStatusBarColor(BG);
                    w.setNavigationBarColor(BG);
                    View decor = w.getDecorView();
                    if (decor != null) {
                        int flags = decor.getSystemUiVisibility();
                        if (dark) {
                            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                        } else {
                            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                        }
                        decor.setSystemUiVisibility(flags);
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    /** Tema dos diálogos acompanhando claro/escuro. */
    static int dialogTheme() {
        return dark ? android.R.style.Theme_Material_Dialog_Alert
                : android.R.style.Theme_Material_Light_Dialog_Alert;
    }

    static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color),
                Color.blue(color));
    }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable rounded(int fill, int stroke, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        // Recortes angulares estilo HUD: cantos alternados
        // (pequeno/grande) em vez de arredondamento uniforme.
        float big = dp(c, radiusDp);
        float small = dp(c, Math.min(6f, radiusDp));
        d.setCornerRadii(new float[]{
                small, small, big, big, small, small, big, big});
        if (stroke != 0) d.setStroke(dp(c, 1), stroke);
        return d;
    }

    static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(rounded(SURFACE, BORDER, 22, c));
        l.setPadding(dp(c, 20), dp(c, 18), dp(c, 20), dp(c, 18));
        l.setElevation(dp(c, 6));
        // Brilho neon BESTZONE ao redor do cartão (tema gamer).
        l.setOutlineAmbientShadowColor(withAlpha(PRIMARY, 160));
        l.setOutlineSpotShadowColor(withAlpha(PRIMARY, 200));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, 16);
        l.setLayoutParams(lp);
        return l;
    }

    static TextView text(Context c, String s, float sizeSp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        return t;
    }

    static Button primaryButton(Context c, String label) {
        Button b = new Button(c);
        b.setText(label);
        b.setTextSize(17);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.parseColor("#04150B"));
        b.setAllCaps(false);
        b.setLetterSpacing(0.04f);
        b.setBackground(new RippleDrawable(
                ColorStateList.valueOf(withAlpha(Color.WHITE, 90)),
                gradient(PRIMARY, PRIMARY_DARK, 16, c), null));
        b.setElevation(dp(c, 5));
        b.setOutlineSpotShadowColor(withAlpha(PRIMARY, 220));
        b.setPadding(dp(c, 20), dp(c, 14), dp(c, 20), dp(c, 14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 6);
        b.setLayoutParams(lp);
        return b;
    }

    static Button ghostButton(Context c, String label) {
        Button b = primaryButton(c, label);
        b.setTextColor(PRIMARY_DARK);
        b.setBackground(new RippleDrawable(
                ColorStateList.valueOf(withAlpha(PRIMARY, 60)),
                rounded(CHIP, withAlpha(PRIMARY, 140), 16, c), null));
        b.setElevation(dp(c, 2));
        return b;
    }

    static TextView chip(Context c, String label) {
        TextView t = text(c, label, 13, PRIMARY_DARK, true);
        t.setGravity(Gravity.CENTER);
        t.setLetterSpacing(0.14f);
        t.setBackground(rounded(CHIP, withAlpha(PRIMARY, 160), 999, c));
        t.setPadding(dp(c, 14), dp(c, 7), dp(c, 14), dp(c, 7));
        return t;
    }

    /** Gradiente diagonal com os recortes HUD dos cartões. */
    static GradientDrawable gradient(int from, int to, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{from, to});
        float big = dp(c, radiusDp);
        float small = dp(c, Math.min(6f, radiusDp));
        d.setCornerRadii(new float[]{
                small, small, big, big, small, small, big, big});
        return d;
    }

    /** Título de seção com ícone e tipografia forte. */
    static TextView sectionTitle(Context c, String emoji, String title) {
        TextView t = text(c, emoji + "  " + title, 18, TEXT, true);
        t.setLetterSpacing(0.02f);
        return t;
    }

    /**
     * Topo gamer da tela inicial: gradiente verde-escuro com brilho
     * neon, nome do app em tipografia forte e o personagem do
     * Naofumi (arte dele) como mascote.
     */
    static LinearLayout hero(Context c, String title, String subtitle,
                             String chipLabel) {
        LinearLayout hero = new LinearLayout(c);
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setBackground(gradient(Color.parseColor("#0B3D22"),
                Color.parseColor("#06130C"), 26, c));
        hero.setPadding(dp(c, 22), dp(c, 18), dp(c, 14), dp(c, 18));
        hero.setElevation(dp(c, 10));
        hero.setOutlineAmbientShadowColor(withAlpha(PRIMARY, 180));
        hero.setOutlineSpotShadowColor(withAlpha(PRIMARY, 230));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, 18);
        hero.setLayoutParams(lp);

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView chip = chip(c, chipLabel);
        chip.setTextColor(Color.parseColor("#5CFFA8"));
        chip.setBackground(rounded(withAlpha(PRIMARY, 40),
                withAlpha(PRIMARY, 200), 999, c));
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        chip.setLayoutParams(chipLp);
        texts.addView(chip);
        TextView t = text(c, title, 38, Color.WHITE, true);
        t.setLetterSpacing(0.03f);
        t.setPadding(0, dp(c, 10), 0, 0);
        texts.addView(t);
        TextView sub = text(c, subtitle, 14,
                Color.parseColor("#B9E8CC"), false);
        sub.setLineSpacing(0, 1.25f);
        sub.setPadding(0, dp(c, 6), dp(c, 8), 0);
        texts.addView(sub);
        hero.addView(texts);

        ImageView mascot = new ImageView(c);
        mascot.setImageResource(R.drawable.naofumi);
        mascot.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mascot.setContentDescription("Naofumi, mascote BESTZONE");
        mascot.setLayoutParams(new LinearLayout.LayoutParams(
                dp(c, 96), dp(c, 130)));
        hero.addView(mascot);
        return hero;
    }

    /** Estado vazio bonito (nenhum host, nenhum atalho...). */
    static LinearLayout emptyState(Context c, String emoji, String title,
                                   String message) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackground(rounded(withAlpha(CHIP, 120),
                withAlpha(PRIMARY, 90), 18, c));
        box.setPadding(dp(c, 18), dp(c, 20), dp(c, 18), dp(c, 20));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 12);
        box.setLayoutParams(lp);
        TextView icon = text(c, emoji, 40, TEXT, false);
        icon.setGravity(Gravity.CENTER);
        box.addView(icon);
        TextView t = text(c, title, 16, TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(c, 8), 0, 0);
        box.addView(t);
        TextView m = text(c, message, 13, MUTED, false);
        m.setGravity(Gravity.CENTER);
        m.setLineSpacing(0, 1.25f);
        m.setPadding(0, dp(c, 4), 0, 0);
        box.addView(m);
        return box;
    }

    /**
     * Botão principal gigante (iniciar transmissão do Eclipse):
     * neon verde com glow forte, impossível de não ver. Ativo,
     * o mesmo destaque vira estado/parar em vermelho neon.
     */
    static android.graphics.drawable.Drawable heroButtonBackground(
            Context c, boolean active) {
        GradientDrawable bg = active
                ? gradient(Color.parseColor("#FF5A4E"),
                        Color.parseColor("#B3261E"), 22, c)
                : gradient(Color.parseColor("#2BFF8F"),
                        Color.parseColor("#0E8A4A"), 22, c);
        bg.setStroke(dp(c, 2), withAlpha(Color.WHITE, 170));
        return new RippleDrawable(
                ColorStateList.valueOf(withAlpha(Color.WHITE, 110)),
                bg, null);
    }

    static Button heroButton(Context c, String label) {
        Button b = new Button(c);
        b.setText(label);
        b.setTextSize(22);
        b.setTypeface(Typeface.create("sans-serif-condensed",
                Typeface.BOLD));
        b.setLetterSpacing(0.05f);
        b.setTextColor(Color.parseColor("#04150B"));
        b.setAllCaps(false);
        b.setMinHeight(dp(c, 88));
        b.setPadding(dp(c, 24), dp(c, 22), dp(c, 24), dp(c, 22));
        b.setBackground(heroButtonBackground(c, false));
        b.setElevation(dp(c, 14));
        b.setOutlineAmbientShadowColor(withAlpha(PRIMARY, 220));
        b.setOutlineSpotShadowColor(withAlpha(PRIMARY, 255));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, 18);
        b.setLayoutParams(lp);
        return b;
    }

    // ------------------------------------------- boas-vindas (1º uso)

    static boolean welcomeSeen(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean("welcome-seen", false);
    }

    static void markWelcomeSeen(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean("welcome-seen", true).apply();
    }

    /**
     * Tela de boas-vindas gamer: personagem em destaque como
     * mascote, nome do app, frase curta e passo a passo rápido.
     * Aparece no primeiro uso; depois só pelo "Rever boas-vindas".
     */
    static FrameLayout welcome(Activity a, String title, String phrase,
                               String[] steps,
                               View.OnClickListener onStart) {
        FrameLayout overlay = new FrameLayout(a);
        overlay.setBackground(gradient(Color.parseColor("#0A2E1A"),
                Color.parseColor("#040B07"), 0, a));
        overlay.setClickable(true);
        overlay.setFocusable(true);

        ScrollView scroll = new ScrollView(a);
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(a, 26), dp(a, 36), dp(a, 26), dp(a, 32));
        scroll.addView(root);
        overlay.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        TextView chip = chip(a, "BESTZONE");
        chip.setTextColor(Color.parseColor("#5CFFA8"));
        chip.setBackground(rounded(withAlpha(PRIMARY, 40),
                withAlpha(PRIMARY, 220), 999, a));
        root.addView(chip);

        ImageView mascot = new ImageView(a);
        mascot.setImageResource(R.drawable.naofumi);
        mascot.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mascot.setContentDescription("Naofumi, mascote BESTZONE");
        mascot.setBackground(rounded(withAlpha(PRIMARY, 36),
                withAlpha(PRIMARY, 200), 30, a));
        mascot.setPadding(dp(a, 18), dp(a, 14), dp(a, 18), dp(a, 8));
        mascot.setElevation(dp(a, 12));
        mascot.setOutlineSpotShadowColor(withAlpha(PRIMARY, 240));
        LinearLayout.LayoutParams mascotLp = new LinearLayout.LayoutParams(
                dp(a, 210), dp(a, 270));
        mascotLp.topMargin = dp(a, 22);
        mascot.setLayoutParams(mascotLp);
        root.addView(mascot);

        TextView t = text(a, title, 40, Color.WHITE, true);
        t.setGravity(Gravity.CENTER);
        t.setLetterSpacing(0.03f);
        t.setPadding(0, dp(a, 20), 0, 0);
        root.addView(t);
        TextView p = text(a, phrase, 16, Color.parseColor("#B9E8CC"),
                false);
        p.setGravity(Gravity.CENTER);
        p.setLineSpacing(0, 1.3f);
        p.setPadding(dp(a, 8), dp(a, 8), dp(a, 8), dp(a, 20));
        root.addView(p);

        for (int i = 0; i < steps.length; i++) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(rounded(Color.parseColor("#0D2115"),
                    withAlpha(PRIMARY, 110), 18, a));
            row.setPadding(dp(a, 16), dp(a, 14), dp(a, 16), dp(a, 14));
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = dp(a, 10);
            row.setLayoutParams(rowLp);
            TextView num = text(a, String.valueOf(i + 1), 16,
                    Color.parseColor("#04150B"), true);
            num.setGravity(Gravity.CENTER);
            num.setBackground(rounded(PRIMARY, 0, 999, a));
            num.setLayoutParams(new LinearLayout.LayoutParams(
                    dp(a, 32), dp(a, 32)));
            row.addView(num);
            TextView step = text(a, steps[i], 15,
                    Color.parseColor("#E4F5EA"), false);
            step.setLineSpacing(0, 1.25f);
            step.setPadding(dp(a, 14), 0, 0, 0);
            step.setLayoutParams(new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(step);
            root.addView(row);
        }

        Button start = primaryButton(a, "▶  Começar");
        start.setTextSize(19);
        LinearLayout.LayoutParams startLp =
                (LinearLayout.LayoutParams) start.getLayoutParams();
        startLp.topMargin = dp(a, 14);
        start.setOnClickListener(onStart);
        root.addView(start);
        return overlay;
    }
}

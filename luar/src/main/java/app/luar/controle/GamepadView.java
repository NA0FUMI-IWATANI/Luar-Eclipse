package app.luar.controle;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Gamepad virtual do Luar: analógicos, A/B/X/Y, L1/L2/R1/R2, D-pad,
 * Start/Select. Multi-toque, botões móveis/redimensionáveis no modo edição,
 * transparência ajustável e 3 perfis de layout salvos.
 *
 * Sem root não existe gamepad virtual de sistema no Android: cada botão
 * vira um toque mapeado no host, na posição onde o botão está sobre o
 * vídeo. Posicione os botões sobre os botões do jogo uma vez por perfil.
 */
public class GamepadView extends View {

    public interface CommandListener {
        /** action: down|move|up; x/y normalizados na tela do host. */
        void onTouchCommand(int id, String action, float nx, float ny);
    }

    /**
     * Estado "de gamepad" (botão/eixo), usado no modo Gamepad Bluetooth:
     * o Luar se apresenta como controle HID de verdade para o host e os
     * jogos que suportam gamepad reconhecem como controle físico, em
     * vez de toques sobre a tela. Toque direto continua por toque.
     */
    public interface StateListener {
        void onButton(int controlId, boolean down);
        /** dx/dy -1..1 já com zona morta aplicada. */
        void onStick(int controlId, float dx, float dy);
    }

    // IDs dos controles (toques no host).
    public static final int BTN_A = 0, BTN_B = 1, BTN_X = 2, BTN_Y = 3;
    public static final int BTN_L1 = 4, BTN_R1 = 5, BTN_L2 = 6, BTN_R2 = 7;
    public static final int BTN_UP = 8, BTN_DOWN = 9, BTN_LEFT = 10, BTN_RIGHT = 11;
    public static final int BTN_START = 12, BTN_SELECT = 13;
    public static final int STICK_L = 20, STICK_R = 21;

    // Grupos que podem ser mostrados/escondidos por perfil.
    public static final int GROUP_STICKS = 0;
    public static final int GROUP_ACTION = 1;    // A/B/X/Y
    public static final int GROUP_TRIGGERS = 2;  // L1/L2/R1/R2
    public static final int GROUP_DPAD = 3;
    public static final int GROUP_START_SELECT = 4;
    public static final int GROUP_COUNT = 5;

    private static int groupOf(int controlId) {
        switch (controlId) {
            case STICK_L:
            case STICK_R:
                return GROUP_STICKS;
            case BTN_A:
            case BTN_B:
            case BTN_X:
            case BTN_Y:
                return GROUP_ACTION;
            case BTN_L1:
            case BTN_R1:
            case BTN_L2:
            case BTN_R2:
                return GROUP_TRIGGERS;
            case BTN_UP:
            case BTN_DOWN:
            case BTN_LEFT:
            case BTN_RIGHT:
                return GROUP_DPAD;
            default:
                return GROUP_START_SELECT;
        }
    }

    private static final class Control {
        final int id;
        final String label;
        final boolean stick;
        final int group;
        float nx, ny;      // posição normalizada na tela do controle
        float scale = 1f;  // multiplicador de tamanho
        boolean pressed;
        int pressCount;    // dedos (ou gamepad físico) segurando este botão
        float knobDx, knobDy; // analógico: -1..1
        float sentDx, sentDy; // último valor de analógico enviado ao host

        Control(int id, String label, boolean stick, float nx, float ny) {
            this.id = id;
            this.label = label;
            this.stick = stick;
            this.group = groupOf(id);
            this.nx = nx;
            this.ny = ny;
        }
    }

    private final List<Control> controls = new ArrayList<>();
    private final Map<Integer, Control> pointerControl = new HashMap<>();
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private CommandListener listener;
    private StateListener stateListener;
    private boolean btMode; // botões/analógicos viram gamepad Bluetooth HID
    private RectF videoRect; // área do vídeo em coordenadas desta View
    private boolean editMode;
    private boolean padVisible = true;
    /** Toque direto (fora dos botões): pointerId → última posição. */
    private final Map<Integer, float[]> directPointers = new HashMap<>();
    private Control selected;
    private float alpha = 0.55f;
    private float sizeScale = 1f;   // tamanho geral dos botões (por perfil)
    private boolean vibrate = true; // vibração ao tocar (por perfil)
    private final boolean[] groupVisible = {true, true, true, true, true};
    private String profileName = "";
    private boolean lightBackdrop;  // editor fora da transmissão (fundo claro)
    private int profile = 0;

    public GamepadView(Context context) {
        super(context);
        setBackgroundColor(Color.TRANSPARENT);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.5f);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setFakeBoldText(true);
        // Perfil atual é compartilhado entre a tela de configuração e a
        // transmissão (mesma fonte de verdade nas preferências).
        profile = Math.max(0, Math.min(2,
                prefs().getInt("current-profile", 0)));
        buildDefaultLayout();
        loadProfile();
    }

    private void buildDefaultLayout() {
        controls.clear();
        // Analógicos
        controls.add(new Control(STICK_L, "", true, 0.13f, 0.72f));
        controls.add(new Control(STICK_R, "", true, 0.72f, 0.78f));
        // D-pad (acima do analógico esquerdo)
        controls.add(new Control(BTN_UP, "▲", false, 0.13f, 0.34f));
        controls.add(new Control(BTN_DOWN, "▼", false, 0.13f, 0.50f));
        controls.add(new Control(BTN_LEFT, "◀", false, 0.065f, 0.42f));
        controls.add(new Control(BTN_RIGHT, "▶", false, 0.195f, 0.42f));
        // A/B/X/Y (direita)
        controls.add(new Control(BTN_Y, "Y", false, 0.885f, 0.42f));
        controls.add(new Control(BTN_X, "X", false, 0.82f, 0.55f));
        controls.add(new Control(BTN_B, "B", false, 0.95f, 0.55f));
        controls.add(new Control(BTN_A, "A", false, 0.885f, 0.68f));
        // Ombros/gatilhos (topo)
        controls.add(new Control(BTN_L1, "L1", false, 0.08f, 0.12f));
        controls.add(new Control(BTN_L2, "L2", false, 0.20f, 0.12f));
        controls.add(new Control(BTN_R2, "R2", false, 0.80f, 0.12f));
        controls.add(new Control(BTN_R1, "R1", false, 0.92f, 0.12f));
        // Start/Select
        controls.add(new Control(BTN_SELECT, "SELECT", false, 0.42f, 0.90f));
        controls.add(new Control(BTN_START, "START", false, 0.58f, 0.90f));
    }

    public void setCommandListener(CommandListener l) { listener = l; }
    public void setStateListener(StateListener l) { stateListener = l; }
    public boolean isBtMode() { return btMode; }

    /** Liga/desliga o modo gamepad Bluetooth (só com ele conectado). */
    public void setBtMode(boolean on) {
        if (btMode == on) return;
        releaseAll();
        btMode = on;
        invalidate();
    }
    public void setVideoRect(RectF rect) { videoRect = rect; }
    public boolean isEditMode() { return editMode; }
    public boolean isPadVisible() { return padVisible; }

    /** Esconde os botões, mas mantém o toque direto funcionando. */
    public void setPadVisible(boolean visible) {
        padVisible = visible;
        if (!visible) releaseAll();
        invalidate();
    }
    public int getProfile() { return profile; }
    public float getPadAlpha() { return alpha; }
    public float getSizeScale() { return sizeScale; }
    public boolean isVibrate() { return vibrate; }
    public String getProfileName() { return profileName; }

    /** Nome exibido do perfil: o nome dado pelo usuário ou "Perfil N". */
    public String profileDisplayName() {
        return profileName == null || profileName.trim().isEmpty()
                ? "Perfil " + (profile + 1) : profileName.trim();
    }

    /** Nome salvo de um perfil qualquer (para seletores). */
    public static String savedProfileName(Context context, int profileIndex) {
        try {
            String json = context.getSharedPreferences("luar-gamepad", Context.MODE_PRIVATE)
                    .getString("profile-" + profileIndex, null);
            if (json != null) {
                JSONObject cfg = new JSONObject(json).optJSONObject("_cfg");
                if (cfg != null) {
                    String name = cfg.optString("name", "").trim();
                    if (!name.isEmpty()) return name;
                }
            }
        } catch (Exception ignored) {}
        return "Perfil " + (profileIndex + 1);
    }

    public boolean isGroupVisible(int group) {
        return group >= 0 && group < GROUP_COUNT && groupVisible[group];
    }

    /** Fundo claro do editor de configuração (ajusta a dica do modo edição). */
    public void setLightBackdrop(boolean light) {
        lightBackdrop = light;
        invalidate();
    }

    public void setEditMode(boolean edit) {
        editMode = edit;
        if (edit) releaseAll();
        invalidate();
    }

    public void setPadAlpha(float a) {
        alpha = Math.max(0.12f, Math.min(1f, a));
        saveProfile();
        invalidate();
    }

    public void setProfile(int p) {
        releaseAll();
        profile = Math.max(0, Math.min(2, p));
        prefs().edit().putInt("current-profile", profile).apply();
        buildDefaultLayout();
        loadProfile();
        invalidate();
    }

    public void setSizeScale(float s) {
        sizeScale = Math.max(0.6f, Math.min(1.6f, s));
        saveProfile();
        invalidate();
    }

    public void setVibrate(boolean v) {
        vibrate = v;
        saveProfile();
        if (v) buzz();
    }

    public void setProfileName(String name) {
        profileName = name == null ? "" : name.trim();
        saveProfile();
    }

    public void setGroupVisible(int group, boolean visible) {
        if (group < 0 || group >= GROUP_COUNT) return;
        groupVisible[group] = visible;
        if (!visible) {
            // Solta qualquer botão do grupo que estivesse pressionado.
            for (Control c : controls) {
                if (c.group == group) releaseForce(c);
            }
            if (selected != null && selected.group == group) selected = null;
        }
        saveProfile();
        invalidate();
    }

    public void resizeSelected(float factor) {
        if (selected == null) return;
        selected.scale = Math.max(0.5f, Math.min(2.2f, selected.scale * factor));
        saveProfile();
        invalidate();
    }

    /** Restaura posições, tamanhos e ajustes do perfil (mantém o nome). */
    public void resetLayout() {
        buildDefaultLayout();
        alpha = 0.55f;
        sizeScale = 1f;
        vibrate = true;
        for (int i = 0; i < GROUP_COUNT; i++) groupVisible[i] = true;
        selected = null;
        saveProfile();
        invalidate();
    }

    // ------------------------------------------------------------ persistência

    private SharedPreferences prefs() {
        return getContext().getSharedPreferences("luar-gamepad", Context.MODE_PRIVATE);
    }

    private void loadProfile() {
        SharedPreferences p = prefs();
        // Padrões; o _cfg do perfil (se existir) sobrescreve. A chave global
        // "alpha" é o formato antigo (antes a transparência não era por perfil).
        alpha = p.getFloat("alpha", 0.55f);
        sizeScale = 1f;
        vibrate = true;
        profileName = "";
        for (int i = 0; i < GROUP_COUNT; i++) groupVisible[i] = true;
        String json = p.getString("profile-" + profile, null);
        if (json == null) return;
        try {
            JSONObject obj = new JSONObject(json);
            for (Control c : controls) {
                JSONArray arr = obj.optJSONArray(String.valueOf(c.id));
                if (arr != null && arr.length() >= 3) {
                    c.nx = (float) arr.getDouble(0);
                    c.ny = (float) arr.getDouble(1);
                    c.scale = (float) arr.getDouble(2);
                }
            }
            JSONObject cfg = obj.optJSONObject("_cfg");
            if (cfg != null) {
                alpha = (float) cfg.optDouble("alpha", alpha);
                sizeScale = (float) cfg.optDouble("size", 1.0);
                vibrate = cfg.optBoolean("vibrate", true);
                profileName = cfg.optString("name", "");
                JSONArray groups = cfg.optJSONArray("groups");
                if (groups != null) {
                    for (int i = 0; i < Math.min(GROUP_COUNT, groups.length()); i++) {
                        groupVisible[i] = groups.optBoolean(i, true);
                    }
                }
            }
        } catch (Exception ignored) {}
        alpha = Math.max(0.12f, Math.min(1f, alpha));
        sizeScale = Math.max(0.6f, Math.min(1.6f, sizeScale));
    }

    private void saveProfile() {
        try {
            JSONObject obj = new JSONObject();
            for (Control c : controls) {
                obj.put(String.valueOf(c.id),
                        new JSONArray().put(c.nx).put(c.ny).put(c.scale));
            }
            JSONArray groups = new JSONArray();
            for (int i = 0; i < GROUP_COUNT; i++) groups.put(groupVisible[i]);
            obj.put("_cfg", new JSONObject()
                    .put("alpha", alpha)
                    .put("size", sizeScale)
                    .put("vibrate", vibrate)
                    .put("name", profileName)
                    .put("groups", groups));
            prefs().edit()
                    .putString("profile-" + profile, obj.toString())
                    .putFloat("alpha", alpha)
                    .apply();
        } catch (Exception ignored) {}
    }

    // ---------------------------------------------------------------- desenho

    private float radiusOf(Control c) {
        float base = Math.min(getWidth(), getHeight());
        float r = c.stick ? base * 0.115f : base * 0.062f;
        if (c.id == BTN_START || c.id == BTN_SELECT) r = base * 0.045f;
        return r * c.scale * sizeScale;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!padVisible) return;
        int fillAlpha = Math.round(alpha * 255);
        for (Control c : controls) {
            if (!groupVisible[c.group]) continue;
            float cx = c.nx * getWidth();
            float cy = c.ny * getHeight();
            float r = radiusOf(c);
            boolean isSelected = editMode && c == selected;

            fillPaint.setColor(c.pressed ? Ui.PRIMARY : Color.WHITE);
            fillPaint.setAlpha(c.pressed ? Math.min(255, fillAlpha + 70) : fillAlpha);
            canvas.drawCircle(cx, cy, r, fillPaint);

            strokePaint.setColor(isSelected ? Color.parseColor("#FFB300") : Ui.PRIMARY);
            strokePaint.setAlpha(Math.min(255, fillAlpha + 60));
            strokePaint.setStrokeWidth(isSelected ? 5f : 2.5f);
            canvas.drawCircle(cx, cy, r, strokePaint);

            if (c.stick) {
                float knobR = r * 0.45f;
                float kx = cx + c.knobDx * r * 0.55f;
                float ky = cy + c.knobDy * r * 0.55f;
                fillPaint.setColor(Ui.PRIMARY);
                fillPaint.setAlpha(Math.min(255, fillAlpha + 80));
                canvas.drawCircle(kx, ky, knobR, fillPaint);
                strokePaint.setColor(Color.WHITE);
                canvas.drawCircle(kx, ky, knobR, strokePaint);
            } else {
                textPaint.setColor(c.pressed ? Color.WHITE : Ui.PRIMARY_DARK);
                textPaint.setAlpha(Math.min(255, fillAlpha + 90));
                textPaint.setTextSize(c.label.length() > 2 ? r * 0.42f : r * 0.72f);
                Paint.FontMetrics fm = textPaint.getFontMetrics();
                canvas.drawText(c.label, cx, cy - (fm.ascent + fm.descent) / 2f, textPaint);
            }
        }
        if (editMode) {
            textPaint.setColor(lightBackdrop ? Ui.PRIMARY_DARK : Color.WHITE);
            textPaint.setAlpha(230);
            textPaint.setTextSize(Ui.dp(getContext(), 15));
            canvas.drawText("Modo edição: arraste os botões para cima dos botões do jogo",
                    getWidth() / 2f, Ui.dp(getContext(), 26), textPaint);
        }
    }

    // ------------------------------------------------------------------ toque

    private Control hitTest(float x, float y) {
        if (!padVisible) return null;
        // De cima para baixo (últimos desenhados primeiro).
        for (int i = controls.size() - 1; i >= 0; i--) {
            Control c = controls.get(i);
            if (!groupVisible[c.group]) continue;
            float cx = c.nx * getWidth();
            float cy = c.ny * getHeight();
            float r = radiusOf(c) * 1.25f; // área de toque generosa
            if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r) return c;
        }
        return null;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        int index = event.getActionIndex();
        int pointerId = event.getPointerId(index);
        float x = event.getX(index);
        float y = event.getY(index);

        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                Control c = hitTest(x, y);
                if (c == null) {
                    if (editMode) return true;
                    // Toque direto fora da área do vídeo (barras pretas
                    // do aspect-fit) não vira toque na borda do host.
                    if (videoRect != null && videoRect.width() > 0
                            && !videoRect.contains(x, y)) {
                        return true;
                    }
                    directPointers.put(pointerId, new float[]{x, y});
                    send(100 + pointerId, "down", x, y);
                    return true;
                }
                pointerControl.put(pointerId, c);
                if (editMode) {
                    selected = c;
                } else {
                    press(c, x, y);
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                boolean handled = false;
                for (int i = 0; i < event.getPointerCount(); i++) {
                    int pid = event.getPointerId(i);
                    float mx = event.getX(i);
                    float my = event.getY(i);
                    if (directPointers.containsKey(pid)) {
                        handled = true;
                        directPointers.put(pid, new float[]{mx, my});
                        send(100 + pid, "move", mx, my);
                        continue;
                    }
                    Control c = pointerControl.get(pid);
                    if (c == null) continue;
                    handled = true;
                    if (editMode) {
                        c.nx = clamp01(mx / Math.max(1, getWidth()));
                        c.ny = clamp01(my / Math.max(1, getHeight()));
                    } else if (c.stick) {
                        updateStick(c, mx, my);
                    } else if (c.group == GROUP_DPAD) {
                        // Deslizar o dedo no D-pad troca a direção, como
                        // num controle de verdade (▲ → ▶ sem soltar).
                        Control hit = hitTest(mx, my);
                        if (hit != null && hit != c && !hit.stick
                                && hit.group == GROUP_DPAD) {
                            release(c);
                            pointerControl.put(pid, hit);
                            press(hit, mx, my);
                        }
                    }
                }
                if (handled) invalidate();
                return handled;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                if (directPointers.remove(pointerId) != null) {
                    send(100 + pointerId, "up", x, y);
                    return true;
                }
                Control c = pointerControl.remove(pointerId);
                if (c == null) return false;
                if (editMode) {
                    saveProfile();
                } else {
                    release(c);
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                // Sistema cancelou o toque: solta TUDO, senão botão fica
                // pressionado no host sem ninguém segurando.
                if (editMode) {
                    pointerControl.clear();
                } else {
                    releaseAll();
                }
                invalidate();
                return true;
            }
            default:
                return false;
        }
    }

    private void buzz() {
        try {
            Vibrator v = (Vibrator) getContext().getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && v.hasVibrator()) {
                v.vibrate(VibrationEffect.createOneShot(18,
                        VibrationEffect.DEFAULT_AMPLITUDE));
            }
        } catch (Throwable ignored) {}
    }

    private void press(Control c, float x, float y) {
        press(c, x, y, true);
    }

    /**
     * Pressiona contando dedos: dois dedos no mesmo botão (ou dedo +
     * gamepad físico) só soltam quando o último sair — antes, soltar um
     * dedo soltava o botão mesmo com o outro ainda segurando.
     */
    private void press(Control c, float x, float y, boolean fromTouch) {
        c.pressCount++;
        if (c.pressCount > 1) return;
        c.pressed = true;
        if (fromTouch && vibrate && !editMode) buzz();
        if (btMode && stateListener != null) {
            if (c.stick) {
                c.knobDx = 0;
                c.knobDy = 0;
                c.sentDx = 0;
                c.sentDy = 0;
                updateStick(c, x, y);
            } else {
                stateListener.onButton(c.id, true);
            }
            return;
        }
        if (c.stick) {
            c.knobDx = 0;
            c.knobDy = 0;
            c.sentDx = 0;
            c.sentDy = 0;
            send(c.id, "down", c.nx * getWidth(), c.ny * getHeight());
            updateStick(c, x, y);
        } else {
            send(c.id, "down", c.nx * getWidth(), c.ny * getHeight());
        }
    }

    private void release(Control c) {
        if (c.pressCount > 0) c.pressCount--;
        if (c.pressCount > 0 || !c.pressed) return;
        doRelease(c);
    }

    /** Solta na hora, ignorando quantos dedos seguravam. */
    private void releaseForce(Control c) {
        c.pressCount = 0;
        if (!c.pressed) return;
        doRelease(c);
    }

    private void doRelease(Control c) {
        c.pressed = false;
        float cx = c.nx * getWidth();
        float cy = c.ny * getHeight();
        if (btMode && stateListener != null) {
            if (c.stick) {
                stateListener.onStick(c.id, 0f, 0f);
            } else {
                stateListener.onButton(c.id, false);
            }
            c.knobDx = 0;
            c.knobDy = 0;
            c.sentDx = 0;
            c.sentDy = 0;
            return;
        }
        if (c.stick) {
            send(c.id, "up", cx + c.sentDx * radiusOf(c) * 1.5f,
                    cy + c.sentDy * radiusOf(c) * 1.5f);
            c.knobDx = 0;
            c.knobDy = 0;
            c.sentDx = 0;
            c.sentDy = 0;
        } else {
            send(c.id, "up", cx, cy);
        }
    }

    /** Zona morta pequena com reescala: centro parado, resto proporcional. */
    private static float[] deadzone(float dx, float dy) {
        float len = (float) Math.hypot(dx, dy);
        float dead = 0.08f;
        if (len <= dead) return new float[]{0f, 0f};
        float scaled = Math.min(1f, (len - dead) / (1f - dead));
        return new float[]{dx / len * scaled, dy / len * scaled};
    }

    private void updateStick(Control c, float x, float y) {
        float cx = c.nx * getWidth();
        float cy = c.ny * getHeight();
        float r = radiusOf(c);
        float dx = (x - cx) / r;
        float dy = (y - cy) / r;
        float len = (float) Math.hypot(dx, dy);
        if (len > 1f) {
            dx /= len;
            dy /= len;
        }
        c.knobDx = dx;
        c.knobDy = dy;
        float[] out = deadzone(dx, dy);
        emitStick(c, out[0], out[1]);
    }

    /** Envia o valor do analógico (toque arrastado ou eixo Bluetooth). */
    private void emitStick(Control c, float dx, float dy) {
        // Sem mudança relevante, não inunda o canal de comandos.
        if (Math.abs(dx - c.sentDx) < 0.004f
                && Math.abs(dy - c.sentDy) < 0.004f) return;
        c.sentDx = dx;
        c.sentDy = dy;
        if (btMode && stateListener != null) {
            stateListener.onStick(c.id, dx, dy);
            return;
        }
        float cx = c.nx * getWidth();
        float cy = c.ny * getHeight();
        // Arrasto no host um pouco maior que o raio visual (sensibilidade).
        send(c.id, "move", cx + dx * radiusOf(c) * 1.5f,
                cy + dy * radiusOf(c) * 1.5f);
    }

    public void releaseAll() {
        for (Control c : controls) releaseForce(c);
        pointerControl.clear();
        // Toque direto também solta no host (antes só limpava a lista
        // local e o toque ficava pressionado lá).
        for (Map.Entry<Integer, float[]> e : directPointers.entrySet()) {
            send(100 + e.getKey(), "up", e.getValue()[0], e.getValue()[1]);
        }
        directPointers.clear();
        invalidate();
    }

    // ------------------------------------------------------- gamepad físico

    public void physicalButton(int controlId, boolean down) {
        for (Control c : controls) {
            if (c.id != controlId || c.stick) continue;
            if (down) {
                press(c, c.nx * getWidth(), c.ny * getHeight(), false);
            } else {
                release(c);
            }
            invalidate();
            return;
        }
    }

    public void physicalStick(int controlId, float dx, float dy) {
        for (Control c : controls) {
            if (c.id != controlId || !c.stick) continue;
            float len = (float) Math.hypot(dx, dy);
            if (len > 1f) {
                dx /= len;
                dy /= len;
            }
            float[] out = deadzone(dx, dy);
            boolean active = out[0] != 0f || out[1] != 0f;
            if (active && c.pressCount == 0) {
                press(c, c.nx * getWidth(), c.ny * getHeight(), false);
            }
            if (c.pressed) {
                c.knobDx = dx;
                c.knobDy = dy;
                emitStick(c, out[0], out[1]);
                if (!active) release(c);
            }
            invalidate();
            return;
        }
    }

    // ------------------------------------------------------------------ envio

    /** Converte ponto da tela do controle para coordenadas normalizadas do host. */
    private void send(int id, String action, float viewX, float viewY) {
        if (listener == null) return;
        float nx, ny;
        if (videoRect != null && videoRect.width() > 0 && videoRect.height() > 0) {
            nx = (viewX - videoRect.left) / videoRect.width();
            ny = (viewY - videoRect.top) / videoRect.height();
        } else {
            nx = viewX / Math.max(1, getWidth());
            ny = viewY / Math.max(1, getHeight());
        }
        listener.onTouchCommand(id, action, clamp01(nx), clamp01(ny));
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }
}

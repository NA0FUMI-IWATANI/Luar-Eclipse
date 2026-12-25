package app.eclipse.host;

import android.content.Context;
import android.content.SharedPreferences;

/** Preferências do Eclipse (início com o sistema, qualidade, PIN). */
final class Prefs {

    private static final String FILE = "eclipse";
    private static final String KEY_START_WITH_SYSTEM = "start_with_system";
    private static final String KEY_QUALITY_CAP = "quality_cap";
    private static final String KEY_REQUIRE_PIN = "require_pin";
    private static final String KEY_SHIZUKU_GAMEPAD = "shizuku_gamepad";

    private Prefs() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    static boolean startWithSystem(Context c) {
        return prefs(c).getBoolean(KEY_START_WITH_SYSTEM, false);
    }

    static void setStartWithSystem(Context c, boolean value) {
        prefs(c).edit().putBoolean(KEY_START_WITH_SYSTEM, value).apply();
    }

    static int qualityCap(Context c) {
        return prefs(c).getInt(KEY_QUALITY_CAP, 1600);
    }

    static void setQualityCap(Context c, int cap) {
        prefs(c).edit().putInt(KEY_QUALITY_CAP, cap).apply();
    }

    /** PIN de pareamento exigido? Ligado por padrão; o usuário pode
     *  desligar para conectar direto (qualquer aparelho da rede local
     *  passa a conseguir conectar — declarado na tela inicial). */
    static boolean requirePin(Context c) {
        return prefs(c).getBoolean(KEY_REQUIRE_PIN, true);
    }

    static void setRequirePin(Context c, boolean value) {
        prefs(c).edit().putBoolean(KEY_REQUIRE_PIN, value).apply();
    }

    /** Gamepad de verdade via Shizuku (shell/ADB sem root)? Desligado
     *  por padrão; o usuário liga e autoriza no app Shizuku. */
    static boolean shizukuGamepad(Context c) {
        return prefs(c).getBoolean(KEY_SHIZUKU_GAMEPAD, false);
    }

    static void setShizukuGamepad(Context c, boolean value) {
        prefs(c).edit().putBoolean(KEY_SHIZUKU_GAMEPAD, value).apply();
    }
}

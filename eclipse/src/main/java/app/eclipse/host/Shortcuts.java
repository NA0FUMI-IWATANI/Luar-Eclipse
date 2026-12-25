package app.eclipse.host;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Atalhos de aplicativos/jogos estilo Sunshine: o usuário cadastra no
 * Eclipse quais apps aparecem na grade do Luar (estilo Moonlight) para
 * abrir direto ao conectar. Guardados em preferências, na ordem
 * escolhida. Só atalhos cadastrados podem ser abertos remotamente.
 */
final class Shortcuts {

    private static final String TAG = "EclipseShortcuts";
    private static final String FILE = "eclipse";
    private static final String KEY = "shortcuts";
    static final int MAX = 30;
    private static final int ICON_PX = 96;

    static final class Item {
        final String pkg;
        final String name;

        Item(String pkg, String name) {
            this.pkg = pkg;
            this.name = name;
        }
    }

    private Shortcuts() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    static List<Item> load(Context c) {
        List<Item> items = new ArrayList<>();
        try {
            String raw = prefs(c).getString(KEY, "[]");
            JSONArray arr = new JSONArray(raw != null ? raw : "[]");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String pkg = o.optString("pkg");
                String name = o.optString("name", pkg);
                if (!pkg.isEmpty()) items.add(new Item(pkg, name));
            }
        } catch (Throwable t) {
            Log.w(TAG, "ler atalhos", t);
        }
        return items;
    }

    private static void save(Context c, List<Item> items) {
        try {
            JSONArray arr = new JSONArray();
            for (Item item : items) {
                arr.put(new JSONObject().put("pkg", item.pkg).put("name", item.name));
            }
            prefs(c).edit().putString(KEY, arr.toString()).apply();
        } catch (Throwable t) {
            Log.w(TAG, "salvar atalhos", t);
        }
    }

    /** @return false se já existe ou se atingiu o limite. */
    static boolean add(Context c, String pkg, String name) {
        List<Item> items = load(c);
        for (Item item : items) {
            if (item.pkg.equals(pkg)) return false;
        }
        if (items.size() >= MAX) return false;
        items.add(new Item(pkg, name));
        save(c, items);
        return true;
    }

    static void remove(Context c, String pkg) {
        List<Item> items = load(c);
        items.removeIf(item -> item.pkg.equals(pkg));
        save(c, items);
    }

    static void move(Context c, int from, int to) {
        List<Item> items = load(c);
        if (from < 0 || from >= items.size() || to < 0 || to >= items.size()) return;
        Item item = items.remove(from);
        items.add(to, item);
        save(c, items);
    }

    static boolean contains(Context c, String pkg) {
        if (pkg == null) return false;
        for (Item item : load(c)) {
            if (item.pkg.equals(pkg)) return true;
        }
        return false;
    }

    /**
     * Apps lançáveis instalados (ícone na tela inicial), para o seletor.
     * Depende do bloco <queries> MAIN/LAUNCHER no manifest — sem
     * QUERY_ALL_PACKAGES e sem root. Exclui o próprio Eclipse.
     * Chamar fora da thread principal (pode ser lento com muitos apps).
     */
    static List<Item> launchableApps(Context c) {
        List<Item> apps = new ArrayList<>();
        try {
            PackageManager pm = c.getPackageManager();
            Intent query = new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> resolved = pm.queryIntentActivities(query, 0);
            for (ResolveInfo info : resolved) {
                if (info.activityInfo == null) continue;
                String pkg = info.activityInfo.packageName;
                if (pkg == null || pkg.equals(c.getPackageName())) continue;
                boolean duplicate = false;
                for (Item app : apps) {
                    if (app.pkg.equals(pkg)) { duplicate = true; break; }
                }
                if (duplicate) continue;
                CharSequence label = info.loadLabel(pm);
                apps.add(new Item(pkg, label != null ? label.toString() : pkg));
            }
            Collections.sort(apps, (a, b) ->
                    a.name.compareToIgnoreCase(b.name));
        } catch (Throwable t) {
            Log.w(TAG, "listar apps", t);
        }
        return apps;
    }

    /** Ícone do app como PNG 96×96 em base64, ou null se não der. */
    static String iconBase64(Context c, String pkg) {
        try {
            Drawable icon = c.getPackageManager().getApplicationIcon(pkg);
            if (icon == null) return null;
            Bitmap bitmap = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            icon.setBounds(0, 0, ICON_PX, ICON_PX);
            icon.draw(canvas);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
            bitmap.recycle();
            return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable t) {
            Log.w(TAG, "ícone de " + pkg, t);
            return null;
        }
    }

    /**
     * Lista para enviar ao Luar no hello-ok: nome + pacote + ícone.
     * Ícone que falhar vai sem imagem (o Luar mostra um substituto);
     * atalho de app desinstalado continua listado e o erro aparece
     * ao tentar abrir, para o usuário saber e remover no Eclipse.
     */
    static JSONArray clientJson(Context c) {
        JSONArray arr = new JSONArray();
        try {
            for (Item item : load(c)) {
                JSONObject o = new JSONObject()
                        .put("pkg", item.pkg)
                        .put("name", item.name);
                String icon = iconBase64(c, item.pkg);
                if (icon != null) o.put("icon", icon);
                arr.put(o);
            }
        } catch (Throwable t) {
            Log.w(TAG, "montar lista para o Luar", t);
        }
        return arr;
    }

    /**
     * Abre o app do atalho. @return null se abriu, ou mensagem de erro
     * amigável para devolver ao Luar.
     */
    static String launch(Context c, String pkg) {
        try {
            Intent launch = c.getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch == null) {
                return "O app não foi encontrado neste aparelho "
                        + "(talvez tenha sido desinstalado). Remova o atalho no Eclipse.";
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            c.startActivity(launch);
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "abrir " + pkg, t);
            return "Não foi possível abrir o app neste aparelho.";
        }
    }
}

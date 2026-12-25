package app.eclipse.host;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

/**
 * Início com o sistema (só Eclipse): ao ligar o aparelho — ou após
 * atualizar o app —, se o interruptor estiver ligado, sobe o HostService
 * em modo de espera (anuncia na rede, abre a sinalização e mostra a
 * notificação "Eclipse pronto").
 *
 * Limite do Android sem root: a captura de tela (MediaProjection) exige
 * consentimento do usuário a cada sessão e o token não sobrevive ao
 * reboot (Android 14+ nem reutiliza o token). Por isso o boot NÃO começa
 * a transmitir vídeo sozinho: ele deixa tudo pronto e a transmissão só
 * começa quando o usuário aceita a captura (toque na notificação ou
 * quando o Luar conecta com o PIN e o pedido aparece no host).
 *
 * BOOT_COMPLETED só é entregue depois do primeiro desbloqueio do
 * aparelho (armazenamento criptografado por credencial).
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "EclipseBoot";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent != null ? intent.getAction() : null;
        if (action == null) return;
        boolean boot = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)
                || "com.htc.intent.action.QUICKBOOT_POWERON".equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action);
        if (!boot) return;
        if (!Prefs.startWithSystem(context)) {
            Log.i(TAG, action + ": início com o sistema desligado, nada a fazer");
            return;
        }
        if (HostService.getState() != HostService.State.STOPPED) return;
        Log.i(TAG, action + ": subindo Eclipse em modo de espera");
        try {
            Intent service = new Intent(context, HostService.class)
                    .setAction(HostService.ACTION_STANDBY);
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(service);
            } else {
                context.startService(service);
            }
        } catch (Exception e) {
            // Alguns aparelhos/Android restringem subir serviço em primeiro
            // plano a partir do boot. Nesse caso, avisa por notificação
            // para o usuário abrir o Eclipse com um toque.
            Log.w(TAG, "não consegui subir o serviço no boot", e);
            notifyTapToStart(context);
        }
    }

    private void notifyTapToStart(Context context) {
        NotificationManager nm =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(HostService.CHANNEL_ID) == null) {
            nm.createNotificationChannel(new NotificationChannel(
                    HostService.CHANNEL_ID, "Transmissão Eclipse",
                    NotificationManager.IMPORTANCE_LOW));
        }
        Intent open = new Intent(context, MainActivity.class)
                .putExtra(MainActivity.EXTRA_REQUEST_CAPTURE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(context, 7, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(context, HostService.CHANNEL_ID)
                .setContentTitle("Eclipse pronto para iniciar")
                .setContentText("Toque para abrir e autorizar a captura de tela.")
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        try {
            nm.notify(43, notification);
        } catch (Exception ignored) {
            // Sem permissão de notificação: nada a fazer aqui.
        }
    }
}

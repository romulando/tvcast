package br.tvcast.receiver;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;

/** Mantém o servidor vivo em segundo plano, para o celular conseguir enviar vídeos a qualquer momento. */
public class CastService extends Service {
    private static final String CHANNEL = "tvcast";

    @Override
    public void onCreate() {
        super.onCreate();
        Hub.init(this);

        Intent open = new Intent(this, MainActivity.class);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, piFlags);

        Notification.Builder nb;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.createNotificationChannel(new NotificationChannel(CHANNEL, "TV Cast", NotificationManager.IMPORTANCE_LOW));
            }
            nb = new Notification.Builder(this, CHANNEL);
        } else {
            nb = new Notification.Builder(this);
        }
        Notification n = nb
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("TV Cast ativo")
                .setContentText("No celular abra " + Hub.baseUrl())
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        startForeground(1, n);

        // sem isso o Wi-Fi descarta os pacotes multicast (SSDP) e o app do YouTube não acha a TV
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null) {
                multicast = wm.createMulticastLock("tvcast-ssdp");
                multicast.setReferenceCounted(false);
                multicast.acquire();
            }
        } catch (Exception ignored) { }
    }

    private WifiManager.MulticastLock multicast;

    @Override
    public void onDestroy() {
        if (multicast != null && multicast.isHeld()) multicast.release();
        super.onDestroy();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

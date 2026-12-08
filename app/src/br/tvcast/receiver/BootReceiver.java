package br.tvcast.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Liga o servidor quando a TV Box inicia. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            Hub.startService(context);
        }
    }
}

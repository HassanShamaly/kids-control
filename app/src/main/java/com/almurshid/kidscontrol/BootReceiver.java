package com.almurshid.kidscontrol;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** يعيد تشغيل خدمة المراقبة بعد إعادة تشغيل الجهاز. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Watchdog.schedule(context);              // (إعادة) جدولة الحارس الدوري
        if (new Prefs(context).remoteClosed()) {
            // مغلق تماماً من جوال ولي الأمر: تفقّد أمر إعادة التشغيل فقط (طلب إنترنت واحد)
            final PendingResult pr = goAsync();
            final Context app = context.getApplicationContext();
            new Thread(() -> {
                try {
                    if (RemoteSync.checkReopenBlocking(app)) MonitorService.ensureRunning(app);
                    else Watchdog.scheduleClosedCheck(app);
                } catch (Throwable t) {
                    Watchdog.scheduleClosedCheck(app);
                } finally { pr.finish(); }
            }).start();
            return;
        }
        MonitorService.ensureRunning(context);   // يشغّل الخدمة إن كانت المراقبة مفعّلة (آمن من الاستثناءات)
    }
}

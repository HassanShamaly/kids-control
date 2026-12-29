package com.almurshid.kidscontrol;

import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.service.notification.NotificationListenerService;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * خدمة «الوصول إلى الإشعارات». لا تقرأ الإشعارات نفسها، وإنما تمنحنا معرفة
 * أي تطبيق يشغّل فيديو/صوتاً الآن (جلسات الوسائط) — من يوتيوب إلى المتصفح.
 */
public class KidsNotificationListener extends NotificationListenerService {

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        MonitorService.ensureRunning(this);
    }

    /** الحزم التي تشغّل وسائط الآن، أو null إذا لم تُمنح الصلاحية. */
    /** يوقف كل وسائط تعمل (فيديو/صوت) مباشرة عبر جلساتها، لا بزر وسائط واحد. */
    public static void pauseAll(Context c) {
        try {
            MediaSessionManager msm = (MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return;
            List<MediaController> list = msm.getActiveSessions(
                    new ComponentName(c, KidsNotificationListener.class));
            for (MediaController mc : list) {
                if (c.getPackageName().equals(mc.getPackageName())) continue;
                PlaybackState st = mc.getPlaybackState();
                if (st != null && (st.getState() == PlaybackState.STATE_PLAYING
                        || st.getState() == PlaybackState.STATE_BUFFERING)) {
                    try { mc.getTransportControls().pause(); } catch (Throwable ignored) { }
                }
            }
        } catch (Throwable ignored) { }
    }

    private static volatile long sohbaPlayingAt = 0L;

    /** هل يشغّل صحبة القرآن صوت تلاوة الآن (خلال آخر ٣٠ ثانية)؟ */
    public static boolean sohbaPlayingRecently() {
        return sohbaPlayingAt != 0L && android.os.SystemClock.elapsedRealtime() - sohbaPlayingAt < 30_000L;
    }

    /** جلسة صوت صحبة القرآن: تطبيقه المثبّت، أو صفحته في كروم (عنوانها «صحبة القرآن»). */
    private static boolean isSohbaSession(Context c, MediaController mc) {
        String pk = mc.getPackageName();
        if (QuranPass.isSohbaPkg(c, pk)) return true;
        if (!QuranPass.isBrowserFamily(pk)) return false;
        try {
            MediaMetadata md = mc.getMetadata();
            if (md == null) return false;
            return QuranPass.isSohbaTitle(md.getString(MediaMetadata.METADATA_KEY_TITLE))
                    || QuranPass.isSohbaTitle(md.getString(MediaMetadata.METADATA_KEY_ALBUM))
                    || QuranPass.isSohbaTitle(md.getString(MediaMetadata.METADATA_KEY_ARTIST))
                    || QuranPass.isSohbaTitle(md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE));
        } catch (Throwable t) { return false; }
    }

    public static Set<String> playingPackages(Context c) {
        try {
            MediaSessionManager msm = (MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return null;
            List<MediaController> list = msm.getActiveSessions(
                    new ComponentName(c, KidsNotificationListener.class));
            Set<String> out = new HashSet<>();
            for (MediaController mc : list) {
                PlaybackState st = mc.getPlaybackState();
                if (st != null && (st.getState() == PlaybackState.STATE_PLAYING
                        || st.getState() == PlaybackState.STATE_BUFFERING)) {
                    // تلاوة صحبة القرآن ليست فيديو: لا تُحتسب أبداً (نشجّع المراجعة)
                    if (isSohbaSession(c, mc)) { sohbaPlayingAt = android.os.SystemClock.elapsedRealtime(); continue; }
                    out.add(mc.getPackageName());
                }
            }
            return out;
        } catch (SecurityException se) {
            return null; // الصلاحية غير ممنوحة
        } catch (Throwable t) {
            return null;
        }
    }
}

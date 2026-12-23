package com.portpapa.hugissiat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * 드라이브 저장이 도는 동안 앱 프로세스를 살려 두는 서비스.
 * 앱을 나가거나 최근 앱에서 밀어 닫아도 올리던 사진·영상을 끝까지 올린다.
 * 실제 업로드는 MainActivity의 업로드 대기열이 하고, 이 서비스는 알림만 붙잡고 있는다.
 * 알림 번호는 업로드 진행 알림과 같아서(7301) 진행 상황이 같은 알림에 그대로 보인다.
 */
public class UploadService extends Service {
    static final String CH = "upload";
    static final int NOTI = 7301;
    /** 마지막 알림을 남기지 않는다: 사용자가 멈췄거나(MainActivity.driveStopped) 앱을 보고 있을 때(MainActivity.upNoti) */
    static volatile boolean dropNoti = false;
    /** 안드로이드 15부터는 뒤에서 올리는 시간이 하루 여섯 시간이다. 그 시간이 끝나 쉬는 중이면 true (0.9.30~) */
    static volatile boolean resting = false;

    static void start(Context c, String text) {
        try {
            dropNoti = false; resting = false;
            Intent i = new Intent(c, UploadService.class).putExtra("t", text);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Exception ignored) { } // 앱이 뒤에 있을 땐 시작이 막힐 수 있다: 그땐 그냥 대기열만 돈다
    }

    /** 지금 떠 있는 서비스와 마지막 시작 번호 */
    private static volatile UploadService me = null;
    private volatile int last = 0;

    /**
     * 다 올렸다: 알림을 서비스에서 떼어 놓고 스스로 끝낸다 (0.9.30~).
     * 밖에서 stopService로 끝내면 안드로이드가 '저장했어요' 알림까지 같이 지운다.
     * 아직 안 떴으면 onStartCommand가 할 일이 없는 것을 보고 스스로 끝낸다.
     */
    static void stop() {
        final UploadService s = me;
        if (s != null) s.quit();
    }

    private void quit() {
        if (MainActivity.uploading()) return; // 그 사이 새로 저장을 눌렀다
        try { stopForeground(dropNoti ? Service.STOP_FOREGROUND_REMOVE : Service.STOP_FOREGROUND_DETACH); } catch (Exception ignored) { }
        dropNoti = false;
        stopSelf(last); // 새로 시작하라는 부름이 와 있으면 끝나지 않는다
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        me = this; last = startId;
        String t = intent != null ? intent.getStringExtra("t") : null;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CH) == null)
                nm.createNotificationChannel(new NotificationChannel(CH, "드라이브 업로드", NotificationManager.IMPORTANCE_LOW));
            PendingIntent pi = PendingIntent.getActivity(this, NOTI, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification n = new Notification.Builder(this, CH).setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("드라이브에 올리는 중").setContentText(t == null || t.isEmpty() ? "기록" : t)
                    .setContentIntent(pi).setOngoing(true).setOnlyAlertOnce(true).setProgress(0, 0, true)
                    .addAction(new Notification.Action.Builder((android.graphics.drawable.Icon) null, "멈추기", UploadStopReceiver.pending(this)).build())
                    .build();
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTI, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(NOTI, n);
        } catch (Exception e) {
            stopSelf();
        }
        if (!MainActivity.uploading()) { dropNoti = true; quit(); } // 뜨는 사이에 벌써 끝났다
        return START_NOT_STICKY;
    }

    @Override
    public void onTimeout(int startId, int fgsType) { // 안드로이드 15: 하루 여섯 시간이 지나면 멈춰야 한다. 올리던 것은 앱을 열면 이어서 간다 (MainActivity.onResume)
        synchronized (UploadService.class) { try { // 올리던 쪽이 아직 '올리는 중'을 보내고 있을 수 있다: 그 알림이 이것을 덮어쓰지 못하게 (MainActivity.upNoti)
            resting = true;
            stopForeground(Service.STOP_FOREGROUND_DETACH);
            PendingIntent pi = PendingIntent.getActivity(this, NOTI, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).notify(NOTI, new Notification.Builder(this, CH).setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("드라이브에 올리다 쉬는 중").setContentText("앱을 열면 이어서 올려요").setContentIntent(pi).setAutoCancel(true).build());
        } catch (Exception ignored) { } }
        MainActivity.letGo();
        stopSelf();
    }

    @Override
    public void onDestroy() {
        if (me == this) me = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}

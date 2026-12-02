package com.portpapa.hugissiat;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 업로드 알림의 "멈추기" 버튼: 올리는 중인 드라이브 저장과 줄 서 있던 기록을 멈춘다 (0.9.28~) */
public class UploadStopReceiver extends BroadcastReceiver {
    static PendingIntent pending(Context c) {
        return PendingIntent.getBroadcast(c, 7302, new Intent(c, UploadStopReceiver.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    @Override
    public void onReceive(Context c, Intent i) {
        MainActivity.stopUploads();
    }
}

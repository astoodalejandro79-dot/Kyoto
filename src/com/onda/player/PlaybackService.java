package com.onda.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

public class PlaybackService extends Service {
    public static final String CHANNEL_ID = "onda_playback";
    public static final int NOTIF_ID = 1001;

    public static final String ACTION_UPDATE = "com.onda.player.ACTION_UPDATE";
    public static final String ACTION_TOGGLE = "com.onda.player.ACTION_TOGGLE";
    public static final String ACTION_PREV = "com.onda.player.ACTION_PREV";
    public static final String ACTION_NEXT = "com.onda.player.ACTION_NEXT";
    public static final String ACTION_STOP = "com.onda.player.ACTION_STOP";

    public interface ControlListener {
        void onTogglePlay();
        void onPrev();
        void onNext();
    }

    public static volatile ControlListener listener;
    public static volatile String currentTitle = "Onda";
    public static volatile String currentArtist = "";
    public static volatile boolean currentPlaying = false;
    public static volatile Bitmap currentArt = null;

    private PowerManager.WakeLock wakeLock;

    public static void syncNotification(Context ctx, String title, String artist, boolean playing, Bitmap art) {
        currentTitle = (title != null && !title.isEmpty()) ? title : "Onda";
        currentArtist = artist != null ? artist : "";
        currentPlaying = playing;
        currentArt = art;
        Intent i = new Intent(ctx, PlaybackService.class);
        i.setAction(ACTION_UPDATE);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel();
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Onda::PlaybackLock");
                wakeLock.setReferenceCounted(false);
            }
        } catch (Exception ignored) {}
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    "Reproducción de música",
                    NotificationManager.IMPORTANCE_LOW
                );
                ch.setDescription("Controles de reproducción de Onda");
                ch.setShowBadge(false);
                ch.enableVibration(false);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private PendingIntent serviceAction(String action, int reqCode) {
        Intent i = new Intent(this, PlaybackService.class);
        i.setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getService(this, reqCode, i, flags);
    }

    private Notification buildNotification() {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int contentFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            contentFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent contentPi = PendingIntent.getActivity(this, 10, openIntent, contentFlags);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, CHANNEL_ID)
            : new Notification.Builder(this);

        b.setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(currentTitle)
            .setContentText(currentArtist)
            .setContentIntent(contentPi)
            .setOngoing(currentPlaying)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC);

        if (currentArt != null && !currentArt.isRecycled()) {
            b.setLargeIcon(currentArt);
        }

        Notification.Action prevAction = new Notification.Action.Builder(
            android.R.drawable.ic_media_previous,
            "Anterior",
            serviceAction(ACTION_PREV, 1)
        ).build();

        Notification.Action playPauseAction = new Notification.Action.Builder(
            currentPlaying ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
            currentPlaying ? "Pausar" : "Reproducir",
            serviceAction(ACTION_TOGGLE, 2)
        ).build();

        Notification.Action nextAction = new Notification.Action.Builder(
            android.R.drawable.ic_media_next,
            "Siguiente",
            serviceAction(ACTION_NEXT, 3)
        ).build();

        b.addAction(prevAction);
        b.addAction(playPauseAction);
        b.addAction(nextAction);
        b.setStyle(new Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2));

        return b.build();
    }

    private void updateWakeLock() {
        if (wakeLock == null) return;
        try {
            if (currentPlaying && !wakeLock.isHeld()) {
                wakeLock.acquire(6L * 60L * 60L * 1000L);
            } else if (!currentPlaying && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {}
    }

    private void publishForeground() {
        Notification notif = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIF_ID, notif);
            }
        } catch (Exception ignored) {
            try {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) nm.notify(NOTIF_ID, notif);
            } catch (Exception ignored2) {}
        }
        updateWakeLock();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ensureChannel();
        String action = intent != null ? intent.getAction() : ACTION_UPDATE;
        if (ACTION_TOGGLE.equals(action)) {
            ControlListener l = listener;
            if (l != null) l.onTogglePlay();
        } else if (ACTION_PREV.equals(action)) {
            ControlListener l = listener;
            if (l != null) l.onPrev();
        } else if (ACTION_NEXT.equals(action)) {
            ControlListener l = listener;
            if (l != null) l.onNext();
        } else if (ACTION_STOP.equals(action)) {
            currentPlaying = false;
            updateWakeLock();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        publishForeground();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        currentPlaying = false;
        updateWakeLock();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

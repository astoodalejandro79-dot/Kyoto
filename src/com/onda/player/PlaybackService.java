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
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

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
        void onSeekTo(int posMs);
    }

    public static volatile ControlListener listener;
    public static volatile String currentTitle = "Kyoto";
    public static volatile String currentArtist = "";
    public static volatile String currentAlbum = "";
    public static volatile String currentMimeType = "audio/mpeg";
    public static volatile long currentDurationMs = 0L;
    public static volatile long currentPositionMs = 0L;
    public static volatile boolean currentPlaying = false;
    public static volatile boolean englishUi = false;
    public static volatile Bitmap currentArt = null;

    private PowerManager.WakeLock wakeLock;
    private MediaSession mediaSession;

    public static void syncNotification(Context ctx, String title, String artist, boolean playing, Bitmap art) {
        syncNotification(ctx, title, artist, "", "audio/mpeg", 0L, 0L, playing, art);
    }

    public static void syncNotification(
        Context ctx,
        String title,
        String artist,
        String album,
        String mimeType,
        long durationMs,
        long positionMs,
        boolean playing,
        Bitmap art
    ) {
        currentTitle = (title != null && !title.isEmpty()) ? title : "Kyoto";
        currentArtist = artist != null ? artist : "";
        currentAlbum = album != null ? album : "";
        currentMimeType = (mimeType != null && !mimeType.isEmpty()) ? mimeType : "audio/mpeg";
        currentDurationMs = Math.max(0L, durationMs);
        currentPositionMs = Math.max(0L, positionMs);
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
        ensureMediaSession();
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Onda::PlaybackLock");
                wakeLock.setReferenceCounted(false);
            }
        } catch (Exception ignored) {}
    }

    private void ensureMediaSession() {
        if (mediaSession != null) return;
        try {
            mediaSession = new MediaSession(this, "OndaPlayerSession");
            mediaSession.setFlags(
                MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
            );
            mediaSession.setCallback(new MediaSession.Callback() {
                @Override
                public void onPlay() {
                    ControlListener l = listener;
                    if (l != null && !currentPlaying) l.onTogglePlay();
                }

                @Override
                public void onPause() {
                    ControlListener l = listener;
                    if (l != null && currentPlaying) l.onTogglePlay();
                }

                @Override
                public void onSkipToPrevious() {
                    ControlListener l = listener;
                    if (l != null) l.onPrev();
                }

                @Override
                public void onSkipToNext() {
                    ControlListener l = listener;
                    if (l != null) l.onNext();
                }

                @Override
                public void onSeekTo(long pos) {
                    currentPositionMs = Math.max(0L, pos);
                    ControlListener l = listener;
                    if (l != null) l.onSeekTo((int) Math.max(0L, Math.min(Integer.MAX_VALUE, pos)));
                    updateSessionState();
                }

                @Override
                public void onStop() {
                    currentPlaying = false;
                    updateSessionState();
                    updateWakeLock();
                    stopForeground(true);
                    stopSelf();
                }
            });
            mediaSession.setActive(true);
        } catch (Exception ignored) {}
    }

    private void updateSessionState() {
        if (mediaSession == null) return;
        try {
            MediaMetadata.Builder mb = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, currentTitle)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, currentTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, currentArtist)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, currentArtist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, currentAlbum)
                .putString(MediaMetadata.METADATA_KEY_GENRE, currentMimeType)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, currentDurationMs);
            if (currentArt != null && !currentArt.isRecycled()) {
                mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, currentArt);
                mb.putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, currentArt);
            }
            mediaSession.setMetadata(mb.build());

            long actions = PlaybackState.ACTION_PLAY
                | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SKIP_TO_NEXT
                | PlaybackState.ACTION_SEEK_TO
                | PlaybackState.ACTION_STOP;
            int state = currentPlaying ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
            float speed = currentPlaying ? 1.0f : 0.0f;
            PlaybackState ps = new PlaybackState.Builder()
                .setActions(actions)
                .setState(state, currentPositionMs, speed, SystemClock.elapsedRealtime())
                .build();
            mediaSession.setPlaybackState(ps);
            mediaSession.setActive(true);
        } catch (Exception ignored) {}
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    "Reproductor multimedia MP3 y MP4",
                    NotificationManager.IMPORTANCE_LOW
                );
                ch.setDescription("Controles multimedia nativos de Kyoto para audio MP3 y video MP4");
                ch.setShowBadge(false);
                ch.enableVibration(false);
                ch.setSound(null, null);
                ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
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
        ensureMediaSession();
        updateSessionState();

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

        String formatLabel = currentMimeType.startsWith("video/") ? (englishUi ? "MP4 Player" : "Reproductor MP4") : (englishUi ? "MP3 Player" : "Reproductor MP3");
        int smallIconId = getResources().getIdentifier("ic_stat_onda", "drawable", getPackageName());
        if (smallIconId == 0) smallIconId = android.R.drawable.ic_media_play;
        b.setSmallIcon(smallIconId)
            .setContentTitle(currentTitle)
            .setContentText(currentArtist)
            .setSubText(formatLabel)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setContentIntent(contentPi)
            .setOngoing(currentPlaying)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC);

        if (Build.VERSION.SDK_INT >= 26) {
            b.setColorized(false);
        }

        if (currentArt != null && !currentArt.isRecycled()) {
            b.setLargeIcon(currentArt);
        }

        Notification.Action prevAction = new Notification.Action.Builder(
            android.R.drawable.ic_media_previous,
            (englishUi ? "Previous" : "Anterior"),
            serviceAction(ACTION_PREV, 1)
        ).build();

        Notification.Action playPauseAction = new Notification.Action.Builder(
            currentPlaying ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
            currentPlaying ? (englishUi ? "Pause" : "Pausar") : (englishUi ? "Play" : "Reproducir"),
            serviceAction(ACTION_TOGGLE, 2)
        ).build();

        Notification.Action nextAction = new Notification.Action.Builder(
            android.R.drawable.ic_media_next,
            (englishUi ? "Next" : "Siguiente"),
            serviceAction(ACTION_NEXT, 3)
        ).build();

        b.addAction(prevAction);
        b.addAction(playPauseAction);
        b.addAction(nextAction);

        Notification.MediaStyle style = new Notification.MediaStyle()
            .setShowActionsInCompactView(0, 1, 2);
        if (mediaSession != null) {
            style.setMediaSession(mediaSession.getSessionToken());
        }
        b.setStyle(style);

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
            updateSessionState();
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
        if (mediaSession != null) {
            try {
                mediaSession.setActive(false);
                mediaSession.release();
            } catch (Exception ignored) {}
            mediaSession = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

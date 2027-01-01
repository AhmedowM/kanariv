package com.kanariv.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.util.Base64;
import android.util.Log;

import com.kanariv.app.data.KanarivStateBus;

import java.io.File;

/**
 * Foreground service that hosts the kanariv daemon in-process.
 *
 * The service loads the native library, starts the Host (in-process service)
 * via JNI, and manages the Android MediaSession and media notification.
 * Metadata and playback state are pushed from the native media-session
 * backend; this class mirrors them into the platform MediaSession so the
 * system media controls (lock screen, notification shade, quick settings,
 * Bluetooth/headset buttons) show real title/artist/artwork, progress and a
 * working seek bar.
 */
public class KanarivService extends Service implements AudioManager.OnAudioFocusChangeListener {
    private static final String TAG = "KanarivService";
    private static final int FOREGROUND_ID = 1;
    private static final String CHANNEL_ID = "kanariv_playback";

    private static final String ACTION_START_DAEMON = "com.kanariv.app.action.START_DAEMON";
    private static final String ACTION_PREV = "com.kanariv.app.action.PREV";
    private static final String ACTION_PLAY_PAUSE = "com.kanariv.app.action.PLAY_PAUSE";
    private static final String ACTION_NEXT = "com.kanariv.app.action.NEXT";
    private static final String ACTION_STOP = "com.kanariv.app.action.STOP";

    private MediaSession mMediaSession;
    private AudioManager mAudioManager;
    private AudioFocusRequest mAudioFocusRequest;
    private boolean mAudioFocused = false;
    private boolean mResumeOnFocusGain = false;
    private volatile boolean mDucked = false;
    private volatile float mPreDuckVolume = 1.0f;
    private Handler mCallbackHandler;
    private HandlerThread mCallbackThread;
    private Thread mStatusWatcherThread;
    private volatile boolean mWatcherRunning = false;
    private NotificationActionReceiver mNotificationReceiver;
    private BroadcastReceiver mAudioRouteReceiver;

    // Cached now-playing state, mirrored from the native media-session backend.
    private String mTitle = "";
    private String mArtist = "";
    private String mAlbum = "";
    private String mMediaId = "";
    private String mArtworkAttemptedPath = "";
    private Bitmap mArtwork;
    private long mDurationMs = 0;
    private long mPositionMs = 0;
    private long mLastStateUpdateElapsedMs = 0;
    private int mPlaybackState = PlaybackState.STATE_NONE;
    private boolean mHasMetadata = false;

    // Singleton reference so MainActivity can mirror polled StatusReq into the
    // platform MediaSession & notification while Service runs inProcess=true.
    private static volatile KanarivService sInstance;

    public static void refreshNotification() {
        KanarivService svc = sInstance;
        if (svc == null || svc.mCallbackHandler == null) return;
        svc.mCallbackHandler.post(svc::updateNotification);
    }

    public static void syncFromStatus(long trackId, String title, String artist, String album,
                                      String path, int androidState, double positionSec,
                                      double durationSec) {
        KanarivService svc = sInstance;
        if (svc == null || svc.mCallbackHandler == null) return;
        svc.mCallbackHandler.post(() -> {
            String safeTitle = title != null ? title : "";
            String safeArtist = artist != null ? artist : "";
            String safeAlbum = album != null ? album : "";
            String newMediaId = trackId != 0 ? Long.toString(trackId) : safeTitle;
            boolean hasRealTrack = trackId != 0 || (path != null && !path.isEmpty());
            if (!hasRealTrack) {
                boolean hadMetadata = svc.mHasMetadata;
                svc.mTitle = "";
                svc.mArtist = "";
                svc.mAlbum = "";
                svc.mMediaId = "";
                svc.mArtworkAttemptedPath = "";
                svc.mArtwork = null;
                svc.mHasMetadata = false;
                if (hadMetadata) {
                    KanarivStateBus.updateMetadata(0L, "", "", "", null);
                    if (svc.mMediaSession != null) {
                        svc.mMediaSession.setMetadata(null);
                    }
                }
                svc.updatePlaybackStateThrottled(androidState, 0.0, 0.0, hadMetadata);
                return;
            }
            boolean trackChanged = (!newMediaId.equals(svc.mMediaId)
                    || !safeTitle.equals(svc.mTitle)
                    || !safeArtist.equals(svc.mArtist));
            boolean needsArtwork = path != null && !path.isEmpty()
                    && (trackChanged || (svc.mArtwork == null && !path.equals(svc.mArtworkAttemptedPath)));
            boolean metadataChanged = trackChanged;
            if (trackChanged && !safeTitle.isEmpty()) {
                svc.mTitle = safeTitle;
                svc.mArtist = safeArtist;
                svc.mAlbum = safeAlbum;
                svc.mMediaId = newMediaId;
                svc.mHasMetadata = true;
                svc.mArtwork = null;
                svc.mArtworkAttemptedPath = "";
            }
            if (needsArtwork) {
                svc.mArtworkAttemptedPath = path;
                Bitmap art = svc.loadEmbeddedArtwork(path);
                if (art != null) {
                    svc.mArtwork = art;
                    metadataChanged = true;
                }
            }
            if (metadataChanged && svc.mHasMetadata) {
                KanarivStateBus.updateMetadata(trackId, svc.mTitle, svc.mArtist, svc.mAlbum, svc.mArtwork);
                svc.publishMetadata();
            }
            svc.updatePlaybackStateThrottled(androidState, positionSec, durationSec, metadataChanged);
        });
    }

    private Bitmap loadEmbeddedArtwork(String path) {
        if (path == null || path.isEmpty()) return null;
        android.media.MediaMetadataRetriever retriever = new android.media.MediaMetadataRetriever();
        try {
            retriever.setDataSource(path);
            byte[] data = retriever.getEmbeddedPicture();
            if (data != null && data.length > 0) {
                return decodeDownsampledBitmap(data, 512);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "artwork retrieve failed for " + path, e);
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static int computeInSampleSize(int width, int height, int maxDim) {
        int maxSide = Math.max(width, height);
        int sample = 1;
        while (maxSide / (sample * 2) >= maxDim) {
            sample *= 2;
        }
        return sample;
    }

    private static Bitmap decodeDownsampledBitmap(byte[] data, int maxDim) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDim);
        return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
    }

    private static Bitmap decodeDownsampledFile(String path, int maxDim) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, bounds);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDim);
        return BitmapFactory.decodeFile(path, opts);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        Log.d(TAG, "service onCreate");

        mCallbackThread = new HandlerThread("KanarivCallback");
        mCallbackThread.start();
        mCallbackHandler = new Handler(mCallbackThread.getLooper());

        mAudioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        createMediaSession();
        createNotificationChannel();
        registerNotificationReceiver();
        registerAudioRouteReceiver();

        KanarivBridge.setCallbackInstance(new KanarivBridge() {
            @Override
            public void onMediaMetadata(String title, String artist, String album,
                                        String artworkPath, String artworkMime,
                                        String artworkBase64, long trackId) {
                mCallbackHandler.post(() -> updateMediaMetadata(title, artist, album,
                        artworkPath, artworkBase64, trackId));
            }

            @Override
            public void onMediaPlaybackState(int state, double position,
                                             double duration) {
                mCallbackHandler.post(() -> updatePlaybackState(state, position, duration));
            }

            @Override
            public void onMediaPlaybackMode(boolean shuffle, int repeat) {
                mCallbackHandler.post(() -> updatePlaybackMode(shuffle, repeat));
            }

            @Override
            public void onMediaVolume(float volume, boolean muted) {
                // Volume is applied natively in the engine.
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Log.d(TAG, "service onStartCommand");
        // Promote to foreground immediately on main thread, then start the native
        // daemon on the background callback thread so cold start never drops frames.
        startForegroundCompat(buildNotification());
        if (intent == null || ACTION_START_DAEMON.equals(intent.getAction())) {
            if (!KanarivBridge.isDaemonRunning() && mCallbackHandler != null) {
                mCallbackHandler.post(() -> {
                    if (!KanarivBridge.isDaemonRunning()) {
                        startDaemon();
                    }
                });
            }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        sInstance = null;
        Log.d(TAG, "service onDestroy");
        unregisterAudioRouteReceiver();
        unregisterNotificationReceiver();
        stopDaemon();
        KanarivBridge.setCallbackInstance(null);
        releaseMediaSession();
        stopForegroundCompat();
        if (mCallbackThread != null) {
            mCallbackThread.quitSafely();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---- Daemon lifecycle ------------------------------------------------

    private void startDaemon() {
        File dbFile = new File(getFilesDir(), "kanariv.db");
        File logDir = new File(getFilesDir(), "logs");
        File configFile = new File(getFilesDir(), "config.json");
        logDir.mkdirs();

        long hostPtr = KanarivBridge.startDaemon(
                dbFile.getAbsolutePath(),
                logDir.getAbsolutePath(),
                configFile.getAbsolutePath());
        KanarivStateBus.setRunning(hostPtr != 0);
        Log.d(TAG, "daemon started: hostPtr=" + hostPtr);
        if (hostPtr != 0 && mCallbackHandler != null) {
            mCallbackHandler.post(this::syncInitialStatusFromDaemon);
            startBackgroundStatusWatcher();
        }
    }

    /**
     * Background StatusWait observer so Android MediaSession & lockscreen notification
     * update instantaneously on automatic track transitions even when MainActivity is
     * paused/backgrounded or the screen is off (zero CPU while idle — blocks on C++ CV).
     */
    private void startBackgroundStatusWatcher() {
        stopBackgroundStatusWatcher();
        mWatcherRunning = true;
        mStatusWatcherThread = new Thread(() -> {
            while (mWatcherRunning && KanarivBridge.isDaemonRunning()) {
                try {
                    String raw = KanarivBridge.dispatchJson(
                            "{\"type\":\"StatusWait\",\"timeout_ms\":15000,\"subscribe\":false}");
                    if (!mWatcherRunning || raw == null || raw.isEmpty()) continue;
                    applyRawStatusJson(raw, false);
                } catch (Throwable t) {
                    if (mWatcherRunning) {
                        Log.w(TAG, "background status watcher error", t);
                        try { Thread.sleep(1000); } catch (InterruptedException ignored) { break; }
                    }
                }
            }
        }, "KanarivStatusWatcher");
        mStatusWatcherThread.setDaemon(true);
        mStatusWatcherThread.start();
    }

    private void stopBackgroundStatusWatcher() {
        mWatcherRunning = false;
        Thread t = mStatusWatcherThread;
        mStatusWatcherThread = null;
        if (t != null) t.interrupt();
    }

    /**
     * Immediately hydrate MediaSession & lockscreen notification from persisted playback state
     * right after daemon startup, so One UI Now Bar / lockscreen never stays stuck on
     * "Kanariv • No track" before MainActivity resumes. Also recovers internal SDK volume if
     * a previous session crashed while transiently ducked by a notification chime.
     */
    private void syncInitialStatusFromDaemon() {
        try {
            String raw = KanarivBridge.dispatchJson("{\"type\":\"StatusReq\"}");
            if (raw == null || raw.isEmpty()) return;
            applyRawStatusJson(raw, true);
        } catch (Throwable t) {
            Log.w(TAG, "initial status sync skipped", t);
        }
    }

    private void applyRawStatusJson(String raw, boolean recoverDuckedVolume) throws org.json.JSONException {
        org.json.JSONObject obj = new org.json.JSONObject(raw);
        if (!"Status".equals(obj.optString("type"))) return;
        double vol = obj.optDouble("vol", 1.0);
        if (recoverDuckedVolume) {
            // Recover from previous transient-duck crashes that persisted 0.2f to state.json.
            if (vol <= 0.25 && vol > 0.0) {
                KanarivBridge.setVolume(1.0f);
                mPreDuckVolume = 1.0f;
            } else {
                mPreDuckVolume = (float) Math.max(0.5, Math.min(1.0, vol));
            }
        } else if (!mDucked && vol > 0.25) {
            mPreDuckVolume = (float) Math.max(0.1, Math.min(1.0, vol));
        }
        long trackId = obj.optLong("track_id", 0L);
        String path = obj.optString("path", "");
        String title = obj.optString("title", "");
        String artist = obj.optString("artist", "");
        int stateVal = obj.optInt("state_value", 0);
        if (stateVal != 0 && trackId == 0L && path.isEmpty() && title.isEmpty()) return;
        if (title.isEmpty() && !path.isEmpty()) {
            int slash = path.lastIndexOf('/');
            title = slash >= 0 ? path.substring(slash + 1) : path;
        }
        int androidState;
        switch (stateVal) {
            case 0: androidState = PlaybackState.STATE_STOPPED; break;
            case 2: androidState = PlaybackState.STATE_PLAYING; break;
            case 3: androidState = PlaybackState.STATE_PAUSED; break;
            case 4: androidState = PlaybackState.STATE_ERROR; break;
            default: androidState = PlaybackState.STATE_NONE; break;
        }
        double pos = obj.optDouble("pos", 0.0);
        double dur = obj.optDouble("dur", 0.0);
        syncFromStatus(trackId, title, artist, "", path, androidState, pos, dur);
    }

    private void stopDaemon() {
        stopBackgroundStatusWatcher();
        if (mDucked) {
            mDucked = false;
            KanarivBridge.setVolume(mPreDuckVolume);
        }
        KanarivBridge.stopDaemon();
        KanarivStateBus.setRunning(false);
        Log.d(TAG, "daemon stopped");
    }

    // ---- Media session ---------------------------------------------------

    private void createMediaSession() {
        // The platform constructor is deprecated since API 29 in favour of
        // MediaSession.Builder, but the Builder is absent from some SDK
        // platform stubs; the constructor remains functional and is the most
        // portable option for this in-process session.
        mMediaSession = new MediaSession(this, "Kanariv");

        mMediaSession.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                KanarivBridge.play();
            }

            @Override
            public void onPause() {
                KanarivBridge.pause();
            }

            @Override
            public void onStop() {
                KanarivBridge.stop();
            }

            @Override
            public void onSkipToNext() {
                KanarivBridge.next();
            }

            @Override
            public void onSkipToPrevious() {
                KanarivBridge.prev();
            }

            @Override
            public void onSeekTo(long posMs) {
                KanarivBridge.seekTo(posMs / 1000.0);
            }
        });
        mMediaSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS |
                MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        mMediaSession.setSessionActivity(
                PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        mMediaSession.setMediaButtonReceiver(
                PendingIntent.getBroadcast(this, 0,
                        new Intent(Intent.ACTION_MEDIA_BUTTON)
                                .setClass(this, MediaButtonReceiver.class),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        mMediaSession.setActive(true);
    }

    private void releaseMediaSession() {
        if (mMediaSession != null) {
            mMediaSession.setActive(false);
            mMediaSession.release();
            mMediaSession = null;
        }
        abandonAudioFocus();
    }

    private void updateMediaMetadata(String title, String artist, String album,
                                     String artworkPath, String artworkBase64,
                                     long trackId) {
        if (mMediaSession == null) return;

        mTitle = title != null ? title : "";
        mArtist = artist != null ? artist : "";
        mAlbum = album != null ? album : "";
        mMediaId = trackId != 0 ? Long.toString(trackId) : "";
        mHasMetadata = true;
        mArtwork = decodeArtwork(artworkPath, artworkBase64);
        KanarivStateBus.updateMetadata(trackId, mTitle, mArtist, mAlbum, mArtwork);
        publishMetadata();
        updateNotification();
    }

    private void publishMetadata() {
        if (mMediaSession == null || !mHasMetadata) return;

        MediaMetadata.Builder builder = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, mTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, mArtist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, mAlbum)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, mDurationMs);
        if (!mMediaId.isEmpty()) {
            builder.putString(MediaMetadata.METADATA_KEY_MEDIA_ID, mMediaId);
        }
        if (mArtwork != null) {
            builder.putBitmap(MediaMetadata.METADATA_KEY_ART, mArtwork);
            builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, mArtwork);
        }
        mMediaSession.setMetadata(builder.build());
    }

    private void updatePlaybackState(int androidState, double position, double duration) {
        updatePlaybackStateThrottled(androidState, position, duration, false);
    }

    private void updatePlaybackStateThrottled(int androidState, double position, double duration,
                                              boolean forceNotify) {
        if (mMediaSession == null) return;

        boolean stateChanged = androidState != mPlaybackState;
        long newPosMs = Math.max(0, (long) (position * 1000));
        long newDurationMs = Math.max(0, (long) (duration * 1000));
        boolean durationChanged = newDurationMs != mDurationMs;
        long nowElapsed = android.os.SystemClock.elapsedRealtime();
        long expectedPosMs = mPlaybackState == PlaybackState.STATE_PLAYING
                ? mPositionMs + Math.max(0, nowElapsed - mLastStateUpdateElapsedMs)
                : mPositionMs;
        boolean positionDrifted = Math.abs(newPosMs - expectedPosMs) > 1500;

        mPlaybackState = androidState;
        mPositionMs = newPosMs;
        mDurationMs = newDurationMs;

        if (!forceNotify && !stateChanged && !durationChanged && !positionDrifted) {
            return;
        }
        mLastStateUpdateElapsedMs = nowElapsed;

        long actions = PlaybackState.ACTION_PLAY
                | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_STOP
                | PlaybackState.ACTION_SKIP_TO_NEXT
                | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SEEK_TO;

        float speed = (androidState == PlaybackState.STATE_PLAYING) ? 1.0f : 0.0f;
        PlaybackState.Builder builder = new PlaybackState.Builder()
                .setActions(actions)
                .setState(androidState, mPositionMs, speed, nowElapsed)
                .setBufferedPosition(mDurationMs);
        mMediaSession.setPlaybackState(builder.build());

        // Duration arrives with the playback state, so refresh metadata once
        // it is known; Android needs METADATA_KEY_DURATION for the seek bar.
        if (durationChanged) {
            publishMetadata();
        }
        KanarivStateBus.updatePlaybackState(androidState, position, duration);

        if (androidState == PlaybackState.STATE_PLAYING) {
            requestAudioFocus();
        } else if (androidState == PlaybackState.STATE_STOPPED
                || androidState == PlaybackState.STATE_NONE) {
            abandonAudioFocus();
        }

        if (forceNotify || stateChanged || durationChanged) {
            updateNotification();
        }
    }

    private void updatePlaybackMode(boolean shuffle, int repeat) {
        KanarivStateBus.updatePlaybackMode(shuffle, repeat);
        Log.d(TAG, "playback mode: shuffle=" + shuffle + " repeat=" + repeat);
    }

    private Bitmap decodeArtwork(String artworkPath, String artworkBase64) {
        try {
            if (artworkBase64 != null && !artworkBase64.isEmpty()) {
                byte[] bytes = Base64.decode(artworkBase64, Base64.DEFAULT);
                return decodeDownsampledBitmap(bytes, 512);
            }
            if (artworkPath != null && !artworkPath.isEmpty()) {
                return decodeDownsampledFile(artworkPath, 512);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "failed to decode artwork", e);
        }
        return null;
    }

    // ---- Audio focus -----------------------------------------------------

    @SuppressWarnings("deprecation")
    private void requestAudioFocus() {
        if (mAudioManager == null || mAudioFocused) return;
        int result;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (mAudioFocusRequest == null) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build();
                mAudioFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(attrs)
                        .setOnAudioFocusChangeListener(this, mCallbackHandler)
                        .build();
            }
            result = mAudioManager.requestAudioFocus(mAudioFocusRequest);
        } else {
            result = mAudioManager.requestAudioFocus(this,
                    AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
        mAudioFocused = (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        Log.d(TAG, "audio focus requested: " + mAudioFocused);
    }

    @SuppressWarnings("deprecation")
    private void abandonAudioFocus() {
        if (mAudioManager != null && mAudioFocused) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && mAudioFocusRequest != null) {
                mAudioManager.abandonAudioFocusRequest(mAudioFocusRequest);
            } else {
                mAudioManager.abandonAudioFocus(this);
            }
            mAudioFocused = false;
        }
    }

    // ---- Notification action receiver ------------------------------------

    private void registerNotificationReceiver() {
        mNotificationReceiver = new NotificationActionReceiver();
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_PREV);
        filter.addAction(ACTION_PLAY_PAUSE);
        filter.addAction(ACTION_NEXT);
        filter.addAction(ACTION_STOP);
        filter.setPriority(IntentFilter.SYSTEM_HIGH_PRIORITY);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(mNotificationReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(mNotificationReceiver, filter);
        }
    }

    private void unregisterNotificationReceiver() {
        if (mNotificationReceiver != null) {
            try {
                unregisterReceiver(mNotificationReceiver);
            } catch (IllegalArgumentException e) {
                // already unregistered
            }
            mNotificationReceiver = null;
        }
    }

    private void registerAudioRouteReceiver() {
        mAudioRouteReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || intent.getAction() == null) return;
                String action = intent.getAction();
                SharedPreferences prefs = getApplicationContext()
                        .getSharedPreferences("kanariv_appearance", Context.MODE_PRIVATE);
                boolean pauseOnDisconnect = prefs.getBoolean("pause_headset_disconnect", true);
                boolean resumeOnConnect = prefs.getBoolean("resume_headset_connect", false);

                if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(action)) {
                    if (pauseOnDisconnect && mPlaybackState == PlaybackState.STATE_PLAYING) {
                        Log.d(TAG, "audio becoming noisy -> pausing playback");
                        KanarivBridge.pause();
                    }
                } else if (AudioManager.ACTION_HEADSET_PLUG.equals(action)) {
                    if (isInitialStickyBroadcast()) return;
                    int state = intent.getIntExtra("state", -1);
                    if (state == 1 && resumeOnConnect && mPlaybackState != PlaybackState.STATE_PLAYING) {
                        Log.d(TAG, "wired headset connected -> resuming playback");
                        KanarivBridge.play();
                    }
                } else if (BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
                    int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                    if (state == BluetoothProfile.STATE_CONNECTED && resumeOnConnect
                            && mPlaybackState != PlaybackState.STATE_PLAYING) {
                        Log.d(TAG, "Bluetooth A2DP connected -> resuming playback");
                        KanarivBridge.play();
                    }
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        filter.addAction(AudioManager.ACTION_HEADSET_PLUG);
        filter.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(mAudioRouteReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(mAudioRouteReceiver, filter);
        }
    }

    private void unregisterAudioRouteReceiver() {
        if (mAudioRouteReceiver != null) {
            try {
                unregisterReceiver(mAudioRouteReceiver);
            } catch (IllegalArgumentException e) {
                // already unregistered
            }
            mAudioRouteReceiver = null;
        }
    }

    /**
     * Receiver for notification action buttons. All actions go through
     * KanarivBridge so the daemon remains the single source of truth.
     */
    public static class NotificationActionReceiver extends BroadcastReceiver {
        private static final String TAG = "NotificationActionReceiver";

        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) {
                return;
            }
            String action = intent.getAction();
            Log.d(TAG, "notification action: " + action);
            if (action == null) {
                return;
            }
            switch (action) {
                case ACTION_PREV:
                    KanarivBridge.prev();
                    break;
                case ACTION_PLAY_PAUSE:
                    KanarivBridge.togglePlayPause();
                    break;
                case ACTION_NEXT:
                    KanarivBridge.next();
                    break;
                case ACTION_STOP:
                    KanarivBridge.stop();
                    break;
                default:
                    Log.d(TAG, "unhandled notification action: " + action);
                    break;
            }
        }
    }

    @Override
    public void onAudioFocusChange(int focusChange) {
        if (mCallbackHandler != null && android.os.Looper.myLooper() != mCallbackHandler.getLooper()) {
            mCallbackHandler.post(() -> handleAudioFocusChange(focusChange));
            return;
        }
        handleAudioFocusChange(focusChange);
    }

    private void handleAudioFocusChange(int focusChange) {
        switch (focusChange) {
            case AudioManager.AUDIOFOCUS_GAIN:
                mAudioFocused = true;
                if (mDucked) {
                    mDucked = false;
                    KanarivBridge.setVolume(mPreDuckVolume);
                }
                if (mResumeOnFocusGain) {
                    mResumeOnFocusGain = false;
                    KanarivBridge.play();
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS:
                mAudioFocused = false;
                mResumeOnFocusGain = false;
                if (mDucked) {
                    mDucked = false;
                    KanarivBridge.setVolume(mPreDuckVolume);
                }
                KanarivBridge.pause();
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                mAudioFocused = false;
                mResumeOnFocusGain = mPlaybackState == PlaybackState.STATE_PLAYING;
                if (mDucked) {
                    mDucked = false;
                    KanarivBridge.setVolume(mPreDuckVolume);
                }
                KanarivBridge.pause();
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                if (!mDucked) {
                    mDucked = true;
                    KanarivBridge.setVolume(Math.min(mPreDuckVolume, 0.25f));
                }
                break;
        }
    }

    // ---- Notification ----------------------------------------------------

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, getString(R.string.channel_name),
                    NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(getString(R.string.channel_description));
            channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            channel.setShowBadge(false);
            channel.setSound(null, null);
            channel.enableVibration(false);
            NotificationManager manager =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification() {
        PendingIntent contentPendingIntent = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.MediaStyle style = new Notification.MediaStyle()
                .setMediaSession(mMediaSession != null ? mMediaSession.getSessionToken() : null)
                .setShowActionsInCompactView(0, 1, 2);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }

        boolean playing = mPlaybackState == PlaybackState.STATE_PLAYING;
        String title = mHasMetadata && !mTitle.isEmpty() ? mTitle : "Kanariv";
        String text = mHasMetadata ? subtitle() : getString(R.string.notification_no_track);

        builder.setStyle(style)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setSubText(mHasMetadata && !mAlbum.isEmpty() ? mAlbum : null)
                .setLargeIcon(mArtwork)
                .setOnlyAlertOnce(true)
                .setOngoing(playing)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .setContentIntent(contentPendingIntent)
                .addAction(action(R.drawable.ic_prev, getString(R.string.notification_previous),
                        ACTION_PREV))
                .addAction(action(playing ? R.drawable.ic_pause : R.drawable.ic_play,
                        getString(playing ? R.string.notification_pause
                                : R.string.notification_play),
                        ACTION_PLAY_PAUSE))
                .addAction(action(R.drawable.ic_next, getString(R.string.notification_next),
                        ACTION_NEXT));

        return builder.build();
    }

    private String subtitle() {
        if (!mArtist.isEmpty() && !mAlbum.isEmpty()) {
            return mArtist + " \u2014 " + mAlbum;
        }
        if (!mArtist.isEmpty()) {
            return mArtist;
        }
        if (!mAlbum.isEmpty()) {
            return mAlbum;
        }
        return getString(R.string.notification_no_track);
    }

    private Notification.Action action(int iconRes, String title, String action) {
        return new Notification.Action.Builder(
                Icon.createWithResource(this, iconRes), title, buildMediaIntent(action)).build();
    }

    private PendingIntent buildMediaIntent(String action) {
        Intent intent = new Intent(action);
        intent.setPackage(getPackageName());
        return PendingIntent.getBroadcast(this, action.hashCode(), intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void updateNotification() {
        NotificationManager manager =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.notify(FOREGROUND_ID, buildNotification());
        }
    }

    private void startForegroundCompat(Notification notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(FOREGROUND_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(FOREGROUND_ID, notification);
        }
    }

    private void stopForegroundCompat() {
        stopForeground(STOP_FOREGROUND_REMOVE);
    }
}

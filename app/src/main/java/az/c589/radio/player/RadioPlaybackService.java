package az.c589.radio.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;

import androidx.annotation.OptIn;
import androidx.core.app.NotificationCompat;
import androidx.media.session.MediaButtonReceiver;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import az.c589.radio.MainActivity;
import az.c589.radio.R;
import az.c589.radio.data.RadioRepository;
import az.c589.radio.model.RadioStation;
import az.c589.radio.ui.StationLogoLoader;

@OptIn(markerClass = UnstableApi.class)
public final class RadioPlaybackService extends Service {

    public interface Listener {
        void onStateChanged(RadioStation station, int state, String liveTrack, String statusText);
        void onSleepTimerTick(long remainingMs);
    }

    public static final int STATE_IDLE = 0;
    public static final int STATE_BUFFERING = 1;
    public static final int STATE_PLAYING = 2;
    public static final int STATE_PAUSED = 3;
    public static final int STATE_RECONNECTING = 4;
    public static final int STATE_ERROR = 5;

    private static final String CHANNEL_ID = "changan_radio_playback";
    private static final int NOTIF_ID = 58901;
    private static final String ACTION_PREV = "az.c589.radio.PREV";
    private static final String ACTION_TOGGLE = "az.c589.radio.TOGGLE";
    private static final String ACTION_NEXT = "az.c589.radio.NEXT";
    private static final String ACTION_STOP = "az.c589.radio.STOP";

    public static final int PRESET_CUSTOM = 7;
    public static final String[] EQ_PRESET_NAMES = {
            "Normal",
            "Avto dinamik",
            "Bass güclü",
            "Pop",
            "Rok",
            "Caz və yumşaq",
            "Muğam və vokal",
            "Xüsusi"
    };
    public static final String[] EQ_BAND_LABELS = {"60 Hz", "230 Hz", "910 Hz", "3.6 kHz", "14 kHz"};

    // 5-band car cabin curves in millibels (-1200..+1200 mB)
    public static final short[][] EQ_PRESET_GAINS = {
            {0, 0, 0, 0, 0},             // Normal
            {350, 150, -50, 220, 320},   // Avto dinamik (balanced cabin acoustic lift)
            {650, 420, 0, 140, 240},     // Bass güclü
            {160, 340, 180, 300, 220},   // Pop
            {480, 220, -120, 320, 460},  // Rok
            {280, 140, -60, 240, 360},   // Caz və yumşaq
            {-80, 240, 480, 340, 140},   // Muğam və vokal
            {0, 0, 0, 0, 0},             // Xüsusi (reads custom bands)
    };

    private final IBinder binder = new LocalBinder();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();

    private ExoPlayer player;
    private MediaSessionCompat mediaSession;
    private RadioRepository repo;
    private Equalizer equalizer;
    private BassBoost bassBoost;
    private LoudnessEnhancer loudnessEnhancer;
    private int attachedAudioSessionId = C.AUDIO_SESSION_ID_UNSET;

    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;

    private List<RadioStation> queue = new ArrayList<>();
    private RadioStation currentStation;
    private List<String> activeCandidateUrls = new ArrayList<>();
    private final Set<String> failedUrlsForCurrent = new LinkedHashSet<>();
    private int activeUrlIndex = 0;
    private boolean selfHealAttempted = false;
    private boolean selfHealInFlight = false;
    private int currentState = STATE_IDLE;
    private String liveTrack = "";
    private String statusText = "Hazır";
    private int reconnectAttempts = 0;
    private boolean userPaused = false;
    private boolean muted = false;
    private long sleepEndMs = 0L;
    private long lastSkipElapsedMs = 0L;
    private static final long HARDWARE_SKIP_DEBOUNCE_MS = 550L;
    private static final long TOUCH_SKIP_DEBOUNCE_MS = 180L;

    private float fadeVolume = 1.0f;
    private final Runnable fadeInTask = new Runnable() {
        @Override
        public void run() {
            if (player == null || muted) return;
            fadeVolume = Math.min(1.0f, fadeVolume + 0.12f);
            player.setVolume(fadeVolume);
            if (fadeVolume < 1.0f) {
                mainHandler.postDelayed(this, 32L);
            }
        }
    };

    private final Runnable reconnectTask = () -> {
        if (currentStation == null || userPaused) return;
        startStreamInternal(currentStation);
    };

    private final Runnable sleepTickTask = new Runnable() {
        @Override
        public void run() {
            if (sleepEndMs <= 0L) return;
            long rem = sleepEndMs - System.currentTimeMillis();
            if (rem <= 0L) {
                sleepEndMs = 0L;
                pause();
                notifySleepTick(0L);
            } else {
                notifySleepTick(rem);
                mainHandler.postDelayed(this, 1000L);
            }
        }
    };

    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String act = intent.getAction();
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(act)) {
                pause();
            } else if ("az.c589.radio.ACTION_STOP".equals(act)) {
                shutdownCompletely();
            }
        }
    };

    public final class LocalBinder extends Binder {
        public RadioPlaybackService getService() {
            return RadioPlaybackService.this;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        repo = RadioRepository.get(this);
        queue = repo.getAzStations();
        try { createNotificationChannel(); } catch (Throwable ignored) {}
        try { initPlayer(); } catch (Throwable ignored) {}
        try { initMediaSession(); } catch (Throwable ignored) {}
        try { registerNetworkMonitor(); } catch (Throwable ignored) {}
        try {
            IntentFilter f = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
            f.addAction("az.c589.radio.ACTION_STOP");
            registerReceiver(noisyReceiver, f);
        } catch (Throwable ignored) {}
    }

    private void initPlayer() {
        DefaultHttpDataSource.Factory httpFactory = new DefaultHttpDataSource.Factory()
                .setUserAgent("ChanganRadio/2.0 (Linux; Android 9) ExoPlayer/1.4.1")
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(9_000)
                .setReadTimeoutMs(12_000);

        // 1.0s fast start + 45s anti-dropout road-tunnel buffer!
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(6_000, 45_000, 1_000, 2_000)
                .build();

        // Standard 16/24-bit PCM mixer path so Android 9 MT8666 Equalizer/BassBoost/LoudnessEnhancer bind cleanly
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this)
                .setEnableAudioFloatOutput(false);

        AudioAttributes audioAttrs = new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build();

        player = new ExoPlayer.Builder(this, renderers)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(httpFactory))
                .setLoadControl(loadControl)
                .setAudioAttributes(audioAttrs, true)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build();

        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (playbackState == Player.STATE_BUFFERING) {
                    setState(STATE_BUFFERING, "Qoşulur...");
                } else if (playbackState == Player.STATE_READY) {
                    reconnectAttempts = 0;
                    ensureAudioEffectsAttached();
                    if (player.getPlayWhenReady()) {
                        triggerSmoothFadeIn();
                        setState(STATE_PLAYING, "Canlı yayım");
                    } else {
                        setState(STATE_PAUSED, "Dayandırıldı");
                    }
                } else if (playbackState == Player.STATE_ENDED) {
                    scheduleReconnect();
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                if (isPlaying) {
                    reconnectAttempts = 0;
                    ensureAudioEffectsAttached();
                    setState(STATE_PLAYING, "Canlı yayım");
                } else if (player.getPlaybackState() == Player.STATE_READY) {
                    setState(STATE_PAUSED, "Dayandırıldı");
                }
            }

            @Override
            public void onMediaMetadataChanged(MediaMetadata metadata) {
                if (metadata == null) return;
                CharSequence title = metadata.title != null ? metadata.title : metadata.station;
                if (title != null) {
                    String t = title.toString().trim();
                    if (isRedundantStationTitle(t, currentStation)) return;
                    if (!t.isEmpty() && !t.equals(liveTrack)) {
                        liveTrack = t;
                        if (currentStation != null) {
                            repo.recordSong(currentStation.name, t);
                        }
                        notifyListeners();
                        updateMediaSession();
                        updateNotification();
                    }
                }
            }

            @Override
            public void onAudioSessionIdChanged(int audioSessionId) {
                attachAudioEffects(audioSessionId);
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                scheduleReconnect();
            }
        });
    }

    private static boolean isRedundantStationTitle(String raw, RadioStation st) {
        if (raw == null || raw.isEmpty()) return true;
        if (st == null || st.name == null) return false;
        String a = normAlpha(raw);
        String b = normAlpha(st.name);
        return a.length() < 3 || a.equals(b) || (b.length() >= 5 && a.equals(b + "fm"));
    }

    private static String normAlpha(String s) {
        String lower = s.toLowerCase(Locale.ROOT)
                .replace('ə', 'e').replace('ı', 'i').replace('ö', 'o')
                .replace('ü', 'u').replace('ş', 's').replace('ç', 'c').replace('ğ', 'g');
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) sb.append(c);
        }
        return sb.toString();
    }

    private void triggerSmoothFadeIn() {
        mainHandler.removeCallbacks(fadeInTask);
        if (player == null) return;
        if (muted) {
            player.setVolume(0f);
            return;
        }
        fadeVolume = 0.08f;
        player.setVolume(fadeVolume);
        mainHandler.postDelayed(fadeInTask, 32L);
    }

    private void ensureAudioEffectsAttached() {
        if (player == null) return;
        int sid = player.getAudioSessionId();
        if (sid != C.AUDIO_SESSION_ID_UNSET && sid > 0 && (sid != attachedAudioSessionId || equalizer == null)) {
            attachAudioEffects(sid);
        }
    }

    private void attachAudioEffects(int sessionId) {
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0) return;
        if (sessionId == attachedAudioSessionId && equalizer != null) {
            applyEqFromPrefs();
            return;
        }
        releaseAudioEffects();
        attachedAudioSessionId = sessionId;
        try {
            equalizer = new Equalizer(0, sessionId);
        } catch (Throwable ignored) {
            equalizer = null;
        }
        try {
            bassBoost = new BassBoost(0, sessionId);
        } catch (Throwable ignored) {
            bassBoost = null;
        }
        try {
            loudnessEnhancer = new LoudnessEnhancer(sessionId);
        } catch (Throwable ignored) {
            loudnessEnhancer = null;
        }
        applyEqFromPrefs();
    }

    public short[] getActiveBandGains() {
        int preset = Math.max(0, Math.min(EQ_PRESET_GAINS.length - 1, repo.getEqPreset()));
        if (preset == PRESET_CUSTOM) {
            return repo.getCustomEqBands();
        }
        return EQ_PRESET_GAINS[preset].clone();
    }

    public void applyEqFromPrefs() {
        boolean enabled = repo.isEqEnabled();
        short[] gains = getActiveBandGains();
        int bass = Math.max(0, Math.min(1000, repo.getBassStrength()));
        int loud = Math.max(0, Math.min(600, repo.getLoudnessGain()));
        try {
            if (equalizer != null) {
                equalizer.setEnabled(enabled);
                if (enabled) {
                    short bands = equalizer.getNumberOfBands();
                    short[] range = equalizer.getBandLevelRange();
                    short minL = range[0], maxL = range[1];
                    for (short i = 0; i < bands; i++) {
                        int gIdx = Math.min(i, gains.length - 1);
                        short lvl = (short) Math.max(minL, Math.min(maxL, gains[gIdx]));
                        equalizer.setBandLevel(i, lvl);
                    }
                }
            }
        } catch (Throwable ignored) {}
        try {
            if (bassBoost != null) {
                boolean bOn = enabled && bass > 0;
                bassBoost.setEnabled(bOn);
                if (bOn && bassBoost.getStrengthSupported()) {
                    bassBoost.setStrength((short) bass);
                }
            }
        } catch (Throwable ignored) {}
        try {
            if (loudnessEnhancer != null) {
                boolean lOn = enabled && loud > 0;
                loudnessEnhancer.setEnabled(lOn);
                if (lOn) {
                    loudnessEnhancer.setTargetGain(loud);
                }
            }
        } catch (Throwable ignored) {}
    }

    private void releaseAudioEffects() {
        try { if (equalizer != null) equalizer.release(); } catch (Throwable ignored) {}
        try { if (bassBoost != null) bassBoost.release(); } catch (Throwable ignored) {}
        try { if (loudnessEnhancer != null) loudnessEnhancer.release(); } catch (Throwable ignored) {}
        equalizer = null;
        bassBoost = null;
        loudnessEnhancer = null;
        attachedAudioSessionId = C.AUDIO_SESSION_ID_UNSET;
    }

    private void registerNetworkMonitor() {
        try {
            connectivityManager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (connectivityManager == null) return;
            NetworkRequest req = new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build();
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    // Instant zero-delay recovery when exiting underground tunnel / parking!
                    mainHandler.post(() -> {
                        if (currentStation != null && !userPaused
                                && (currentState == STATE_RECONNECTING || currentState == STATE_ERROR)) {
                            reconnectAttempts = 0;
                            startStreamInternal(currentStation);
                        }
                    });
                }
            };
            connectivityManager.registerNetworkCallback(req, networkCallback);
        } catch (Throwable ignored) {}
    }

    private void initMediaSession() {
        ComponentName mbr = new ComponentName(this, MediaButtonReceiver.class);
        Intent mbIntent = new Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(mbr);
        PendingIntent mbPi = PendingIntent.getBroadcast(this, 0, mbIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        mediaSession = new MediaSessionCompat(this, "ChanganRadioSession", mbr, mbPi);
        mediaSession.setFlags(MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS);
        mediaSession.setCallback(new MediaSessionCompat.Callback() {
            @Override public void onPlay() { resume(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { playNext(true); }
            @Override public void onSkipToPrevious() { playPrevious(true); }
            @Override public void onStop() { pause(); }
        });
        mediaSession.setActive(true);
    }

    private void scheduleReconnect() {
        if (currentStation == null || userPaused || selfHealInFlight) return;
        String activeUrl = getActiveStreamUrl();
        reconnectAttempts++;

        // Layer 1: After 2 quick attempts on current URL, fail over immediately to next backup URL!
        if (reconnectAttempts >= 2 && activeUrlIndex + 1 < activeCandidateUrls.size()) {
            if (activeUrl != null) failedUrlsForCurrent.add(activeUrl);
            activeUrlIndex++;
            reconnectAttempts = 0;
            setState(STATE_RECONNECTING, "Ehtiyat yayım yoxlanır...");
            mainHandler.removeCallbacks(reconnectTask);
            mainHandler.postDelayed(reconnectTask, 350L);
            return;
        }

        // Layer 2: After all configured URLs fail, trigger autonomous Live Self-Healer once!
        if (reconnectAttempts >= 2 && !selfHealAttempted) {
            if (activeUrl != null) failedUrlsForCurrent.add(activeUrl);
            selfHealAttempted = true;
            selfHealInFlight = true;
            final RadioStation targetStation = currentStation;
            final Set<String> triedSnap = new LinkedHashSet<>(failedUrlsForCurrent);
            setState(STATE_RECONNECTING, "Yeni yayım axtarılır...");
            mainHandler.removeCallbacks(reconnectTask);
            StreamSelfHealer.resolveReplacementAsync(targetStation, triedSnap, foundUrl -> mainHandler.post(() -> {
                selfHealInFlight = false;
                if (userPaused || currentStation == null || !currentStation.id.equals(targetStation.id)) return;
                if (foundUrl != null && foundUrl.startsWith("http")) {
                    repo.saveHealedUrl(targetStation.id, foundUrl);
                    activeCandidateUrls = new ArrayList<>();
                    activeCandidateUrls.add(foundUrl);
                    activeUrlIndex = 0;
                    reconnectAttempts = 0;
                    setState(STATE_BUFFERING, "Yeni yayım tapıldı...");
                    startStreamInternal(targetStation);
                } else {
                    // No replacement found (e.g. offline tunnel) — resume normal retry loop on primary URL
                    activeUrlIndex = 0;
                    startStreamInternal(targetStation);
                }
            }));
            return;
        }

        if (reconnectAttempts >= 12) {
            setState(STATE_ERROR, "Bağlantı kəsildi — yenidən toxunun");
            return;
        }
        long delayMs = reconnectAttempts <= 2 ? 1200L : (reconnectAttempts <= 6 ? 2500L : 4500L);
        setState(STATE_RECONNECTING, "Yenidən qoşulur...");
        mainHandler.removeCallbacks(reconnectTask);
        mainHandler.postDelayed(reconnectTask, delayMs);
    }

    private String getActiveStreamUrl() {
        if (activeCandidateUrls != null && activeUrlIndex >= 0 && activeUrlIndex < activeCandidateUrls.size()) {
            return activeCandidateUrls.get(activeUrlIndex);
        }
        return currentStation != null ? currentStation.url : null;
    }

    public void playStation(RadioStation station, List<RadioStation> activeQueue) {
        if (station == null) return;
        if (activeQueue != null && !activeQueue.isEmpty()) {
            this.queue = new ArrayList<>(activeQueue);
        }
        this.currentStation = station;
        this.activeCandidateUrls = station.getCandidateUrls(repo.getHealedUrl(station.id));
        this.activeUrlIndex = 0;
        this.failedUrlsForCurrent.clear();
        this.selfHealAttempted = false;
        this.selfHealInFlight = false;
        this.userPaused = false;
        this.reconnectAttempts = 0;
        this.liveTrack = "";
        repo.markPlayed(station.id);
        startForegroundSafe();
        startStreamInternal(station);
    }

    private void startStreamInternal(RadioStation station) {
        mainHandler.removeCallbacks(reconnectTask);
        mainHandler.removeCallbacks(fadeInTask);
        String streamUrl = getActiveStreamUrl();
        if (streamUrl == null || streamUrl.isEmpty()) {
            scheduleReconnect();
            return;
        }
        setState(STATE_BUFFERING, activeUrlIndex > 0 ? "Ehtiyat yayım qoşulur..." : "Qoşulur...");
        try {
            player.stop();
            player.clearMediaItems();
            MediaItem.Builder mb = new MediaItem.Builder().setUri(streamUrl);
            if ("HLS".equalsIgnoreCase(station.format)
                    || streamUrl.toLowerCase(Locale.ROOT).contains(".m3u8")) {
                mb.setMimeType(MimeTypes.APPLICATION_M3U8);
            }
            player.setMediaItem(mb.build());
            player.setVolume(muted ? 0f : 0.08f);
            player.prepare();
            player.setPlayWhenReady(true);
        } catch (Throwable e) {
            scheduleReconnect();
        }
    }

    public void togglePlayPause() {
        if (currentStation == null) {
            RadioStation last = repo.getLastStation();
            if (last != null) playStation(last, queue);
            return;
        }
        if (currentState == STATE_PLAYING || currentState == STATE_BUFFERING || currentState == STATE_RECONNECTING) {
            pause();
        } else {
            resume();
        }
    }

    public boolean isMuted() { return muted; }

    public boolean toggleMute() {
        muted = !muted;
        mainHandler.removeCallbacks(fadeInTask);
        if (player != null) {
            player.setVolume(muted ? 0f : 1.0f);
        }
        notifyListeners();
        return muted;
    }

    public void resume() {
        if (currentStation == null) return;
        userPaused = false;
        reconnectAttempts = 0;
        startForegroundSafe();
        startStreamInternal(currentStation);
    }

    public void pause() {
        userPaused = true;
        mainHandler.removeCallbacks(reconnectTask);
        mainHandler.removeCallbacks(fadeInTask);
        if (player != null) {
            player.setPlayWhenReady(false);
            player.stop();
        }
        setState(STATE_PAUSED, "Dayandırıldı");
        stopForeground(false);
    }

    /** Full clean shutdown triggered by the red Power button: stops audio, removes notification, exits service. */
    public void shutdownCompletely() {
        userPaused = true;
        sleepEndMs = 0L;
        mainHandler.removeCallbacksAndMessages(null);
        try {
            if (player != null) {
                player.setPlayWhenReady(false);
                player.stop();
                player.clearMediaItems();
            }
        } catch (Throwable ignored) {}
        releaseAudioEffects();
        try {
            if (mediaSession != null) {
                mediaSession.setActive(false);
            }
        } catch (Throwable ignored) {}
        try {
            stopForeground(true);
        } catch (Throwable ignored) {}
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID);
        } catch (Throwable ignored) {}
        stopSelf();
    }

    public void playNext() {
        playNext(false);
    }

    public void playNext(boolean fromHardware) {
        if (queue == null || queue.isEmpty()) return;
        long now = SystemClock.elapsedRealtime();
        long minGap = fromHardware ? HARDWARE_SKIP_DEBOUNCE_MS : TOUCH_SKIP_DEBOUNCE_MS;
        if (now - lastSkipElapsedMs < minGap) return;
        lastSkipElapsedMs = now;
        int idx = findQueueIndex();
        int next = (idx + 1) % queue.size();
        playStation(queue.get(next), queue);
    }

    public void playPrevious() {
        playPrevious(false);
    }

    public void playPrevious(boolean fromHardware) {
        if (queue == null || queue.isEmpty()) return;
        long now = SystemClock.elapsedRealtime();
        long minGap = fromHardware ? HARDWARE_SKIP_DEBOUNCE_MS : TOUCH_SKIP_DEBOUNCE_MS;
        if (now - lastSkipElapsedMs < minGap) return;
        lastSkipElapsedMs = now;
        int idx = findQueueIndex();
        int prev = (idx <= 0) ? (queue.size() - 1) : (idx - 1);
        playStation(queue.get(prev), queue);
    }

    private int findQueueIndex() {
        if (currentStation == null) return -1;
        for (int i = 0; i < queue.size(); i++) {
            if (queue.get(i).id.equals(currentStation.id)) return i;
        }
        return -1;
    }

    public void setSleepTimerMinutes(int minutes) {
        mainHandler.removeCallbacks(sleepTickTask);
        if (minutes <= 0) {
            sleepEndMs = 0L;
            notifySleepTick(0L);
            return;
        }
        sleepEndMs = System.currentTimeMillis() + minutes * 60_000L;
        notifySleepTick(minutes * 60_000L);
        mainHandler.postDelayed(sleepTickTask, 1000L);
    }

    public long getSleepRemainingMs() {
        return sleepEndMs > 0L ? Math.max(0L, sleepEndMs - System.currentTimeMillis()) : 0L;
    }

    public RadioStation getCurrentStation() { return currentStation; }
    public int getCurrentState() { return currentState; }
    public String getLiveTrack() { return liveTrack; }
    public String getStatusText() { return statusText; }

    public void addListener(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
        l.onStateChanged(currentStation, currentState, liveTrack, statusText);
        l.onSleepTimerTick(getSleepRemainingMs());
    }

    public void removeListener(Listener l) { listeners.remove(l); }

    private void setState(int st, String msg) {
        currentState = st;
        statusText = msg;
        notifyListeners();
        updateMediaSession();
        updateNotification();
    }

    private void notifyListeners() {
        for (Listener l : new ArrayList<>(listeners)) {
            l.onStateChanged(currentStation, currentState, liveTrack, statusText);
        }
    }

    private void notifySleepTick(long rem) {
        for (Listener l : new ArrayList<>(listeners)) {
            l.onSleepTimerTick(rem);
        }
    }

    private void updateMediaSession() {
        if (mediaSession == null) return;
        int pbState;
        if (currentState == STATE_PLAYING) pbState = PlaybackStateCompat.STATE_PLAYING;
        else if (currentState == STATE_BUFFERING || currentState == STATE_RECONNECTING) pbState = PlaybackStateCompat.STATE_BUFFERING;
        else pbState = PlaybackStateCompat.STATE_PAUSED;

        long actions = PlaybackStateCompat.ACTION_PLAY
                | PlaybackStateCompat.ACTION_PAUSE
                | PlaybackStateCompat.ACTION_PLAY_PAUSE
                | PlaybackStateCompat.ACTION_SKIP_TO_NEXT
                | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                | PlaybackStateCompat.ACTION_STOP;

        mediaSession.setPlaybackState(new PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(pbState, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1.0f)
                .build());

        if (currentStation != null) {
            String sub = (liveTrack != null && !liveTrack.isEmpty())
                    ? liveTrack : (currentStation.freq + " · " + currentStation.category);
            MediaMetadataCompat.Builder mb = new MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentStation.name)
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, sub)
                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, "Changan radio");
            Bitmap art = StationLogoLoader.load(this, currentStation.logoAsset);
            if (art != null && !art.isRecycled()) {
                mb.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art);
            }
            mediaSession.setMetadata(mb.build());
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Changan radio yayımı", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification() {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent contentPi = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String title = currentStation != null ? currentStation.name : "Changan radio";
        String sub = (liveTrack != null && !liveTrack.isEmpty()) ? liveTrack : statusText;
        boolean playing = (currentState == STATE_PLAYING || currentState == STATE_BUFFERING);
        Bitmap art = currentStation != null ? StationLogoLoader.load(this, currentStation.logoAsset) : null;

        NotificationCompat.Builder nb = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(sub)
                .setContentIntent(contentPi)
                .setOngoing(playing)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .addAction(android.R.drawable.ic_media_previous, "Əvvəlki", actionPi(ACTION_PREV, 1))
                .addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        playing ? "Dayandır" : "Oynat", actionPi(ACTION_TOGGLE, 2))
                .addAction(android.R.drawable.ic_media_next, "Növbəti", actionPi(ACTION_NEXT, 3))
                .setStyle(new androidx.media.app.NotificationCompat.MediaStyle()
                        .setMediaSession(mediaSession.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        if (art != null && !art.isRecycled()) {
            nb.setLargeIcon(art);
        }
        return nb.build();
    }

    private PendingIntent actionPi(String action, int req) {
        Intent i = new Intent(this, RadioPlaybackService.class).setAction(action);
        return PendingIntent.getService(this, req, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void startForegroundSafe() {
        try {
            startForeground(NOTIF_ID, buildNotification());
        } catch (Throwable ignored) {}
    }

    private void updateNotification() {
        if (currentStation == null) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        } catch (Throwable ignored) {}
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            MediaButtonReceiver.handleIntent(mediaSession, intent);
            String act = intent.getAction();
            if (ACTION_PREV.equals(act)) playPrevious();
            else if (ACTION_NEXT.equals(act)) playNext();
            else if (ACTION_TOGGLE.equals(act)) togglePlayPause();
            else if (ACTION_STOP.equals(act)) pause();
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return binder; }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (currentState != STATE_PLAYING && currentState != STATE_BUFFERING) {
            stopSelf();
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        try { unregisterReceiver(noisyReceiver); } catch (Throwable ignored) {}
        try {
            if (connectivityManager != null && networkCallback != null) {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            }
        } catch (Throwable ignored) {}
        releaseAudioEffects();
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
        }
        if (player != null) player.release();
        super.onDestroy();
    }
}

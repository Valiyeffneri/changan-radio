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
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.util.Log;

import androidx.annotation.NonNull;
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
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.CertPathValidatorException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import az.c589.radio.MainActivity;
import az.c589.radio.R;
import az.c589.radio.data.RadioRepository;
import az.c589.radio.model.RadioStation;
import az.c589.radio.ui.StationLogoLoader;

@OptIn(markerClass = UnstableApi.class)
public final class RadioPlaybackService extends Service {

    private static final String TAG = "RadioFlow";

    public interface Listener {
        void onStateChanged(RadioStation station, int state, String liveTrack, String statusText);
        void onSleepTimerTick(long remainingMs);
        void onRadioClosed();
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
    private static final String USER_AGENT = "ChanganRadio/3.1 (Linux; Android 9) ExoPlayer/1.4.1";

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
            {350, 150, -50, 220, 320},   // Avto dinamik
            {650, 420, 0, 140, 240},     // Bass güclü
            {160, 340, 180, 300, 220},   // Pop
            {480, 220, -120, 320, 460},  // Rok
            {280, 140, -60, 240, 360},   // Caz və yumşaq
            {-80, 240, 480, 340, 140},   // Muğam və vokal
            {0, 0, 0, 0, 0},             // Xüsusi
    };

    private final IBinder binder = new LocalBinder();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();

    private ExoPlayer player;
    private DefaultMediaSourceFactory strictSourceFactory;
    private DefaultMediaSourceFactory tolerantAudioSourceFactory;
    private MediaSessionCompat mediaSession;
    private RadioRepository repo;
    private Equalizer equalizer;
    private BassBoost bassBoost;
    private LoudnessEnhancer loudnessEnhancer;
    private int attachedAudioSessionId = C.AUDIO_SESSION_ID_UNSET;

    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private boolean hasAudioFocus = false;
    private boolean pausedByFocus = false;
    private boolean ducked = false;
    private long lastPlayRequestElapsedMs = 0L;
    private boolean startupFocusRecovered = false;

    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;

    private List<RadioStation> queue = new ArrayList<>();
    private RadioStation currentStation;
    private List<String> activeCandidateUrls = new ArrayList<>();
    private final Set<String> failedUrlsForCurrent = new LinkedHashSet<>();
    private int activeUrlIndex = 0;
    private boolean useTolerantTlsForCurrentUrl = false;
    private boolean selfHealAttempted = false;
    private boolean selfHealInFlight = false;
    private int currentState = STATE_IDLE;
    private String liveTrack = "";
    private String statusText = "Hazır";
    private int reconnectAttempts = 0;
    private boolean waitingForNetwork = false;
    private long lastNetworkRetry = 0L;
    private int generation = 0;
    private boolean destroyed = false;
    private boolean started = false;
    private boolean userPaused = false;
    private long sleepEndMs = 0L;
    private long lastSkipElapsedMs = 0L;

    private static final long HARDWARE_SKIP_DEBOUNCE_MS = 550L;
    private static final long TOUCH_SKIP_DEBOUNCE_MS = 180L;
    private static final long BUFFER_STALL_TIMEOUT_MS = 10_000L;

    private float fadeVolume = 1.0f;
    private final Runnable fadeInTask = new Runnable() {
        @Override
        public void run() {
            if (destroyed || player == null) return;
            float cap = ducked ? 0.22f : 1.0f;
            fadeVolume = Math.min(cap, fadeVolume + 0.14f);
            player.setVolume(fadeVolume);
            if (fadeVolume < cap) {
                mainHandler.postDelayed(this, 30L);
            }
        }
    };

    private final Runnable stallTimeout = () -> {
        if (destroyed || userPaused || pausedByFocus || currentStation == null || currentState != STATE_BUFFERING) return;
        Log.w(TAG, "Buffer stall timeout for " + currentStation.name + " -> failing over");
        if (player != null) {
            try { player.stop(); } catch (Throwable ignored) {}
        }
        scheduleReconnect();
    };

    private final Runnable healingTimeout = () -> {
        if (!selfHealInFlight || userPaused || destroyed || currentStation == null) return;
        generation++;
        selfHealInFlight = false;
        activeUrlIndex = 0;
        startStreamInternal(currentStation);
    };

    private final Runnable reconnectTask = () -> {
        if (destroyed || currentStation == null || userPaused || pausedByFocus) return;
        startStreamInternal(currentStation);
    };

    private final Runnable startupFocusRecoveryTask = () -> {
        if (destroyed || userPaused || !pausedByFocus || currentStation == null) return;
        // If OEM boot mediagroup briefly grabbed focus and no real media app is active now, recover cleanly once
        if (audioManager != null && !audioManager.isMusicActive()) {
            Log.i(TAG, "Auto-recovering from transient OEM startup focus grab");
            pausedByFocus = false;
            startupFocusRecovered = true;
            startForegroundSafe();
            startStreamInternal(currentStation);
        }
    };

    private final Runnable sleepTickTask = new Runnable() {
        @Override
        public void run() {
            if (sleepEndMs <= 0L) return;
            long rem = sleepEndMs - SystemClock.elapsedRealtime();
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

    private final AudioManager.OnAudioFocusChangeListener focusListener = focusChange -> mainHandler.post(() -> {
        if (destroyed) return;
        Log.i(TAG, "AudioFocus change=" + focusChange + " userPaused=" + userPaused);
        if (focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            ducked = true;
            mainHandler.removeCallbacks(fadeInTask);
            if (player != null) player.setVolume(0.22f);
        } else if (focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            hasAudioFocus = false;
            ducked = false;
            if (!userPaused && (currentState == STATE_PLAYING || currentState == STATE_BUFFERING || currentState == STATE_RECONNECTING)) {
                pausedByFocus = true;
                mainHandler.removeCallbacks(stallTimeout);
                mainHandler.removeCallbacks(reconnectTask);
                if (player != null) player.setPlayWhenReady(false);
                setState(STATE_PAUSED, "Fasilə verildi");
            }
        } else if (focusChange == AudioManager.AUDIOFOCUS_LOSS) {
            hasAudioFocus = false;
            ducked = false;
            boolean wasActive = !userPaused && (currentState == STATE_PLAYING
                    || currentState == STATE_BUFFERING || currentState == STATE_RECONNECTING);
            if (wasActive) {
                pausedByFocus = true;
                mainHandler.removeCallbacks(stallTimeout);
                mainHandler.removeCallbacks(reconnectTask);
                if (player != null) {
                    player.setPlayWhenReady(false);
                    player.stop();
                }
                setState(STATE_PAUSED, "Dayandırıldı");
                // Changan C589 OEM mediagroup occasionally fires transient focus grabs during first 8s after boot
                long sincePlay = SystemClock.elapsedRealtime() - lastPlayRequestElapsedMs;
                if (sincePlay < 9000L && !startupFocusRecovered) {
                    mainHandler.removeCallbacks(startupFocusRecoveryTask);
                    mainHandler.postDelayed(startupFocusRecoveryTask, 2400L);
                }
            }
        } else if (focusChange == AudioManager.AUDIOFOCUS_GAIN) {
            hasAudioFocus = true;
            ducked = false;
            mainHandler.removeCallbacks(startupFocusRecoveryTask);
            if (pausedByFocus && !userPaused && currentStation != null) {
                pausedByFocus = false;
                startForegroundSafe();
                startStreamInternal(currentStation);
            } else if (player != null && !userPaused) {
                fadeVolume = 1.0f;
                player.setVolume(1.0f);
            }
        }
    });

    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String act = intent.getAction();
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(act)) {
                pause();
            } else if ("az.c589.radio.ACTION_STOP".equals(act)) {
                shutdownCompletely();
                for (Listener listener : new ArrayList<>(listeners)) listener.onRadioClosed();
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
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        try { createNotificationChannel(); } catch (Throwable ignored) {}
        try { initMediaSession(); } catch (RuntimeException e) { Log.e(TAG, "Session failed", e); }
        try { registerNetworkMonitor(); } catch (Throwable ignored) {}
        try {
            IntentFilter f = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
            f.addAction("az.c589.radio.ACTION_STOP");
            registerReceiver(noisyReceiver, f);
        } catch (Throwable ignored) {}
    }

    private boolean requestAudioFocusSafe() {
        if (audioManager == null) return true;
        if (hasAudioFocus) return true;
        try {
            int res;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (focusRequest == null) {
                    android.media.AudioAttributes attrs = new android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build();
                    focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                            .setAudioAttributes(attrs)
                            .setOnAudioFocusChangeListener(focusListener, mainHandler)
                            .setAcceptsDelayedFocusGain(false)
                            .build();
                }
                res = audioManager.requestAudioFocus(focusRequest);
            } else {
                res = audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            }
            hasAudioFocus = (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
            return hasAudioFocus;
        } catch (Throwable t) {
            Log.w(TAG, "requestAudioFocus error: " + t.getMessage());
            return true;
        }
    }

    private void abandonAudioFocusSafe() {
        hasAudioFocus = false;
        ducked = false;
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest);
            } else {
                audioManager.abandonAudioFocus(focusListener);
            }
        } catch (Throwable ignored) {}
    }

    private void initPlayer() {
        DefaultHttpDataSource.Factory strictHttp = new DefaultHttpDataSource.Factory()
                .setUserAgent(USER_AGENT)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(8_000)
                .setReadTimeoutMs(11_000);
        strictSourceFactory = new DefaultMediaSourceFactory(strictHttp);

        // Public-radio-only TLS-tolerant fallback used strictly AFTER verified TLS fails
        // (e.g. regional broadcaster expired Let's Encrypt cert like stream.itv.az on Android 9).
        tolerantAudioSourceFactory = new DefaultMediaSourceFactory(new TolerantPublicRadioDataSourceFactory());

        // Fast 1.0s startup + generous 45s tunnel buffer
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(6_000, 45_000, 1_000, 2_000)
                .build();

        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this)
                .setEnableAudioFloatOutput(false);

        AudioAttributes audioAttrs = new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build();

        player = new ExoPlayer.Builder(this, renderers)
                .setMediaSourceFactory(strictSourceFactory)
                .setLoadControl(loadControl)
                .setAudioAttributes(audioAttrs, false) // Managed explicitly via CarAudioFocus-aware focusListener
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build();

        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (destroyed || userPaused || pausedByFocus) return;
                if (playbackState == Player.STATE_BUFFERING) {
                    setState(STATE_BUFFERING, activeUrlIndex > 0 ? "Ehtiyat yayım qoşulur..." : "Qoşulur...");
                    armStallWatchdog();
                } else if (playbackState == Player.STATE_READY) {
                    mainHandler.removeCallbacks(stallTimeout);
                    reconnectAttempts = 0;
                    ensureAudioEffectsAttached();
                    if (player.isPlaying()) {
                        triggerSmoothFadeIn();
                        setState(STATE_PLAYING, "Canlı yayım");
                    } else if (!player.getPlayWhenReady()) {
                        setState(STATE_PAUSED, "Dayandırıldı");
                    }
                } else if (playbackState == Player.STATE_ENDED) {
                    mainHandler.removeCallbacks(stallTimeout);
                    scheduleReconnect();
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                if (destroyed || userPaused || pausedByFocus) return;
                if (isPlaying) {
                    mainHandler.removeCallbacks(stallTimeout);
                    String playingUrl = getActiveStreamUrl();
                    if (currentStation != null && playingUrl != null && !playingUrl.equals(currentStation.url)
                            && !playingUrl.equals(repo.getHealedUrl(currentStation.id))) {
                        repo.saveHealedUrl(currentStation.id, playingUrl);
                    }
                    if (currentState != STATE_PLAYING) triggerSmoothFadeIn();
                    reconnectAttempts = 0;
                    ensureAudioEffectsAttached();
                    setState(STATE_PLAYING, "Canlı yayım");
                } else if (player.getPlaybackState() == Player.STATE_READY && !player.getPlayWhenReady()) {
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
                mainHandler.removeCallbacks(stallTimeout);
                Log.w(TAG, "Player error " + error.getErrorCodeName() + " on " + getActiveStreamUrl());
                if (isTlsCertificateError(error) && !useTolerantTlsForCurrentUrl) {
                    // Seamless public-radio TLS fallback (fixes expired station certs like stream.itv.az / Android 9 CAs)
                    useTolerantTlsForCurrentUrl = true;
                    Log.i(TAG, "Public audio stream TLS fallback activated for "
                            + (currentStation != null ? currentStation.name : "station"));
                    mainHandler.post(() -> {
                        if (!destroyed && !userPaused && !pausedByFocus && currentStation != null) {
                            startStreamInternal(currentStation);
                        }
                    });
                    return;
                }
                scheduleReconnect();
            }
        });
    }

    private static boolean isTlsCertificateError(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof CertificateException
                    || cause instanceof CertPathValidatorException
                    || cause instanceof SSLPeerUnverifiedException
                    || cause instanceof SSLHandshakeException) {
                return true;
            }
        }
        return false;
    }

    private void armStallWatchdog() {
        mainHandler.removeCallbacks(stallTimeout);
        mainHandler.postDelayed(stallTimeout, BUFFER_STALL_TIMEOUT_MS);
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
        float cap = ducked ? 0.22f : 1.0f;
        fadeVolume = Math.min(cap, 0.14f);
        player.setVolume(fadeVolume);
        mainHandler.postDelayed(fadeInTask, 30L);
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
        try { equalizer = new Equalizer(0, sessionId); } catch (Throwable ignored) { equalizer = null; }
        try { bassBoost = new BassBoost(0, sessionId); } catch (Throwable ignored) { bassBoost = null; }
        try { loudnessEnhancer = new LoudnessEnhancer(sessionId); } catch (Throwable ignored) { loudnessEnhancer = null; }
        applyEqFromPrefs();
    }

    public short[] getActiveBandGains() {
        int preset = Math.max(0, Math.min(EQ_PRESET_GAINS.length - 1, repo.getEqPreset()));
        if (preset == PRESET_CUSTOM) {
            return repo.getCustomEqBands();
        }
        return EQ_PRESET_GAINS[preset].clone();
    }

    private final Runnable updateEq = this::applyEqFromPrefs;
    public void queueEqUpdate() {
        mainHandler.removeCallbacks(updateEq);
        mainHandler.postDelayed(updateEq, 45L);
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
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    mainHandler.post(() -> retryOnline(false));
                }
                @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        mainHandler.post(() -> retryOnline(true));
                    }
                }
            };
            connectivityManager.registerDefaultNetworkCallback(networkCallback);
        } catch (Throwable ignored) {}
    }

    private void retryOnline(boolean validated) {
        if (destroyed || userPaused || pausedByFocus || currentStation == null) return;
        if (currentState != STATE_RECONNECTING && currentState != STATE_ERROR) return;
        if (currentState != STATE_ERROR && !waitingForNetwork && !validated) return;
        if (lastNetworkRetry != 0 && SystemClock.elapsedRealtime() - lastNetworkRetry < 5000L) return;
        lastNetworkRetry = SystemClock.elapsedRealtime();
        Log.i(TAG, "Network returned -> resuming stream");
        resumeFromPrimary();
    }

    private void resumeFromPrimary() {
        generation++;
        selfHealInFlight = selfHealAttempted = false;
        useTolerantTlsForCurrentUrl = false;
        failedUrlsForCurrent.clear();
        activeCandidateUrls = currentStation.getCandidateUrls(repo.getHealedUrl(currentStation.id));
        activeUrlIndex = reconnectAttempts = 0;
        startStreamInternal(currentStation);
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
        if (destroyed || currentStation == null || userPaused || pausedByFocus || selfHealInFlight) return;
        mainHandler.removeCallbacks(stallTimeout);
        mainHandler.removeCallbacks(reconnectTask);
        if (connectivityManager != null && connectivityManager.getActiveNetwork() == null) {
            waitingForNetwork = true;
            setState(STATE_RECONNECTING, "İnternet gözlənilir...");
            mainHandler.postDelayed(reconnectTask, 12_000L);
            return;
        }
        waitingForNetwork = false;
        String activeUrl = getActiveStreamUrl();
        reconnectAttempts++;

        // Layer 1: Quick failover to verified backup URL
        if (reconnectAttempts >= 2 && activeUrlIndex + 1 < activeCandidateUrls.size()) {
            if (activeUrl != null) failedUrlsForCurrent.add(activeUrl);
            activeUrlIndex++;
            useTolerantTlsForCurrentUrl = false;
            reconnectAttempts = 0;
            setState(STATE_RECONNECTING, "Ehtiyat yayım yoxlanır...");
            mainHandler.postDelayed(reconnectTask, 250L);
            return;
        }

        // Layer 2: Multi-source live self-healer (GitHub OTA -> Official Site -> Radio-Browser)
        if (reconnectAttempts >= 2 && !selfHealAttempted) {
            if (activeUrl != null) failedUrlsForCurrent.add(activeUrl);
            selfHealAttempted = true;
            selfHealInFlight = true;
            mainHandler.removeCallbacks(healingTimeout);
            mainHandler.postDelayed(healingTimeout, 13_500L);
            final int request = generation;
            final RadioStation targetStation = currentStation;
            final Set<String> triedSnap = new LinkedHashSet<>(failedUrlsForCurrent);
            setState(STATE_RECONNECTING, "Yeni yayım axtarılır...");
            StreamSelfHealer.resolveReplacementAsync(this, targetStation, triedSnap, foundUrl -> mainHandler.post(() -> {
                if (destroyed || generation != request) return;
                mainHandler.removeCallbacks(healingTimeout);
                selfHealInFlight = false;
                if (userPaused || pausedByFocus || currentStation == null || !currentStation.id.equals(targetStation.id)) return;
                if (foundUrl != null && foundUrl.startsWith("http")) {
                    activeCandidateUrls = new ArrayList<>();
                    activeCandidateUrls.addAll(targetStation.getCandidateUrls(foundUrl));
                    activeUrlIndex = 0;
                    useTolerantTlsForCurrentUrl = false;
                    reconnectAttempts = 0;
                    setState(STATE_BUFFERING, "Yeni yayım tapıldı...");
                    startStreamInternal(targetStation);
                } else {
                    activeUrlIndex = 0;
                    useTolerantTlsForCurrentUrl = false;
                    startStreamInternal(targetStation);
                }
            }));
            return;
        }

        if (reconnectAttempts >= 12) {
            setState(STATE_ERROR, "Bağlantı kəsildi — yenidən toxunun");
            return;
        }
        long delayMs = reconnectAttempts <= 2 ? 1000L : (reconnectAttempts <= 6 ? 2400L : 4500L);
        setState(STATE_RECONNECTING, "Yenidən qoşulur...");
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
        if (currentStation != null && station.id.equals(currentStation.id) && station.url.equals(currentStation.url)
                && !userPaused && !pausedByFocus
                && (currentState == STATE_PLAYING || currentState == STATE_BUFFERING)) {
            return;
        }
        generation++;
        currentState = STATE_IDLE;
        this.currentStation = station;
        this.activeCandidateUrls = station.getCandidateUrls(repo.getHealedUrl(station.id));
        this.activeUrlIndex = 0;
        this.useTolerantTlsForCurrentUrl = false;
        this.failedUrlsForCurrent.clear();
        this.selfHealAttempted = false;
        this.selfHealInFlight = false;
        this.userPaused = false;
        this.pausedByFocus = false;
        this.startupFocusRecovered = false;
        this.lastPlayRequestElapsedMs = SystemClock.elapsedRealtime();
        this.reconnectAttempts = 0;
        this.liveTrack = "";
        mainHandler.removeCallbacks(startupFocusRecoveryTask);
        repo.markPlayed(station.id);
        startForegroundSafe();
        startStreamInternal(station);
    }

    private void startStreamInternal(RadioStation station) {
        mainHandler.removeCallbacks(reconnectTask);
        mainHandler.removeCallbacks(fadeInTask);
        mainHandler.removeCallbacks(stallTimeout);
        String streamUrl = getActiveStreamUrl();
        if (streamUrl == null || streamUrl.isEmpty()) {
            scheduleReconnect();
            return;
        }
        requestAudioFocusSafe();
        setState(STATE_BUFFERING, activeUrlIndex > 0 ? "Ehtiyat yayım qoşulur..." : "Qoşulur...");
        armStallWatchdog();
        try {
            if (player == null) initPlayer();
            player.stop();
            player.clearMediaItems();
            MediaItem.Builder mb = new MediaItem.Builder().setUri(streamUrl);
            if ((streamUrl.equals(station.url) && "HLS".equalsIgnoreCase(station.format))
                    || streamUrl.toLowerCase(Locale.ROOT).contains(".m3u8")) {
                mb.setMimeType(MimeTypes.APPLICATION_M3U8);
            }
            MediaItem item = mb.build();
            DefaultMediaSourceFactory factory = useTolerantTlsForCurrentUrl
                    ? tolerantAudioSourceFactory : strictSourceFactory;
            MediaSource mediaSource = factory.createMediaSource(item);
            player.setMediaSource(mediaSource);
            player.setVolume(ducked ? 0.22f : 0.14f);
            player.setPlayWhenReady(true);
            player.prepare();
        } catch (Throwable e) {
            Log.w(TAG, "startStreamInternal error: " + e.getMessage());
            scheduleReconnect();
        }
    }

    public void togglePlayPause() {
        if (currentStation == null) {
            RadioStation last = repo.getLastStation();
            if (last != null) resume();
            return;
        }
        if (currentState == STATE_PLAYING || currentState == STATE_BUFFERING || currentState == STATE_RECONNECTING) {
            pause();
        } else {
            resume();
        }
    }

    public void resume() {
        if (destroyed) return;
        if (currentStation == null) {
            RadioStation last = repo.getLastStation();
            if (last != null) playStation(last, "TR".equals(last.country) ? repo.getTrStations() : repo.getAzStations());
            return;
        }
        if (!userPaused && !pausedByFocus && (currentState == STATE_PLAYING || currentState == STATE_BUFFERING
                || currentState == STATE_RECONNECTING)) {
            return;
        }
        userPaused = false;
        pausedByFocus = false;
        startupFocusRecovered = false;
        lastPlayRequestElapsedMs = SystemClock.elapsedRealtime();
        mainHandler.removeCallbacks(startupFocusRecoveryTask);
        startForegroundSafe();
        resumeFromPrimary();
    }

    public void pause() {
        generation++;
        selfHealInFlight = false;
        mainHandler.removeCallbacks(stallTimeout);
        mainHandler.removeCallbacks(reconnectTask);
        mainHandler.removeCallbacks(fadeInTask);
        mainHandler.removeCallbacks(healingTimeout);
        mainHandler.removeCallbacks(startupFocusRecoveryTask);
        userPaused = true;
        pausedByFocus = false;
        if (player != null) {
            player.setPlayWhenReady(false);
            player.stop();
        }
        abandonAudioFocusSafe();
        setState(STATE_PAUSED, "Dayandırıldı");
        stopForeground(false);
        started = false;
        stopSelf();
    }

    /** Full clean shutdown triggered by the red Power button or voice command. */
    public void shutdownCompletely() {
        generation++;
        selfHealInFlight = false;
        userPaused = true;
        pausedByFocus = false;
        sleepEndMs = 0L;
        mainHandler.removeCallbacksAndMessages(null);
        try {
            if (player != null) {
                player.setPlayWhenReady(false);
                player.stop();
                player.clearMediaItems();
            }
        } catch (Throwable ignored) {}
        abandonAudioFocusSafe();
        releaseAudioEffects();
        try {
            if (mediaSession != null) mediaSession.setActive(false);
        } catch (Throwable ignored) {}
        try { stopForeground(true); } catch (Throwable ignored) {}
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID);
        } catch (Throwable ignored) {}
        started = false;
        stopSelf();
    }

    public void playNext() { playNext(false); }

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

    public void playPrevious() { playPrevious(false); }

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
        sleepEndMs = SystemClock.elapsedRealtime() + minutes * 60_000L;
        notifySleepTick(minutes * 60_000L);
        mainHandler.postDelayed(sleepTickTask, 1000L);
    }

    public long getSleepRemainingMs() {
        return sleepEndMs > 0L ? Math.max(0L, sleepEndMs - SystemClock.elapsedRealtime()) : 0L;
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
        Log.i(TAG, "state=" + st + " attempt=" + reconnectAttempts + " msg=" + msg);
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
            String sub = (currentState == STATE_PLAYING && liveTrack != null && !liveTrack.isEmpty())
                    ? liveTrack : (currentStation.freq + " · " + currentStation.category);
            MediaMetadataCompat.Builder mb = new MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentStation.name)
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, sub)
                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, "Changan Radio");
            Bitmap art = StationLogoLoader.getCached(currentStation.logoAsset);
            if (art != null && !art.isRecycled()) {
                mb.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art);
            }
            mediaSession.setMetadata(mb.build());
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Changan Radio yayımı", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification() {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent contentPi = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String title = currentStation != null ? currentStation.name : "Changan Radio";
        String sub = (currentState == STATE_PLAYING && liveTrack != null && !liveTrack.isEmpty()) ? liveTrack : statusText;
        boolean playing = currentState == STATE_PLAYING || currentState == STATE_BUFFERING || currentState == STATE_RECONNECTING;
        Bitmap art = currentStation != null ? StationLogoLoader.getCached(currentStation.logoAsset) : null;

        NotificationCompat.Builder nb = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(sub)
                .setContentIntent(contentPi)
                .setOngoing(playing)
                .setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .addAction(android.R.drawable.ic_media_previous, "Əvvəlki", actionPi(ACTION_PREV, 1))
                .addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        playing ? "Dayandır" : "Oynat", actionPi(ACTION_TOGGLE, 2))
                .addAction(android.R.drawable.ic_media_next, "Növbəti", actionPi(ACTION_NEXT, 3));
        if (mediaSession != null) {
            nb.setStyle(new androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(mediaSession.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2));
        }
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

    private void promoteImmediately() {
        Notification initial = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Changan Radio")
                .setContentText(statusText)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .build();
        startForeground(NOTIF_ID, initial);
    }

    private void startForegroundSafe() {
        try {
            promoteImmediately();
            if (!started) {
                startService(new Intent(this, RadioPlaybackService.class));
                started = true;
            }
            startForeground(NOTIF_ID, buildNotification());
        } catch (RuntimeException e) {
            Log.e(TAG, "Foreground failed", e);
        }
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
            String act = intent.getAction();
            if (Intent.ACTION_MEDIA_BUTTON.equals(act)) {
                promoteImmediately();
                started = true;
                if (mediaSession != null) MediaButtonReceiver.handleIntent(mediaSession, intent);
                mainHandler.postDelayed(() -> {
                    if (destroyed || !started) return;
                    if (currentState == STATE_IDLE || currentState == STATE_PAUSED || currentState == STATE_ERROR) {
                        if (stopSelfResult(startId)) {
                            started = false;
                            stopForeground(true);
                        }
                    } else {
                        updateNotification();
                    }
                }, 1500L);
            }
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
        if (currentState != STATE_PLAYING && currentState != STATE_BUFFERING && currentState != STATE_RECONNECTING) {
            stopSelf();
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        generation++;
        mainHandler.removeCallbacksAndMessages(null);
        abandonAudioFocusSafe();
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

    /**
     * Scoped public-radio-only TLS-tolerant HttpDataSource used ONLY as a fallback
     * after strict HTTPS fails with a broadcaster certificate expiry / Android 9 legacy CA gap.
     */
    private static final class TolerantPublicRadioDataSourceFactory implements DataSource.Factory {
        private static final SSLSocketFactory TOLERANT_SSL_FACTORY = createTolerantSslFactory();

        private static SSLSocketFactory createTolerantSslFactory() {
            try {
                TrustManager[] tm = new TrustManager[]{
                        new X509TrustManager() {
                            @Override public void checkClientTrusted(X509Certificate[] c, String a) {}
                            @Override public void checkServerTrusted(X509Certificate[] c, String a) {}
                            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                        }
                };
                SSLContext sc = SSLContext.getInstance("TLS");
                sc.init(null, tm, new SecureRandom());
                return sc.getSocketFactory();
            } catch (Throwable ignored) {
                return null;
            }
        }

        @NonNull
        @Override
        public DataSource createDataSource() {
            return new TolerantPublicRadioDataSource(TOLERANT_SSL_FACTORY);
        }
    }

    private static final class TolerantPublicRadioDataSource extends BaseDataSource {
        private final SSLSocketFactory sslFactory;
        private HttpURLConnection connection;
        private InputStream inputStream;
        private Uri uri;
        private boolean opened;
        private long bytesRemaining;

        TolerantPublicRadioDataSource(SSLSocketFactory sslFactory) {
            super(true);
            this.sslFactory = sslFactory;
        }

        @Override
        public long open(@NonNull DataSpec dataSpec) throws IOException {
            this.uri = dataSpec.uri;
            transferInitializing(dataSpec);
            URL url = new URL(dataSpec.uri.toString());
            int redirects = 0;
            while (true) {
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                if (conn instanceof HttpsURLConnection && sslFactory != null) {
                    HttpsURLConnection https = (HttpsURLConnection) conn;
                    https.setSSLSocketFactory(sslFactory);
                    https.setHostnameVerifier((hostname, session) -> true);
                }
                conn.setConnectTimeout(8_000);
                conn.setReadTimeout(11_000);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", USER_AGENT);
                conn.setRequestProperty("Icy-MetaData", "1");
                if (dataSpec.position > 0) {
                    conn.setRequestProperty("Range", "bytes=" + dataSpec.position + "-");
                }
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    if (loc == null || ++redirects > 6) {
                        throw new HttpDataSource.HttpDataSourceException("Too many redirects", dataSpec,
                                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                                HttpDataSource.HttpDataSourceException.TYPE_OPEN);
                    }
                    url = new URL(url, loc);
                    this.uri = Uri.parse(url.toString());
                    continue;
                }
                if (code < 200 || code >= 300) {
                    Map<String, List<String>> hdrs = conn.getHeaderFields();
                    conn.disconnect();
                    throw new HttpDataSource.InvalidResponseCodeException(code, null, null,
                            hdrs != null ? hdrs : Collections.emptyMap(), dataSpec, new byte[0]);
                }
                connection = conn;
                inputStream = conn.getInputStream();
                long len = conn.getContentLengthLong();
                bytesRemaining = len >= 0 ? len : C.LENGTH_UNSET;
                opened = true;
                transferStarted(dataSpec);
                return bytesRemaining;
            }
        }

        @Override
        public int read(@NonNull byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (bytesRemaining == 0) return C.RESULT_END_OF_INPUT;
            int toRead = bytesRemaining == C.LENGTH_UNSET ? length : (int) Math.min(length, bytesRemaining);
            int read = inputStream.read(buffer, offset, toRead);
            if (read == -1) return C.RESULT_END_OF_INPUT;
            if (bytesRemaining != C.LENGTH_UNSET) bytesRemaining -= read;
            bytesTransferred(read);
            return read;
        }

        @Override
        public Uri getUri() { return uri; }

        @NonNull
        @Override
        public Map<String, List<String>> getResponseHeaders() {
            return connection != null && connection.getHeaderFields() != null
                    ? connection.getHeaderFields() : Collections.emptyMap();
        }

        @Override
        public void close() {
            try { if (inputStream != null) inputStream.close(); } catch (Throwable ignored) {}
            try { if (connection != null) connection.disconnect(); } catch (Throwable ignored) {}
            inputStream = null;
            connection = null;
            if (opened) {
                opened = false;
                transferEnded();
            }
        }
    }
}

package az.c589.radio;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.IBinder;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.ContextThemeWrapper;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.SimpleItemAnimator;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import az.c589.radio.data.RadioRepository;
import az.c589.radio.data.StationCatalogUpdater;
import az.c589.radio.model.RadioStation;
import az.c589.radio.model.StationGroup;
import az.c589.radio.player.RadioPlaybackService;
import az.c589.radio.ui.AudioSpectrumView;
import az.c589.radio.ui.StationAdapter;
import az.c589.radio.ui.StationLogoLoader;
import az.c589.radio.ui.ThemePalette;
import az.c589.radio.ui.UiUtil;

public final class MainActivity extends AppCompatActivity implements RadioPlaybackService.Listener {

    private static final int TAB_AZ = 0;
    private static final int TAB_TR = 1;
    private static final int TAB_FAV = 2;
    private static final int TAB_GROUPS = 3;

    private RadioRepository repo;
    private ThemePalette palette;
    private RadioPlaybackService service;
    private boolean bound = false;

    private int activeTab = TAB_AZ;
    private String activeCategory = "Hamısı";
    private boolean showRecentsInFavTab = false;
    private String activeGroupId = null;
    private String searchQuery = "";
    private boolean fullPlayerVisible = false;
    private boolean autoStartAttempted = false;

    // Root & main cockpit views
    private FrameLayout rootFrame;
    private LinearLayout mainContainer;
    private TextView brandTitle;
    private ImageView btnEq, btnTimer, btnTheme, btnAdd, btnSettings, btnPower;
    private LinearLayout searchWrap;
    private ImageView searchIcon;
    private EditText searchInput;
    private ImageView searchClear;
    private LinearLayout tabBar;
    private final LinearLayout[] tabItems = new LinearLayout[4];
    private final ImageView[] tabIcons = new ImageView[4];
    private final TextView[] tabLabels = new TextView[4];
    private HorizontalScrollView chipScroll;
    private LinearLayout chipRow;
    private RecyclerView recyclerView;
    private TextView emptyView;
    private StationAdapter adapter;

    // Floating Now-Playing Dock
    private LinearLayout playerDock;
    private FrameLayout dockLogoWrap;
    private ImageView dockLogoImg;
    private TextView dockMono;
    private AudioSpectrumView dockSpectrum;
    private TextView dockTitle;
    private TextView dockSub;
    private TextView dockSleepBadge;
    private ImageView dockFav, dockPrev, dockPlay, dockNext, dockExpand;

    // Full-Screen Driving Mode Overlay
    private LinearLayout fullOverlay;
    private TextView fullModeLbl;
    private FrameLayout fullArtWrap;
    private ImageView fullArtImg;
    private TextView fullArtMono;
    private TextView fullFreqPill;
    private TextView fullTitle;
    private TextView fullTrack;
    private TextView fullSleepPill;
    private AudioSpectrumView fullSpectrum;
    private ImageView fullPrev, fullPlay, fullNext;
    private ImageView fullVolLow, fullVolHigh;
    private SeekBar fullVolSeek;
    private LinearLayout fullFavPill, fullGroupPill, fullEqPill, fullTimerPill;
    private ImageView fullFavIcon, fullGroupIcon, fullEqIcon, fullTimerIcon;
    private TextView fullFavText, fullGroupText, fullEqText, fullTimerText;
    private ImageView fullCloseBtn, fullPowerBtn;

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((RadioPlaybackService.LocalBinder) binder).getService();
            bound = true;
            service.addListener(MainActivity.this);
            if (!autoStartAttempted) {
                autoStartAttempted = true;
                if (service.getCurrentStation() == null && repo.isAutoPlayOnStart()) {
                    RadioStation last = repo.getLastStation();
                    if (last != null) {
                        service.playStation(last, getQueueForStation(last));
                    }
                }
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            bound = false;
            service = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ChanganRadioApp.applyCarDpi(this);
        super.onCreate(savedInstanceState);
        repo = RadioRepository.get(this);
        palette = ThemePalette.of(repo.getThemeMode());

        buildUi();
        applyTheme();
        refreshList();

        Intent svcIntent = new Intent(this, RadioPlaybackService.class);
        try {
            startService(svcIntent);
        } catch (Throwable ignored) {}
        bindService(svcIntent, conn, Context.BIND_AUTO_CREATE);

        // Silent background OTA catalog check (max once per 24h)
        StationCatalogUpdater.syncIfStaleAsync(this, (updated, msg) -> {
            if (updated) {
                rebuildChips();
                refreshList();
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (bound && service != null) {
            service.removeListener(this);
            unbindService(conn);
            bound = false;
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (fullPlayerVisible) {
            setFullPlayerVisible(false);
            return;
        }
        if (!searchQuery.isEmpty()) {
            searchInput.setText("");
            return;
        }
        super.onBackPressed();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (service != null) {
            boolean isRepeat = (event != null && event.getRepeatCount() > 0);
            switch (keyCode) {
                case KeyEvent.KEYCODE_MEDIA_NEXT:
                case 1015: // Changan C589 OEM_KEYCODE_MEDIA_NEXT
                    if (!isRepeat) service.playNext(true);
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                case 1014: // Changan C589 OEM_KEYCODE_MEDIA_PREVIOUS
                    if (!isRepeat) service.playPrevious(true);
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                case KeyEvent.KEYCODE_HEADSETHOOK:
                    if (!isRepeat) service.togglePlayPause();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PLAY:
                    if (!isRepeat) service.resume();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PAUSE:
                case KeyEvent.KEYCODE_MEDIA_STOP:
                    if (!isRepeat) service.pause();
                    return true;
                case KeyEvent.KEYCODE_VOLUME_MUTE:
                    if (!isRepeat) {
                        boolean m = service.toggleMute();
                        updateMuteUi();
                        Toast.makeText(this, m ? "Səs söndürüldü" : "Səs aktivləşdirildi", Toast.LENGTH_SHORT).show();
                    }
                    return true;
                case KeyEvent.KEYCODE_VOLUME_UP:
                case KeyEvent.KEYCODE_VOLUME_DOWN:
                    if (fullPlayerVisible && fullVolSeek != null) {
                        fullVolSeek.postDelayed(() -> {
                            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                            if (am != null) fullVolSeek.setProgress(am.getStreamVolume(AudioManager.STREAM_MUSIC));
                        }, 60L);
                    }
                    break;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    private void buildUi() {
        rootFrame = new FrameLayout(this);
        setContentView(rootFrame);

        mainContainer = new LinearLayout(this);
        mainContainer.setOrientation(LinearLayout.VERTICAL);
        // Changan C589 mAppBounds already stops above the 136px OEM HVAC bar — keep a sleek 12dp gap!
        mainContainer.setPadding(UiUtil.dp(this, 18), UiUtil.dp(this, 14), UiUtil.dp(this, 18), UiUtil.dp(this, 12));
        rootFrame.addView(mainContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 1. CLEAN LUXURY HEADER BAR (No unnecessary subtitle clutter!)
        LinearLayout headerBar = new LinearLayout(this);
        headerBar.setOrientation(LinearLayout.HORIZONTAL);
        headerBar.setGravity(Gravity.CENTER_VERTICAL);
        headerBar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiUtil.dp(this, 52)));

        ImageView logoBadge = new ImageView(this);
        logoBadge.setImageResource(R.mipmap.ic_launcher);
        logoBadge.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams lbp = new LinearLayout.LayoutParams(UiUtil.dp(this, 42), UiUtil.dp(this, 42));
        lbp.setMarginEnd(UiUtil.dp(this, 12));
        headerBar.addView(logoBadge, lbp);

        brandTitle = new TextView(this);
        brandTitle.setText("Changan radio");
        brandTitle.setTextSize(22f);
        brandTitle.setTypeface(Typeface.DEFAULT_BOLD);
        brandTitle.setLetterSpacing(-0.01f);
        brandTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        headerBar.addView(brandTitle);

        // 6 symmetrical vector icon buttons (Equalizer, Timer, Theme, Add, Settings, Red Power Exit)
        btnEq = makeHeaderIconBtn();
        btnTimer = makeHeaderIconBtn();
        btnTheme = makeHeaderIconBtn();
        btnAdd = makeHeaderIconBtn();
        btnSettings = makeHeaderIconBtn();
        btnPower = makeHeaderIconBtn();

        btnEq.setOnClickListener(v -> showEqDialog());
        btnTimer.setOnClickListener(v -> showSleepTimerDialog());
        btnTheme.setOnClickListener(v -> cycleTheme());
        btnAdd.setOnClickListener(v -> showAddStationDialog());
        btnSettings.setOnClickListener(v -> showSettingsDialog());
        btnPower.setOnClickListener(v -> exitApplicationCompletely());

        headerBar.addView(btnEq);
        headerBar.addView(btnTimer);
        headerBar.addView(btnTheme);
        headerBar.addView(btnAdd);
        headerBar.addView(btnSettings);
        headerBar.addView(btnPower);
        mainContainer.addView(headerBar);

        // 2. SLEEK GLASS SEARCH PILL
        searchWrap = new LinearLayout(this);
        searchWrap.setOrientation(LinearLayout.HORIZONTAL);
        searchWrap.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams swp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiUtil.dp(this, 46));
        swp.topMargin = UiUtil.dp(this, 12);
        searchWrap.setLayoutParams(swp);
        searchWrap.setPadding(UiUtil.dp(this, 16), 0, UiUtil.dp(this, 10), 0);

        searchIcon = new ImageView(this);
        searchIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        searchIcon.setLayoutParams(new LinearLayout.LayoutParams(UiUtil.dp(this, 20), UiUtil.dp(this, 20)));
        searchWrap.addView(searchIcon);

        searchInput = new EditText(this);
        searchInput.setBackground(null);
        searchInput.setHint("Stansiya, tezlik və ya janr axtar...");
        searchInput.setTextSize(14.5f);
        searchInput.setSingleLine(true);
        searchInput.setPadding(UiUtil.dp(this, 12), 0, UiUtil.dp(this, 8), 0);
        searchInput.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                searchQuery = s != null ? s.toString().trim() : "";
                searchClear.setVisibility(searchQuery.isEmpty() ? View.GONE : View.VISIBLE);
                refreshList();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        searchWrap.addView(searchInput);

        searchClear = new ImageView(this);
        searchClear.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int cp = UiUtil.dp(this, 8);
        searchClear.setPadding(cp, cp, cp, cp);
        searchClear.setVisibility(View.GONE);
        searchClear.setLayoutParams(new LinearLayout.LayoutParams(UiUtil.dp(this, 34), UiUtil.dp(this, 34)));
        searchClear.setOnClickListener(v -> searchInput.setText(""));
        searchWrap.addView(searchClear);
        mainContainer.addView(searchWrap);

        // 3. SYMMETRICAL 4-TAB SEGMENTED NAVIGATION (Crisp vector icons, NO count clutter!)
        tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tbp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiUtil.dp(this, 50));
        tbp.topMargin = UiUtil.dp(this, 12);
        tabBar.setLayoutParams(tbp);
        tabBar.setPadding(UiUtil.dp(this, 5), UiUtil.dp(this, 5), UiUtil.dp(this, 5), UiUtil.dp(this, 5));

        String[] names = {"Azərbaycan", "Türkiyə", "Sevimlilər", "Qruplar"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) lp.setMarginStart(UiUtil.dp(this, 5));
            item.setLayoutParams(lp);
            item.setOnClickListener(v -> selectTab(idx));
            UiUtil.attachPressScale(item, 0.96f);

            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int iconW = (i == TAB_AZ || i == TAB_TR) ? UiUtil.dp(this, 20) : UiUtil.dp(this, 18);
            int iconH = (i == TAB_AZ || i == TAB_TR) ? UiUtil.dp(this, 14) : UiUtil.dp(this, 18);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(iconW, iconH);
            ilp.setMarginEnd(UiUtil.dp(this, 7));
            iv.setLayoutParams(ilp);
            item.addView(iv);

            TextView tv = new TextView(this);
            tv.setText(names[i]);
            tv.setTextSize(14f);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setMaxLines(1);
            item.addView(tv);

            tabItems[i] = item;
            tabIcons[i] = iv;
            tabLabels[i] = tv;
            tabBar.addView(item);
        }
        mainContainer.addView(tabBar);

        // 4. MINIMAL CATEGORY / GROUP PILLS
        chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams csp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        csp.topMargin = UiUtil.dp(this, 12);
        chipScroll.setLayoutParams(csp);

        chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipScroll.addView(chipRow);
        mainContainer.addView(chipScroll);

        // 5. SYMMETRICAL 2-COLUMN STATION GRID
        FrameLayout listHost = new FrameLayout(this);
        LinearLayout.LayoutParams lhp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        lhp.topMargin = UiUtil.dp(this, 8);
        listHost.setLayoutParams(lhp);

        recyclerView = new RecyclerView(this);
        recyclerView.setLayoutManager(new GridLayoutManager(this, 2));
        recyclerView.setHasFixedSize(true);
        recyclerView.setItemViewCacheSize(24);
        RecyclerView.ItemAnimator ia = recyclerView.getItemAnimator();
        if (ia instanceof SimpleItemAnimator) {
            ((SimpleItemAnimator) ia).setSupportsChangeAnimations(false);
        }
        recyclerView.setClipToPadding(false);
        int negPad = UiUtil.dp(this, 0);
        recyclerView.setPadding(negPad, 0, negPad, UiUtil.dp(this, 8));
        adapter = new StationAdapter(repo, palette, new StationAdapter.Callbacks() {
            @Override
            public void onStationClick(RadioStation station) {
                if (service != null) {
                    service.playStation(station, adapter.getItems());
                }
            }

            @Override
            public void onFavoriteToggle(RadioStation station) {
                boolean added = repo.toggleFavorite(station.id);
                Toast.makeText(MainActivity.this,
                        added ? "Sevimlilərə əlavə edildi" : "Sevimlilərdən çıxarıldı",
                        Toast.LENGTH_SHORT).show();
                refreshList();
                updateDockFavorite();
            }

            @Override
            public void onStationMenu(RadioStation station) {
                showStationOptionsDialog(station);
            }
        });
        recyclerView.setAdapter(adapter);
        listHost.addView(recyclerView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = new TextView(this);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setTextSize(15f);
        emptyView.setVisibility(View.GONE);
        listHost.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mainContainer.addView(listHost);

        // 6. FLOATING GLASS NOW-PLAYING CONSOLE
        buildPlayerDock();
        mainContainer.addView(playerDock);

        // 7. FULL-SCREEN DRIVING MODE OVERLAY
        buildFullPlayerOverlay();
        rootFrame.addView(fullOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private ImageView makeHeaderIconBtn() {
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int p = UiUtil.dp(this, 10);
        iv.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(UiUtil.dp(this, 42), UiUtil.dp(this, 42));
        lp.setMarginStart(UiUtil.dp(this, 8));
        iv.setLayoutParams(lp);
        UiUtil.attachPressScale(iv, 0.90f);
        return iv;
    }

    private void buildPlayerDock() {
        playerDock = new LinearLayout(this);
        playerDock.setOrientation(LinearLayout.HORIZONTAL);
        playerDock.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams pdp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiUtil.dp(this, 90));
        pdp.topMargin = UiUtil.dp(this, 8);
        playerDock.setLayoutParams(pdp);
        playerDock.setPadding(UiUtil.dp(this, 14), UiUtil.dp(this, 12), UiUtil.dp(this, 14), UiUtil.dp(this, 12));

        // Real Station Logo in Dock
        dockLogoWrap = new FrameLayout(this);
        LinearLayout.LayoutParams dtp = new LinearLayout.LayoutParams(UiUtil.dp(this, 60), UiUtil.dp(this, 60));
        dtp.setMarginEnd(UiUtil.dp(this, 14));
        dockLogoWrap.setLayoutParams(dtp);
        UiUtil.clipRounded(dockLogoWrap, 14f);

        dockLogoImg = new ImageView(this);
        dockLogoImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        dockLogoWrap.addView(dockLogoImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        dockMono = new TextView(this);
        dockMono.setGravity(Gravity.CENTER);
        dockMono.setTextColor(0xFFFFFFFF);
        dockMono.setTextSize(17f);
        dockMono.setTypeface(Typeface.DEFAULT_BOLD);
        dockMono.setText("FM");
        dockLogoWrap.addView(dockMono, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dockLogoWrap.setOnClickListener(v -> setFullPlayerVisible(true));
        playerDock.addView(dockLogoWrap);

        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER_VERTICAL);
        center.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        attachSwipeControls(center, false, () -> setFullPlayerVisible(true));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        dockTitle = new TextView(this);
        dockTitle.setText("Changan radio");
        dockTitle.setTextSize(16.5f);
        dockTitle.setTypeface(Typeface.DEFAULT_BOLD);
        dockTitle.setMaxLines(1);
        dockTitle.setEllipsize(TextUtils.TruncateAt.END);
        dockTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topRow.addView(dockTitle);

        dockSleepBadge = new TextView(this);
        dockSleepBadge.setTextSize(11f);
        dockSleepBadge.setTypeface(Typeface.DEFAULT_BOLD);
        dockSleepBadge.setPadding(UiUtil.dp(this, 8), UiUtil.dp(this, 2), UiUtil.dp(this, 8), UiUtil.dp(this, 2));
        dockSleepBadge.setVisibility(View.GONE);
        topRow.addView(dockSleepBadge);
        center.addView(topRow);

        dockSub = new TextView(this);
        dockSub.setText("Stansiya seçin");
        dockSub.setTextSize(12.5f);
        dockSub.setMaxLines(1);
        dockSub.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        dockSub.setMarqueeRepeatLimit(-1);
        dockSub.setSelected(true);
        center.addView(dockSub);

        dockSpectrum = new AudioSpectrumView(this);
        dockSpectrum.setBarCount(16);
        LinearLayout.LayoutParams dsp = new LinearLayout.LayoutParams(UiUtil.dp(this, 140), UiUtil.dp(this, 15));
        dsp.topMargin = UiUtil.dp(this, 5);
        dockSpectrum.setLayoutParams(dsp);
        center.addView(dockSpectrum);
        playerDock.addView(center);

        dockFav = makeDockIconBtn(40, 40, 10);
        dockPrev = makeDockIconBtn(44, 44, 11);
        dockPlay = makeDockIconBtn(56, 56, 15);
        dockNext = makeDockIconBtn(44, 44, 11);
        dockExpand = makeDockIconBtn(40, 40, 10);

        dockFav.setOnClickListener(v -> {
            if (service != null && service.getCurrentStation() != null) {
                repo.toggleFavorite(service.getCurrentStation().id);
                refreshList();
                updateDockFavorite();
            }
        });
        dockPrev.setOnClickListener(v -> { if (service != null) service.playPrevious(); });
        dockPlay.setOnClickListener(v -> { if (service != null) service.togglePlayPause(); });
        dockNext.setOnClickListener(v -> { if (service != null) service.playNext(); });
        dockExpand.setOnClickListener(v -> setFullPlayerVisible(true));

        playerDock.addView(dockFav);
        playerDock.addView(dockPrev);
        playerDock.addView(dockPlay);
        playerDock.addView(dockNext);
        playerDock.addView(dockExpand);
    }

    private ImageView makeDockIconBtn(int wDp, int hDp, int padDp) {
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int p = UiUtil.dp(this, padDp);
        iv.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(UiUtil.dp(this, wDp), UiUtil.dp(this, hDp));
        lp.setMarginStart(UiUtil.dp(this, 8));
        iv.setLayoutParams(lp);
        UiUtil.attachPressScale(iv, 0.90f);
        return iv;
    }

    private void buildFullPlayerOverlay() {
        fullOverlay = new LinearLayout(this);
        fullOverlay.setOrientation(LinearLayout.VERTICAL);
        fullOverlay.setGravity(Gravity.CENTER_HORIZONTAL);
        fullOverlay.setPadding(UiUtil.dp(this, 28), UiUtil.dp(this, 22), UiUtil.dp(this, 28), UiUtil.dp(this, 24));
        fullOverlay.setVisibility(View.GONE);
        fullOverlay.setClickable(true);
        attachSwipeControls(fullOverlay, true, null);

        // Top bar inside Driving Mode
        LinearLayout fTop = new LinearLayout(this);
        fTop.setOrientation(LinearLayout.HORIZONTAL);
        fTop.setGravity(Gravity.CENTER_VERTICAL);
        fTop.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiUtil.dp(this, 48)));

        fullModeLbl = new TextView(this);
        fullModeLbl.setText("Sürüş rejimi");
        fullModeLbl.setTextSize(16f);
        fullModeLbl.setTypeface(Typeface.DEFAULT_BOLD);
        fullModeLbl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        fTop.addView(fullModeLbl);

        fullSleepPill = new TextView(this);
        fullSleepPill.setTextSize(12f);
        fullSleepPill.setTypeface(Typeface.DEFAULT_BOLD);
        fullSleepPill.setPadding(UiUtil.dp(this, 10), UiUtil.dp(this, 4), UiUtil.dp(this, 10), UiUtil.dp(this, 4));
        fullSleepPill.setVisibility(View.GONE);
        fTop.addView(fullSleepPill);

        fullCloseBtn = new ImageView(this);
        fullCloseBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int cp = UiUtil.dp(this, 10);
        fullCloseBtn.setPadding(cp, cp, cp, cp);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(UiUtil.dp(this, 44), UiUtil.dp(this, 44));
        clp.setMarginStart(UiUtil.dp(this, 10));
        fullCloseBtn.setLayoutParams(clp);
        UiUtil.attachPressScale(fullCloseBtn, 0.90f);
        fullCloseBtn.setOnClickListener(v -> setFullPlayerVisible(false));
        fTop.addView(fullCloseBtn);

        fullPowerBtn = new ImageView(this);
        fullPowerBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        fullPowerBtn.setPadding(cp, cp, cp, cp);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(UiUtil.dp(this, 44), UiUtil.dp(this, 44));
        plp.setMarginStart(UiUtil.dp(this, 10));
        fullPowerBtn.setLayoutParams(plp);
        UiUtil.attachPressScale(fullPowerBtn, 0.90f);
        fullPowerBtn.setOnClickListener(v -> exitApplicationCompletely());
        fTop.addView(fullPowerBtn);
        fullOverlay.addView(fTop);

        // Large rounded official Station Logo Artwork
        fullArtWrap = new FrameLayout(this);
        LinearLayout.LayoutParams fap = new LinearLayout.LayoutParams(UiUtil.dp(this, 220), UiUtil.dp(this, 220));
        fap.topMargin = UiUtil.dp(this, 30);
        fullArtWrap.setLayoutParams(fap);
        UiUtil.clipRounded(fullArtWrap, 34f);

        fullArtImg = new ImageView(this);
        fullArtImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        fullArtWrap.addView(fullArtImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        fullArtMono = new TextView(this);
        fullArtMono.setGravity(Gravity.CENTER);
        fullArtMono.setTextColor(0xFFFFFFFF);
        fullArtMono.setTextSize(56f);
        fullArtMono.setTypeface(Typeface.DEFAULT_BOLD);
        fullArtMono.setVisibility(View.GONE);
        fullArtWrap.addView(fullArtMono, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        fullOverlay.addView(fullArtWrap);

        fullFreqPill = new TextView(this);
        fullFreqPill.setTextSize(13.5f);
        fullFreqPill.setTypeface(Typeface.DEFAULT_BOLD);
        fullFreqPill.setPadding(UiUtil.dp(this, 16), UiUtil.dp(this, 6), UiUtil.dp(this, 16), UiUtil.dp(this, 6));
        LinearLayout.LayoutParams ffp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ffp.topMargin = UiUtil.dp(this, 22);
        fullFreqPill.setLayoutParams(ffp);
        fullOverlay.addView(fullFreqPill);

        fullTitle = new TextView(this);
        fullTitle.setTextSize(28f);
        fullTitle.setTypeface(Typeface.DEFAULT_BOLD);
        fullTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ftp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ftp.topMargin = UiUtil.dp(this, 14);
        fullTitle.setLayoutParams(ftp);
        fullOverlay.addView(fullTitle);

        fullTrack = new TextView(this);
        fullTrack.setTextSize(15.5f);
        fullTrack.setGravity(Gravity.CENTER);
        fullTrack.setMaxLines(2);
        LinearLayout.LayoutParams ftrp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ftrp.topMargin = UiUtil.dp(this, 6);
        fullTrack.setLayoutParams(ftrp);
        fullTrack.setOnClickListener(v -> showSongHistoryDialog());
        fullOverlay.addView(fullTrack);

        // Symmetrical 26-bar visualizer
        fullSpectrum = new AudioSpectrumView(this);
        fullSpectrum.setBarCount(26);
        LinearLayout.LayoutParams fsp = new LinearLayout.LayoutParams(UiUtil.dp(this, 440), UiUtil.dp(this, 52));
        fsp.topMargin = UiUtil.dp(this, 26);
        fullSpectrum.setLayoutParams(fsp);
        fullOverlay.addView(fullSpectrum);

        // Ergonomic circular car transport controls
        LinearLayout ctrlRow = new LinearLayout(this);
        ctrlRow.setOrientation(LinearLayout.HORIZONTAL);
        ctrlRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams crp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        crp.topMargin = UiUtil.dp(this, 28);
        ctrlRow.setLayoutParams(crp);

        fullPrev = makeDockIconBtn(78, 78, 22);
        fullPlay = makeDockIconBtn(104, 104, 28);
        fullNext = makeDockIconBtn(78, 78, 22);
        ((LinearLayout.LayoutParams) fullPrev.getLayoutParams()).setMarginStart(0);
        ((LinearLayout.LayoutParams) fullPlay.getLayoutParams()).setMarginStart(UiUtil.dp(this, 30));
        ((LinearLayout.LayoutParams) fullNext.getLayoutParams()).setMarginStart(UiUtil.dp(this, 30));

        fullPrev.setOnClickListener(v -> { if (service != null) service.playPrevious(); });
        fullPlay.setOnClickListener(v -> { if (service != null) service.togglePlayPause(); });
        fullNext.setOnClickListener(v -> { if (service != null) service.playNext(); });

        ctrlRow.addView(fullPrev);
        ctrlRow.addView(fullPlay);
        ctrlRow.addView(fullNext);
        fullOverlay.addView(ctrlRow);

        // Volume row with crisp vector speaker icons
        LinearLayout volRow = new LinearLayout(this);
        volRow.setOrientation(LinearLayout.HORIZONTAL);
        volRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams vrp = new LinearLayout.LayoutParams(UiUtil.dp(this, 480), ViewGroup.LayoutParams.WRAP_CONTENT);
        vrp.topMargin = UiUtil.dp(this, 28);
        volRow.setLayoutParams(vrp);

        fullVolLow = new ImageView(this);
        int vp = UiUtil.dp(this, 6);
        fullVolLow.setPadding(vp, vp, vp, vp);
        fullVolLow.setLayoutParams(new LinearLayout.LayoutParams(UiUtil.dp(this, 36), UiUtil.dp(this, 36)));
        UiUtil.attachPressScale(fullVolLow, 0.88f);
        fullVolLow.setOnClickListener(v -> {
            if (service != null) {
                boolean muted = service.toggleMute();
                updateMuteUi();
                Toast.makeText(this, muted ? "Səs söndürüldü" : "Səs aktivləşdirildi", Toast.LENGTH_SHORT).show();
            }
        });
        volRow.addView(fullVolLow);

        fullVolSeek = new SeekBar(this);
        tintSeekBar(fullVolSeek, palette.accent);
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        int maxVol = am != null ? am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) : 15;
        int curVol = am != null ? am.getStreamVolume(AudioManager.STREAM_MUSIC) : 10;
        fullVolSeek.setMax(maxVol);
        fullVolSeek.setProgress(curVol);
        LinearLayout.LayoutParams vsp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        vsp.setMarginStart(UiUtil.dp(this, 10));
        vsp.setMarginEnd(UiUtil.dp(this, 10));
        fullVolSeek.setLayoutParams(vsp);
        fullVolSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && am != null) {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0);
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        volRow.addView(fullVolSeek);

        fullVolHigh = new ImageView(this);
        fullVolHigh.setLayoutParams(new LinearLayout.LayoutParams(UiUtil.dp(this, 24), UiUtil.dp(this, 24)));
        volRow.addView(fullVolHigh);
        fullOverlay.addView(volRow);

        // 4 Symmetrical bottom action pills with crisp vector icons
        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        actRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams arp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arp.topMargin = UiUtil.dp(this, 28);
        actRow.setLayoutParams(arp);

        fullFavPill = makeFullActionPill("Sevimli");
        fullFavIcon = (ImageView) fullFavPill.getChildAt(0);
        fullFavText = (TextView) fullFavPill.getChildAt(1);

        fullGroupPill = makeFullActionPill("Qrup");
        fullGroupIcon = (ImageView) fullGroupPill.getChildAt(0);
        fullGroupText = (TextView) fullGroupPill.getChildAt(1);

        fullEqPill = makeFullActionPill("Ekvalayzer");
        fullEqIcon = (ImageView) fullEqPill.getChildAt(0);
        fullEqText = (TextView) fullEqPill.getChildAt(1);

        fullTimerPill = makeFullActionPill("Taymer");
        fullTimerIcon = (ImageView) fullTimerPill.getChildAt(0);
        fullTimerText = (TextView) fullTimerPill.getChildAt(1);

        fullFavPill.setOnClickListener(v -> {
            if (service != null && service.getCurrentStation() != null) {
                repo.toggleFavorite(service.getCurrentStation().id);
                refreshList();
                updateDockFavorite();
            }
        });
        fullGroupPill.setOnClickListener(v -> {
            if (service != null && service.getCurrentStation() != null) {
                showAssignGroupsDialog(service.getCurrentStation());
            }
        });
        fullEqPill.setOnClickListener(v -> showEqDialog());
        fullTimerPill.setOnClickListener(v -> showSleepTimerDialog());

        actRow.addView(fullFavPill);
        actRow.addView(fullGroupPill);
        actRow.addView(fullEqPill);
        actRow.addView(fullTimerPill);
        fullOverlay.addView(actRow);
    }

    private LinearLayout makeFullActionPill(String text) {
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(UiUtil.dp(this, 16), UiUtil.dp(this, 12), UiUtil.dp(this, 18), UiUtil.dp(this, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(UiUtil.dp(this, 6), 0, UiUtil.dp(this, 6), 0);
        pill.setLayoutParams(lp);

        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(UiUtil.dp(this, 18), UiUtil.dp(this, 18));
        ilp.setMarginEnd(UiUtil.dp(this, 7));
        iv.setLayoutParams(ilp);
        pill.addView(iv);

        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(13.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        pill.addView(tv);
        UiUtil.attachPressScale(pill, 0.94f);
        return pill;
    }

    @SuppressLint("ClickableViewAccessibility")
    private void attachSwipeControls(View target, boolean allowSwipeDownClose, Runnable onTap) {
        final int minSwipePx = UiUtil.dp(this, 64);
        final GestureDetector gd = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                if (onTap != null) {
                    onTap.run();
                    return true;
                }
                return false;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (e1 == null || e2 == null) return false;
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                if (Math.abs(dx) > Math.abs(dy) * 1.3f && Math.abs(dx) > minSwipePx) {
                    if (service != null) {
                        if (dx < 0) service.playNext();
                        else service.playPrevious();
                    }
                    return true;
                }
                if (allowSwipeDownClose && dy > minSwipePx * 1.6f && Math.abs(dy) > Math.abs(dx) * 1.4f) {
                    setFullPlayerVisible(false);
                    return true;
                }
                return false;
            }
        });
        target.setOnTouchListener((v, ev) -> gd.onTouchEvent(ev));
    }

    private void setFullPlayerVisible(boolean show) {
        if (fullPlayerVisible == show && (show ? fullOverlay.getVisibility() == View.VISIBLE : fullOverlay.getVisibility() == View.GONE)) {
            return;
        }
        fullPlayerVisible = show;
        fullOverlay.animate().cancel();
        if (show) {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null) fullVolSeek.setProgress(am.getStreamVolume(AudioManager.STREAM_MUSIC));
            if (service != null) {
                onStateChanged(service.getCurrentStation(), service.getCurrentState(),
                        service.getLiveTrack(), service.getStatusText());
            }
            updateMuteUi();
            fullOverlay.setVisibility(View.VISIBLE);
            fullOverlay.setAlpha(0f);
            fullOverlay.setTranslationY(UiUtil.dp(this, 48));
            fullOverlay.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(250L)
                    .setInterpolator(new DecelerateInterpolator(1.8f))
                    .withEndAction(null)
                    .start();
        } else {
            fullOverlay.animate()
                    .alpha(0f)
                    .translationY(UiUtil.dp(this, 48))
                    .setDuration(190L)
                    .setInterpolator(new DecelerateInterpolator(1.4f))
                    .withEndAction(() -> {
                        if (!fullPlayerVisible) {
                            fullOverlay.setVisibility(View.GONE);
                            fullOverlay.setTranslationY(0f);
                            fullOverlay.setAlpha(1f);
                        }
                    })
                    .start();
        }
    }

    private void selectTab(int tab) {
        activeTab = tab;
        activeCategory = "Hamısı";
        if (tab == TAB_GROUPS) {
            List<StationGroup> gs = repo.getGroups();
            if (!gs.isEmpty() && (activeGroupId == null || findGroup(activeGroupId) == null)) {
                activeGroupId = gs.get(0).id;
            }
        }
        updateTabStyles();
        rebuildChips();
        refreshList();
        recyclerView.scrollToPosition(0);
    }

    private StationGroup findGroup(String id) {
        for (StationGroup g : repo.getGroups()) if (g.id.equals(id)) return g;
        return null;
    }

    private LinearLayout makeChip(String label, int iconRes, boolean selected, boolean outlineAccent) {
        LinearLayout chip = new LinearLayout(this);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(UiUtil.dp(this, 15), UiUtil.dp(this, 8), UiUtil.dp(this, 15), UiUtil.dp(this, 8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(UiUtil.dp(this, 8));
        chip.setLayoutParams(lp);

        int fg = selected ? 0xFFFFFFFF : (outlineAccent ? palette.accent : palette.textSecondary);
        if (outlineAccent) {
            chip.setBackground(UiUtil.rippleRounded(this, palette.bgSurface, palette.accentGlow, 20f, palette.accent, 1.1f));
        } else {
            chip.setBackground(UiUtil.rippleRounded(this,
                    selected ? palette.bgChipSelected : palette.bgChip,
                    palette.accentGlow, 20f, selected ? 0 : palette.borderSubtle, selected ? 0f : 0.8f));
        }

        if (iconRes != 0) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(UiUtil.dp(this, 15), UiUtil.dp(this, 15));
            ilp.setMarginEnd(UiUtil.dp(this, 6));
            iv.setLayoutParams(ilp);
            UiUtil.setTintedIcon(iv, iconRes, fg);
            chip.addView(iv);
        }

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(fg);
        chip.addView(tv);
        return chip;
    }

    private void rebuildChips() {
        chipRow.removeAllViews();
        if (activeTab == TAB_AZ || activeTab == TAB_TR) {
            chipScroll.setVisibility(View.VISIBLE);
            String country = (activeTab == TAB_AZ) ? "AZ" : "TR";
            for (String cat : repo.getCategoriesForCountry(country)) {
                boolean sel = cat.equals(activeCategory);
                LinearLayout chip = makeChip(cat, 0, sel, false);
                chip.setOnClickListener(v -> {
                    activeCategory = cat;
                    rebuildChips();
                    refreshList();
                    recyclerView.scrollToPosition(0);
                });
                chipRow.addView(chip);
            }
        } else if (activeTab == TAB_FAV) {
            chipScroll.setVisibility(View.VISIBLE);
            LinearLayout favChip = makeChip("Sevimlilər", R.drawable.ic_star_filled, !showRecentsInFavTab, false);
            favChip.setOnClickListener(v -> {
                showRecentsInFavTab = false;
                rebuildChips();
                refreshList();
            });
            chipRow.addView(favChip);

            LinearLayout recChip = makeChip("Son dinlənilənlər", R.drawable.ic_history, showRecentsInFavTab, false);
            recChip.setOnClickListener(v -> {
                showRecentsInFavTab = true;
                rebuildChips();
                refreshList();
            });
            chipRow.addView(recChip);

            LinearLayout songsChip = makeChip("Son mahnılar", R.drawable.ic_music_note, false, true);
            songsChip.setOnClickListener(v -> showSongHistoryDialog());
            chipRow.addView(songsChip);
        } else if (activeTab == TAB_GROUPS) {
            chipScroll.setVisibility(View.VISIBLE);
            for (StationGroup g : repo.getGroups()) {
                boolean sel = g.id.equals(activeGroupId);
                LinearLayout chip = makeChip(g.name, R.drawable.ic_folder, sel, false);
                chip.setOnClickListener(v -> {
                    activeGroupId = g.id;
                    rebuildChips();
                    refreshList();
                });
                chip.setOnLongClickListener(v -> {
                    confirmDeleteGroup(g);
                    return true;
                });
                chipRow.addView(chip);
            }
            LinearLayout addG = makeChip("Yeni qrup", R.drawable.ic_add, false, true);
            addG.setOnClickListener(v -> showCreateGroupDialog(null));
            chipRow.addView(addG);
        } else {
            chipScroll.setVisibility(View.GONE);
        }
    }

    private void refreshList() {
        List<RadioStation> source;
        if (!searchQuery.isEmpty()) {
            source = repo.getAllStations();
        } else if (activeTab == TAB_AZ) {
            source = repo.getAzStations();
        } else if (activeTab == TAB_TR) {
            source = repo.getTrStations();
        } else if (activeTab == TAB_FAV) {
            source = showRecentsInFavTab ? repo.getRecents() : repo.getFavorites();
        } else {
            source = repo.getStationsInGroup(findGroup(activeGroupId));
        }

        List<RadioStation> filtered = new ArrayList<>();
        String q = searchQuery.toLowerCase(Locale.ROOT);
        for (RadioStation s : source) {
            if (searchQuery.isEmpty() && (activeTab == TAB_AZ || activeTab == TAB_TR) && !"Hamısı".equals(activeCategory)) {
                if (!activeCategory.equals(s.category)) continue;
            }
            if (!q.isEmpty()) {
                String hay = (s.name + " " + s.freq + " " + s.category + " " + s.country).toLowerCase(Locale.ROOT);
                if (!hay.contains(q)) continue;
            }
            filtered.add(s);
        }

        adapter.setItems(filtered);
        if (filtered.isEmpty()) {
            emptyView.setVisibility(View.VISIBLE);
            if (activeTab == TAB_FAV) {
                emptyView.setText(showRecentsInFavTab
                        ? "Hələ dinlənilmiş stansiya yoxdur."
                        : "Hələ sevimli stansiya yoxdur.");
            } else if (activeTab == TAB_GROUPS) {
                emptyView.setText("Bu qrupda stansiya yoxdur.");
            } else {
                emptyView.setText("Axtarışa uyğun radio tapılmadı.");
            }
        } else {
            emptyView.setVisibility(View.GONE);
        }
    }

    private List<RadioStation> getQueueForStation(RadioStation s) {
        return "TR".equals(s.country) ? repo.getTrStations() : repo.getAzStations();
    }

    private void cycleTheme() {
        int next = (repo.getThemeMode() + 1) % 3;
        repo.setThemeMode(next);
        palette = ThemePalette.of(next);
        applyTheme();
        Toast.makeText(this, palette.label, Toast.LENGTH_SHORT).show();
    }

    private void applyTheme() {
        Window w = getWindow();
        w.setStatusBarColor(palette.bgRoot);
        w.setNavigationBarColor(palette.bgRoot);
        View decor = w.getDecorView();
        int sysFlags = decor.getSystemUiVisibility();
        if (palette.isLight) sysFlags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        else sysFlags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        decor.setSystemUiVisibility(sysFlags);
        if (repo.isKeepScreenOn()) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        rootFrame.setBackgroundColor(palette.bgRoot);
        brandTitle.setTextColor(palette.textPrimary);

        // Header vector buttons
        int themeIconRes = repo.getThemeMode() == RadioRepository.THEME_AMOLED ? R.drawable.ic_theme_amoled
                : (repo.getThemeMode() == RadioRepository.THEME_DARK ? R.drawable.ic_theme_dark : R.drawable.ic_theme_light);
        styleHeaderIcon(btnEq, R.drawable.ic_equalizer, repo.isEqEnabled());
        styleHeaderIcon(btnTimer, R.drawable.ic_timer, service != null && service.getSleepRemainingMs() > 0L);
        styleHeaderIcon(btnTheme, themeIconRes, false);
        styleHeaderIcon(btnAdd, R.drawable.ic_add, false);
        styleHeaderIcon(btnSettings, R.drawable.ic_settings, false);
        btnPower.setBackground(UiUtil.rippleGradientPill(this, 0xFFEF4444, 0xFFB91C1C, 0x55FFFFFF, 14f));
        UiUtil.setTintedIcon(btnPower, R.drawable.ic_power, 0xFFFFFFFF);

        // Search pill
        searchWrap.setBackground(UiUtil.roundedBg(this, palette.bgSurface, 23f, palette.borderSubtle, 1f));
        searchWrap.setElevation(palette.isLight ? UiUtil.dp(this, 2f) : 0f);
        UiUtil.setTintedIcon(searchIcon, R.drawable.ic_search, palette.textMuted);
        UiUtil.setTintedIcon(searchClear, R.drawable.ic_close, palette.textSecondary);
        searchInput.setTextColor(palette.textPrimary);
        searchInput.setHintTextColor(palette.textMuted);

        // Segmented tabs & chips
        tabBar.setBackground(UiUtil.roundedBg(this, palette.bgSurface, 16f, palette.borderSubtle, 0.9f));
        tabBar.setElevation(palette.isLight ? UiUtil.dp(this, 2f) : 0f);
        updateTabStyles();
        rebuildChips();

        emptyView.setTextColor(palette.textSecondary);
        adapter.setPalette(palette);

        // Player Dock styling
        RadioStation cur = service != null ? service.getCurrentStation() : repo.getLastStation();
        int curAccent = cur != null ? cur.accentColor() : palette.accent;
        playerDock.setBackground(UiUtil.dockAmbientBg(this, palette.bgPlayerDock, curAccent, palette.borderSubtle, palette.isLight));
        playerDock.setElevation(palette.isLight ? UiUtil.dp(this, 6f) : 0f);
        dockTitle.setTextColor(palette.textPrimary);
        dockSub.setTextColor(palette.textSecondary);
        dockSpectrum.setBarColor(palette.accent);

        for (ImageView b : new ImageView[]{dockFav, dockPrev, dockNext, dockExpand}) {
            b.setBackground(UiUtil.rippleRounded(this, palette.bgCard, palette.accentGlow, 22f, palette.borderSubtle, 0.8f));
        }
        UiUtil.setTintedIcon(dockPrev, R.drawable.ic_prev, palette.textPrimary);
        UiUtil.setTintedIcon(dockNext, R.drawable.ic_next, palette.textPrimary);
        UiUtil.setTintedIcon(dockExpand, R.drawable.ic_expand, palette.textSecondary);
        dockPlay.setBackground(UiUtil.rippleGradientPill(this, palette.accent, palette.accentDeep, 0x55FFFFFF, 28f));

        // Full Driving Mode palette
        fullOverlay.setBackground(UiUtil.drivingAmbientBg(palette.bgRoot, curAccent, palette.isLight));
        fullArtWrap.setElevation(palette.isLight ? UiUtil.dp(this, 8f) : 0f);
        fullModeLbl.setTextColor(palette.textSecondary);
        fullTitle.setTextColor(palette.textPrimary);
        fullTrack.setTextColor(palette.textSecondary);
        fullCloseBtn.setBackground(UiUtil.rippleRounded(this, palette.bgCard, palette.accentGlow, 22f, palette.borderSubtle, 1f));
        UiUtil.setTintedIcon(fullCloseBtn, R.drawable.ic_chevron_down, palette.textPrimary);
        fullPowerBtn.setBackground(UiUtil.rippleGradientPill(this, 0xFFEF4444, 0xFFB91C1C, 0x55FFFFFF, 22f));
        UiUtil.setTintedIcon(fullPowerBtn, R.drawable.ic_power, 0xFFFFFFFF);

        for (ImageView b : new ImageView[]{fullPrev, fullNext}) {
            b.setBackground(UiUtil.rippleRounded(this, palette.bgCard, palette.accentGlow, 39f, palette.borderSubtle, 1f));
        }
        UiUtil.setTintedIcon(fullPrev, R.drawable.ic_prev, palette.textPrimary);
        UiUtil.setTintedIcon(fullNext, R.drawable.ic_next, palette.textPrimary);
        fullPlay.setBackground(UiUtil.rippleGradientPill(this, palette.accent, palette.accentDeep, 0x55FFFFFF, 52f));

        updateMuteUi();
        tintSeekBar(fullVolSeek, palette.accent);
        UiUtil.setTintedIcon(fullVolHigh, R.drawable.ic_volume_high, palette.textSecondary);

        for (LinearLayout p : new LinearLayout[]{fullFavPill, fullGroupPill, fullEqPill, fullTimerPill}) {
            p.setBackground(UiUtil.rippleRounded(this, palette.bgCard, palette.accentGlow, 18f, palette.borderSubtle, 0.9f));
        }
        UiUtil.setTintedIcon(fullGroupIcon, R.drawable.ic_folder, palette.textPrimary);
        UiUtil.setTintedIcon(fullEqIcon, R.drawable.ic_equalizer, palette.textPrimary);
        UiUtil.setTintedIcon(fullTimerIcon, R.drawable.ic_timer, palette.textPrimary);
        fullGroupText.setTextColor(palette.textPrimary);
        fullEqText.setTextColor(palette.textPrimary);
        fullTimerText.setTextColor(palette.textPrimary);

        refreshList();
        if (service != null) {
            onStateChanged(service.getCurrentStation(), service.getCurrentState(),
                    service.getLiveTrack(), service.getStatusText());
        } else {
            bindStationPreview(repo.getLastStation(), false, "Hazır");
        }
        updateDockFavorite();
    }

    private void styleHeaderIcon(ImageView iv, int iconRes, boolean active) {
        if (active) {
            iv.setBackground(UiUtil.rippleRounded(this, palette.accent, 0x44FFFFFF, 14f, 0, 0));
            UiUtil.setTintedIcon(iv, iconRes, 0xFFFFFFFF);
        } else {
            iv.setBackground(UiUtil.rippleRounded(this, palette.bgCard, palette.accentGlow, 14f, palette.borderSubtle, 0.9f));
            UiUtil.setTintedIcon(iv, iconRes, palette.textPrimary);
        }
    }

    private void updateTabStyles() {
        for (int i = 0; i < 4; i++) {
            boolean sel = (i == activeTab);
            tabLabels[i].setTextColor(sel ? 0xFFFFFFFF : palette.textSecondary);
            tabItems[i].setBackground(sel
                    ? UiUtil.gradientPill(this, palette.accent, UiUtil.darken(palette.accent, 0.80f), 12f)
                    : null);
            if (i == TAB_AZ) {
                tabIcons[i].setImageDrawable(ContextCompat.getDrawable(this, R.drawable.ic_flag_az));
            } else if (i == TAB_TR) {
                tabIcons[i].setImageDrawable(ContextCompat.getDrawable(this, R.drawable.ic_flag_tr));
            } else if (i == TAB_FAV) {
                UiUtil.setTintedIcon(tabIcons[i], R.drawable.ic_star_filled, sel ? 0xFFFFFFFF : palette.favGold);
            } else {
                UiUtil.setTintedIcon(tabIcons[i], R.drawable.ic_folder, sel ? 0xFFFFFFFF : palette.textSecondary);
            }
        }
    }

    private void updateMuteUi() {
        if (fullVolLow == null) return;
        boolean muted = service != null && service.isMuted();
        UiUtil.setTintedIcon(fullVolLow,
                muted ? R.drawable.ic_volume_mute : R.drawable.ic_volume_low,
                muted ? 0xFFEF4444 : palette.textSecondary);
    }

    private void updateDockFavorite() {
        RadioStation s = service != null ? service.getCurrentStation() : repo.getLastStation();
        boolean fav = s != null && repo.isFavorite(s.id);
        UiUtil.setTintedIcon(dockFav, fav ? R.drawable.ic_star_filled : R.drawable.ic_star_outline,
                fav ? palette.favGold : palette.textSecondary);
        UiUtil.setTintedIcon(fullFavIcon, fav ? R.drawable.ic_star_filled : R.drawable.ic_star_outline,
                fav ? palette.favGold : palette.textPrimary);
        fullFavText.setTextColor(fav ? palette.favGold : palette.textPrimary);
    }

    private void bindStationPreview(RadioStation shown, boolean active, String subText) {
        if (shown == null) return;
        int accent = shown.accentColor();
        Bitmap bmp = StationLogoLoader.load(this, shown.logoAsset);

        if (bmp != null) {
            dockLogoImg.setImageBitmap(bmp);
            dockLogoImg.setVisibility(View.VISIBLE);
            dockMono.setVisibility(View.GONE);
            dockLogoWrap.setBackground(null);

            fullArtImg.setImageBitmap(bmp);
            fullArtImg.setVisibility(View.VISIBLE);
            fullArtMono.setVisibility(View.GONE);
            fullArtWrap.setBackground(null);
        } else {
            dockLogoImg.setVisibility(View.GONE);
            dockMono.setVisibility(View.VISIBLE);
            dockMono.setText(shown.monogram());
            dockLogoWrap.setBackground(UiUtil.gradientTile(this, accent, 14f));

            fullArtImg.setVisibility(View.GONE);
            fullArtMono.setVisibility(View.VISIBLE);
            fullArtMono.setText(shown.monogram());
            fullArtWrap.setBackground(UiUtil.gradientTile(this, accent, 34f));
        }

        playerDock.setBackground(UiUtil.dockAmbientBg(this, palette.bgPlayerDock, accent, palette.borderSubtle, palette.isLight));
        dockTitle.setText(shown.name);
        dockSub.setText(subText);
        dockSpectrum.setBarColor(palette.accent);
        dockSpectrum.setAnimating(active);
        UiUtil.setTintedIcon(dockPlay, active ? R.drawable.ic_pause : R.drawable.ic_play, 0xFFFFFFFF);
        dockPlay.setBackground(UiUtil.rippleGradientPill(this, palette.accent, palette.accentDeep, 0x55FFFFFF, 28f));

        fullOverlay.setBackground(UiUtil.drivingAmbientBg(palette.bgRoot, accent, palette.isLight));
        fullFreqPill.setText(shown.freq + " · " + shown.category);
        fullFreqPill.setTextColor(0xFFFFFFFF);
        fullFreqPill.setBackground(UiUtil.gradientPill(this, palette.accent, palette.accentDeep, 14f));
        fullTitle.setText(shown.name);
        fullTrack.setText(subText);
        fullSpectrum.setBarColor(palette.accent);
        fullSpectrum.setAnimating(active);
        UiUtil.setTintedIcon(fullPlay, active ? R.drawable.ic_pause : R.drawable.ic_play, 0xFFFFFFFF);
        fullPlay.setBackground(UiUtil.rippleGradientPill(this, palette.accent, palette.accentDeep, 0x55FFFFFF, 52f));
        updateMuteUi();
    }

    @Override
    public void onStateChanged(RadioStation station, int state, String liveTrack, String statusText) {
        runOnUiThread(() -> {
            boolean active = (state == RadioPlaybackService.STATE_PLAYING);
            adapter.setPlayingState(station != null ? station.id : null, active);

            RadioStation shown = station != null ? station : repo.getLastStation();
            if (shown != null) {
                String sub = (liveTrack != null && !liveTrack.isEmpty())
                        ? liveTrack
                        : (shown.freq + " · " + statusText);
                bindStationPreview(shown, active, sub);
            }
            updateDockFavorite();
        });
    }

    @Override
    public void onSleepTimerTick(long remainingMs) {
        runOnUiThread(() -> {
            styleHeaderIcon(btnTimer, R.drawable.ic_timer, remainingMs > 0L);
            if (remainingMs <= 0L) {
                dockSleepBadge.setVisibility(View.GONE);
                fullSleepPill.setVisibility(View.GONE);
            } else {
                long totalSec = remainingMs / 1000L;
                String fmt = String.format(Locale.US, "%02d:%02d", totalSec / 60, totalSec % 60);
                dockSleepBadge.setText(fmt);
                dockSleepBadge.setTextColor(0xFFFFFFFF);
                dockSleepBadge.setBackground(UiUtil.roundedBg(this, 0xFFF59E0B, 8f, 0, 0));
                dockSleepBadge.setVisibility(View.VISIBLE);

                fullSleepPill.setText(fmt);
                fullSleepPill.setTextColor(0xFFFFFFFF);
                fullSleepPill.setBackground(UiUtil.roundedBg(this, 0xFFF59E0B, 10f, 0, 0));
                fullSleepPill.setVisibility(View.VISIBLE);
            }
        });
    }

    // ==================== LUXURY COCKPIT DIALOGS ====================

    private void tintSeekBar(SeekBar sb, int color) {
        if (sb == null) return;
        ColorStateList csl = ColorStateList.valueOf(color);
        sb.setProgressTintList(csl);
        sb.setThumbTintList(csl);
        sb.setProgressBackgroundTintList(ColorStateList.valueOf(palette.borderSubtle));
    }

    private void styleSwitch(Switch sw) {
        sw.setTextColor(palette.textPrimary);
        sw.setThumbTintList(ColorStateList.valueOf(palette.accent));
        sw.setTrackTintList(ColorStateList.valueOf(UiUtil.withAlpha(palette.accent, 110)));
    }

    private EditText makeStyledInput(String hint) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setTextSize(15f);
        et.setTextColor(palette.textPrimary);
        et.setHintTextColor(palette.textMuted);
        et.setSingleLine(true);
        et.setPadding(UiUtil.dp(this, 14), UiUtil.dp(this, 12), UiUtil.dp(this, 14), UiUtil.dp(this, 12));
        et.setBackground(UiUtil.roundedBg(this, palette.bgCard, 12f, palette.borderSubtle, 1f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiUtil.dp(this, 10);
        et.setLayoutParams(lp);
        return et;
    }

    private Spinner makeThemedSpinner(String[] items, int selectedIdx) {
        Spinner sp = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
            @Override
            public View getView(int pos, View cv, ViewGroup parent) {
                TextView tv = (TextView) super.getView(pos, cv, parent);
                tv.setTextColor(palette.textPrimary);
                tv.setTextSize(15f);
                tv.setTypeface(Typeface.DEFAULT_BOLD);
                tv.setPadding(UiUtil.dp(MainActivity.this, 14), UiUtil.dp(MainActivity.this, 11),
                        UiUtil.dp(MainActivity.this, 14), UiUtil.dp(MainActivity.this, 11));
                return tv;
            }

            @Override
            public View getDropDownView(int pos, View cv, ViewGroup parent) {
                TextView tv = (TextView) super.getDropDownView(pos, cv, parent);
                tv.setTextColor(palette.textPrimary);
                tv.setBackgroundColor(palette.bgCard);
                tv.setTextSize(15f);
                tv.setPadding(UiUtil.dp(MainActivity.this, 16), UiUtil.dp(MainActivity.this, 13),
                        UiUtil.dp(MainActivity.this, 16), UiUtil.dp(MainActivity.this, 13));
                return tv;
            }
        };
        sp.setAdapter(ad);
        sp.setSelection(Math.max(0, Math.min(items.length - 1, selectedIdx)));
        sp.setBackground(UiUtil.roundedBg(this, palette.bgCard, 12f, palette.borderSubtle, 1f));
        sp.setPopupBackgroundDrawable(UiUtil.roundedBg(this, palette.bgCard, 12f, palette.borderSubtle, 1f));
        return sp;
    }

    private AlertDialog showLuxuryModal(String title, String subtitle, View body,
                                        String primaryText, Runnable onPrimary,
                                        String secondaryText, Runnable onSecondary) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiUtil.roundedBg(this, palette.bgSurface, 24f, palette.borderSubtle, 1.3f));
        card.setPadding(UiUtil.dp(this, 22), UiUtil.dp(this, 20), UiUtil.dp(this, 22), UiUtil.dp(this, 18));

        TextView tView = new TextView(this);
        tView.setText(title);
        tView.setTextSize(20f);
        tView.setTypeface(Typeface.DEFAULT_BOLD);
        tView.setTextColor(palette.textPrimary);
        card.addView(tView);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sView = new TextView(this);
            sView.setText(subtitle);
            sView.setTextSize(13f);
            sView.setTextColor(palette.textSecondary);
            sView.setPadding(0, UiUtil.dp(this, 4), 0, 0);
            card.addView(sView);
        }

        View div = new View(this);
        div.setBackgroundColor(palette.borderSubtle);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, UiUtil.dp(this, 1)));
        dlp.topMargin = UiUtil.dp(this, 14);
        dlp.bottomMargin = UiUtil.dp(this, 14);
        card.addView(div, dlp);

        card.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog dlg = new AlertDialog.Builder(this).setView(card).create();

        if (primaryText != null || secondaryText != null) {
            LinearLayout btnRow = new LinearLayout(this);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setGravity(Gravity.END);
            LinearLayout.LayoutParams brp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            brp.topMargin = UiUtil.dp(this, 18);
            btnRow.setLayoutParams(brp);

            if (secondaryText != null) {
                TextView secBtn = new TextView(this);
                secBtn.setText(secondaryText);
                secBtn.setTextSize(14.5f);
                secBtn.setTypeface(Typeface.DEFAULT_BOLD);
                secBtn.setTextColor(palette.textPrimary);
                secBtn.setGravity(Gravity.CENTER);
                secBtn.setPadding(UiUtil.dp(this, 22), UiUtil.dp(this, 12), UiUtil.dp(this, 22), UiUtil.dp(this, 12));
                secBtn.setBackground(UiUtil.rippleRounded(this, palette.bgCard, palette.accentGlow, 14f, palette.borderSubtle, 1f));
                UiUtil.attachPressScale(secBtn, 0.94f);
                secBtn.setOnClickListener(v -> {
                    dlg.dismiss();
                    if (onSecondary != null) onSecondary.run();
                });
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                slp.setMarginEnd(UiUtil.dp(this, 10));
                btnRow.addView(secBtn, slp);
            }

            if (primaryText != null) {
                TextView priBtn = new TextView(this);
                priBtn.setText(primaryText);
                priBtn.setTextSize(14.5f);
                priBtn.setTypeface(Typeface.DEFAULT_BOLD);
                priBtn.setTextColor(0xFFFFFFFF);
                priBtn.setGravity(Gravity.CENTER);
                priBtn.setPadding(UiUtil.dp(this, 26), UiUtil.dp(this, 12), UiUtil.dp(this, 26), UiUtil.dp(this, 12));
                priBtn.setBackground(UiUtil.rippleGradientPill(this, palette.accent, palette.accentDeep, 0x55FFFFFF, 14f));
                UiUtil.attachPressScale(priBtn, 0.94f);
                priBtn.setOnClickListener(v -> {
                    dlg.dismiss();
                    if (onPrimary != null) onPrimary.run();
                });
                btnRow.addView(priBtn);
            }
            card.addView(btnRow);
        }

        dlg.show();
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(UiUtil.dp(this, 560), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        return dlg;
    }

    private interface IntAction { void onIndex(int idx); }

    private void showLuxuryChoiceList(String title, String subtitle, String[] items, IntAction onSelect) {
        ScrollView sv = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);

        final AlertDialog[] holder = new AlertDialog[1];
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            TextView row = new TextView(this);
            row.setText(items[i]);
            row.setTextSize(15f);
            row.setTypeface(Typeface.DEFAULT_BOLD);
            row.setTextColor(palette.textPrimary);
            row.setPadding(UiUtil.dp(this, 16), UiUtil.dp(this, 14), UiUtil.dp(this, 16), UiUtil.dp(this, 14));
            row.setBackground(UiUtil.rippleRounded(this, palette.bgCard, palette.accentGlow, 14f, palette.borderSubtle, 0.9f));
            UiUtil.attachPressScale(row, 0.97f);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) rlp.topMargin = UiUtil.dp(this, 8);
            row.setLayoutParams(rlp);
            row.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                if (onSelect != null) onSelect.onIndex(idx);
            });
            list.addView(row);
        }
        holder[0] = showLuxuryModal(title, subtitle, sv, null, null, "Bağla", null);
    }

    private void showStationOptionsDialog(RadioStation s) {
        List<String> opts = new ArrayList<>();
        opts.add(repo.isFavorite(s.id) ? "Sevimlilərdən çıxar" : "Sevimlilərə əlavə et");
        opts.add("Qrupa əlavə et və ya çıxar");
        opts.add("İndi dinlə");
        if (s.isCustom) opts.add("Bu stansiyanı sil");

        showLuxuryChoiceList(s.name, s.freq + " · " + s.category, opts.toArray(new String[0]), which -> {
            if (which == 0) {
                repo.toggleFavorite(s.id);
                refreshList();
                updateDockFavorite();
            } else if (which == 1) {
                showAssignGroupsDialog(s);
            } else if (which == 2 && service != null) {
                service.playStation(s, adapter.getItems());
            } else if (which == 3 && s.isCustom) {
                repo.deleteCustomStation(s.id);
                refreshList();
            }
        });
    }

    private void showAssignGroupsDialog(RadioStation s) {
        List<StationGroup> gs = repo.getGroups();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        for (StationGroup g : gs) {
            CheckBox cb = new CheckBox(this);
            cb.setText(g.name);
            cb.setTextSize(15.5f);
            cb.setTextColor(palette.textPrimary);
            cb.setButtonTintList(ColorStateList.valueOf(palette.accent));
            cb.setChecked(g.stationIds.contains(s.id));
            cb.setPadding(UiUtil.dp(this, 8), UiUtil.dp(this, 10), UiUtil.dp(this, 8), UiUtil.dp(this, 10));
            cb.setOnCheckedChangeListener((btn, checked) -> {
                if (checked && !g.stationIds.contains(s.id)) g.stationIds.add(s.id);
                else if (!checked) g.stationIds.remove(s.id);
                repo.saveGroups();
                if (activeTab == TAB_GROUPS) {
                    rebuildChips();
                    refreshList();
                }
            });
            box.addView(cb);
        }

        showLuxuryModal("Qruplara əlavə et", s.name, box,
                "Hazır", () -> { rebuildChips(); refreshList(); },
                "Yeni qrup", () -> showCreateGroupDialog(s));
    }

    private void showCreateGroupDialog(RadioStation autoAdd) {
        EditText input = makeStyledInput("Məsələn: İş yolu, Ailə, Şən mahnılar");
        showLuxuryModal("Yeni qrup", "Stansiyalarınızı toplamaq üçün qrup adı yazın", input,
                "Yarat", () -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) return;
                    StationGroup g = repo.createGroup(name, "");
                    if (autoAdd != null) repo.toggleStationInGroup(g.id, autoAdd.id);
                    activeGroupId = g.id;
                    rebuildChips();
                    refreshList();
                },
                "Ləğv et", null);
    }

    private void confirmDeleteGroup(StationGroup g) {
        TextView msg = new TextView(this);
        msg.setText("\"" + g.name + "\" qrupu silinsin? Stansiyalar özləri qalacaq.");
        msg.setTextSize(15f);
        msg.setTextColor(palette.textSecondary);
        showLuxuryModal("Qrupu sil", null, msg,
                "Sil", () -> {
                    repo.deleteGroup(g.id);
                    activeGroupId = repo.getGroups().isEmpty() ? null : repo.getGroups().get(0).id;
                    rebuildChips();
                    refreshList();
                },
                "Ləğv et", null);
    }

    private void showEqDialog() {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        sv.addView(box);

        LinearLayout swWrap = new LinearLayout(this);
        swWrap.setOrientation(LinearLayout.HORIZONTAL);
        swWrap.setGravity(Gravity.CENTER_VERTICAL);
        swWrap.setBackground(UiUtil.roundedBg(this, palette.bgCard, 14f, palette.borderSubtle, 0.9f));
        swWrap.setPadding(UiUtil.dp(this, 14), UiUtil.dp(this, 10), UiUtil.dp(this, 14), UiUtil.dp(this, 10));

        Switch sw = new Switch(this);
        sw.setText("Ekvalayzer və səs gücləndirmə aktiv");
        sw.setTextSize(15f);
        sw.setTypeface(Typeface.DEFAULT_BOLD);
        styleSwitch(sw);
        sw.setChecked(repo.isEqEnabled());
        sw.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sw.setOnCheckedChangeListener((btn, checked) -> {
            repo.setEqEnabled(checked);
            if (service != null) service.applyEqFromPrefs();
            styleHeaderIcon(btnEq, R.drawable.ic_equalizer, checked);
        });
        swWrap.addView(sw);
        box.addView(swWrap);

        TextView pLbl = new TextView(this);
        pLbl.setText("Səs profili");
        pLbl.setTextSize(13.5f);
        pLbl.setTypeface(Typeface.DEFAULT_BOLD);
        pLbl.setTextColor(palette.textSecondary);
        pLbl.setPadding(0, UiUtil.dp(this, 14), 0, UiUtil.dp(this, 6));
        box.addView(pLbl);

        int initPreset = Math.max(0, Math.min(RadioPlaybackService.EQ_PRESET_NAMES.length - 1, repo.getEqPreset()));
        Spinner sp = makeThemedSpinner(RadioPlaybackService.EQ_PRESET_NAMES, initPreset);
        box.addView(sp);

        short[] currentBands = (initPreset == RadioPlaybackService.PRESET_CUSTOM)
                ? repo.getCustomEqBands()
                : RadioPlaybackService.EQ_PRESET_GAINS[initPreset].clone();
        final SeekBar[] bandSeeks = new SeekBar[5];
        final TextView[] bandVals = new TextView[5];
        final boolean[] programmatic = {false};

        TextView bandTitle = new TextView(this);
        bandTitle.setText("5 zolaqlı tezlik tənzimləməsi");
        bandTitle.setTextSize(13.5f);
        bandTitle.setTypeface(Typeface.DEFAULT_BOLD);
        bandTitle.setTextColor(palette.textSecondary);
        bandTitle.setPadding(0, UiUtil.dp(this, 16), 0, UiUtil.dp(this, 6));
        box.addView(bandTitle);

        for (int i = 0; i < 5; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, UiUtil.dp(this, 4), 0, UiUtil.dp(this, 4));

            TextView fLbl = new TextView(this);
            fLbl.setText(RadioPlaybackService.EQ_BAND_LABELS[i]);
            fLbl.setTextSize(13.5f);
            fLbl.setTypeface(Typeface.DEFAULT_BOLD);
            fLbl.setTextColor(palette.textPrimary);
            fLbl.setLayoutParams(new LinearLayout.LayoutParams(UiUtil.dp(this, 64), ViewGroup.LayoutParams.WRAP_CONTENT));
            row.addView(fLbl);

            SeekBar sb = new SeekBar(this);
            sb.setMax(2400);
            sb.setProgress(Math.max(0, Math.min(2400, currentBands[i] + 1200)));
            tintSeekBar(sb, palette.accent);
            sb.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(sb);

            TextView vLbl = new TextView(this);
            vLbl.setText(formatDb(currentBands[i]));
            vLbl.setTextSize(13f);
            vLbl.setTypeface(Typeface.DEFAULT_BOLD);
            vLbl.setTextColor(palette.freqPillText);
            vLbl.setGravity(Gravity.END);
            vLbl.setLayoutParams(new LinearLayout.LayoutParams(UiUtil.dp(this, 62), ViewGroup.LayoutParams.WRAP_CONTENT));
            row.addView(vLbl);

            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                    short mb = (short) (p - 1200);
                    currentBands[idx] = mb;
                    vLbl.setText(formatDb(mb));
                    if (fromUser && !programmatic[0]) {
                        repo.setCustomEqBands(currentBands);
                        if (sp.getSelectedItemPosition() != RadioPlaybackService.PRESET_CUSTOM) {
                            programmatic[0] = true;
                            sp.setSelection(RadioPlaybackService.PRESET_CUSTOM);
                            programmatic[0] = false;
                        }
                        repo.setEqPreset(RadioPlaybackService.PRESET_CUSTOM);
                        if (!sw.isChecked()) sw.setChecked(true);
                        if (service != null) service.applyEqFromPrefs();
                    }
                }
                @Override public void onStartTrackingTouch(SeekBar s) {}
                @Override public void onStopTrackingTouch(SeekBar s) {}
            });

            bandSeeks[i] = sb;
            bandVals[i] = vLbl;
            box.addView(row);
        }

        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (programmatic[0]) return;
                repo.setEqPreset(pos);
                short[] gains = (pos == RadioPlaybackService.PRESET_CUSTOM)
                        ? repo.getCustomEqBands()
                        : RadioPlaybackService.EQ_PRESET_GAINS[pos];
                programmatic[0] = true;
                for (int i = 0; i < 5; i++) {
                    currentBands[i] = gains[i];
                    bandSeeks[i].setProgress(Math.max(0, Math.min(2400, gains[i] + 1200)));
                    bandVals[i].setText(formatDb(gains[i]));
                }
                programmatic[0] = false;
                if (service != null) service.applyEqFromPrefs();
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });

        TextView bLbl = new TextView(this);
        bLbl.setText("Bass gücü: " + (repo.getBassStrength() / 10) + "%");
        bLbl.setTextSize(14f);
        bLbl.setTypeface(Typeface.DEFAULT_BOLD);
        bLbl.setTextColor(palette.textPrimary);
        bLbl.setPadding(0, UiUtil.dp(this, 14), 0, UiUtil.dp(this, 4));
        box.addView(bLbl);

        SeekBar bassSeek = new SeekBar(this);
        bassSeek.setMax(1000);
        bassSeek.setProgress(repo.getBassStrength());
        tintSeekBar(bassSeek, palette.liveGreen);
        bassSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                bLbl.setText("Bass gücü: " + (p / 10) + "%");
                if (fromUser) {
                    repo.setBassStrength(p);
                    if (service != null) service.applyEqFromPrefs();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        box.addView(bassSeek);

        TextView lLbl = new TextView(this);
        lLbl.setText("Səs aydınlığı: " + Math.round(repo.getLoudnessGain() / 6f) + "%");
        lLbl.setTextSize(14f);
        lLbl.setTypeface(Typeface.DEFAULT_BOLD);
        lLbl.setTextColor(palette.textPrimary);
        lLbl.setPadding(0, UiUtil.dp(this, 12), 0, UiUtil.dp(this, 4));
        box.addView(lLbl);

        SeekBar loudSeek = new SeekBar(this);
        loudSeek.setMax(600);
        loudSeek.setProgress(repo.getLoudnessGain());
        tintSeekBar(loudSeek, palette.liveGreen);
        loudSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                lLbl.setText("Səs aydınlığı: " + Math.round(p / 6f) + "%");
                if (fromUser) {
                    repo.setLoudnessGain(p);
                    if (service != null) service.applyEqFromPrefs();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        box.addView(loudSeek);

        showLuxuryModal("Avtomobil ekvalayzeri", "Real vaxt 5 zolaqlı DSP səs tənzimləməsi", sv,
                "Hazır", () -> {
                    if (service != null) service.applyEqFromPrefs();
                    styleHeaderIcon(btnEq, R.drawable.ic_equalizer, repo.isEqEnabled());
                },
                "Sıfırla", () -> {
                    repo.setEqEnabled(true);
                    repo.setEqPreset(1);
                    repo.setBassStrength(250);
                    repo.setLoudnessGain(180);
                    if (service != null) service.applyEqFromPrefs();
                    styleHeaderIcon(btnEq, R.drawable.ic_equalizer, true);
                    Toast.makeText(this, "Avto dinamik səs rejimi bərpa edildi", Toast.LENGTH_SHORT).show();
                });
    }

    private static String formatDb(short millibels) {
        float db = millibels / 100f;
        return String.format(Locale.US, "%+.1f dB", db);
    }

    private void showSongHistoryDialog() {
        List<String> songs = repo.getSongHistory();
        if (songs.isEmpty()) {
            Toast.makeText(this, "Hələ canlı mahnı qeydə alınmayıb", Toast.LENGTH_SHORT).show();
            return;
        }
        showLuxuryChoiceList("Son mahnılar", "Canlı yayımlarda oxunan son treklər",
                songs.toArray(new String[0]), null);
    }

    private void showSleepTimerDialog() {
        String[] labels = {"Söndür", "15 dəqiqə", "30 dəqiqə", "45 dəqiqə", "60 dəqiqə", "90 dəqiqə"};
        int[] mins = {0, 15, 30, 45, 60, 90};
        showLuxuryChoiceList("Yuxu taymeri", "Seçilmiş müddətdən sonra yayım avtomatik dayanacaq", labels, which -> {
            if (service != null) service.setSleepTimerMinutes(mins[which]);
            Toast.makeText(this,
                    mins[which] == 0 ? "Taymer söndürüldü" : ("Radio " + mins[which] + " dəqiqə sonra dayanacaq"),
                    Toast.LENGTH_SHORT).show();
        });
    }

    private void showAddStationDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        EditText etName = makeStyledInput("Stansiyanın adı");
        box.addView(etName);

        EditText etFreq = makeStyledInput("Tezlik (məs: 102.5 FM)");
        box.addView(etFreq);

        EditText etUrl = makeStyledInput("Yayım ünvanı (https://...)");
        box.addView(etUrl);

        Spinner spCountry = makeThemedSpinner(new String[]{"Azərbaycan", "Türkiyə"}, 0);
        box.addView(spCountry);

        showLuxuryModal("Öz stansiyanı əlavə et", "Canlı MP3, AAC və ya HLS ünvanı daxil edin", box,
                "Əlavə et", () -> {
                    String name = etName.getText().toString().trim();
                    String url = etUrl.getText().toString().trim();
                    if (name.isEmpty() || !url.startsWith("http")) {
                        Toast.makeText(this, "Ad və düzgün ünvan daxil edin", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String c = spCountry.getSelectedItemPosition() == 0 ? "AZ" : "TR";
                    RadioStation added = repo.addCustomStation(name, c, etFreq.getText().toString(), "Pop və hit", url);
                    refreshList();
                    if (service != null) service.playStation(added, adapter.getItems());
                },
                "Ləğv et", null);
    }

    private void showSettingsDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        TextView tLbl = new TextView(this);
        tLbl.setText("Görünüş rejimi");
        tLbl.setTextSize(13.5f);
        tLbl.setTypeface(Typeface.DEFAULT_BOLD);
        tLbl.setTextColor(palette.textSecondary);
        tLbl.setPadding(0, 0, 0, UiUtil.dp(this, 6));
        box.addView(tLbl);

        Spinner spTheme = makeThemedSpinner(new String[]{"Tünd rejim", "Qaranlıq rejim", "Açıq rejim"}, repo.getThemeMode());
        box.addView(spTheme);

        Switch swAuto = new Switch(this);
        swAuto.setText("Açılışda son radiodan avtomatik davam et");
        swAuto.setTextSize(14.5f);
        styleSwitch(swAuto);
        swAuto.setPadding(0, UiUtil.dp(this, 16), 0, UiUtil.dp(this, 8));
        swAuto.setChecked(repo.isAutoPlayOnStart());
        box.addView(swAuto);

        Switch swKeep = new Switch(this);
        swKeep.setText("Radio açıq ikən ekranı sönməyə qoyma");
        swKeep.setTextSize(14.5f);
        styleSwitch(swKeep);
        swKeep.setPadding(0, UiUtil.dp(this, 8), 0, UiUtil.dp(this, 14));
        swKeep.setChecked(repo.isKeepScreenOn());
        box.addView(swKeep);

        TextView otaBtn = new TextView(this);
        otaBtn.setText("Radio siyahısını internetdən yenilə (OTA)");
        otaBtn.setTextSize(14f);
        otaBtn.setTypeface(Typeface.DEFAULT_BOLD);
        otaBtn.setTextColor(palette.accent);
        otaBtn.setGravity(Gravity.CENTER);
        otaBtn.setPadding(UiUtil.dp(this, 16), UiUtil.dp(this, 12), UiUtil.dp(this, 16), UiUtil.dp(this, 12));
        otaBtn.setBackground(UiUtil.rippleRounded(this, palette.bgCard, palette.accentGlow, 14f, palette.accent, 1f));
        UiUtil.attachPressScale(otaBtn, 0.96f);
        LinearLayout.LayoutParams obp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        obp.topMargin = UiUtil.dp(this, 4);
        obp.bottomMargin = UiUtil.dp(this, 12);
        otaBtn.setLayoutParams(obp);
        otaBtn.setOnClickListener(v -> {
            otaBtn.setText("Yoxlanır...");
            StationCatalogUpdater.syncNowAsync(this, false, (updated, msg) -> {
                otaBtn.setText("Radio siyahısını internetdən yenilə (OTA)");
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                if (updated) {
                    rebuildChips();
                    refreshList();
                }
            });
        });
        box.addView(otaBtn);

        TextView info = new TextView(this);
        info.setText("Changan radio v2.1.0 (Kataloq v" + repo.getCatalogVersion() + ")\n"
                + repo.getAllStations().size() + " canlı stansiya · Ehtiyat yayım · Canlı avto-bərpa · OTA aktivdir.");
        info.setTextSize(12.5f);
        info.setTextColor(palette.textMuted);
        box.addView(info);

        showLuxuryModal("Ayarlar", "Avtomobil kokpit və görünüş seçimləri", box,
                "Yadda saxla", () -> {
                    repo.setThemeMode(spTheme.getSelectedItemPosition());
                    repo.setAutoPlayOnStart(swAuto.isChecked());
                    repo.setKeepScreenOn(swKeep.isChecked());
                    palette = ThemePalette.of(repo.getThemeMode());
                    applyTheme();
                },
                "Bağla", null);
    }

    /** Completely shuts down audio playback, foreground service, notification, task, and process. */
    private void exitApplicationCompletely() {
        try {
            if (bound && service != null) {
                service.removeListener(this);
                service.shutdownCompletely();
                unbindService(conn);
                bound = false;
                service = null;
            }
        } catch (Throwable ignored) {}
        try {
            stopService(new Intent(this, RadioPlaybackService.class));
        } catch (Throwable ignored) {}
        try {
            finishAndRemoveTask();
        } catch (Throwable e) {
            finish();
        }
        rootFrame.postDelayed(() -> {
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(0);
        }, 160L);
    }
}

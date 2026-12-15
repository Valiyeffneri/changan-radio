package az.c589.radio.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

import az.c589.radio.R;
import az.c589.radio.data.RadioRepository;
import az.c589.radio.model.RadioStation;

public final class StationAdapter extends RecyclerView.Adapter<StationAdapter.VH> {

    public interface Callbacks {
        void onStationClick(RadioStation station);
        void onFavoriteToggle(RadioStation station);
        void onStationMenu(RadioStation station);
    }

    private final RadioRepository repo;
    private final Callbacks callbacks;
    private final List<RadioStation> items = new ArrayList<>();
    private ThemePalette palette;
    private String playingId = null;
    private boolean isPlayingActive = false;

    public StationAdapter(RadioRepository repo, ThemePalette palette, Callbacks callbacks) {
        this.repo = repo;
        this.palette = palette;
        this.callbacks = callbacks;
    }

    public void setPalette(ThemePalette p) {
        this.palette = p;
        notifyDataSetChanged();
    }

    public void setItems(List<RadioStation> list) {
        items.clear();
        if (list != null) items.addAll(list);
        notifyDataSetChanged();
    }

    public List<RadioStation> getItems() {
        return items;
    }

    public void setPlayingState(String stationId, boolean active) {
        String prevId = this.playingId;
        boolean prevActive = this.isPlayingActive;
        if ((prevId == null ? stationId == null : prevId.equals(stationId)) && prevActive == active) {
            return;
        }
        this.playingId = stationId;
        this.isPlayingActive = active;
        int oldPos = indexOfId(prevId);
        int newPos = indexOfId(stationId);
        if (oldPos >= 0) notifyItemChanged(oldPos);
        if (newPos >= 0 && newPos != oldPos) notifyItemChanged(newPos);
    }

    private int indexOfId(String id) {
        if (id == null) return -1;
        for (int i = 0; i < items.size(); i++) {
            if (id.equals(items.get(i).id)) return i;
        }
        return -1;
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        Context ctx = parent.getContext();

        // Symmetrical luxury automotive station card (98dp height, 18dp corners)
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiUtil.dp(ctx, 98));
        int m = UiUtil.dp(ctx, 6);
        lp.setMargins(m, m, m, m);
        card.setLayoutParams(lp);
        card.setPadding(UiUtil.dp(ctx, 14), UiUtil.dp(ctx, 12), UiUtil.dp(ctx, 10), UiUtil.dp(ctx, 12));
        UiUtil.attachPressScale(card, 0.975f);

        // Official Station Logo Container (64x64dp, smooth 14dp rounded corners)
        FrameLayout logoWrap = new FrameLayout(ctx);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(UiUtil.dp(ctx, 64), UiUtil.dp(ctx, 64));
        tlp.setMarginEnd(UiUtil.dp(ctx, 14));
        logoWrap.setLayoutParams(tlp);
        UiUtil.clipRounded(logoWrap, 14f);

        ImageView logoImg = new ImageView(ctx);
        logoImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        logoWrap.addView(logoImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Monogram fallback ONLY for user-added custom stations without an asset logo
        TextView mono = new TextView(ctx);
        mono.setGravity(Gravity.CENTER);
        mono.setTextColor(0xFFFFFFFF);
        mono.setTextSize(17f);
        mono.setTypeface(Typeface.DEFAULT_BOLD);
        mono.setVisibility(View.GONE);
        logoWrap.addView(mono, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Translucent dark playing scrim + animated spectrum overlay on logo when live
        FrameLayout liveScrim = new FrameLayout(ctx);
        liveScrim.setBackgroundColor(0x88000000);
        liveScrim.setVisibility(View.GONE);
        AudioSpectrumView eqMini = new AudioSpectrumView(ctx);
        eqMini.setBarCount(4);
        eqMini.setBarColor(0xFFFFFFFF);
        liveScrim.addView(eqMini, new FrameLayout.LayoutParams(
                UiUtil.dp(ctx, 30), UiUtil.dp(ctx, 26), Gravity.CENTER));
        logoWrap.addView(liveScrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        card.addView(logoWrap);

        // Center info column (clean 2-line minimal luxury typography, ZERO bitrate clutter)
        LinearLayout info = new LinearLayout(ctx);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView name = new TextView(ctx);
        name.setTextSize(15.5f);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(name);

        // Meta row: Frequency badge + Category (or Live status pill)
        LinearLayout metaRow = new LinearLayout(ctx);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = UiUtil.dp(ctx, 7);
        metaRow.setLayoutParams(mlp);

        TextView freq = new TextView(ctx);
        freq.setTextSize(11.5f);
        freq.setTypeface(Typeface.DEFAULT_BOLD);
        freq.setPadding(UiUtil.dp(ctx, 8), UiUtil.dp(ctx, 3), UiUtil.dp(ctx, 8), UiUtil.dp(ctx, 3));
        metaRow.addView(freq);

        TextView cat = new TextView(ctx);
        cat.setTextSize(12f);
        cat.setMaxLines(1);
        cat.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.setMarginStart(UiUtil.dp(ctx, 8));
        cat.setLayoutParams(clp);
        metaRow.addView(cat);

        info.addView(metaRow);
        card.addView(info);

        // Right symmetrical vector action column (Favorite Star + 3-dots menu)
        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setGravity(Gravity.CENTER);
        actions.setLayoutParams(new LinearLayout.LayoutParams(UiUtil.dp(ctx, 38), ViewGroup.LayoutParams.MATCH_PARENT));

        ImageView favBtn = new ImageView(ctx);
        favBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int fp = UiUtil.dp(ctx, 7);
        favBtn.setPadding(fp, fp, fp, fp);
        favBtn.setLayoutParams(new LinearLayout.LayoutParams(UiUtil.dp(ctx, 36), UiUtil.dp(ctx, 36)));
        actions.addView(favBtn);

        ImageView moreBtn = new ImageView(ctx);
        moreBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        moreBtn.setPadding(fp, fp, fp, fp);
        moreBtn.setLayoutParams(new LinearLayout.LayoutParams(UiUtil.dp(ctx, 36), UiUtil.dp(ctx, 36)));
        actions.addView(moreBtn);

        card.addView(actions);

        return new VH(card, logoWrap, logoImg, mono, liveScrim, eqMini, name, freq, cat, favBtn, moreBtn);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        RadioStation s = items.get(position);
        Context ctx = h.card.getContext();
        boolean isCurrent = s.id.equals(playingId);
        int accent = s.accentColor();

        int bg = isCurrent ? palette.bgCardActive : palette.bgCard;
        int stroke = isCurrent ? palette.accent : palette.borderSubtle;
        float strokeW = isCurrent ? 1.6f : 0.9f;
        h.card.setBackground(UiUtil.rippleRounded(ctx, bg, UiUtil.withAlpha(palette.accent, 52), 18f, stroke, strokeW));
        h.card.setElevation(palette.isLight ? UiUtil.dp(ctx, isCurrent ? 3.5f : 2f) : 0f);

        // Load real official station logo smoothly (instant cache hit, async decode on miss)
        h.logoImg.setTag(s.logoAsset);
        Bitmap cached = StationLogoLoader.getCached(s.logoAsset);
        if (cached != null) {
            h.logoImg.setImageBitmap(cached);
            h.logoImg.setVisibility(View.VISIBLE);
            h.mono.setVisibility(View.GONE);
            h.logoWrap.setBackground(null);
        } else if (s.logoAsset != null && !s.logoAsset.isEmpty()) {
            h.logoImg.setImageDrawable(null);
            h.logoImg.setVisibility(View.GONE);
            h.mono.setVisibility(View.VISIBLE);
            h.mono.setText(s.monogram());
            h.logoWrap.setBackground(UiUtil.gradientTile(ctx, accent, 14f));
            StationLogoLoader.loadAsync(ctx, s.logoAsset, (path, bmp) -> {
                if (bmp != null && path.equals(h.logoImg.getTag())) {
                    h.logoImg.setImageBitmap(bmp);
                    h.logoImg.setVisibility(View.VISIBLE);
                    h.mono.setVisibility(View.GONE);
                    h.logoWrap.setBackground(null);
                }
            });
        } else {
            h.logoImg.setImageDrawable(null);
            h.logoImg.setVisibility(View.GONE);
            h.mono.setVisibility(View.VISIBLE);
            h.mono.setText(s.monogram());
            h.logoWrap.setBackground(UiUtil.gradientTile(ctx, accent, 14f));
        }

        if (isCurrent && isPlayingActive) {
            h.liveScrim.setVisibility(View.VISIBLE);
            h.eqMini.setAnimating(true);
        } else {
            h.eqMini.setAnimating(false);
            h.liveScrim.setVisibility(View.GONE);
        }

        h.name.setText(s.name);
        h.name.setTextColor(isCurrent ? (palette.isLight ? palette.accentDeep : 0xFFFFFFFF) : palette.textPrimary);

        if (isCurrent && isPlayingActive) {
            h.freq.setText("● Canlı");
            h.freq.setTextColor(0xFFFFFFFF);
            h.freq.setBackground(UiUtil.roundedBg(ctx, palette.liveGreen, 7f, 0, 0));
            h.cat.setText(s.freq + " · " + s.category);
            h.cat.setTextColor(palette.textSecondary);
        } else {
            h.freq.setText(s.freq);
            h.freq.setTextColor(palette.freqPillText);
            h.freq.setBackground(UiUtil.roundedBg(ctx, palette.freqPillBg, 7f, 0, 0));
            h.cat.setText(s.category);
            h.cat.setTextColor(palette.textSecondary);
        }

        boolean fav = repo.isFavorite(s.id);
        UiUtil.setTintedIcon(h.favBtn,
                fav ? R.drawable.ic_star_filled : R.drawable.ic_star_outline,
                fav ? palette.favGold : palette.textMuted);
        UiUtil.setTintedIcon(h.moreBtn, R.drawable.ic_more_vert, palette.textSecondary);

        h.card.setOnClickListener(v -> callbacks.onStationClick(s));
        h.card.setOnLongClickListener(v -> {
            callbacks.onStationMenu(s);
            return true;
        });
        h.favBtn.setOnClickListener(v -> callbacks.onFavoriteToggle(s));
        h.moreBtn.setOnClickListener(v -> callbacks.onStationMenu(s));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class VH extends RecyclerView.ViewHolder {
        final LinearLayout card;
        final FrameLayout logoWrap;
        final ImageView logoImg;
        final TextView mono;
        final FrameLayout liveScrim;
        final AudioSpectrumView eqMini;
        final TextView name;
        final TextView freq;
        final TextView cat;
        final ImageView favBtn;
        final ImageView moreBtn;

        VH(LinearLayout card, FrameLayout logoWrap, ImageView logoImg, TextView mono,
           FrameLayout liveScrim, AudioSpectrumView eqMini,
           TextView name, TextView freq, TextView cat,
           ImageView favBtn, ImageView moreBtn) {
            super(card);
            this.card = card;
            this.logoWrap = logoWrap;
            this.logoImg = logoImg;
            this.mono = mono;
            this.liveScrim = liveScrim;
            this.eqMini = eqMini;
            this.name = name;
            this.freq = freq;
            this.cat = cat;
            this.favBtn = favBtn;
            this.moreBtn = moreBtn;
        }
    }
}

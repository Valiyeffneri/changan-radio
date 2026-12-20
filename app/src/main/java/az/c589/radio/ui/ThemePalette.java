package az.c589.radio.ui;

import az.c589.radio.data.RadioRepository;

/**
 * Flagship automotive cockpit palettes tuned for glare-free AMOLED night driving (Tünd),
 * luxury midnight sapphire cockpit (Qaranlıq), and crisp alpine daylight legibility (Açıq).
 */
public final class ThemePalette {
    public final int bgRoot;
    public final int bgSurface;
    public final int bgCard;
    public final int bgCardActive;
    public final int bgChip;
    public final int bgChipSelected;
    public final int bgPlayerDock;
    public final int borderSubtle;
    public final int textPrimary;
    public final int textSecondary;
    public final int textMuted;
    public final int freqPillBg;
    public final int freqPillText;
    public final int onlinePillBg;
    public final int onlinePillText;
    public final int accent;
    public final int accentDeep;
    public final int accentGlow;
    public final int favGold;
    public final int liveGreen;
    public final boolean isLight;
    public final String label;

    private ThemePalette(int bgRoot, int bgSurface, int bgCard, int bgCardActive,
                         int bgChip, int bgChipSelected, int bgPlayerDock, int borderSubtle,
                         int textPrimary, int textSecondary, int textMuted,
                         int freqPillBg, int freqPillText,
                         int onlinePillBg, int onlinePillText,
                         int accent, int accentDeep, int accentGlow, int favGold, int liveGreen,
                         boolean isLight, String label) {
        this.bgRoot = bgRoot;
        this.bgSurface = bgSurface;
        this.bgCard = bgCard;
        this.bgCardActive = bgCardActive;
        this.bgChip = bgChip;
        this.bgChipSelected = bgChipSelected;
        this.bgPlayerDock = bgPlayerDock;
        this.borderSubtle = borderSubtle;
        this.textPrimary = textPrimary;
        this.textSecondary = textSecondary;
        this.textMuted = textMuted;
        this.freqPillBg = freqPillBg;
        this.freqPillText = freqPillText;
        this.onlinePillBg = onlinePillBg;
        this.onlinePillText = onlinePillText;
        this.accent = accent;
        this.accentDeep = accentDeep;
        this.accentGlow = accentGlow;
        this.favGold = favGold;
        this.liveGreen = liveGreen;
        this.isLight = isLight;
        this.label = label;
    }

    public static ThemePalette of(int mode) {
        if (mode == RadioRepository.THEME_LIGHT) {
            return new ThemePalette(
                    0xFFEEF2F7, // bgRoot (glare-free alpine pearl)
                    0xFFFFFFFF, // bgSurface
                    0xFFFFFFFF, // bgCard
                    0xFFE7F4FF, // bgCardActive
                    0xFFE3EAF3, // bgChip
                    0xFF0284C7, // bgChipSelected
                    0xFFFFFFFF, // bgPlayerDock
                    0xFFD2DCE9, // borderSubtle
                    0xFF0B1324, // textPrimary
                    0xFF334155, // textSecondary
                    0xFF52627A, // textMuted
                    0xFFDEF1FE, // freqPillBg
                    0xFF0369A1, // freqPillText
                    0xFFEDF1F7, // onlinePillBg
                    0xFF475569, // onlinePillText
                    0xFF0284C7, // accent
                    0xFF0369A1, // accentDeep
                    0x2E0284C7, // accentGlow
                    0xFFD97706, // favGold
                    0xFF059669, // liveGreen
                    true,
                    "Açıq rejim"
            );
        }
        if (mode == RadioRepository.THEME_DARK) {
            return new ThemePalette(
                    0xFF080E1B, // bgRoot (Midnight Sapphire Cockpit)
                    0xFF10192D, // bgSurface
                    0xFF131E34, // bgCard
                    0xFF192B4A, // bgCardActive
                    0xFF17243D, // bgChip
                    0xFF0EA5E9, // bgChipSelected
                    0xFF111C31, // bgPlayerDock
                    0xFF243757, // borderSubtle (crisp metallic hairline)
                    0xFFF8FAFC, // textPrimary
                    0xFFB4C5DB, // textSecondary
                    0xFF7E92AE, // textMuted
                    0xFF163252, // freqPillBg
                    0xFF7DD3FC, // freqPillText
                    0xFF1B2840, // onlinePillBg
                    0xFF9FB2CC, // onlinePillText
                    0xFF38BDF8, // accent
                    0xFF0284C7, // accentDeep
                    0x4038BDF8, // accentGlow
                    0xFFFBBF24, // favGold
                    0xFF10B981, // liveGreen
                    false,
                    "Qaranlıq rejim"
            );
        }
        // Default: Tünd rejim (Obsidian Luxury AMOLED)
        return new ThemePalette(
                0xFF04060A, // bgRoot (Rich Obsidian)
                0xFF0B101A, // bgSurface
                0xFF0F1522, // bgCard (Layered Graphite)
                0xFF132238, // bgCardActive
                0xFF131B2A, // bgChip
                0xFF0EA5E9, // bgChipSelected
                0xFF0C121E, // bgPlayerDock
                0xFF202D44, // borderSubtle (Precision Hairline Rim)
                0xFFFFFFFF, // textPrimary
                0xFFB5C4D8, // textSecondary
                0xFF7B8DA6, // textMuted
                0xFF132A45, // freqPillBg
                0xFF7DD3FC, // freqPillText
                0xFF172031, // onlinePillBg
                0xFF98AAC2, // onlinePillText
                0xFF38BDF8, // accent
                0xFF0284C7, // accentDeep
                0x4438BDF8, // accentGlow
                0xFFFBBF24, // favGold
                0xFF10B981, // liveGreen
                false,
                "Tünd rejim"
        );
    }
}

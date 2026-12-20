package az.c589.radio;

import az.c589.radio.model.RadioStation;
import java.util.List;
import java.util.WeakHashMap;

/** Reuse folded names across voice and keyboard lookups. OTA stations are immutable
 * and get new identities when the catalog changes. */
final class RadioSearch {
    private static final WeakHashMap<RadioStation, Entry> index = new WeakHashMap<>();
    private static final class Entry {
        final String name, frequency, searchable;
        Entry(RadioStation s) {
            name = RadioWords.station(s.name);
            frequency = RadioWords.station(s.freq);
            searchable = RadioWords.fold(s.name + " " + s.freq + " " + s.category + " " + s.country);
        }
    }

    private static synchronized Entry entry(RadioStation s) {
        Entry e = index.get(s);
        if (e == null) { e = new Entry(s); index.put(s,e); }
        return e;
    }

    static void warm(List<RadioStation> snapshot) {
        Thread loader = new Thread(() -> {
            for (RadioStation s : snapshot) entry(s);
        }, "RadioSearch");
        loader.setPriority(Thread.MIN_PRIORITY);
        loader.start();
    }

    private final String query, compact;
    private final boolean numeric;

    RadioSearch(String text) {
        query = RadioWords.fold(text);
        compact = RadioWords.station(text);
        numeric = compact.matches("[0-9]+");
    }

    boolean exact(RadioStation station) {
        Entry e = entry(station);
        return !compact.isEmpty() && (e.name.equals(compact) || (numeric && e.frequency.equals(compact)));
    }

    boolean matches(RadioStation station) {
        Entry e = entry(station);
        return (!query.isEmpty() && e.searchable.contains(query))
                || (!compact.isEmpty() && (e.name.contains(compact) || e.frequency.contains(compact)));
    }
}

package az.c589.radio.model;

import java.util.ArrayList;
import java.util.List;

public final class StationGroup {
    public String id;
    public String name;
    public String icon;
    public final List<String> stationIds = new ArrayList<>();

    public StationGroup(String id, String name, String icon) {
        this.id = id;
        this.name = name;
        this.icon = icon != null ? icon : "📻";
    }
}

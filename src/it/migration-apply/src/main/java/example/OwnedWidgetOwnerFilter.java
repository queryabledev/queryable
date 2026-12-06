package example;

import io.quarkus.hibernate.orm.panache.PanacheQuery;
import java.util.Map;

public final class OwnedWidgetOwnerFilter {
    private OwnedWidgetOwnerFilter() {}

    public static PanacheQuery<OwnedWidget> apply(PanacheQuery<OwnedWidget> search, String username) {
        return search.filter("OwnedWidget.owner.visible", Map.of("owner", username));
    }

    public static OwnedWidget find(String uuid, String username) {
        return OwnedWidget.find("uuid = ?1 AND (owner = ?2 OR owner = 'ALL')", uuid, username).firstResult();
    }
}

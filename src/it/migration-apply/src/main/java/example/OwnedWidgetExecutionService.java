package example;

import jakarta.enterprise.context.ApplicationScoped;
import java.util.List;

@ApplicationScoped
public class OwnedWidgetExecutionService {
    public List<String> execute(List<String> ids, String username) {
        return ids.stream().map(id -> username + ":" + id).toList();
    }
}

package example;

import io.quarkus.hibernate.orm.panache.PanacheQuery;
import jakarta.ws.rs.Path;
import java.util.Map;

@Path("/filtered-customers")
public class FilteredCustomerService extends RsRepositoryServiceV3<FilteredCustomer, Long> {
    public FilteredCustomerService() { super(FilteredCustomer.class); }
    @Override protected Long getId(FilteredCustomer customer) { return customer.id; }
    @Override public PanacheQuery<FilteredCustomer> getSearch(String orderBy) {
        PanacheQuery<FilteredCustomer> search = FilteredCustomer.findAll();
        if (nn("group")) {
            search.filter("FilteredCustomer.group", Map.of("groupName", get("group")));
        }
        if (nn("group2") && nn("exclude")) {
            search.filter("FilteredCustomer.groupExcept", Map.of("groupName", get("group2"), "excluded", get("exclude")));
        }
        return search;
    }
}

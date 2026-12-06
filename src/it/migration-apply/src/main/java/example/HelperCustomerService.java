package example;

import io.quarkus.hibernate.orm.panache.PanacheQuery;
import io.quarkus.panache.common.Sort;
import jakarta.ws.rs.Path;
import java.util.Map;

@Path("/helper-customers")
public class HelperCustomerService extends RsRepositoryServiceV3<HelperCustomer, Long> {
    public HelperCustomerService() { super(HelperCustomer.class); }
    @Override protected Long getId(HelperCustomer customer) { return customer.id; }
    @Override protected String getDefaultOrderBy() { return "name ASC"; }
    @Override public PanacheQuery<HelperCustomer> getSearch(String orderBy) {
        PanacheQuery<HelperCustomer> search;
        Sort sort = sort(orderBy);
        if (sort != null) {
            search = HelperCustomer.find(null, sort);
        } else {
            search = HelperCustomer.find(null);
        }
        if (nn("obj.name")) {
            search.filter("HelperCustomer.obj.name", Map.of("name", get("obj.name")));
        }
        return HelperCustomerFilters.apply(search, this::nn, this::get, this::_integer, this::_long);
    }
}

package example;

import io.quarkus.hibernate.orm.panache.PanacheQuery;
import jakarta.inject.Singleton;
import jakarta.ws.rs.Path;
import java.util.Map;

@Singleton
@Path("/native-customers")
public class NativeCustomerService extends RsRepositoryServiceV3<NativeCustomer, Long> {
    public NativeCustomerService() { super(NativeCustomer.class); }
    @Override protected Long getId(NativeCustomer customer) { return customer.id; }
    @Override protected void prePersist(NativeCustomer customer) {
        if ("invalid".equals(customer.name)) throw new IllegalArgumentException("invalid name");
        if ("database-error".equals(customer.name)) { customer.name = null; return; }
        customer.name = "created:" + customer.name;
    }
    @Override protected NativeCustomer preUpdate(NativeCustomer customer) {
        if ("invalid".equals(customer.name)) throw new IllegalArgumentException("invalid name");
        if (getId(customer) == null) throw new IllegalArgumentException("missing id");
        customer.name = "updated:" + customer.name;
        return customer;
    }
    @Override public PanacheQuery<NativeCustomer> getSearch(String orderBy) {
        PanacheQuery<NativeCustomer> search = NativeCustomer.findAll();
        if (nn("obj.name")) search.filter("NativeCustomer.obj.name", Map.of("name", get("obj.name")));
        return search;
    }
}

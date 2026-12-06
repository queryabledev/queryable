package example;

import io.quarkus.hibernate.orm.panache.PanacheQuery;
import jakarta.inject.Singleton;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Response;

@Path("/customers")
@Singleton
public class CustomerServiceRs extends RsRepositoryServiceV3<Customer, Long> {
    public CustomerServiceRs() { super(Customer.class); }
    @Override protected Long getId(Customer customer) { return customer.id; }
    @Override protected String getDefaultOrderBy() { return "name asc"; }
    @Override protected void prePersist(Customer customer) { customer.name = "before:" + customer.name; }
    @Override protected void afterPersist(Customer customer) { customer.name += ":after"; }
    @Override protected Customer preUpdate(Customer customer) {
        Customer replacement = new Customer();
        replacement.id = customer.id;
        replacement.name = "updated:" + customer.name;
        return replacement;
    }
    @Override public PanacheQuery<Customer> getSearch(String orderBy) {
        PanacheQuery<Customer> search = Customer.findAll();
        return search;
    }
    @GET @Path("/custom") public Response custom() { return Response.ok("custom").build(); }
}

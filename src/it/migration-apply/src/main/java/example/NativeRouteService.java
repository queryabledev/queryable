package example;

import io.quarkus.hibernate.orm.panache.PanacheQuery;
import jakarta.inject.Singleton;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.Response;

@Singleton
@Path("/native-routes")
public class NativeRouteService extends RsRepositoryServiceV3<NativeRoute, Long> {
    public NativeRouteService() { super(NativeRoute.class); }
    @Override protected Long getId(NativeRoute route) { return route.id; }
    @Override protected NativeRoute preUpdate(NativeRoute route) {
        NativeRoute replacement = new NativeRoute();
        replacement.id = route.id;
        replacement.name = "replacement:" + route.name;
        return replacement;
    }
    @Override public PanacheQuery<NativeRoute> getSearch(String orderBy) {
        PanacheQuery<NativeRoute> search = NativeRoute.findAll();
        return search;
    }
    @GET @Path("/custom") public String custom() { return "custom"; }
    @GET @Path("/principal") public String principal() {
        return super.getCurrentUser().getPrincipal().getName();
    }
    @Override @DELETE @Path("/{id:[^/]+}") @Transactional
    public Response delete(@PathParam("id") Long id) {
        NativeRoute route = NativeRoute.findById(id);
        if (route == null) return jsonMessageResponse(Response.Status.NOT_FOUND, id);
        route.delete();
        return Response.status(202).header("X-Custom-Delete", "yes").build();
    }
}

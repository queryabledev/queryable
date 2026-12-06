package example;

import io.quarkus.hibernate.orm.panache.PanacheQuery;
import io.quarkus.panache.common.Sort;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import java.util.List;
import java.util.Map;

@Path("/owned-widgets")
@Singleton
public class OwnedWidgetService extends RsRepositoryServiceV3<OwnedWidget, String> {
    @Inject SecurityIdentity securityIdentity;
    @Inject OwnedWidgetExecutionService widgetExecutionService;

    @Override public OwnedWidget find(String id) {
        return OwnedWidgetOwnerFilter.find(id, securityIdentity.getPrincipal().getName());
    }

    @GET @Path("/execute")
    public List<String> execute(@QueryParam("obj.uuids") String uuids) {
        if (uuids == null || uuids.isBlank()) throw new BadRequestException("missing");
        List<String> parsedUuids = asList("obj.uuids").stream().map(identifier -> identifier.trim()).toList();
        if (parsedUuids.stream().anyMatch(identifier -> identifier.isEmpty())) throw new BadRequestException("empty");
        return widgetExecutionService.execute(parsedUuids, securityIdentity.getPrincipal().getName());
    }

    public OwnedWidgetService() { super(OwnedWidget.class); }
    protected String getId(OwnedWidget object) { return object.uuid; }
    protected String getDefaultOrderBy() { return "uuid ASC"; }

    @Override public PanacheQuery<OwnedWidget> getSearch(String orderBy) throws Exception {
        PanacheQuery<OwnedWidget> search;
        Sort sort = sort(orderBy);
        if (sort != null) { search = OwnedWidget.find(null, sort); }
        else { search = OwnedWidget.find(null); }
        if (nn("obj.uuids")) {
            search.filter("OwnedWidget.obj.uuids", Map.of("uuids", asList("obj.uuids")));
        }
        if (nn("like.title")) {
            search.filter("OwnedWidget.like.title", Map.of("title", likeParamToLowerCase("like.title")));
        }
        if (nn("obj.ids")) {
            search.filter("OwnedWidget.obj.ids", Map.of("ids", asList("obj.ids").stream().map(identifier -> identifier.trim()).toList()));
        }
        return OwnedWidgetOwnerFilter.apply(search, securityIdentity.getPrincipal().getName());
    }
}

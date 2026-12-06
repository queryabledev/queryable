package example;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.UriInfo;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public abstract class RsResponseService {
    @Context protected UriInfo ui;

    public String get(String key) {
        return ui.getQueryParameters().getFirst(key);
    }

    public List<String> asList(String key) {
        String value = get(key);
        return Stream.of(value.split(",", -1)).collect(Collectors.toList());
    }

    protected final String likeParamToLowerCase(String value) {
        return "%" + get(value).toLowerCase() + "%";
    }

    protected boolean nn(String key) {
        return ui.getQueryParameters().containsKey(key)
                && ui.getQueryParameters().getFirst(key) != null
                && !ui.getQueryParameters().getFirst(key).trim().isEmpty();
    }

    public Integer _integer(String key) {
        String value = ui.getQueryParameters().getFirst(key);
        return Integer.valueOf(value);
    }

    public Long _long(String key) {
        String value = ui.getQueryParameters().getFirst(key);
        return Long.valueOf(value);
    }

    public static Response jsonMessageResponse(Response.Status status, Object value) {
        return Response.status(status).entity(value.toString()).build();
    }

    public static Response jsonErrorMessageResponse(Object value) {
        return Response.serverError().entity(value.toString()).build();
    }
}

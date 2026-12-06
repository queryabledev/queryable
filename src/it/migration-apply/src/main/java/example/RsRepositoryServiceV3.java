package example;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import io.quarkus.hibernate.orm.panache.PanacheQuery;
import io.quarkus.panache.common.Sort;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;

public abstract class RsRepositoryServiceV3<T extends PanacheEntityBase, U> extends RsResponseService {
    @Inject EntityManager entityManager;
    @Inject SecurityIdentity securityIdentity;
    private final Class<T> type;

    protected RsRepositoryServiceV3(Class<T> type) { this.type = type; }
    protected SecurityIdentity getCurrentUser() { return securityIdentity; }
    protected void prePersist(T object) throws Exception {}
    protected void afterPersist(T object) throws Exception {}
    protected T preUpdate(T object) throws Exception { return object; }
    protected void preDelete(U id) throws Exception {}
    protected void postDelete(U id) throws Exception {}
    protected void postFetch(T object) throws Exception {}
    public void toDelete(T object) { object.delete(); }
    protected String getDefaultOrderBy() { return null; }
    protected Sort sort(String orderBy) { return null; }
    protected abstract U getId(T object);
    public abstract PanacheQuery<T> getSearch(String orderBy) throws Exception;

    public Response persist(T object) {
        try {
            prePersist(object);
        } catch (Exception e) {
            return Response.status(400).entity(e.getMessage()).build();
        }
        entityManager.persist(object);
        try {
            afterPersist(object);
        } catch (Exception e) {
            return Response.serverError().entity(e.getMessage()).build();
        }
        return Response.ok(object).build();
    }

    public Response update(U id, T object) {
        try {
            object = preUpdate(object);
        } catch (Exception e) {
            return Response.status(400).entity(e.getMessage()).build();
        }
        entityManager.merge(object);
        return Response.ok(object).build();
    }

    public Response fetch(U id) {
        T object = entityManager.find(type, id);
        return object == null ? Response.status(404).build() : Response.ok(object).build();
    }

    public Response delete(U id) {
        T object = entityManager.find(type, id);
        if (object == null) return Response.status(404).build();
        entityManager.remove(object);
        return Response.noContent().build();
    }

    public Response exist(U id) { return Response.ok(entityManager.find(type, id) != null).build(); }
    public Response getList(Integer start, Integer size, String order, UriInfo uri) {
        try {
            return Response.ok(getSearch(order).list()).build();
        } catch (Exception e) {
            return Response.serverError().entity(e.toString()).build();
        }
    }
    public Response getListSize(UriInfo uri) { return Response.ok(0).build(); }
}

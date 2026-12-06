package it.ness.queryable.plugin.migrate;

import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.source.JavaClassSource;
import org.junit.Test;

import static org.junit.Assert.*;

public class V3ServiceMigrationTest {
    @Test
    public void convertsSimpleLifecycleToListenerWithExplicitPreActions() {
        JavaClassSource original = Roaster.parse(JavaClassSource.class, """
                package example;
                import jakarta.inject.Singleton;
                import jakarta.ws.rs.Path;
                import example.api.RsRepositoryServiceV3;
                @Singleton @Path("/customers")
                class CustomerService extends RsRepositoryServiceV3<Customer, Long> {
                    public CustomerService() { super(Customer.class); }
                    @Override protected void prePersist(Customer value) { value.owner = getCurrentUsername(); }
                    @Override protected Customer preUpdate(Customer value) { value.name = "updated"; return value; }
                    @Override protected Long getId(Customer value) { return value.id; }
                    @Override public Object getSearch(String orderBy) { return null; }
                }
                """);
        assertTrue(V3ServiceMigration.canUseListener(original, false));
        JavaClassSource migrated = Roaster.parse(JavaClassSource.class,
                V3ServiceMigration.prepareNative(original, false, "example.QueryableMigrationPreActionMapper"));
        assertFalse(migrated.toString().contains("RsRepositoryServiceV3"));
        assertNull(migrated.getAnnotation("Path"));
        assertTrue(migrated.getInterfaces().toString().replace(" ", "").contains("QueryableRsListener<Customer>"));
        assertNull(migrated.getMethod("prePersist", "Customer").getAnnotation("PrePersist"));
        assertNull(migrated.getMethod("preUpdate", "Customer").getAnnotation("PreUpdate"));
        assertNotNull(migrated.getMethod("queryablePrePersist", "Customer").getAnnotation("PrePersist"));
        assertNotNull(migrated.getMethod("queryablePreUpdate", "Customer").getAnnotation("PreUpdate"));
        assertTrue(migrated.getMethod("queryablePrePersist", "Customer").getBody().contains("prePersist(entity)"));
        assertTrue(migrated.getMethod("queryablePreUpdate", "Customer").getBody().contains("preUpdate(entity)"));
        assertNull(migrated.getMethod("create", "Customer", "QueryableContext"));
        assertNull(migrated.getMethod("getSearch", "String"));
        assertNotNull(migrated.getField("securityIdentity"));
    }

    @Test
    public void doesNotUseListenerForCustomRoutesOrEntityReplacement() {
        JavaClassSource original = Roaster.parse(JavaClassSource.class, """
                package example;
                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;
                @Path("/customers")
                class CustomerService extends RsRepositoryServiceV3<Customer, Long> {
                    @GET @Path("/custom") public String custom() { return "custom"; }
                }
                """);
        assertFalse(V3ServiceMigration.canUseListener(original, false));
        assertTrue(V3ServiceMigration.canUseNativeService(original, false));
        JavaClassSource migrated = Roaster.parse(JavaClassSource.class, V3ServiceMigration.prepareNative(original, true));
        assertTrue(migrated.getInterfaces().toString().replace(" ", "").contains("QueryableResource<Customer,Long>"));
        assertFalse(migrated.toString().contains("RsRepositoryServiceV3"));
        assertEquals("/customers", migrated.getAnnotation("QRs").getStringValue());
        assertEquals("/custom", migrated.getMethod("custom").getAnnotation("Path").getStringValue());
    }

    @Test
    public void rejectsLegacyCrudOverrides() {
        JavaClassSource original = Roaster.parse(JavaClassSource.class, """
                package example;
                import jakarta.ws.rs.Path;
                import jakarta.ws.rs.DELETE;
                import jakarta.ws.rs.core.Response;
                @Path("/customers")
                class CustomerService extends RsRepositoryServiceV3<Customer, Long> {
                    @Override protected void prePersist(Customer value) throws Exception { validate(value); }
                    @Override @DELETE @Path("/{id:[^/]+}") public Response delete(Long id) { return super.delete(id); }
                }
                """);
        assertFalse(V3ServiceMigration.canUseNativeService(original, false));
        assertThrows(IllegalArgumentException.class, () -> V3ServiceMigration.prepareNative(original, true));
    }

    @Test
    public void preservesDirectCrudRouteAndCustomMethodsWithoutLegacyBase() {
        JavaClassSource original = Roaster.parse(JavaClassSource.class, """
                package example;
                import example.api.RsRepositoryServiceV3;
                import jakarta.ws.rs.Path;
                import jakarta.ws.rs.DELETE;
                import jakarta.ws.rs.POST;
                import jakarta.ws.rs.core.Response;
                @Path("/customers")
                class CustomerService extends RsRepositoryServiceV3<Customer, Long> {
                    @POST @Path("/upload") public Response upload() {
                        return jsonErrorMessageResponse(super.getCurrentUser());
                    }
                    @Override @DELETE @Path("/{id:[^/]+}") public Response delete(Long id) {
                        return jsonMessageResponse(null, id);
                    }
                }
                """);
        assertTrue(V3ServiceMigration.canUseNativeService(original, false));
        JavaClassSource migrated = Roaster.parse(JavaClassSource.class, V3ServiceMigration.prepareNative(original, true));
        assertFalse(migrated.toString().contains("RsRepositoryServiceV3"));
        assertEquals("/{id}", migrated.getMethod("delete", "Long").getAnnotation("Path").getStringValue());
        assertNull(migrated.getMethod("delete", "Long").getAnnotation("Override"));
        assertTrue(migrated.getMethod("upload").getBody().contains("securityIdentity"));
        assertNotNull(migrated.getField("securityIdentity"));
        assertNotNull(migrated.getImport("example.api.RsResponseService.jsonMessageResponse"));
    }

    @Test
    public void doesNotRewriteCurrentUserTextInStringsOrComments() {
        JavaClassSource original = Roaster.parse(JavaClassSource.class, """
                package example;
                import jakarta.ws.rs.Path;
                @Path("/customers")
                class CustomerService extends RsRepositoryServiceV3<Customer, Long> {
                    public String custom() { return "super.getCurrentUser()"; }
                }
                """);
        assertFalse(V3ServiceMigration.canUseNativeService(original, false));
    }

    @Test
    public void doesNotTreatLifecycleHooksAsDirectCrudRoutes() {
        JavaClassSource original = Roaster.parse(JavaClassSource.class, """
                package example;
                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;
                @Path("/customers")
                class CustomerService extends RsRepositoryServiceV3<Customer, Long> {
                    @GET @Path("/{id}") public Object postFetch(Long id) { return id; }
                }
                """);
        assertFalse(V3ServiceMigration.canUseNativeService(original, false));
    }
}

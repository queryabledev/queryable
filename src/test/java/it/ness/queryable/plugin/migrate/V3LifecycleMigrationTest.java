package it.ness.queryable.plugin.migrate;

import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.source.JavaClassSource;
import org.junit.Test;

import static org.junit.Assert.*;

public class V3LifecycleMigrationTest {
    @Test
    public void preservesActionBodiesAndAnnotatesMutatingCallbacks() {
        JavaClassSource original = service("""
                @Override protected void prePersist(Customer object) { object.name = "new"; }
                @Override protected Customer preUpdate(Customer object) {
                    if (object.name == null) { return object; }
                    object.name = "updated";
                    return object;
                }
                """);
        String before = original.toString();
        V3LifecycleMigration.Result result = V3LifecycleMigration.prepare(original);
        assertTrue(result.blockers().toString(), result.ready());
        assertEquals(2, result.converted());
        JavaClassSource migrated = Roaster.parse(JavaClassSource.class, result.source());
        assertEquals("io.quarkiverse.queryable.runtime.PrePersist",
                migrated.getMethods().get(0).getAnnotation("PrePersist").getQualifiedName());
        assertEquals("io.quarkiverse.queryable.runtime.PreUpdate",
                migrated.getMethods().get(1).getAnnotation("PreUpdate").getQualifiedName());
        assertTrue(migrated.getMethods().get(1).getBody().contains("return object"));
        assertEquals(before, original.toString());
    }

    @Test
    public void blocksReplacementOfTheUpdateEntity() {
        JavaClassSource original = service("""
                @Override protected Customer preUpdate(Customer object) {
                    object = lifecycle.beforeUpdate(object);
                    return object;
                }
                """);
        V3LifecycleMigration.Result result = V3LifecycleMigration.prepare(original);
        assertFalse(result.ready());
        assertNull(result.source());
        assertTrue(result.blockers().toString(), result.blockers().get(0).contains("may replace"));
    }

    @Test
    public void blocksAfterPersistAndPostActionsRatherThanChangingTheirTiming() {
        JavaClassSource original = service("""
                @Override protected void afterPersist(Customer object) { audit(object); }
                @Override protected void postUpdate(Customer object) { audit(object); }
                """);
        V3LifecycleMigration.Result result = V3LifecycleMigration.prepare(original);
        assertFalse(result.ready());
        assertNull(result.source());
        assertEquals(2, result.blockers().size());
    }

    private JavaClassSource service(String methods) {
        return Roaster.parse(JavaClassSource.class, """
                package example;
                import example.Customer;
                class CustomerService extends RsRepositoryServiceV3<Customer, Long> {
                """ + methods + "}");
    }
}

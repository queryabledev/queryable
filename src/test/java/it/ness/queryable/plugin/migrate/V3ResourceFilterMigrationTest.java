package it.ness.queryable.plugin.migrate;

import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.source.JavaClassSource;
import org.junit.Test;

import static org.junit.Assert.*;

public class V3ResourceFilterMigrationTest {
    private static final String ENTITY = """
            package example;
            import it.ness.queryable.annotations.QRs;
            import org.hibernate.annotations.Filter;
            import org.hibernate.annotations.FilterDef;
            import org.hibernate.annotations.ParamDef;
            @QRs("/customers")
            @FilterDef(name="Customer.group", parameters=@ParamDef(name="groupName",type=String.class))
            @Filter(name="Customer.group", condition="group_name = :groupName")
            class Customer {}
            """;
    private static final String SERVICE = """
            package example;
            import java.util.Map;
            import io.quarkus.hibernate.orm.panache.PanacheQuery;
            class CustomerService extends RsRepositoryServiceV3<Customer, Long> {
                public PanacheQuery<Customer> getSearch(String orderBy) {
                    PanacheQuery<Customer> search = Customer.findAll();
                    if (nn("group")) {
                        search.filter("Customer.group", Map.of("groupName", get("group")));
                    }
                    return search;
                }
            }
            """;

    @Test
    public void translatesExplicitFilterBeforeProceed() {
        var entity = Roaster.parse(JavaClassSource.class, ENTITY);
        var service = Roaster.parse(JavaClassSource.class, SERVICE);
        var filters = V3ResourceFilterMigration.inspect(entity, service);
        assertEquals(1, filters.size());
        var resource = Roaster.parse(JavaClassSource.class, "class Resource {}");
        V3ResourceFilterMigration.addList(resource, new V3ServiceMigration.Types("Customer", "Long"), filters);
        String list = resource.getMethods().get(0).getBody();
        assertTrue(list.contains("context.filter(\"Customer.group\""));
        assertTrue(list.indexOf("context.filter(") < list.indexOf("context.proceed()"));
    }

    @Test
    public void rejectsTransformationsAndDuplicateFilterActivations() {
        var entity = Roaster.parse(JavaClassSource.class, ENTITY);
        assertTrue(V3ResourceFilterMigration.inspect(entity, Roaster.parse(JavaClassSource.class,
                SERVICE.replace("get(\"group\")", "get(\"group\").toLowerCase()"))).isEmpty());
        assertTrue(V3ResourceFilterMigration.inspect(entity, Roaster.parse(JavaClassSource.class,
                SERVICE.replace("return search;", """
                        if (nn("group")) {
                            search.filter("Customer.group", Map.of("groupName", get("group")));
                        }
                        return search;
                        """))).isEmpty());
    }

    @Test
    public void rejectsOverlappingExtensionFilterMappings() {
        var entity = Roaster.parse(JavaClassSource.class, ENTITY.replace(
                "@QRs(\"/customers\")", """
                @io.quarkiverse.queryable.runtime.QFilter(name="Customer.group", queryParam="group")
                @QRs("/customers")
                """));
        assertTrue(V3ResourceFilterMigration.inspect(entity,
                Roaster.parse(JavaClassSource.class, SERVICE)).isEmpty());
    }
}

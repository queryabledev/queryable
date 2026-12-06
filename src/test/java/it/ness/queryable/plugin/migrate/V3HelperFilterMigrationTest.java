package it.ness.queryable.plugin.migrate;

import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.source.JavaClassSource;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.Assert.*;

public class V3HelperFilterMigrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final String ENTITY = """
            package example;
            import it.ness.queryable.annotations.Q;
            import org.hibernate.annotations.Filter;
            import org.hibernate.annotations.FilterDef;
            import org.hibernate.annotations.ParamDef;
            @FilterDef(name="Customer.obj.name", parameters=@ParamDef(name="name",type=String.class))
            @Filter(name="Customer.obj.name",condition="name = :name")
            @FilterDef(name="Customer.custom", parameters=@ParamDef(name="name",type=String.class))
            @Filter(name="Customer.custom",condition="name = :name")
            class Customer { @Q String name; }
            """;
    private static final String SERVICE = """
            package example;
            class CustomerService extends RsRepositoryServiceV3<Customer, Long> {
                public PanacheQuery<Customer> getSearch(String orderBy) {
                    PanacheQuery<Customer> search;
                    Sort sort = sort(orderBy);
                    if (sort != null) { search = Customer.find(null, sort); }
                    else { search = Customer.find(null); }
                    if (nn("obj.name")) {
                        search.filter("Customer.obj.name", Map.of("name", get("obj.name")));
                    }
                    return CustomerFilters.apply(search, this::nn, this::get, this::_integer, this::_long);
                }
            }
            """;
    private static final String HELPER = """
            package example;
            class CustomerFilters {
                static void apply(Object search) { nested(search, "custom"); }
                static void nested(Object search, String name) {
                    search.filter("Customer." + name, Map.of("name", "value"));
                }
            }
            """;

    @Test
    public void generatedFiltersMustMatchCompleteUnmodifiedSearch() throws Exception {
        var entity = Roaster.parse(JavaClassSource.class, ENTITY);
        assertNotNull(V3GeneratedFilterSearch.helperReturn(entity, Roaster.parse(JavaClassSource.class, SERVICE)));
        assertNull(V3GeneratedFilterSearch.helperReturn(entity, Roaster.parse(JavaClassSource.class,
                SERVICE.replace("get(\"obj.name\")", "get(\"obj.name\").trim()"))));
        assertNull(V3GeneratedFilterSearch.helperReturn(entity, Roaster.parse(JavaClassSource.class,
                SERVICE.replace("return CustomerFilters", "audit(); return CustomerFilters"))));
    }

    @Test
    public void dynamicHelperNamesMustResolveToPreservedFilters() throws Exception {
        var entity = Roaster.parse(JavaClassSource.class, ENTITY);
        assertTrue(V3HelperFilterNames.safe(HELPER, entity, Set.of("apply", "nested")));
        assertFalse(V3HelperFilterNames.safe(HELPER.replace("\"custom\"", "\"obj.name\""),
                entity, Set.of("apply", "nested")));
        assertFalse(V3HelperFilterNames.safe(HELPER.replace("\"custom\"", "\"missing\""),
                entity, Set.of("apply", "nested")));
        assertFalse(V3HelperFilterNames.safe(HELPER.replace(
                "search.filter(\"Customer.\" + name", "name = \"obj.name\"; search.filter(\"Customer.\" + name"),
                entity, Set.of("apply", "nested")));
        assertFalse(V3HelperFilterNames.safe(HELPER.replace("Object search) { nested(search, \"custom\")",
                "Object search, String dynamic) { nested(search, dynamic)"),
                entity, Set.of("apply", "nested")));
    }

    @Test
    public void rejectsHelperUsingQueryResultsAndLegacyMethodsOutsideSearch() throws Exception {
        Path root = temporary.getRoot().toPath();
        Path example = root.resolve("example");
        Files.createDirectories(example);
        Files.writeString(example.resolve("RsRepositoryServiceV3.java"), """
                package example;
                import jakarta.ws.rs.*;
                class RsRepositoryServiceV3<T, U> extends RsResponseService {}
                """);
        Files.writeString(example.resolve("RsResponseService.java"), """
                package example;
                import jakarta.ws.rs.core.Context;
                import jakarta.ws.rs.core.UriInfo;
                class RsResponseService {
                    @Context UriInfo ui;
                    String get(String key) { return ui.getQueryParameters().getFirst(key); }
                    boolean nn(String key) { return ui.getQueryParameters().containsKey(key)
                        && ui.getQueryParameters().getFirst(key) != null
                        && !ui.getQueryParameters().getFirst(key).trim().isEmpty(); }
                    Integer _integer(String key) { String value=ui.getQueryParameters().getFirst(key); return Integer.valueOf(value); }
                    Long _long(String key) { String value=ui.getQueryParameters().getFirst(key); return Long.valueOf(value); }
                }
                """);
        var entity = Roaster.parse(JavaClassSource.class, ENTITY);
        var service = Roaster.parse(JavaClassSource.class, SERVICE);
        Path helper = example.resolve("CustomerFilters.java");
        Files.writeString(helper, """
                package example;
                import io.quarkus.hibernate.orm.panache.PanacheQuery;
                import java.util.function.Function;
                import java.util.function.Predicate;
                class CustomerFilters {
                    static PanacheQuery<Customer> apply(PanacheQuery<Customer> search, Predicate<String> has,
                            Function<String,String> get, Function<String,Integer> integer, Function<String,Long> lng) {
                        search.filter("Customer.custom", java.util.Map.of("name", get.apply("custom")));
                        return search;
                    }
                }
                """);
        assertNotNull(V3HelperFilterMigration.inspect(root, entity, service));
        String originalHelper = Files.readString(helper);
        Files.writeString(helper, originalHelper.replace("search.filter(", "Object result = search.filter("));
        assertNull(V3HelperFilterMigration.inspect(root, entity, service));
        Files.writeString(helper, originalHelper);
        assertNull(V3HelperFilterMigration.inspect(root, entity, Roaster.parse(JavaClassSource.class,
                SERVICE.replace("public PanacheQuery<Customer> getSearch", """
                        public void custom() { this.get("x"); }
                        public PanacheQuery<Customer> getSearch
                        """))));
        Path other = root.resolve("other");
        Files.createDirectories(other);
        Files.writeString(other.resolve("RsResponseService.java"),
                Files.readString(example.resolve("RsResponseService.java"))
                        .replace("package example;", "package other;")
                        .replace("return ui.getQueryParameters().getFirst(key);", "return \"changed\";"));
        Files.writeString(example.resolve("RsRepositoryServiceV3.java"), """
                package example;
                class RsRepositoryServiceV3<T, U> extends other.RsResponseService {}
                """);
        assertNull(V3HelperFilterMigration.inspect(root, entity, service));
    }
}

package it.ness.queryable.plugin.migrate;

import org.apache.maven.model.Model;
import org.apache.maven.project.MavenProject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class V3MigrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void appliesPomEntityAndServiceTogether() throws Exception {
        MavenProject project = project();
        Path root = project.getBasedir().toPath().resolve("src/main/java/example");
        Files.createDirectories(root);
        Path entity = root.resolve("Customer.java");
        Files.writeString(entity, """
                package example;
                import it.ness.queryable.annotations.Q;
                import it.ness.queryable.annotations.QRs;
                import org.hibernate.annotations.Filter;
                import org.hibernate.annotations.FilterDef;
                import org.hibernate.annotations.ParamDef;
                @QRs("/customers")
                @FilterDef(name="Customer.obj.name", parameters=@ParamDef(name="name",type=String.class))
                @Filter(name="Customer.obj.name",condition="name = :name")
                class Customer { @jakarta.persistence.Id Long id; @Q String name; }
                """);
        Path service = root.resolve("CustomerService.java");
        Files.writeString(service, """
                package example;
                import jakarta.ws.rs.Path;
                @Path("/customers")
                class CustomerService extends RsRepositoryServiceV3<Customer, Long> {
                    protected Long getId(Customer customer) { return customer.id; }
                    public Object getSearch(String orderBy) { return search; }
                }
                """);
        V3Migration.Plan plan = V3Migration.prepare(project);
        assertEquals(3, plan.changes().size());
        assertTrue(Files.readString(project.getFile().toPath()).contains("queryable-maven-plugin"));
        plan.apply();
        assertTrue(Files.readString(project.getFile().toPath()).contains("quarkus-queryable"));
        assertFalse(Files.readString(entity).contains("@FilterDef"));
        assertTrue(Files.readString(service).contains("QueryableRsListener<Customer>"));
        assertFalse(Files.readString(service).contains("getId("));
        assertFalse(Files.readString(service).contains("RsRepositoryServiceV3"));
    }

    @Test
    public void detectsConcurrentChangesBeforeWritingAnything() throws Exception {
        MavenProject project = project();
        Path root = project.getBasedir().toPath().resolve("src/main/java");
        Files.createDirectories(root);
        V3Migration.Plan plan = V3Migration.prepare(project);
        Path pom = project.getFile().toPath();
        Files.writeString(pom, "changed");
        assertThrows(java.io.IOException.class, plan::apply);
        assertEquals("changed", Files.readString(pom));
    }

    @Test
    public void doesNotDiscardCustomSearchHelper() throws Exception {
        MavenProject project = project();
        Path root = project.getBasedir().toPath().resolve("src/main/java/example");
        Files.createDirectories(root);
        Files.writeString(root.resolve("Customer.java"), """
                package example;
                import it.ness.queryable.annotations.QRs;
                @QRs("/customers") class Customer {}
                """);
        Path service = root.resolve("CustomerService.java");
        Files.writeString(service, """
                package example;
                import jakarta.ws.rs.Path;
                @Path("/customers") class CustomerService extends RsRepositoryServiceV3<Customer, Long> {
                    public Object getSearch(String orderBy) {
                        Object search = Customer.findAll();
                        applyOwnerScope(search);
                        return search;
                    }
                }
                """);
        String pomBefore = Files.readString(project.getFile().toPath());
        String entityBefore = Files.readString(root.resolve("Customer.java"));
        String serviceBefore = Files.readString(service);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> V3Migration.prepare(project));
        assertTrue(error.getMessage().contains("CustomerService.java"));
        assertTrue(error.getMessage().contains("custom search or filters"));
        assertEquals(pomBefore, Files.readString(project.getFile().toPath()));
        assertEquals(entityBefore, Files.readString(root.resolve("Customer.java")));
        assertEquals(serviceBefore, Files.readString(service));
        assertTrue(Files.readString(service).contains("applyOwnerScope(search)"));
    }

    @Test
    public void blocksDirectFilterWhenInheritedParameterHelpersAreUnknown() throws Exception {
        MavenProject project = project();
        Path root = project.getBasedir().toPath().resolve("src/main/java/example");
        Files.createDirectories(root);
        Path entity = root.resolve("Customer.java");
        Files.writeString(entity, """
                package example;
                import it.ness.queryable.annotations.QRs;
                import org.hibernate.annotations.Filter;
                import org.hibernate.annotations.FilterDef;
                import org.hibernate.annotations.ParamDef;
                @QRs("/customers")
                @FilterDef(name="Customer.group",parameters=@ParamDef(name="groupName",type=String.class))
                @Filter(name="Customer.group",condition="group_name = :groupName")
                class Customer {}
                """);
        Path service = root.resolve("CustomerService.java");
        Files.writeString(service, """
                package example;
                import io.quarkus.hibernate.orm.panache.PanacheQuery;
                import java.util.Map;
                import jakarta.ws.rs.Path;
                @Path("/customers") class CustomerService extends RsRepositoryServiceV3<Customer, Long> {
                    public PanacheQuery<Customer> getSearch(String orderBy) {
                        PanacheQuery<Customer> search = Customer.findAll();
                        if (nn("group")) {
                            search.filter("Customer.group", Map.of("groupName", get("group")));
                        }
                        return search;
                    }
                }
                """);
        String originalEntity = Files.readString(entity);
        String originalService = Files.readString(service);
        assertThrows(IllegalArgumentException.class, () -> V3Migration.prepare(project));
        assertEquals(originalEntity, Files.readString(entity));
        assertEquals(originalService, Files.readString(service));
        assertTrue(Files.readString(project.getFile().toPath()).contains("queryable-maven-plugin"));
    }

    @Test
    public void blocksMissingInheritedResponseHelperWithoutWriting() throws Exception {
        MavenProject project = project();
        Path root = project.getBasedir().toPath().resolve("src/main/java/example");
        Files.createDirectories(root);
        Files.writeString(root.resolve("Customer.java"), """
                package example;
                import it.ness.queryable.annotations.QRs;
                @QRs("/customers") class Customer {}
                """);
        Path service = root.resolve("CustomerService.java");
        Files.writeString(service, """
                package example;
                import jakarta.ws.rs.Path;
                import jakarta.ws.rs.DELETE;
                @Path("/customers") class CustomerService extends RsRepositoryServiceV3<Customer, Long> {
                    public Object getSearch(String orderBy) { return search; }
                    @DELETE @Path("/{id}") public Object delete(Long id) {
                        return jsonMessageResponse(status, id);
                    }
                }
                """);
        String before = Files.readString(service);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> V3Migration.prepare(project));
        assertTrue(error.getMessage().contains("RsResponseService.java"));
        assertEquals(before, Files.readString(service));
        assertTrue(Files.readString(project.getFile().toPath()).contains("queryable-maven-plugin"));
    }

    @Test
    public void preservesServiceRouteWhenEntityRouteDiffers() throws Exception {
        MavenProject project = project();
        Path root = project.getBasedir().toPath().resolve("src/main/java/example");
        Files.createDirectories(root);
        Path entity = root.resolve("Customer.java");
        Files.writeString(entity, """
                package example;
                import it.ness.queryable.annotations.QRs;
                @QRs("/old") class Customer {}
                """);
        Path service = root.resolve("CustomerService.java");
        Files.writeString(service, """
                package example;
                import jakarta.ws.rs.Path;
                @Path("/customers") class CustomerService extends RsRepositoryServiceV3<Customer, Long> {
                    public Object getSearch(String orderBy) { return search; }
                }
                """);
        V3Migration.prepare(project).apply();
        assertTrue(Files.readString(service).contains("QueryableResource<Customer, Long>"));
        assertTrue(Files.readString(service).contains("@QRs(\"/customers\")"));
        assertFalse(Files.readString(entity).contains("@QRs"));
    }

    @Test
    public void plansListenerAndNewErrorMapperAtomically() throws Exception {
        MavenProject project = project();
        Path root = project.getBasedir().toPath().resolve("src/main/java/example");
        lifecycleSources(root);
        Path mapper = root.resolve("QueryableMigrationPreActionMapper.java");
        V3Migration.Plan plan = V3Migration.prepare(project);
        assertFalse(Files.exists(mapper));
        Files.writeString(mapper, "concurrent change");
        assertThrows(java.io.IOException.class, plan::apply);
        assertEquals("concurrent change", Files.readString(mapper));
        assertTrue(Files.readString(root.resolve("CustomerService.java")).contains("RsRepositoryServiceV3"));
        Files.delete(mapper);
        V3Migration.prepare(project).apply();
        String listener = Files.readString(root.resolve("CustomerService.java"));
        assertTrue(listener.contains("QueryableRsListener<Customer>"));
        assertTrue(listener.contains("@PrePersist"));
        assertTrue(Files.readString(root.resolve("Customer.java")).contains("@QRs"));
        assertTrue(Files.readString(mapper).contains("RestDataPanacheExceptionMapper().toResponse(error)"));
    }

    @Test
    public void retainsResourceWhenProjectMayHaveRestDataExceptionMapper() throws Exception {
        MavenProject project = project();
        Path root = project.getBasedir().toPath().resolve("src/main/java/example");
        lifecycleSources(root);
        Files.writeString(root.resolve("ExistingMapper.java"),
                "package example; class ExistingMapper { io.quarkus.rest.data.panache.RestDataPanacheException failure; }");
        V3Migration.Plan plan = V3Migration.prepare(project);
        plan.apply();
        assertTrue(Files.readString(root.resolve("CustomerService.java")).contains("QueryableResource<Customer, Long>"));
        assertFalse(Files.exists(root.resolve("QueryableMigrationPreActionMapper.java")));
        assertTrue(plan.warnings().stream().anyMatch(warning -> warning.contains("pre-action mapper")));
    }

    private void lifecycleSources(Path root) throws Exception {
        Files.createDirectories(root);
        Files.writeString(root.resolve("Customer.java"), """
                package example;
                import it.ness.queryable.annotations.QRs;
                @QRs("/customers") class Customer {}
                """);
        Files.writeString(root.resolve("CustomerService.java"), """
                package example;
                import jakarta.ws.rs.Path;
                @Path("/customers") class CustomerService extends RsRepositoryServiceV3<Customer, Long> {
                    protected void prePersist(Customer value) { validate(value); }
                    public Object getSearch(String orderBy) { return search; }
                }
                """);
        Files.writeString(root.resolve("RsResponseService.java"), """
                package example;
                public class RsResponseService {
                    public static Object jsonMessageResponse(Object status, Object value) { return value; }
                    public static Object jsonErrorMessageResponse(Object value) { return value; }
                }
                """);
    }

    private MavenProject project() throws Exception {
        Path pom = temporary.newFile("pom.xml").toPath();
        Files.writeString(pom, """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <properties><quarkus.platform.version>3.40.1</quarkus.platform.version></properties>
                  <dependencyManagement><dependencies><dependency>
                    <groupId>io.quarkus.platform</groupId><artifactId>quarkus-bom</artifactId>
                    <version>${quarkus.platform.version}</version><type>pom</type><scope>import</scope>
                  </dependency></dependencies></dependencyManagement>
                  <dependencies><dependency><groupId>it.n-ess.queryable</groupId>
                    <artifactId>queryable-maven-plugin</artifactId><version>3.0.16</version>
                  </dependency></dependencies>
                  <build><plugins><plugin><groupId>it.n-ess.queryable</groupId>
                    <artifactId>queryable-maven-plugin</artifactId>
                  </plugin></plugins></build>
                </project>
                """);
        MavenProject project = new MavenProject(new Model());
        project.setFile(pom.toFile());
        project.getProperties().setProperty("quarkus.platform.version", "3.40.1");
        return project;
    }
}

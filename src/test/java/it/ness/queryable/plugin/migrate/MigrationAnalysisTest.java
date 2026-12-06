package it.ness.queryable.plugin.migrate;

import org.apache.maven.model.Dependency;
import org.apache.maven.model.Model;
import org.apache.maven.model.Plugin;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.project.MavenProject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class MigrationAnalysisTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void inventoriesCustomActionsFiltersAndPartialMigrationWithoutWriting() throws Exception {
        MavenProject project = project();
        project.getProperties().setProperty("quarkus.platform.version", "3.40.1");
        Dependency dependency = new Dependency();
        dependency.setGroupId("io.quarkiverse.queryable");
        dependency.setArtifactId("quarkus-queryable");
        dependency.setVersion("3.17");
        project.getModel().addDependency(dependency);
        Plugin plugin = new Plugin();
        plugin.setGroupId("it.n-ess.queryable");
        plugin.setArtifactId("queryable-maven-plugin");
        project.getBuild().addPlugin(plugin);

        Path model = write(project, "Customer.java", """
                import it.ness.queryable.annotations.*;
                import org.hibernate.annotations.*;
                @QRs("CUSTOMER")
                @QPreserveFilters("manual")
                @FilterDef(name = "manual")
                @Filter(name = "manual", condition = "active = true")
                class Customer { @QList String name; }
                """);
        Path service = write(project, "CustomerServiceRs.java", """
                import it.ness.queryable.annotations.QPreservedFilter;
                @Path("/customers")
                class CustomerServiceRs extends RsRepositoryServiceV3<Customer, String> {
                    CustomerServiceRs() {}
                    protected void prePersist(Customer value) {}
                    protected void afterPersist(Customer value) {}
                    protected Customer preUpdate(Customer value) { return value; }
                    @QPreservedFilter("manual") void applyManual(Object query) {}
                    void customRoute() {}
                }
                """);
        String originalModel = Files.readString(model);
        String originalService = Files.readString(service);
        String report = String.join("\n", MigrationAnalysis.inspect(project).lines());
        assertTrue(report.contains("Candidate extension version: 3.18"));
        assertTrue(report.contains("Existing Quarkus Queryable dependency: 3.17"));
        assertTrue(report.contains("Legacy Queryable build plugin"));
        assertTrue(report.contains("Lifecycle method: preUpdate"));
        assertTrue(report.contains("Lifecycle method: afterPersist"));
        assertTrue(report.contains("Preserved filter hook: applyManual"));
        assertTrue(report.contains("Additional method: customRoute"));
        assertTrue(report.contains("preserved filters in src/main/java/Customer.java"));
        assertTrue(report.contains("Hibernate filter annotations in src/main/java/Customer.java"));
        assertTrue(report.contains("QList field src/main/java/Customer.java#name"));
        assertTrue(report.contains("rounds startRow down to a page boundary"));
        assertTrue(report.contains("legacy /listSize and /{id}/exist routes"));
        assertTrue(report.contains("legacy filters ignore blank values"));
        assertTrue(report.contains("parameters ignored by V3"));
        assertTrue(report.contains("post-persist and post-update hooks run in finally blocks"));
        assertEquals(originalModel, Files.readString(model));
        assertEquals(originalService, Files.readString(service));
    }

    @Test
    public void doesNotChooseVersionFromConflictingProperties() throws Exception {
        MavenProject project = project();
        project.getProperties().setProperty("quarkus.platform.version", "3.40.1");
        project.getProperties().setProperty("quarkus.version", "4.0.1");
        String report = String.join("\n", MigrationAnalysis.inspect(project).lines());
        assertTrue(report.contains("conflicting Quarkus version properties"));
        assertFalse(report.contains("Candidate extension version"));
    }

    @Test
    public void previewsSupportedEntityWithoutChangingIt() throws Exception {
        MavenProject project = project();
        Path model = write(project, "Customer.java", """
                import jakarta.persistence.Entity;
                import it.ness.queryable.annotations.QList;
                import org.hibernate.annotations.Filter;
                import org.hibernate.annotations.FilterDef;
                import org.hibernate.annotations.ParamDef;
                @Entity
                @FilterDef(name = "Customer.obj.ids", parameters = @ParamDef(name = "ids", type = Long.class))
                @Filter(name = "Customer.obj.ids", condition = "id IN (:ids)")
                class Customer { @QList Long id; }
                """);
        String before = Files.readString(model);
        String report = String.join("\n", MigrationAnalysis.inspect(project).lines());
        assertTrue(report, report.contains("candidate entity rewrite prepared in memory for src/main/java/Customer.java"));
        assertEquals(before, Files.readString(model));
    }

    @Test
    public void reportsWhyAnEntityRewriteIsBlocked() throws Exception {
        MavenProject project = project();
        write(project, "Customer.java", """
                import jakarta.persistence.Entity;
                import it.ness.queryable.annotations.QNil;
                @Entity
                class Customer { @QNil String code; }
                """);
        String report = String.join("\n", MigrationAnalysis.inspect(project).lines());
        assertTrue(report, report.contains("entity rewrite blocked for src/main/java/Customer.java"));
        assertTrue(report, report.contains("Entity blocker: Customer.nil.code: missing, ambiguous or different Hibernate definition"));
    }

    @Test
    public void previewsSupportedLifecycleAndReportsEntityReplacement() throws Exception {
        MavenProject project = project();
        write(project, "CustomerServiceRs.java", """
                class CustomerServiceRs extends RsRepositoryServiceV3<Customer, Long> {
                    @Override protected void prePersist(Customer value) { value.name = "new"; }
                    @Override protected Customer preUpdate(Customer value) { return value; }
                }
                """);
        write(project, "OperatorServiceRs.java", """
                class OperatorServiceRs extends RsRepositoryServiceV3<Operator, Long> {
                    @Override protected Operator preUpdate(Operator value) {
                        value = replace(value);
                        return value;
                    }
                }
                """);
        String report = String.join("\n", MigrationAnalysis.inspect(project).lines());
        assertTrue(report, report.contains("2 lifecycle callback(s) prepared in memory for "
                + "src/main/java/CustomerServiceRs.java"));
        assertTrue(report, report.contains("lifecycle migration blocked for src/main/java/OperatorServiceRs.java"));
        assertTrue(report, report.contains("preUpdate may replace its entity"));
    }

    @Test
    public void selectsQuarkusFourCandidateAndRequiresProjectForApply() throws Exception {
        MavenProject project = project();
        project.getProperties().setProperty("quarkus.version", "4.0.1");
        String report = String.join("\n", MigrationAnalysis.inspect(project).lines());
        assertTrue(report.contains("Candidate extension version: 4.0.6"));

        MigrateMojo mojo = new MigrateMojo();
        var apply = MigrateMojo.class.getDeclaredField("apply");
        apply.setAccessible(true);
        apply.setBoolean(mojo, true);
        MojoExecutionException error = assertThrows(MojoExecutionException.class, mojo::execute);
        assertTrue(error.getMessage().contains("requires a Maven project"));
    }

    @Test
    public void reportsBaseServiceAndRejectsBrokenRelevantJava() throws Exception {
        MavenProject project = project();
        write(project, "RsRepositoryServiceV3.java", "abstract class RsRepositoryServiceV3<T, U> {}");
        String report = String.join("\n", MigrationAnalysis.inspect(project).lines());
        assertTrue(report.contains("legacy base service src/main/java/RsRepositoryServiceV3.java"));
        write(project, "Broken.java", "import it.ness.queryable.annotations.Q; class Broken { @Q void x( }");
        IOException error = assertThrows(IOException.class, () -> MigrationAnalysis.inspect(project));
        assertTrue(error.getMessage().contains("Broken.java"));
    }

    private MavenProject project() throws IOException {
        Model model = new Model();
        model.setGroupId("example");
        model.setArtifactId("app");
        model.setVersion("1");
        model.setBuild(new org.apache.maven.model.Build());
        MavenProject project = new MavenProject(model);
        project.setFile(temporary.newFile("pom.xml"));
        return project;
    }

    private Path write(MavenProject project, String name, String content) throws IOException {
        Path directory = project.getBasedir().toPath().resolve("src/main/java");
        Files.createDirectories(directory);
        return Files.writeString(directory.resolve(name), content);
    }
}

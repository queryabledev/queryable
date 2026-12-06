package it.ness.queryable.plugin.migrate;

import org.junit.Test;

import org.apache.maven.model.io.xpp3.MavenXpp3Reader;
import java.io.StringReader;

import static org.junit.Assert.*;

public class PomMigrationTest {
    @Test
    public void preparesPomWithoutRemovingUnrelatedDependenciesOrComments() throws Exception {
        String source = pom("""
                <dependencies>
                    <!-- keep this comment -->
                    <dependency><groupId>example</groupId><artifactId>app</artifactId><version>1</version></dependency>
                    <dependency><groupId>it.n-ess.queryable</groupId><artifactId>queryable-maven-plugin</artifactId><version>3.0.16</version></dependency>
                </dependencies>
                <build><plugins>
                    <plugin><groupId>it.n-ess.queryable</groupId><artifactId>queryable-maven-plugin</artifactId>
                        <executions><execution><goals><goal>source</goal></goals></execution></executions>
                    </plugin>
                    <plugin><groupId>example</groupId><artifactId>other</artifactId></plugin>
                </plugins></build>
                """);
        PomMigration.Result result = PomMigration.prepare(source, "3.40.1");
        assertTrue(result.blockers().toString(), result.ready());
        assertTrue(result.source().contains("keep this comment"));
        assertTrue(result.source().contains("<artifactId>app</artifactId>"));
        assertTrue(result.source().contains("<artifactId>other</artifactId>"));
        assertTrue(result.source().contains("<artifactId>quarkus-queryable</artifactId>"));
        assertTrue(result.source().contains("<version>3.18</version>"));
        assertFalse(result.source().contains("<artifactId>queryable-maven-plugin</artifactId>"));
        assertTrue(source.contains("<artifactId>queryable-maven-plugin</artifactId>"));
    }

    @Test
    public void choosesQuarkusFourVersion() throws Exception {
        PomMigration.Result result = PomMigration.prepare(pom(legacyPlugin(), "4.0.1"), "4.0.1");
        assertTrue(result.blockers().toString(), result.ready());
        assertTrue(result.source().contains("<version>4.0.6</version>"));
        var model = new MavenXpp3Reader().read(new StringReader(result.source()));
        assertEquals("io.quarkiverse.queryable", model.getDependencies().get(0).getGroupId());
    }

    @Test
    public void replacesClassicRestDependenciesWithQuarkusRest() throws Exception {
        String source = pom("""
                <dependencies>
                    <dependency><groupId>io.quarkus</groupId><artifactId>quarkus-resteasy-jackson</artifactId></dependency>
                    <dependency><groupId>io.quarkus</groupId><artifactId>quarkus-resteasy-multipart</artifactId></dependency>
                </dependencies>
                """ + legacyPlugin());
        PomMigration.Result result = PomMigration.prepare(source, "3.40.1");
        assertTrue(result.blockers().toString(), result.ready());
        assertTrue(result.source().contains("<artifactId>quarkus-rest-jackson</artifactId>"));
        assertFalse(result.source().contains("quarkus-resteasy"));
    }

    @Test
    public void blocksOtherGoalsProfilesAndUnverifiedVersions() throws Exception {
        String otherGoal = legacyPlugin().replace("</plugin>", """
                <executions><execution><goals><goal>qeexsource</goal></goals></execution></executions>
                </plugin>""");
        assertFalse(PomMigration.prepare(pom(otherGoal), "3.40.1").ready());
        assertFalse(PomMigration.prepare(pom(legacyPlugin()), "3.39.5").ready());
        String profile = legacyPlugin() + """
                <profiles><profile><id>other</id><build><plugins><plugin>
                    <groupId>it.n-ess.queryable</groupId><artifactId>queryable-maven-plugin</artifactId>
                </plugin></plugins></build></profile></profiles>
                """;
        assertFalse(PomMigration.prepare(pom(profile), "3.40.1").ready());
        assertFalse(PomMigration.prepare(pom("<parent><groupId>a</groupId><artifactId>b</artifactId>"
                + "<version>1</version></parent>" + legacyPlugin()), "3.40.1").ready());
    }

    @Test
    public void rejectsExternalEntityDeclarations() {
        assertThrows(java.io.IOException.class, () -> PomMigration.prepare("""
                <!DOCTYPE project [<!ENTITY xxe SYSTEM "file:///nonexistent">]>
                <project xmlns="http://maven.apache.org/POM/4.0.0">&xxe;</project>
                """, "3.40.1"));
    }

    @Test
    public void blocksMissingConflictingOrProfileOverriddenPlatformBom() throws Exception {
        String valid = pom(legacyPlugin());
        assertTrue(PomMigration.prepare(valid, "3.40.1").ready());
        String propertyCoordinates = valid.replace("<platform.version>3.40.1</platform.version>",
                "<platform.version>3.40.1</platform.version><platform.group>io.quarkus.platform</platform.group>"
                        + "<platform.artifact>quarkus-bom</platform.artifact>")
                .replace("<groupId>io.quarkus.platform</groupId>", "<groupId>${platform.group}</groupId>")
                .replace("<artifactId>quarkus-bom</artifactId>", "<artifactId>${platform.artifact}</artifactId>");
        assertTrue(PomMigration.prepare(propertyCoordinates, "3.40.1").ready());
        assertFalse(PomMigration.prepare(propertyCoordinates.replace("</project>", """
                <profiles><profile><id>other</id><properties><platform.artifact>other-bom</platform.artifact>
                </properties></profile></profiles></project>"""), "3.40.1").ready());
        assertFalse(PomMigration.prepare(valid.replace("quarkus-bom", "other-bom"), "3.40.1").ready());
        assertFalse(PomMigration.prepare(valid.replace("<platform.version>3.40.1</platform.version>",
                "<platform.version>3.39.5</platform.version>"), "3.40.1").ready());
        assertFalse(PomMigration.prepare(valid.replace("</dependencies></dependencyManagement>", """
                <dependency><groupId>example</groupId><artifactId>${unknown.bom}</artifactId>
                <version>1</version><type>pom</type><scope>import</scope></dependency>
                </dependencies></dependencyManagement>"""), "3.40.1").ready());
        assertFalse(PomMigration.prepare(valid.replace("</project>", """
                <profiles><profile><id>other</id><properties><platform.version>4.0.1</platform.version>
                </properties></profile></profiles></project>"""), "3.40.1").ready());
        assertTrue(PomMigration.prepare(valid.replace("</project>", """
                <profiles><profile><id>native</id><properties><skipITs>false</skipITs>
                </properties></profile></profiles></project>"""), "3.40.1").ready());
    }

    private String legacyPlugin() {
        return """
                <build><plugins><plugin>
                    <groupId>it.n-ess.queryable</groupId><artifactId>queryable-maven-plugin</artifactId>
                </plugin></plugins></build>
                """;
    }

    private String pom(String content) {
        return pom(content, "3.40.1");
    }

    private String pom(String content, String version) {
        return "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><modelVersion>4.0.0</modelVersion>"
                + "<properties><platform.version>" + version + "</platform.version></properties>"
                + "<dependencyManagement><dependencies><dependency>"
                + "<groupId>io.quarkus.platform</groupId><artifactId>quarkus-bom</artifactId>"
                + "<version>${platform.version}</version><type>pom</type><scope>import</scope>"
                + "</dependency></dependencies></dependencyManagement>" + content + "</project>";
    }
}

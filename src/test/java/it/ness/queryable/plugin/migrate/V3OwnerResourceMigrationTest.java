package it.ness.queryable.plugin.migrate;

import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.source.JavaClassSource;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class V3OwnerResourceMigrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void rejectsModifiedOwnerAndLegacyHooks() throws Exception {
        Path root = temporary.getRoot().toPath();
        Path example = root.resolve("example");
        Files.createDirectories(example);
        Path fixture = Path.of("src/it/migration-apply/src/main/java/example");
        for (String file : new String[]{"OwnedWidgetOwnerFilter.java", "RsResponseService.java", "RsRepositoryServiceV3.java"}) {
            Files.copy(fixture.resolve(file), example.resolve(file));
        }
        var entity = Roaster.parse(JavaClassSource.class, Files.readString(fixture.resolve("OwnedWidget.java")));
        var service = Roaster.parse(JavaClassSource.class, Files.readString(fixture.resolve("OwnedWidgetService.java")));
        var result = V3OwnerResourceMigration.inspect(root, entity, service);
        assertNotNull(result);
        assertTrue(V3OwnerResourceMigration.groupOwnerCondition(entity.toString(), result)
                .contains("(owner = :owner OR owner = 'ALL')"));

        Path helper = example.resolve("OwnedWidgetOwnerFilter.java");
        String originalHelper = Files.readString(helper);
        Files.writeString(helper, originalHelper.replace("return search.filter", "audit(); return search.filter"));
        assertNull(V3OwnerResourceMigration.inspect(root, entity, service));
        Files.writeString(helper, originalHelper);

        Path base = example.resolve("RsRepositoryServiceV3.java");
        String originalBase = Files.readString(base);
        Files.writeString(base, originalBase.replace("protected void postFetch(T object) throws Exception {}",
                "protected void postFetch(T object) throws Exception { audit(); }"));
        assertNull(V3OwnerResourceMigration.inspect(root, entity, service));
        Files.writeString(base, originalBase);
        assertNull(V3OwnerResourceMigration.inspect(root, entity, Roaster.parse(JavaClassSource.class,
                service.toString().replace("identifier.trim()).toList()", "identifier.toUpperCase()).toList()"))));
        assertNull(V3OwnerResourceMigration.inspect(root, entity, Roaster.parse(JavaClassSource.class,
                service.toString().replace("return OwnedWidgetOwnerFilter.find(id,",
                        "audit(); return OwnedWidgetOwnerFilter.find(id,"))));
    }
}

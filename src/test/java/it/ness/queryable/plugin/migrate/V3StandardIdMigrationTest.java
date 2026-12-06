package it.ness.queryable.plugin.migrate;

import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.source.JavaClassSource;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class V3StandardIdMigrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void removesStandardIdAndRewritesCallsWithoutChangingTextOrOtherMethods() throws Exception {
        String source = """
                package example;
                class Service {
                    protected Long getId(Customer value) { // identifier
                        return value.key;
                    }
                    Long use(Customer value, Customer other) { return this.getId(value) + getId(other); }
                    String text() { return "getId(value)"; }
                }
                """;
        JavaClassSource migrated = parse(V3StandardIdMigration.removeIfStandard(root(), entity(), source));
        assertNull(migrated.getMethod("getId", "Customer"));
        assertTrue(migrated.getMethod("use", "Customer", "Customer").getBody().contains("(value).key"));
        assertTrue(migrated.getMethod("use", "Customer", "Customer").getBody().contains("(other).key"));
        assertTrue(migrated.getMethod("text").getBody().contains("\"getId(value)\""));
    }

    @Test
    public void removesInheritedIdButNotShadowedOrNonIdFields() throws Exception {
        Path root = root();
        Path parent = root.resolve("example/Base.java");
        Files.createDirectories(parent.getParent());
        Files.writeString(parent, "package example; import jakarta.persistence.Id; class Base { @Id public Long key; }");
        String source = "package example; class Service { Long getId(Customer value) { return value.key; } }";
        JavaClassSource inherited = parse("package example; class Customer extends Base {}");
        assertNull(parse(V3StandardIdMigration.removeIfStandard(root, inherited, source)).getMethod("getId", "Customer"));
        JavaClassSource shadowed = parse("package example; class Customer extends Base { public Long key; }");
        assertNotNull(parse(V3StandardIdMigration.removeIfStandard(root, shadowed, source)).getMethod("getId", "Customer"));
        String nonId = source.replace("value.key", "value.other");
        assertNotNull(parse(V3StandardIdMigration.removeIfStandard(root, entity(), nonId)).getMethod("getId", "Customer"));
    }

    @Test
    public void retainsNontrivialMethodsAndUnrewritableReferences() throws Exception {
        for (String body : new String[] {
                "return value.key == null ? 0L : value.key;",
                "log(); return value.key;",
                "return value.other;"}) {
            String source = "package example; class Service { Long getId(Customer value) { " + body + " } }";
            assertNotNull(parse(V3StandardIdMigration.removeIfStandard(root(), entity(), source))
                    .getMethod("getId", "Customer"));
        }
        String reference = """
                package example; class Service {
                    Long getId(Customer value) { return value.key; }
                    Object use() { return this::getId; }
                }
                """;
        assertNotNull(parse(V3StandardIdMigration.removeIfStandard(root(), entity(), reference))
                .getMethod("getId", "Customer"));
        String expression = "package example; class Service { Long getId(Customer value) { return value.key; } "
                + "Long use() { return getId(null); } }";
        assertNotNull(parse(V3StandardIdMigration.removeIfStandard(root(), entity(), expression))
                .getMethod("getId", "Customer"));
    }

    private Path root() {
        return temporary.getRoot().toPath();
    }

    private JavaClassSource entity() {
        return parse("package example; import jakarta.persistence.Id; class Customer { @Id Long key; Long other; }");
    }

    private JavaClassSource parse(String source) {
        return Roaster.parse(JavaClassSource.class, source);
    }
}

package it.ness.queryable.plugin.migrate;

import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.source.JavaClassSource;
import org.junit.Test;

import static org.junit.Assert.*;

public class V3EntityMigrationTest {
    @Test
    public void preparesFiltersAndPreservesLegacyListParameterWithoutMutatingOriginal() {
        JavaClassSource original = entity("""
                @QRs("/customers")
                @QOrderBy("code asc")
                @FilterDef(name = "Customer.obj.ids", parameters = @ParamDef(name = "ids", type = Long.class))
                @Filter(name = "Customer.obj.ids", condition = "id IN (:ids)")
                @FilterDef(name = "Customer.obj.code", parameters = @ParamDef(name = "code", type = String.class))
                @Filter(name = "Customer.obj.code", condition = "code = :code")
                """, "@QList Long id; @Q String code;");
        String before = original.toString();
        V3EntityMigration.Result result = V3EntityMigration.prepare(original);
        assertTrue(result.blockers().toString(), result.ready());
        JavaClassSource migrated = Roaster.parse(JavaClassSource.class, result.source());
        assertNull(migrated.getAnnotation("QRs"));
        assertNull(migrated.getAnnotation("FilterDef"));
        assertNull(migrated.getAnnotation("Filter"));
        assertEquals("ids", migrated.getField("id").getAnnotation("QList").getStringValue("name"));
        assertEquals("io.quarkiverse.queryable.runtime.QList",
                migrated.getField("id").getAnnotation("QList").getQualifiedName());
        assertEquals("io.quarkiverse.queryable.runtime.Q",
                migrated.getField("code").getAnnotation("Q").getQualifiedName());
        assertEquals("io.quarkiverse.queryable.runtime.QOrderBy",
                migrated.getAnnotation("QOrderBy").getQualifiedName());
        assertEquals(before, original.toString());
    }

    @Test
    public void rejectsCustomAndPreservedFiltersWithoutProducingSource() {
        JavaClassSource entity = entity("""
                @QPreserveFilters("Customer.obj.code")
                @FilterDef(name = "Customer.obj.code", parameters = @ParamDef(name = "code", type = String.class))
                @Filter(name = "Customer.obj.code", condition = "code = :code")
                """, "@Q String code;");
        V3EntityMigration.Result result = V3EntityMigration.prepare(entity);
        assertFalse(result.ready());
        assertNull(result.source());
        assertTrue(result.blockers().toString(), result.blockers().stream().anyMatch(s -> s.contains("preserved")));
    }

    @Test
    public void rejectsUnmatchedManualFilterAndUnsupportedAnnotations() {
        JavaClassSource entity = entity("""
                @FilterDef(name = "manual", parameters = @ParamDef(name = "code", type = String.class))
                @Filter(name = "manual", condition = "code = :code")
                """, "@QNil String code;");
        V3EntityMigration.Result result = V3EntityMigration.prepare(entity);
        assertFalse(result.ready());
        assertNull(result.source());
        assertTrue(result.blockers().toString(), result.blockers().stream().anyMatch(s -> s.contains("manual")));
        assertTrue(result.blockers().toString(), result.blockers().stream().anyMatch(s -> s.contains("nil.code")));
    }

    @Test
    public void preparesTemporalNilAndLogicalDeleteFilters() {
        JavaClassSource original = Roaster.parse(JavaClassSource.class, """
                package example;
                import java.time.LocalDate;
                import it.ness.queryable.annotations.Q;
                import it.ness.queryable.annotations.QNil;
                import it.ness.queryable.annotations.QLogicalDelete;
                import org.hibernate.annotations.Filter;
                import org.hibernate.annotations.FilterDef;
                import org.hibernate.annotations.ParamDef;
                @FilterDef(name = "Customer.obj.created", parameters = @ParamDef(name = "created", type = LocalDate.class))
                @Filter(name = "Customer.obj.created", condition = "created = :created")
                @FilterDef(name = "Customer.from.created", parameters = @ParamDef(name = "created", type = LocalDate.class))
                @Filter(name = "Customer.from.created", condition = "created >= :created")
                @FilterDef(name = "Customer.to.created", parameters = @ParamDef(name = "created", type = LocalDate.class))
                @Filter(name = "Customer.to.created", condition = "created <= :created")
                @FilterDef(name = "Customer.nil.created")
                @Filter(name = "Customer.nil.created", condition = "created IS NULL")
                @FilterDef(name = "Customer.obj.active", parameters = @ParamDef(name = "active", type = Boolean.class))
                @Filter(name = "Customer.obj.active", condition = "active = :active")
                class Customer { @Q @QNil LocalDate created; @QLogicalDelete boolean active; }
                """);
        V3EntityMigration.Result result = V3EntityMigration.prepare(original);
        assertTrue(result.blockers().toString(), result.ready());
        JavaClassSource migrated = Roaster.parse(JavaClassSource.class, result.source());
        assertEquals("io.quarkiverse.queryable.runtime.QNotNil",
                migrated.getField("created").getAnnotation("QNotNil").getQualifiedName());
        assertEquals("nil", migrated.getField("created").getAnnotation("QNotNil").getStringValue("prefix"));
        assertEquals("io.quarkiverse.queryable.runtime.QLogicalDelete",
                migrated.getField("active").getAnnotation("QLogicalDelete").getQualifiedName());
        assertNull(migrated.getAnnotation("FilterDef"));
        assertNull(migrated.getAnnotation("Filter"));
    }

    @Test
    public void migratesGeneratedTemporalFiltersToNativeQueryAnnotation() {
        JavaClassSource original = Roaster.parse(JavaClassSource.class, """
                package example;
                import java.time.LocalDate;
                import it.ness.queryable.annotations.Q;
                import org.hibernate.annotations.Filter;
                import org.hibernate.annotations.FilterDef;
                import org.hibernate.annotations.ParamDef;
                @FilterDef(name = "Customer.obj.created", parameters = @ParamDef(name = "created", type = LocalDate.class))
                @Filter(name = "Customer.obj.created", condition = "created = :created")
                @FilterDef(name = "Customer.from.created", parameters = @ParamDef(name = "created", type = LocalDate.class))
                @Filter(name = "Customer.from.created", condition = "created >= :created")
                @FilterDef(name = "Customer.to.created", parameters = @ParamDef(name = "created", type = LocalDate.class))
                @Filter(name = "Customer.to.created", condition = "created <= :created")
                class Customer { @Q LocalDate created; }
                """);
        V3EntityMigration.Result result = V3EntityMigration.prepareForApply(original, false, false);
        assertTrue(result.blockers().toString(), result.ready());
        JavaClassSource migrated = Roaster.parse(JavaClassSource.class, result.source());
        assertEquals("io.quarkiverse.queryable.runtime.Q",
                migrated.getField("created").getAnnotation("Q").getQualifiedName());
        assertNull(migrated.getAnnotation("FilterDef"));
        assertNull(migrated.getAnnotation("Filter"));
        assertNull(migrated.getAnnotation("QFilter"));
        assertNull(migrated.getImport("org.hibernate.annotations.Filter"));
        assertNull(migrated.getImport("org.hibernate.annotations.FilterDef"));
        assertNull(migrated.getImport("org.hibernate.annotations.ParamDef"));
        assertNotNull(migrated.getImport("java.time.LocalDate"));
    }

    @Test
    public void removesUnusedImportsButRetainsImportsUsedByCustomFiltersAndCode() {
        JavaClassSource original = Roaster.parse(JavaClassSource.class, """
                package example;
                import static example.Paths.CUSTOMERS;
                import static example.Paths.UNUSED;
                import java.util.Map;
                import java.util.List;
                import it.ness.queryable.annotations.QRs;
                import org.hibernate.annotations.Filter;
                import org.hibernate.annotations.FilterDef;
                import org.hibernate.annotations.ParamDef;
                @QRs(CUSTOMERS)
                @FilterDef(name="custom", parameters=@ParamDef(name="name", type=String.class))
                @Filter(name="custom", condition="name = :name")
                class Customer {
                    Map<String, String> values;
                    String text = "List";
                }
                """);
        V3EntityMigration.Result result = V3EntityMigration.prepareForApply(original, true, true);
        assertTrue(result.blockers().toString(), result.ready());
        JavaClassSource migrated = Roaster.parse(JavaClassSource.class, result.source());
        assertNull(migrated.getImport("example.Paths.CUSTOMERS"));
        assertNull(migrated.getImport("example.Paths.UNUSED"));
        assertNull(migrated.getImport("java.util.List"));
        assertNotNull(migrated.getImport("java.util.Map"));
        assertNotNull(migrated.getImport("org.hibernate.annotations.Filter"));
        assertNotNull(migrated.getImport("org.hibernate.annotations.FilterDef"));
        assertNotNull(migrated.getImport("org.hibernate.annotations.ParamDef"));
    }

    @Test
    public void migratesFiltersUsingMappedColumnNames() {
        JavaClassSource original = Roaster.parse(JavaClassSource.class, """
                package example;
                import it.ness.queryable.annotations.QList;
                import jakarta.persistence.Column;
                import org.hibernate.annotations.Filter;
                import org.hibernate.annotations.FilterDef;
                import org.hibernate.annotations.ParamDef;
                @FilterDef(name = "Customer.obj.ids", parameters = @ParamDef(name = "ids", type = Long.class))
                @Filter(name = "Customer.obj.ids", condition = "customer_id IN (:ids)")
                class Customer { @QList @Column(name = "customer_id") Long id; }
                """);
        V3EntityMigration.Result result = V3EntityMigration.prepareForApply(original, false, false);
        assertTrue(result.blockers().toString(), result.ready());
        JavaClassSource migrated = Roaster.parse(JavaClassSource.class, result.source());
        assertNull(migrated.getAnnotation("FilterDef"));
        assertNull(migrated.getAnnotation("Filter"));
        assertEquals("ids", migrated.getField("id").getAnnotation("QList").getStringValue("name"));
    }

    @Test
    public void preservesBothNullFilterPredicatesAndTheirParameters() {
        JavaClassSource original = Roaster.parse(JavaClassSource.class, """
                package example;
                import it.ness.queryable.annotations.QNil;
                import it.ness.queryable.annotations.QNotNil;
                import org.hibernate.annotations.Filter;
                import org.hibernate.annotations.FilterDef;
                @FilterDef(name = "Customer.nil.code")
                @Filter(name = "Customer.nil.code", condition = "code IS NULL")
                @FilterDef(name = "Customer.custom.code")
                @Filter(name = "Customer.custom.code", condition = "code IS NOT NULL")
                class Customer { @QNil @QNotNil(prefix = "custom") String code; }
                """);
        V3EntityMigration.Result result = V3EntityMigration.prepare(original);
        assertTrue(result.blockers().toString(), result.ready());
        JavaClassSource migrated = Roaster.parse(JavaClassSource.class, result.source());
        var field = migrated.getField("code");
        assertEquals("io.quarkiverse.queryable.runtime.QNotNil",
                field.getAnnotation("QNotNil").getQualifiedName());
        assertEquals("nil", field.getAnnotation("QNotNil").getStringValue("prefix"));
        assertEquals("io.quarkiverse.queryable.runtime.QNil",
                field.getAnnotation("QNil").getQualifiedName());
        assertEquals("custom", field.getAnnotation("QNil").getStringValue("prefix"));
    }

    private JavaClassSource entity(String annotations, String fields) {
        String imports = """
                package example;
                import it.ness.queryable.annotations.Q;
                import it.ness.queryable.annotations.QList;
                import it.ness.queryable.annotations.QOrderBy;
                import it.ness.queryable.annotations.QRs;
                import org.hibernate.annotations.Filter;
                import org.hibernate.annotations.FilterDef;
                import org.hibernate.annotations.ParamDef;
                """;
        if (fields.contains("@QNil")) {
            imports += "import it.ness.queryable.annotations.QNil;\n";
        }
        if (annotations.contains("@QPreserveFilters")) {
            imports += "import it.ness.queryable.annotations.QPreserveFilters;\n";
        }
        return Roaster.parse(JavaClassSource.class, imports + annotations + "\nclass Customer { " + fields + " }");
    }
}

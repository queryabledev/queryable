package it.ness.queryable.plugin.migrate;

import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.source.JavaClassSource;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class V3FilterAnalysisTest {
    @Test
    public void recognisesExactDefinitionsAndPreservesLegacyListParameter() {
        var entity = entity("""
                @FilterDef(name = "Customer.obj.ids", parameters = @ParamDef(name = "ids", type = Long.class))
                @Filter(name = "Customer.obj.ids", condition = "id IN (:ids)")
                @FilterDef(name = "Customer.obj.code", parameters = @ParamDef(name = "code", type = String.class))
                @Filter(name = "Customer.obj.code", condition = "code = :code")
                @FilterDef(name = "Customer.like.code", parameters = @ParamDef(name = "code", type = String.class))
                @Filter(name = "Customer.like.code", condition = "lower(code) LIKE :code")
                """, "@QList Long id; @Q @QLike String code;");
        List<V3FilterAnalysis.Finding> results = V3FilterAnalysis.inspect(entity);
        assertEquals(3, results.size());
        assertTrue(results.toString(), results.stream().allMatch(V3FilterAnalysis.Finding::matching));
        assertEquals("obj.ids", results.get(0).queryParameter());
        assertTrue(results.get(0).reason().contains("QList(name = \"ids\")"));
    }

    @Test
    public void doesNotMatchModifiedOrPreservedDefinitions() {
        var entity = entity("""
                @QPreserveFilters("Customer.obj.name")
                @FilterDef(name = "Customer.obj.name", parameters = @ParamDef(name = "name", type = String.class))
                @Filter(name = "Customer.obj.name", condition = "name = :name")
                @FilterDef(name = "Customer.obj.code", parameters = @ParamDef(name = "code", type = String.class))
                @Filter(name = "Customer.obj.code", condition = "lower(code) = :code")
                @FilterDef(name = "Customer.obj.ids", parameters = @ParamDef(name = "ids", type = String.class))
                @Filter(name = "Customer.obj.ids", condition = "id IN (:ids)")
                """, "@Q String name; @Q String code; @QList Long id;");
        List<V3FilterAnalysis.Finding> results = V3FilterAnalysis.inspect(entity);
        assertEquals(3, results.size());
        assertTrue(results.toString(), results.stream().noneMatch(V3FilterAnalysis.Finding::matching));
        assertTrue(results.get(0).reason().contains("preserved"));
    }

    @Test
    public void rejectsDuplicateExtraOptionsAndContainerDefinitions() {
        var entity = entity("""
                @FilterDef(name = "Customer.obj.code", parameters = @ParamDef(name = "code", type = String.class))
                @FilterDef(name = "Customer.obj.code", parameters = @ParamDef(name = "code", type = String.class))
                @Filter(name = "Customer.obj.code", condition = "code = :code", deduceAliasInjectionPoints = false)
                """, "@Q String code; @Q(condition = \"active\") String status;");
        assertTrue(V3FilterAnalysis.inspect(entity).stream().noneMatch(V3FilterAnalysis.Finding::matching));

        var container = entity("""
                @FilterDefs({@FilterDef(name = "Customer.obj.code", parameters = @ParamDef(name = "code", type = String.class))})
                @Filter(name = "Customer.obj.code", condition = "code = :code")
                """, "@Q String code;");
        assertFalse(V3FilterAnalysis.inspect(container).get(0).matching());
    }

    @Test
    public void calculatesPluralOnSuffixAndRejectsRenamedFields() {
        var entity = entity("""
                @FilterDef(name = "Customer.obj.team_ids", parameters = @ParamDef(name = "team_ids", type = Long.class))
                @Filter(name = "Customer.obj.team_ids", condition = "team_id IN (:team_ids)")
                """, "@QList Long team_id; @Q(name = \"other\") String name;");
        List<V3FilterAnalysis.Finding> results = V3FilterAnalysis.inspect(entity);
        assertTrue(results.toString(), results.get(0).matching());
        assertEquals("obj.team_ids", results.get(0).queryParameter());
        assertFalse(results.get(1).matching());
    }

    @Test
    public void refusesAmbiguousAnnotationsAndConstantNames() {
        var wildcard = Roaster.parse(JavaClassSource.class, """
                package example;
                import it.ness.queryable.annotations.*;
                import org.hibernate.annotations.*;
                @FilterDef(name = "Customer.obj.code", parameters = @ParamDef(name = "code", type = String.class))
                @Filter(name = "Customer.obj.code", condition = "code = :code")
                class Customer { @Q String code; }
                """);
        assertFalse(V3FilterAnalysis.inspect(wildcard).get(0).matching());
        var constant = entity("", "@Q(prefix = PREFIX) String code;");
        assertFalse(V3FilterAnalysis.inspect(constant).get(0).matching());
    }

    @Test
    public void doesNotTreatExtensionAnnotationsAsLegacy() {
        var entity = Roaster.parse(JavaClassSource.class, """
                package example;
                import io.quarkiverse.queryable.runtime.Q;
                import io.quarkiverse.queryable.runtime.QList;
                class Customer { @Q String code; @QList Long id; }
                """);
        assertTrue(V3FilterAnalysis.inspect(entity).isEmpty());
    }

    @Test
    public void doesNotProposeAmbiguousQueryParameterMappings() {
        var entity = entity("""
                @FilterDef(name = "Customer.obj.ids", parameters = @ParamDef(name = "ids", type = Long.class))
                @Filter(name = "Customer.obj.ids", condition = "id IN (:ids)")
                """, "@QList Long id; @Q Long ids;");
        List<V3FilterAnalysis.Finding> results = V3FilterAnalysis.inspect(entity);
        assertEquals(2, results.size());
        assertTrue(results.stream().noneMatch(V3FilterAnalysis.Finding::matching));
        assertTrue(results.get(0).reason().contains("same query parameter"));
    }

    private JavaClassSource entity(String annotations, String fields) {
        return Roaster.parse(JavaClassSource.class, """
                package example;
                import it.ness.queryable.annotations.Q;
                import it.ness.queryable.annotations.QLike;
                import it.ness.queryable.annotations.QList;
                import it.ness.queryable.annotations.QPreserveFilters;
                import org.hibernate.annotations.Filter;
                import org.hibernate.annotations.FilterDef;
                import org.hibernate.annotations.FilterDefs;
                import org.hibernate.annotations.ParamDef;
                """ + annotations + "\nclass Customer { " + fields + " }");
    }
}

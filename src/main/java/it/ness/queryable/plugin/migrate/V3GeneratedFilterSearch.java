package it.ness.queryable.plugin.migrate;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.util.JavacTask;
import it.ness.queryable.model.v3.FilterDefBase;
import it.ness.queryable.model.v3.QFilterDef;
import it.ness.queryable.model.v3.QLikeFilterDef;
import it.ness.queryable.model.v3.QListFilterDef;
import org.apache.maven.plugin.logging.SystemStreamLog;
import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.source.JavaClassSource;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class V3GeneratedFilterSearch {
    static String helperReturn(JavaClassSource entity, JavaClassSource service) throws IOException {
        return helperReturn(entity, service, List.of());
    }

    static String helperReturn(JavaClassSource entity, JavaClassSource service, List<String> extraStatements) throws IOException {
        var searches = service.getMethods().stream().filter(method -> method.getName().equals("getSearch")).toList();
        if (searches.size() != 1 || searches.get(0).getParameters().size() != 1
                || !searches.get(0).getParameters().get(0).getName().equals("orderBy")
                || searches.get(0).getBody() == null) return null;
        var findings = V3FilterAnalysis.inspect(entity);
        if (findings.stream().anyMatch(finding -> !finding.matching())) return null;
        List<String> expected = new ArrayList<>();
        var log = new SystemStreamLog();
        for (var field : entity.getFields()) {
            for (FilterDefBase generator : List.of(new QFilterDef(log), new QLikeFilterDef(log), new QListFilterDef(log))) {
                var definition = generator.parseQFilterDef(entity.getName(), field, false);
                if (definition != null) {
                    if (definition instanceof QListFilterDef) {
                        definition.addAnnotationToModelClass(Roaster.parse(JavaClassSource.class, entity.toUnformattedString()));
                    }
                    for (StatementTree statement : statements(definition.getSearchMethod())) {
                        expected.add(statement.toString());
                    }
                }
            }
        }
        if (expected.size() != findings.size() || new HashSet<>(expected).size() != expected.size()) return null;
        for (String extra : extraStatements) {
            var parsed = statements(extra);
            if (parsed.size() != 1) return null;
            expected.add(parsed.get(0).toString());
        }
        if (new HashSet<>(expected).size() != expected.size()) return null;
        List<? extends StatementTree> actual = statements(searches.get(0).getBody());
        List<? extends StatementTree> prefix = statements("PanacheQuery<" + entity.getName() + "> search; "
                + "Sort sort = sort(orderBy); if (sort != null) { search = " + entity.getName()
                + ".find(null, sort); } else { search = " + entity.getName() + ".find(null); }");
        if (actual.size() != prefix.size() + expected.size() + 1) return null;
        for (int i = 0; i < prefix.size(); i++) {
            if (!actual.get(i).toString().equals(prefix.get(i).toString())) return null;
        }
        Set<String> remaining = new HashSet<>(expected);
        for (int i = prefix.size(); i < actual.size() - 1; i++) {
            if (!remaining.remove(actual.get(i).toString())) return null;
        }
        return remaining.isEmpty() ? actual.get(actual.size() - 1).toString() : null;
    }

    private static List<? extends StatementTree> statements(String body) throws IOException {
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IllegalArgumentException("A JDK compiler is required to analyze generated search");
        JavaFileObject file = new SimpleJavaFileObject(URI.create("string:///SearchCheck.java"), JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return "class SearchCheck { void check() { " + body + " } }";
            }
        };
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var manager = compiler.getStandardFileManager(diagnostics, null, null)) {
            var task = (JavacTask) compiler.getTask(null, manager, diagnostics, List.of("-proc:none"), null, List.of(file));
            var units = task.parse().iterator();
            if (!units.hasNext()) return List.of();
            var unit = units.next();
            if (diagnostics.getDiagnostics().stream().anyMatch(d -> d.getKind() == Diagnostic.Kind.ERROR)) return List.of();
            var type = (ClassTree) unit.getTypeDecls().get(0);
            var method = (MethodTree) type.getMembers().get(0);
            return List.copyOf(method.getBody().getStatements());
        }
    }
}

package it.ness.queryable.plugin.migrate;

import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.source.JavaClassSource;
import org.jboss.forge.roaster.model.source.MethodSource;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Prepares lifecycle annotations for methods whose existing behavior can be
 * retained when a service becomes a Queryable resource.
 */
final class V3LifecycleMigration {
    private static final String EXTENSION = "io.quarkiverse.queryable.runtime.";
    private static final Map<String, String> PRE_ACTIONS = Map.of(
            "prePersist", "PrePersist",
            "preUpdate", "PreUpdate");
    private static final Set<String> OTHER_ACTIONS = Set.of(
            "afterPersist", "postPersist", "postUpdate", "preDelete", "postDelete", "postFetch", "postList");

    record Result(String source, List<String> blockers, int converted) {
        boolean ready() {
            return blockers.isEmpty();
        }
    }

    static Result prepare(JavaClassSource original) {
        List<String> blockers = new ArrayList<>();
        List<String> actions = new ArrayList<>();
        for (MethodSource<JavaClassSource> method : original.getMethods()) {
            String annotation = PRE_ACTIONS.get(method.getName());
            if (annotation == null) {
                if (OTHER_ACTIONS.contains(method.getName())) {
                    blockers.add("Lifecycle method requires explicit migration: " + method.getName());
                }
                continue;
            }
            if (method.isStatic() || method.isAbstract() || method.getBody() == null
                    || method.getAnnotation("Override") == null || method.getParameters().size() != 1
                    || !method.getThrownExceptions().isEmpty()) {
                blockers.add("Unsupported lifecycle signature: " + method.getName());
                continue;
            }
            String parameterType = method.getParameters().get(0).getType().getQualifiedName();
            if (method.getName().equals("prePersist") && !method.isReturnTypeVoid()) {
                blockers.add("prePersist must return void");
                continue;
            }
            if (method.getName().equals("preUpdate")
                    && (method.isReturnTypeVoid()
                    || !parameterType.equals(method.getReturnType().getQualifiedName())
                    || !returnsOriginalParameter(method))) {
                blockers.add("preUpdate may replace its entity; a callback cannot preserve its return value");
                continue;
            }
            var existing = method.getAnnotation(annotation);
            if (existing != null && !existing.getQualifiedName().equals(EXTENSION + annotation)) {
                blockers.add("Conflicting lifecycle annotation on " + method.getName());
                continue;
            }
            if (original.getImports().stream().anyMatch(imported ->
                    imported.getQualifiedName().endsWith("." + annotation)
                            && !imported.getQualifiedName().equals(EXTENSION + annotation))) {
                blockers.add("Conflicting import for " + annotation);
                continue;
            }
            actions.add(method.getName());
        }
        if (!blockers.isEmpty()) {
            return new Result(null, List.copyOf(blockers), 0);
        }
        JavaClassSource migrated = Roaster.parse(JavaClassSource.class, original.toUnformattedString());
        for (String action : actions) {
            MethodSource<JavaClassSource> method = migrated.getMethods().stream()
                    .filter(candidate -> candidate.getName().equals(action)).findFirst().orElseThrow();
            String annotation = PRE_ACTIONS.get(action);
            if (method.getAnnotation(annotation) == null) {
                migrated.addImport(EXTENSION + annotation);
                method.addAnnotation(annotation);
            }
        }
        return new Result(migrated.toString(), List.of(), actions.size());
    }

    static boolean returnsOriginalParameter(MethodSource<JavaClassSource> method) {
        String parameter = method.getParameters().get(0).getName();
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("A JDK is required to inspect lifecycle methods");
        }
        String source = "class LifecycleCheck { Object check(Object " + parameter + ") {"
                + method.getBody() + "} }";
        JavaFileObject file = new SimpleJavaFileObject(URI.create("string:///LifecycleCheck.java"),
                JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return source;
            }
        };
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        MethodTree parsed;
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, null)) {
            JavacTask task = (JavacTask) compiler.getTask(null, fileManager, diagnostics,
                    List.of("-proc:none"), null, List.of(file));
            var unit = task.parse().iterator().next();
            if (diagnostics.getDiagnostics().stream().anyMatch(d -> d.getKind() == Diagnostic.Kind.ERROR)) {
                return false;
            }
            ClassTree type = (ClassTree) unit.getTypeDecls().get(0);
            parsed = (MethodTree) type.getMembers().get(0);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot parse lifecycle method", e);
        }
        boolean[] valid = {true};
        boolean[] returned = {false};
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitAssignment(AssignmentTree node, Void unused) {
                inspectAssignment(node.getVariable());
                return super.visitAssignment(node, unused);
            }

            @Override
            public Void visitCompoundAssignment(CompoundAssignmentTree node, Void unused) {
                inspectAssignment(node.getVariable());
                return super.visitCompoundAssignment(node, unused);
            }

            private void inspectAssignment(ExpressionTree target) {
                while (target instanceof ParenthesizedTree parenthesized) {
                    target = parenthesized.getExpression();
                }
                if (target instanceof IdentifierTree name && name.getName().contentEquals(parameter)) {
                    valid[0] = false;
                }
            }

            @Override
            public Void visitReturn(ReturnTree node, Void unused) {
                returned[0] = true;
                if (!(node.getExpression() instanceof IdentifierTree name)
                        || !name.getName().contentEquals(parameter)) {
                    valid[0] = false;
                }
                return super.visitReturn(node, unused);
            }

            @Override
            public Void visitLambdaExpression(LambdaExpressionTree node, Void unused) {
                return null;
            }

            @Override
            public Void visitClass(ClassTree node, Void unused) {
                return null;
            }
        }.scan(parsed.getBody(), null);
        return valid[0] && returned[0];
    }
}

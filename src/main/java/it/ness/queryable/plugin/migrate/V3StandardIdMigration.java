package it.ness.queryable.plugin.migrate;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.source.JavaClassSource;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class V3StandardIdMigration {
    private record Replacement(int start, int end, String text) {}

    static String removeIfStandard(Path root, JavaClassSource entity, String serviceSource) throws IOException {
        JavaClassSource service = Roaster.parse(JavaClassSource.class, serviceSource);
        var methods = service.getMethods().stream().filter(m -> m.getName().equals("getId")).toList();
        if (methods.size() != 1) return serviceSource;
        var method = methods.get(0);
        if (method.isStatic() || method.isAbstract() || method.getParameters().size() != 1
                || !method.getAnnotations().isEmpty() || !method.getThrownExceptions().isEmpty()
                || !method.getParameters().get(0).getType().getQualifiedName().equals(entity.getQualifiedName())) {
            return serviceSource;
        }

        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IllegalStateException("A JDK is required to inspect getId");
        JavaFileObject file = new SimpleJavaFileObject(URI.create("string:///Service.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return serviceSource;
            }
        };
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager manager = compiler.getStandardFileManager(diagnostics, null, null)) {
            JavacTask task = (JavacTask) compiler.getTask(null, manager, diagnostics,
                    List.of("-proc:none"), null, List.of(file));
            var unit = task.parse().iterator().next();
            if (diagnostics.getDiagnostics().stream().anyMatch(d -> d.getKind() == Diagnostic.Kind.ERROR)) {
                throw new IOException("Cannot parse migrated service " + service.getQualifiedName());
            }
            ClassTree type = (ClassTree) unit.getTypeDecls().stream()
                    .filter(t -> t instanceof ClassTree).findFirst().orElseThrow();
            var declaration = type.getMembers().stream().filter(m -> m instanceof MethodTree candidate
                    && candidate.getName().contentEquals("getId")).map(m -> (MethodTree) m).findFirst().orElseThrow();
            if (declaration.getBody() == null || declaration.getBody().getStatements().size() != 1
                    || !(declaration.getBody().getStatements().get(0) instanceof ReturnTree returned)) return serviceSource;
            var expression = returned.getExpression();
            while (expression instanceof ParenthesizedTree parenthesized) expression = parenthesized.getExpression();
            if (!(expression instanceof MemberSelectTree select)
                    || !(select.getExpression() instanceof IdentifierTree parameter)
                    || !parameter.getName().contentEquals(method.getParameters().get(0).getName())) return serviceSource;
            String fieldName = select.getIdentifier().toString();
            if (!isIdField(root, entity, fieldName, method.getReturnType().getQualifiedName())) return serviceSource;

            SourcePositions positions = Trees.instance(task).getSourcePositions();
            List<Replacement> replacements = new ArrayList<>();
            boolean[] safe = {true};
            new TreeScanner<Void, Integer>() {
                @Override
                public Void visitClass(ClassTree node, Integer depth) {
                    return super.visitClass(node, depth + 1);
                }

                @Override
                public Void visitMethod(MethodTree node, Integer depth) {
                    return node == declaration ? null : super.visitMethod(node, depth);
                }

                @Override
                public Void visitMethodInvocation(MethodInvocationTree node, Integer depth) {
                    var target = node.getMethodSelect();
                    boolean simple = target instanceof IdentifierTree id && id.getName().contentEquals("getId");
                    boolean member = target instanceof MemberSelectTree memberSelect
                            && memberSelect.getIdentifier().contentEquals("getId");
                    if (simple || member) {
                        boolean onThis = simple || ((MemberSelectTree) target).getExpression() instanceof IdentifierTree id
                                && id.getName().contentEquals("this");
                        if (!onThis || depth != 1 || node.getArguments().size() != 1
                                || !(node.getArguments().get(0) instanceof IdentifierTree)) {
                            safe[0] = false;
                        } else {
                            var argument = node.getArguments().get(0);
                            int start = (int) positions.getStartPosition(unit, node);
                            int end = (int) positions.getEndPosition(unit, node);
                            int argStart = (int) positions.getStartPosition(unit, argument);
                            int argEnd = (int) positions.getEndPosition(unit, argument);
                            if (start < 0 || end < 0 || argStart < 0 || argEnd < 0) safe[0] = false;
                            else replacements.add(new Replacement(start, end,
                                    "(" + serviceSource.substring(argStart, argEnd) + ")." + fieldName));
                        }
                        node.getArguments().forEach(arg -> scan(arg, depth));
                        return null;
                    }
                    return super.visitMethodInvocation(node, depth);
                }

                @Override
                public Void visitMemberReference(MemberReferenceTree node, Integer depth) {
                    if (node.getName().contentEquals("getId")) safe[0] = false;
                    return super.visitMemberReference(node, depth);
                }
            }.scan(type, 0);
            replacements.sort(Comparator.comparingInt(Replacement::start).reversed());
            StringBuilder updated = new StringBuilder(serviceSource);
            int previous = serviceSource.length();
            for (Replacement replacement : replacements) {
                if (replacement.end() > previous) safe[0] = false;
                previous = replacement.start();
            }
            if (!safe[0]) return serviceSource;
            for (Replacement replacement : replacements) {
                updated.replace(replacement.start(), replacement.end(), replacement.text());
            }
            JavaClassSource result = Roaster.parse(JavaClassSource.class, updated.toString());
            result.removeMethod(result.getMethods().stream().filter(m -> m.getName().equals("getId"))
                    .findFirst().orElseThrow());
            return result.toString();
        }
    }

    private static boolean isIdField(Path root, JavaClassSource entity, String name, String returnType) throws IOException {
        Set<String> visited = new HashSet<>();
        JavaClassSource current = entity;
        while (current != null && visited.add(current.getQualifiedName())) {
            var field = current.getField(name);
            if (field != null) {
                return field.getAnnotation("jakarta.persistence.Id") != null
                        && field.getType().getQualifiedName().equals(returnType);
            }
            String parent = current.getSuperType();
            if ("io.quarkus.hibernate.orm.panache.PanacheEntity".equals(parent)) {
                return name.equals("id") && returnType.equals("java.lang.Long");
            }
            current = V3ResourceFilterMigration.readClass(root, parent);
        }
        return false;
    }
}

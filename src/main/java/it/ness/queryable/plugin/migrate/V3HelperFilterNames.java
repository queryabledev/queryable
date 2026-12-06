package it.ness.queryable.plugin.migrate;

import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import org.jboss.forge.roaster.model.source.JavaClassSource;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

final class V3HelperFilterNames {
    private record Call(String caller, MethodInvocationTree invocation) {}
    private record FilterCall(String method, ExpressionTree name) {}

    static boolean safe(String source, JavaClassSource entity, Set<String> queryMethods) throws IOException {
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IllegalArgumentException("A JDK compiler is required to analyze filter helpers");
        JavaFileObject file = new SimpleJavaFileObject(URI.create("string:///HelperCheck.java"), JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) { return source; }
        };
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        Map<String, MethodTree> methods = new HashMap<>();
        Map<String, List<Call>> callers = new HashMap<>();
        List<FilterCall> filters = new ArrayList<>();
        boolean[] valid = {true};
        try (var manager = compiler.getStandardFileManager(diagnostics, null, null)) {
            var task = (JavacTask) compiler.getTask(null, manager, diagnostics, List.of("-proc:none"), null, List.of(file));
            var units = task.parse().iterator();
            if (!units.hasNext()) return false;
            var unit = units.next();
            if (diagnostics.getDiagnostics().stream().anyMatch(d -> d.getKind() == Diagnostic.Kind.ERROR)) return false;
            if (!(unit.getTypeDecls().get(0) instanceof ClassTree type)) return false;
            for (var member : type.getMembers()) {
                if (!(member instanceof MethodTree method) || method.getBody() == null) continue;
                String methodName = method.getName().toString();
                if (methods.putIfAbsent(methodName, method) != null) return false;
                Set<String> parameters = method.getParameters().stream()
                        .map(parameter -> parameter.getName().toString()).collect(Collectors.toSet());
                new TreeScanner<Void, Void>() {
                    private void checkAssignment(ExpressionTree expression) {
                        if (expression instanceof IdentifierTree identifier
                                && parameters.contains(identifier.getName().toString())) valid[0] = false;
                    }

                    @Override public Void visitAssignment(AssignmentTree assignment, Void unused) {
                        checkAssignment(assignment.getVariable());
                        return super.visitAssignment(assignment, unused);
                    }

                    @Override public Void visitCompoundAssignment(CompoundAssignmentTree assignment, Void unused) {
                        checkAssignment(assignment.getVariable());
                        return super.visitCompoundAssignment(assignment, unused);
                    }

                    @Override public Void visitUnary(UnaryTree unary, Void unused) {
                        if (Set.of(Tree.Kind.PREFIX_INCREMENT, Tree.Kind.PREFIX_DECREMENT,
                                Tree.Kind.POSTFIX_INCREMENT, Tree.Kind.POSTFIX_DECREMENT).contains(unary.getKind())) {
                            checkAssignment(unary.getExpression());
                        }
                        return super.visitUnary(unary, unused);
                    }

                    @Override public Void visitMethodInvocation(MethodInvocationTree invocation, Void unused) {
                        if (invocation.getMethodSelect() instanceof IdentifierTree target) {
                            callers.computeIfAbsent(target.getName().toString(), ignored -> new ArrayList<>())
                                    .add(new Call(methodName, invocation));
                        } else if (queryMethods.contains(methodName)
                                && invocation.getMethodSelect() instanceof MemberSelectTree select
                                && select.getIdentifier().contentEquals("filter")
                                && select.getExpression() instanceof IdentifierTree receiver
                                && !method.getParameters().isEmpty()
                                && receiver.getName().contentEquals(method.getParameters().get(0).getName())
                                && !invocation.getArguments().isEmpty()) {
                            filters.add(new FilterCall(methodName, invocation.getArguments().get(0)));
                        }
                        return super.visitMethodInvocation(invocation, unused);
                    }
                }.scan(method.getBody(), null);
            }
        }
        if (!valid[0]) return false;
        Set<String> generated = V3FilterAnalysis.inspect(entity).stream()
                .filter(V3FilterAnalysis.Finding::matching).map(V3FilterAnalysis.Finding::filter).collect(Collectors.toSet());
        for (FilterCall filter : filters) {
            Set<String> names = resolveStrings(filter.method(), filter.name(), methods, callers, new HashSet<>());
            if (names == null || names.isEmpty()) return false;
            for (String name : names) {
                if (generated.contains(name)) return false;
                boolean definition = entity.getAnnotations().stream().anyMatch(annotation ->
                        annotation.getQualifiedName().equals("org.hibernate.annotations.FilterDef")
                                && name.equals(annotation.getStringValue("name")));
                boolean mapping = entity.getAnnotations().stream().anyMatch(annotation ->
                        annotation.getQualifiedName().equals("org.hibernate.annotations.Filter")
                                && name.equals(annotation.getStringValue("name")));
                if (!definition || !mapping) return false;
            }
        }
        return true;
    }

    private static Set<String> resolveStrings(String methodName, ExpressionTree expression, Map<String, MethodTree> methods,
                                               Map<String, List<Call>> callers, Set<String> visiting) {
        if (expression instanceof LiteralTree literal && literal.getValue() instanceof String value) return Set.of(value);
        if (expression instanceof BinaryTree binary && binary.getKind() == Tree.Kind.PLUS) {
            Set<String> left = resolveStrings(methodName, binary.getLeftOperand(), methods, callers, visiting);
            Set<String> right = resolveStrings(methodName, binary.getRightOperand(), methods, callers, visiting);
            if (left == null || right == null || (long) left.size() * right.size() > 1024) return null;
            Set<String> result = new HashSet<>();
            for (String prefix : left) for (String suffix : right) result.add(prefix + suffix);
            return result;
        }
        if (!(expression instanceof IdentifierTree identifier)) return null;
        MethodTree method = methods.get(methodName);
        if (method == null) return null;
        int index = -1;
        for (int i = 0; i < method.getParameters().size(); i++) {
            if (method.getParameters().get(i).getName().contentEquals(identifier.getName())) index = i;
        }
        String key = methodName + ":" + identifier.getName();
        if (index < 0 || !visiting.add(key)) return null;
        Set<String> result = new HashSet<>();
        for (Call call : callers.getOrDefault(methodName, List.of())) {
            if (call.invocation().getArguments().size() <= index) return null;
            Set<String> values = resolveStrings(call.caller(), call.invocation().getArguments().get(index),
                    methods, callers, visiting);
            if (values == null) return null;
            result.addAll(values);
        }
        visiting.remove(key);
        return result.isEmpty() ? null : result;
    }
}

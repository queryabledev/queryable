package it.ness.queryable.plugin.migrate;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Prepares a POM rewrite without writing it. This is only one part of a migration.
 */
final class PomMigration {
    private static final String MAVEN = "http://maven.apache.org/POM/4.0.0";
    private static final String LEGACY_GROUP = "it.n-ess.queryable";
    private static final String LEGACY_ARTIFACT = "queryable-maven-plugin";
    private static final String EXTENSION_GROUP = "io.quarkiverse.queryable";
    private static final String EXTENSION_ARTIFACT = "quarkus-queryable";

    record Result(String source, List<String> blockers) {
        boolean ready() {
            return blockers.isEmpty();
        }
    }

    static Result prepare(String source, String quarkusVersion) throws IOException {
        String extensionVersion = switch (quarkusVersion == null ? "" : quarkusVersion) {
            case "3.40.1" -> "3.18";
            case "4.0.1" -> "4.0.6";
            default -> null;
        };
        List<String> blockers = new ArrayList<>();
        if (extensionVersion == null) {
            blockers.add("No verified extension/platform version pair for " + quarkusVersion);
        }
        Document document = parse(source);
        Element root = document.getDocumentElement();
        if (!"project".equals(root.getLocalName()) || !MAVEN.equals(root.getNamespaceURI())) {
            throw new IOException("Expected a Maven POM with the standard namespace");
        }
        if (child(root, "parent") != null || child(root, "modules") != null) {
            blockers.add("Parent and multi-module POMs require manual review");
        }
        for (String name : List.of("parent", "modules", "dependencies", "dependencyManagement", "build", "profiles")) {
            if (children(root, name).size() > 1) {
                blockers.add("Duplicate POM section requires manual review: " + name);
            }
        }
        verifyPlatformBom(root, quarkusVersion, blockers);
        Element dependencies = child(root, "dependencies");
        List<Element> legacyDependencies = matching(dependencies, "dependency", LEGACY_GROUP, LEGACY_ARTIFACT);
        List<Element> extensionDependencies = matching(dependencies, "dependency", EXTENSION_GROUP, EXTENSION_ARTIFACT);
        Element build = child(root, "build");
        Element plugins = child(build, "plugins");
        List<Element> legacyPlugins = matching(plugins, "plugin", LEGACY_GROUP, LEGACY_ARTIFACT);
        if (legacyPlugins.size() != 1 || legacyDependencies.size() > 1 || extensionDependencies.size() > 1) {
            blockers.add("Expected exactly one local legacy plugin and at most one matching dependency");
        }
        if (containsQueryable(child(root, "dependencyManagement"))
                || containsQueryable(child(build, "pluginManagement"))
                || containsQueryable(child(root, "profiles"))) {
            blockers.add("Queryable in dependency management, plugin management or profiles requires manual review");
        }
        if (!extensionDependencies.isEmpty()) {
            String existing = text(extensionDependencies.get(0), "version");
            if (!extensionVersionEquals(extensionVersion, existing)) {
                blockers.add("Existing extension version requires manual review: " + existing);
            }
        }
        if (legacyPlugins.size() == 1) {
            Element plugin = legacyPlugins.get(0);
            if (child(plugin, "dependencies") != null) {
                blockers.add("Legacy plugin dependencies require manual review");
            }
            Element executions = child(plugin, "executions");
            for (Element execution : children(executions, "execution")) {
                Element goals = child(execution, "goals");
                for (Element goal : children(goals, "goal")) {
                    if (!"source".equals(goal.getTextContent().trim())) {
                        blockers.add("Legacy goal requires manual review: " + goal.getTextContent().trim());
                    }
                }
            }
        }
        if (!blockers.isEmpty()) {
            return new Result(null, List.copyOf(blockers));
        }
        for (Element dependency : legacyDependencies) {
            dependencies.removeChild(dependency);
        }
        for (Element dependency : List.copyOf(children(dependencies, "dependency"))) {
            if (!"io.quarkus".equals(text(dependency, "groupId"))) {
                continue;
            }
            String artifact = text(dependency, "artifactId");
            if ("quarkus-resteasy-multipart".equals(artifact)) {
                dependencies.removeChild(dependency);
            } else if ("quarkus-resteasy".equals(artifact)
                    || "quarkus-resteasy-jackson".equals(artifact)
                    || "quarkus-resteasy-jsonb".equals(artifact)) {
                String replacement = artifact.replace("quarkus-resteasy", "quarkus-rest");
                boolean alreadyDeclared = children(dependencies, "dependency").stream().anyMatch(candidate ->
                        "io.quarkus".equals(text(candidate, "groupId"))
                                && replacement.equals(text(candidate, "artifactId")));
                if (alreadyDeclared) {
                    dependencies.removeChild(dependency);
                } else {
                    child(dependency, "artifactId").setTextContent(replacement);
                }
            }
        }
        plugins.removeChild(legacyPlugins.get(0));
        if (extensionDependencies.isEmpty()) {
            if (dependencies == null) {
                dependencies = document.createElementNS(MAVEN, "dependencies");
                if (build == null) {
                    insert(root, dependencies, "    ");
                } else {
                    root.insertBefore(dependencies, build);
                    root.insertBefore(document.createTextNode("\n    "), build);
                }
            }
            Element extension = document.createElementNS(MAVEN, "dependency");
            appendTextElement(document, extension, "groupId", EXTENSION_GROUP);
            appendTextElement(document, extension, "artifactId", EXTENSION_ARTIFACT);
            appendTextElement(document, extension, "version", extensionVersion);
            extension.appendChild(document.createTextNode("\n        "));
            insert(dependencies, extension, "        ");
        }
        return new Result(serialize(document), List.of());
    }

    private static void verifyPlatformBom(Element root, String version, List<String> blockers) {
        Element management = child(root, "dependencyManagement");
        Element managedDependencies = child(management, "dependencies");
        List<Element> platformBoms = new ArrayList<>();
        Set<String> platformProperties = new HashSet<>(List.of("quarkus.platform.version", "quarkus.version"));
        for (Element dependency : children(managedDependencies, "dependency")) {
            String artifact = resolveProperty(root, text(dependency, "artifactId"));
            if ("import".equals(text(dependency, "scope")) && (artifact == null || artifact.contains("${"))) {
                blockers.add("Imported BOM coordinates cannot be resolved from local properties");
            }
            if ("quarkus-bom".equals(artifact)) {
                platformBoms.add(dependency);
                for (String coordinate : List.of("groupId", "artifactId", "version")) {
                    String raw = text(dependency, coordinate);
                    if (raw != null && raw.startsWith("${") && raw.endsWith("}")) {
                        platformProperties.add(raw.substring(2, raw.length() - 1));
                    }
                }
            }
        }
        if (platformBoms.size() != 1) {
            blockers.add("Expected exactly one explicitly declared Quarkus platform BOM");
        } else {
            Element bom = platformBoms.get(0);
            String group = resolveProperty(root, text(bom, "groupId"));
            String declaredVersion = resolveProperty(root, text(bom, "version"));
            if (!"io.quarkus.platform".equals(group)
                    || !"pom".equals(text(bom, "type"))
                    || !"import".equals(text(bom, "scope"))
                    || version == null || !version.equals(declaredVersion)) {
                blockers.add("Quarkus platform BOM coordinates or version cannot be verified");
            }
        }
        Element profiles = child(root, "profiles");
        for (Element profile : children(profiles, "profile")) {
            Element properties = child(profile, "properties");
            if (child(profile, "dependencyManagement") != null
                    || platformProperties.stream().anyMatch(name -> child(properties, name) != null)) {
                blockers.add("Profile dependency management or properties may change the platform BOM");
                break;
            }
        }
    }

    private static String resolveProperty(Element root, String value) {
        if (value == null || !value.startsWith("${") || !value.endsWith("}")) {
            return value;
        }
        Element properties = child(root, "properties");
        String name = value.substring(2, value.length() - 1);
        String resolved = text(properties, name);
        return resolved == null || resolved.contains("${") ? null : resolved;
    }

    private static boolean extensionVersionEquals(String expected, String existing) {
        return expected != null && expected.equals(existing);
    }

    private static Document parse(String source) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler() {
                @Override
                public void error(SAXParseException exception) throws SAXException {
                    throw exception;
                }

                @Override
                public void fatalError(SAXParseException exception) throws SAXException {
                    throw exception;
                }
            });
            return builder.parse(new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)));
        } catch (ParserConfigurationException | SAXException e) {
            throw new IOException("Cannot safely parse Maven POM", e);
        }
    }

    private static String serialize(Document document) throws IOException {
        try {
            TransformerFactory factory = TransformerFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
            var transformer = factory.newTransformer();
            transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            transformer.setOutputProperty(OutputKeys.INDENT, "no");
            StringWriter output = new StringWriter();
            transformer.transform(new DOMSource(document), new StreamResult(output));
            return output.toString();
        } catch (TransformerException e) {
            throw new IOException("Cannot prepare Maven POM", e);
        }
    }

    private static boolean containsQueryable(Element element) {
        if (element == null) {
            return false;
        }
        for (String name : List.of("plugin", "dependency")) {
            var nodes = element.getElementsByTagNameNS(MAVEN, name);
            for (int i = 0; i < nodes.getLength(); i++) {
                Element candidate = (Element) nodes.item(i);
                if (coordinates(candidate, LEGACY_GROUP, LEGACY_ARTIFACT)
                        || coordinates(candidate, EXTENSION_GROUP, EXTENSION_ARTIFACT)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<Element> matching(Element container, String name, String group, String artifact) {
        return children(container, name).stream().filter(element -> coordinates(element, group, artifact)).toList();
    }

    private static boolean coordinates(Element element, String group, String artifact) {
        return group.equals(text(element, "groupId")) && artifact.equals(text(element, "artifactId"));
    }

    private static String text(Element element, String name) {
        Element child = child(element, name);
        return child == null ? null : child.getTextContent().trim();
    }

    private static Element child(Element parent, String name) {
        List<Element> children = children(parent, name);
        return children.size() == 1 ? children.get(0) : null;
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> result = new ArrayList<>();
        if (parent != null) {
            for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (node instanceof Element element && MAVEN.equals(element.getNamespaceURI())
                        && name.equals(element.getLocalName())) {
                    result.add(element);
                }
            }
        }
        return result;
    }

    private static void appendTextElement(Document document, Element parent, String name, String value) {
        parent.appendChild(document.createTextNode("\n            "));
        Element child = document.createElementNS(MAVEN, name);
        child.setTextContent(value);
        parent.appendChild(child);
    }

    private static void insert(Element parent, Element child, String indentation) {
        Node trailing = parent.getLastChild();
        Node before = trailing != null && trailing.getNodeType() == Node.TEXT_NODE
                && trailing.getTextContent().isBlank() ? trailing : null;
        parent.insertBefore(parent.getOwnerDocument().createTextNode("\n" + indentation), before);
        parent.insertBefore(child, before);
    }
}

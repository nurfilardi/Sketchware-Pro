package pro.sketchware.utility;

import android.util.Log;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXParseException;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

public final class ManifestMerger {

    private static final String TAG = "ManifestMerger";
    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";

    private ManifestMerger() {
    }

    public static String merge(String custom, String generated) {
        if (custom == null || custom.trim().isEmpty()) return generated;
        if (generated == null || generated.trim().isEmpty()) return custom;

        try {
            Document customDoc = parse(custom);
            Document generatedDoc = parse(generated);
            Element customRoot = customDoc.getDocumentElement();
            Element generatedRoot = generatedDoc.getDocumentElement();

            if (!"manifest".equals(customRoot.getTagName())) return custom;

            mergeAttributes(customRoot, generatedRoot);
            mergeManifestChildren(customRoot, generatedRoot);
            return serialize(customDoc);
        } catch (Exception e) {
            Log.w(TAG, "Unable to merge manifests, using custom manifest as-is", e);
            return custom;
        }
    }

    public static List<Issue> validate(String manifest, String packageName) {
        List<Issue> issues = new ArrayList<>();
        if (manifest == null || manifest.trim().isEmpty()) {
            issues.add(new Issue(true, "Manifest kosong"));
            return issues;
        }

        Document document;
        try {
            document = parse(manifest);
        } catch (SAXParseException e) {
            issues.add(new Issue(true, "XML tidak valid di baris " + e.getLineNumber() + ": " + e.getMessage()));
            return issues;
        } catch (Exception e) {
            issues.add(new Issue(true, "XML tidak valid: " + e.getMessage()));
            return issues;
        }

        Element root = document.getDocumentElement();
        if (!"manifest".equals(root.getTagName())) {
            issues.add(new Issue(true, "Elemen akar harus <manifest>, ditemukan <" + root.getTagName() + ">"));
        }

        String declaredPackage = root.getAttribute("package");
        if (declaredPackage.isEmpty()) {
            issues.add(new Issue(false, "Atribut package tidak dideklarasikan"));
        } else if (packageName != null && !packageName.isEmpty() && !packageName.equals(declaredPackage)) {
            issues.add(new Issue(false, "package \"" + declaredPackage + "\" berbeda dengan project \"" + packageName + "\""));
        }

        Element application = firstChild(root, "application");
        if (application == null) {
            issues.add(new Issue(true, "Tidak ada elemen <application>"));
        }

        int launcherCount = 0;
        Map<String, String> componentNames = new LinkedHashMap<>();
        Set<String> permissions = new LinkedHashSet<>();
        int targetSdk = readTargetSdk(root);

        NodeList rootChildren = root.getChildNodes();
        for (int i = 0; i < rootChildren.getLength(); i++) {
            Node node = rootChildren.item(i);
            if (!(node instanceof Element element)) continue;
            String tag = element.getTagName();
            if ("uses-permission".equals(tag) || "uses-permission-sdk-23".equals(tag)) {
                String name = androidAttribute(element, "name");
                if (name.isEmpty()) {
                    issues.add(new Issue(false, "<uses-permission> tanpa android:name"));
                } else if (!permissions.add(name)) {
                    issues.add(new Issue(false, "Izin duplikat: " + name));
                }
            }
        }

        if (application != null) {
            NodeList children = application.getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                Node node = children.item(i);
                if (!(node instanceof Element element)) continue;
                String tag = element.getTagName();
                if (!isComponentTag(tag)) continue;
                String name = androidAttribute(element, "name");
                if (name.isEmpty()) {
                    issues.add(new Issue(true, "<" + tag + "> tanpa android:name"));
                    continue;
                }
                if (componentNames.containsKey(name)) {
                    issues.add(new Issue(false, "Komponen duplikat: " + name));
                } else {
                    componentNames.put(name, tag);
                }

                boolean hasIntentFilter = firstChild(element, "intent-filter") != null;
                if (hasIntentFilter && !element.hasAttributeNS(ANDROID_NS, "exported")) {
                    if (targetSdk >= 31) {
                        issues.add(new Issue(true, name + " punya intent-filter tetapi tidak punya android:exported (targetSdk " + targetSdk + ")"));
                    } else {
                        issues.add(new Issue(false, name + " punya intent-filter tetapi tidak punya android:exported"));
                    }
                }
                if (isLauncher(element)) launcherCount++;
            }
        }

        if (launcherCount == 0) {
            issues.add(new Issue(true, "Tidak ada activity launcher (MAIN + LAUNCHER)"));
        } else if (launcherCount > 1) {
            issues.add(new Issue(false, "Ada " + launcherCount + " activity launcher; hanya satu yang dipakai"));
        }

        if (issues.isEmpty()) {
            issues.add(new Issue(false, "Manifest valid"));
        }
        return issues;
    }

    public static String diff(String oldText, String newText) {
        String[] oldLines = normalizeLines(oldText);
        String[] newLines = normalizeLines(newText);
        List<String> result = myers(oldLines, newLines);
        StringBuilder builder = new StringBuilder();
        for (String line : result) {
            builder.append(line).append('\n');
        }
        return builder.toString();
    }


    private static String[] normalizeLines(String text) {
        if (text == null) return new String[0];
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("<?xml")) continue;
            String normalized = trimmed.replaceAll("\\s+", " ");
            if (!normalized.isEmpty()) lines.add(normalized);
        }
        return lines.toArray(new String[0]);
    }

    private static Document parse(String xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        try {
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        } catch (Exception ignored) {
        }
        try {
            factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "");
            factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "");
        } catch (Exception ignored) {
        }
        DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setErrorHandler(null);
        return builder.parse(new InputSource(new StringReader(xml)));
    }

    private static String serialize(Document document) throws Exception {
        TransformerFactory factory = TransformerFactory.newInstance();
        try {
            factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "");
            factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalStylesheet", "");
        } catch (Exception ignored) {
        }
        Transformer transformer = factory.newTransformer();
        transformer.setOutputProperty(OutputKeys.ENCODING, "utf-8");
        transformer.setOutputProperty(OutputKeys.INDENT, "yes");
        try {
            transformer.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "4");
        } catch (Exception ignored) {
        }
        StringWriter writer = new StringWriter();
        transformer.transform(new DOMSource(document), new StreamResult(writer));
        return writer.toString();
    }

    private static void mergeManifestChildren(Element customRoot, Element generatedRoot) {
        NodeList children = generatedRoot.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (!(node instanceof Element generatedChild)) continue;
            String tag = generatedChild.getTagName();
            if ("application".equals(tag)) {
                Element customApplication = firstChild(customRoot, "application");
                if (customApplication == null) {
                    customRoot.appendChild(customRoot.getOwnerDocument().importNode(generatedChild, true));
                } else {
                    mergeApplication(customApplication, generatedChild);
                }
                continue;
            }

            if ("uses-sdk".equals(tag) || "supports-screens".equals(tag) || "compatible-screens".equals(tag)) {
                Element existing = firstChild(customRoot, tag);
                if (existing == null) {
                    customRoot.appendChild(customRoot.getOwnerDocument().importNode(generatedChild, true));
                } else {
                    mergeAttributes(existing, generatedChild);
                }
                continue;
            }

            Element existing = findMatchingChild(customRoot, generatedChild);
            if (existing == null) {
                customRoot.appendChild(customRoot.getOwnerDocument().importNode(generatedChild, true));
            } else if ("queries".equals(tag)) {
                mergeContainer(existing, generatedChild);
            }
        }
    }

    private static void mergeApplication(Element customApplication, Element generatedApplication) {
        mergeAttributes(customApplication, generatedApplication);
        NodeList children = generatedApplication.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (!(node instanceof Element generatedChild)) continue;
            Element existing = findMatchingChild(customApplication, generatedChild);
            if (existing == null) {
                customApplication.appendChild(customApplication.getOwnerDocument().importNode(generatedChild, true));
            } else if (isComponentTag(generatedChild.getTagName())) {
                mergeComponent(existing, generatedChild);
            } else if ("application".equals(generatedChild.getTagName())) {
                mergeApplication(existing, generatedChild);
            } else {
                mergeAttributes(existing, generatedChild);
                mergeContainer(existing, generatedChild);
            }
        }
    }

    private static void mergeComponent(Element customComponent, Element generatedComponent) {
        mergeAttributes(customComponent, generatedComponent);
        NodeList children = generatedComponent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (!(node instanceof Element generatedChild)) continue;
            if ("intent-filter".equals(generatedChild.getTagName())) {
                if (!hasEquivalentIntentFilter(customComponent, generatedChild)) {
                    customComponent.appendChild(customComponent.getOwnerDocument().importNode(generatedChild, true));
                }
            } else {
                Element existing = findMatchingChild(customComponent, generatedChild);
                if (existing == null) {
                    customComponent.appendChild(customComponent.getOwnerDocument().importNode(generatedChild, true));
                } else {
                    mergeAttributes(existing, generatedChild);
                    mergeContainer(existing, generatedChild);
                }
            }
        }
    }

    private static void mergeContainer(Element customParent, Element generatedParent) {
        NodeList children = generatedParent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (!(node instanceof Element generatedChild)) continue;
            Element existing = findMatchingChild(customParent, generatedChild);
            if (existing == null) {
                customParent.appendChild(customParent.getOwnerDocument().importNode(generatedChild, true));
            } else {
                mergeAttributes(existing, generatedChild);
                mergeContainer(existing, generatedChild);
            }
        }
    }

    private static void mergeAttributes(Element target, Element source) {
        NamedNodeMap attributes = source.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            Node attribute = attributes.item(i);
            String namespace = attribute.getNamespaceURI();
            String name = attribute.getLocalName() != null ? attribute.getLocalName() : attribute.getNodeName();
            if (namespace != null) {
                if (!target.hasAttributeNS(namespace, name)) {
                    target.setAttributeNS(namespace, attribute.getNodeName(), attribute.getNodeValue());
                }
            } else if (!target.hasAttribute(name)) {
                target.setAttribute(name, attribute.getNodeValue());
            }
        }
    }

    private static Element findMatchingChild(Element parent, Element candidate) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (!(node instanceof Element existing)) continue;
            if (sameElement(existing, candidate)) return existing;
        }
        return null;
    }

    private static boolean sameElement(Element left, Element right) {
        if (!left.getTagName().equals(right.getTagName())) return false;
        String tag = left.getTagName();
        if ("intent-filter".equals(tag)) {
            return intentFilterSignature(left).equals(intentFilterSignature(right));
        }
        String key = identifyingAttribute(left);
        String otherKey = identifyingAttribute(right);
        if (!key.isEmpty() || !otherKey.isEmpty()) return key.equals(otherKey);
        return signature(left).equals(signature(right));
    }

    private static String identifyingAttribute(Element element) {
        for (String attribute : new String[]{"name", "permission", "authorities", "scheme"}) {
            String value = androidAttribute(element, attribute);
            if (!value.isEmpty()) return value;
        }
        String value = element.getAttribute("name");
        return value.isEmpty() ? "" : value;
    }

    private static boolean hasEquivalentIntentFilter(Element component, Element candidate) {
        String candidateSignature = intentFilterSignature(candidate);
        NodeList children = component.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node instanceof Element element && "intent-filter".equals(element.getTagName())
                    && candidateSignature.equals(intentFilterSignature(element))) {
                return true;
            }
        }
        return false;
    }

    private static String intentFilterSignature(Element intentFilter) {
        List<String> parts = new ArrayList<>();
        NodeList children = intentFilter.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (!(node instanceof Element element)) continue;
            parts.add(element.getTagName() + ":" + signature(element));
        }
        Collections.sort(parts);
        return String.join("|", parts);
    }

    private static String signature(Element element) {
        List<String> attributes = new ArrayList<>();
        NamedNodeMap map = element.getAttributes();
        for (int i = 0; i < map.getLength(); i++) {
            Node attribute = map.item(i);
            attributes.add(attribute.getNodeName() + "=" + attribute.getNodeValue());
        }
        Collections.sort(attributes);
        return String.join(",", attributes);
    }

    private static String androidAttribute(Element element, String name) {
        String value = element.getAttributeNS(ANDROID_NS, name);
        return value == null ? "" : value;
    }

    private static Element firstChild(Element parent, String tag) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node instanceof Element element && tag.equals(element.getTagName())) return element;
        }
        return null;
    }

    private static boolean isComponentTag(String tag) {
        return "activity".equals(tag) || "activity-alias".equals(tag)
                || "service".equals(tag) || "receiver".equals(tag) || "provider".equals(tag);
    }

    private static boolean isLauncher(Element component) {
        if (!"activity".equals(component.getTagName()) && !"activity-alias".equals(component.getTagName())) {
            return false;
        }
        NodeList filters = component.getChildNodes();
        for (int i = 0; i < filters.getLength(); i++) {
            Node node = filters.item(i);
            if (!(node instanceof Element filter) || !"intent-filter".equals(filter.getTagName())) continue;
            boolean main = false;
            boolean launcher = false;
            NodeList actions = filter.getChildNodes();
            for (int j = 0; j < actions.getLength(); j++) {
                Node actionNode = actions.item(j);
                if (!(actionNode instanceof Element action)) continue;
                String name = androidAttribute(action, "name");
                if ("android.intent.action.MAIN".equals(name)) main = true;
                if ("android.intent.category.LAUNCHER".equals(name)) launcher = true;
            }
            if (main && launcher) return true;
        }
        return false;
    }

    private static int readTargetSdk(Element root) {
        String value = androidAttribute(root, "targetSdkVersion");
        if (!value.isEmpty()) {
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException ignored) {
            }
        }
        Element usesSdk = firstChild(root, "uses-sdk");
        if (usesSdk != null) {
            value = androidAttribute(usesSdk, "targetSdkVersion");
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException ignored) {
            }
        }
        return 0;
    }

    private static List<String> myers(String[] a, String[] b) {
        int n = a.length;
        int m = b.length;
        int max = n + m;
        int offset = max;
        int[] v = new int[2 * max + 2];
        List<int[]> trace = new ArrayList<>();

        for (int d = 0; d <= max; d++) {
            trace.add(v.clone());
            for (int k = -d; k <= d; k += 2) {
                int x;
                if (k == -d || (k != d && v[offset + k - 1] < v[offset + k + 1])) {
                    x = v[offset + k + 1];
                } else {
                    x = v[offset + k - 1] + 1;
                }
                int y = x - k;
                while (x < n && y < m && a[x].equals(b[y])) {
                    x++;
                    y++;
                }
                v[offset + k] = x;
                if (x >= n && y >= m) {
                    return backtrack(trace, a, b, d, offset);
                }
            }
        }
        return new ArrayList<>();
    }

    private static List<String> backtrack(List<int[]> trace, String[] a, String[] b, int distance, int offset) {
        List<String> result = new ArrayList<>();
        int x = a.length;
        int y = b.length;

        for (int d = distance; d > 0; d--) {
            int[] v = trace.get(d);
            int k = x - y;
            int previousK;
            if (k == -d || (k != d && v[offset + k - 1] < v[offset + k + 1])) {
                previousK = k + 1;
            } else {
                previousK = k - 1;
            }
            int previousX = v[offset + previousK];
            int previousY = previousX - previousK;
            while (x > previousX && y > previousY) {
                result.add(" " + a[x - 1]);
                x--;
                y--;
            }
            if (x == previousX) {
                result.add("+" + b[y - 1]);
                y--;
            } else {
                result.add("-" + a[x - 1]);
                x--;
            }
        }
        while (x > 0 && y > 0) {
            result.add(" " + a[x - 1]);
            x--;
            y--;
        }
        while (x > 0) {
            result.add("-" + a[x - 1]);
            x--;
        }
        while (y > 0) {
            result.add("+" + b[y - 1]);
            y--;
        }
        Collections.reverse(result);
        return result;
    }

    public static final class Issue {
        private final boolean error;
        private final String message;

        public Issue(boolean error, String message) {
            this.error = error;
            this.message = message;
        }

        public boolean isError() {
            return error;
        }

        public String getMessage() {
            return message;
        }

        @Override
        public String toString() {
            if ("Manifest valid".equals(message)) return message;
            return (error ? "[ERROR] " : "[WARN] ") + message;
        }
    }
}

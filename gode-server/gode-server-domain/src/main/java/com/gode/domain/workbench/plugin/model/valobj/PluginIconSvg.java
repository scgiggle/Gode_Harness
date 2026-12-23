package com.gode.domain.workbench.plugin.model.valobj;

import java.io.StringReader;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

/** 模型绘制的静态 SVG；只允许本地图形与内部渐变，不包含脚本或外部资源。 */
public final class PluginIconSvg {
    public static final int MAX_LENGTH = 16_000;
    private static final String SVG_NS = "http://www.w3.org/2000/svg";
    private static final Set<String> ELEMENTS = Set.of(
            "svg", "g", "path", "rect", "circle", "ellipse", "line", "polyline", "polygon",
            "defs", "linearGradient", "radialGradient", "stop", "clipPath", "title", "desc");
    private static final Set<String> ATTRIBUTES = Set.of(
            "xmlns", "viewBox", "width", "height", "x", "y", "x1", "y1", "x2", "y2",
            "cx", "cy", "r", "rx", "ry", "fx", "fy", "fr", "d", "points", "fill", "stroke",
            "stroke-width", "stroke-linecap", "stroke-linejoin", "stroke-miterlimit", "stroke-dasharray",
            "stroke-dashoffset", "fill-rule", "clip-rule", "opacity", "fill-opacity", "stroke-opacity",
            "transform", "id", "offset", "stop-color", "stop-opacity", "gradientUnits", "gradientTransform",
            "spreadMethod", "clip-path", "color", "preserveAspectRatio");
    // 兼容已经保存过的旧图标标识；新安装工具只向模型约定 SVG。
    private static final Set<String> LEGACY_ICONS = Set.of(
            "puzzle", "timer", "notebook", "book-open", "list-checks", "chart-column",
            "calculator", "calendar", "target", "trophy", "lightbulb", "code",
            "terminal", "search", "bookmark", "brain", "coffee", "sticky-note");

    private PluginIconSvg() {}

    public static String normalize(String value) {
        if (value == null || value.isBlank()) return "puzzle";
        String svg = value.trim();
        if (LEGACY_ICONS.contains(svg)) return svg;
        if (svg.length() > MAX_LENGTH)
            throw new IllegalArgumentException("插件图标 SVG 不能超过 16000 字符");
        if (!svg.startsWith("<svg")) throw invalid();
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler() {
                @Override public void error(SAXParseException e) throws SAXParseException { throw e; }
                @Override public void fatalError(SAXParseException e) throws SAXParseException { throw e; }
            });
            var document = builder.parse(new InputSource(new StringReader(svg)));
            var root = document.getDocumentElement();
            if (!"svg".equals(root.getTagName()) || !SVG_NS.equals(root.getNamespaceURI())) throw invalid();
            String[] box = root.getAttribute("viewBox").trim().split("[\\s,]+");
            if (box.length != 4) throw invalid();
            for (int i = 0; i < box.length; i++) {
                double number = Double.parseDouble(box[i]);
                if (!Double.isFinite(number) || (i >= 2 && number <= 0)) throw invalid();
            }
            validate(root, 0, new int[]{0});
            for (Node node = document.getFirstChild(); node != null; node = node.getNextSibling())
                if (node.getNodeType() != Node.ELEMENT_NODE && node.getNodeType() != Node.COMMENT_NODE)
                    throw invalid();
            return svg;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw invalid();
        }
    }

    private static void validate(Element element, int depth, int[] count) {
        if (depth > 16 || ++count[0] > 256 || !SVG_NS.equals(element.getNamespaceURI())
                || !ELEMENTS.contains(element.getTagName())) throw invalid();
        var attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            Node attribute = attributes.item(i);
            String name = attribute.getNodeName();
            String value = attribute.getNodeValue();
            if (!ATTRIBUTES.contains(name)) throw invalid();
            if ("xmlns".equals(name) && !SVG_NS.equals(value)) throw invalid();
            if (value.toLowerCase(java.util.Locale.ROOT).matches("(?s).*url\\s*\\(.*")
                    && !value.matches("url\\(#[a-zA-Z_][a-zA-Z0-9_.-]*\\)")) throw invalid();
        }
        for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element child) validate(child, depth + 1, count);
            else if (node.getNodeType() != Node.TEXT_NODE && node.getNodeType() != Node.COMMENT_NODE)
                throw invalid();
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("插件 icon 需为带 xmlns 和 viewBox 的静态 SVG，仅支持图形、内部渐变与裁剪；不能包含脚本、事件、style、图片、外链或动画");
    }
}

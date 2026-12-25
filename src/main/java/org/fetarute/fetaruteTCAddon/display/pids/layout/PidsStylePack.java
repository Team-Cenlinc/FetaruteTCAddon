package org.fetarute.fetaruteTCAddon.display.pids.layout;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsTheme;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

/** 一个完整编译的样式包。只读取内存中的声明式文件，既不解压到磁盘，也不解析外部实体。 */
record PidsStylePack(
    String id, String name, Map<String, PidsLayout> pages, PidsTheme dark, PidsTheme light) {
  private static final int MAX_BYTES = 1024 * 1024;

  PidsStylePack {
    pages = Map.copyOf(pages);
  }

  /** 每包限制 64 项、合计 1 MiB 展开数据。任何页面校验失败，整包不会进入布局目录。 */
  static PidsStylePack read(InputStream input) throws IOException {
    Objects.requireNonNull(input, "缺少样式包输入流");
    Map<String, byte[]> files = new LinkedHashMap<>();
    try (ZipInputStream zip = new ZipInputStream(input)) {
      int remaining = MAX_BYTES;
      int entries = 0;
      for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
        String path = entry.getName();
        if (++entries > 64) {
          throw new IOException("ZIP 条目超过 64");
        }
        byte[] data = zip.readNBytes(remaining + 1);
        remaining -= data.length;
        if (remaining < 0) {
          throw new IOException("ZIP 展开超过 1 MiB");
        }
        if (entry.isDirectory()) {
          continue;
        }
        if (!path.matches(
                "pack\\.xml|style\\.css|slides/(?:[1-9][0-9]?x[1-9][0-9]?/)?[a-z]+\\.xml|pages/[a-z0-9][a-z0-9_-]{0,47}\\.xml")
            || files.putIfAbsent(path, data) != null) {
          throw new IOException("不支持或重复的路径 " + path);
        }
      }
    }
    if (!files.containsKey("pack.xml") || !files.containsKey("style.css")) {
      throw new IOException("根目录缺少 pack.xml 或 style.css");
    }
    Element meta = xml(files.remove("pack.xml"));
    String id = meta.getAttribute("id");
    if (!meta.getTagName().equals("style")
        || !"1".equals(meta.getAttribute("format"))
        || !id.matches("[a-z0-9][a-z0-9_-]{0,31}")
        || id.contains("--")) {
      throw new IOException("pack.xml 需要 style、format=1 与有效 id");
    }
    int pitch =
        switch (meta.getAttribute("dot-pitch")) {
          case "", "1" -> 1;
          case "2" -> 2;
          default -> throw new IOException("pack.xml 的 dot-pitch 仅接受 1 或 2");
        };
    var sheet = new PidsStyleSheet(new String(files.remove("style.css"), StandardCharsets.UTF_8));
    Map<String, Map<PidsSlide.Kind, PidsSlide>> slides = new LinkedHashMap<>();
    for (var path : List.copyOf(files.keySet())) {
      if (!path.startsWith("slides/")) {
        continue;
      }
      String size = path.substring(0, path.lastIndexOf('/') + 1);
      try {
        var kind =
            PidsSlide.Kind.valueOf(
                path.substring(size.length(), path.length() - 4)
                    .toUpperCase(java.util.Locale.ROOT));
        slides
            .computeIfAbsent(size, k -> new java.util.EnumMap<>(PidsSlide.Kind.class))
            .put(kind, PidsSlide.compile(kind, xml(files.remove(path)), sheet, pitch));
      } catch (IllegalArgumentException | IOException ex) {
        throw new IOException(path + " " + ex.getMessage(), ex);
      }
    }
    String title = meta.getAttribute("name").strip();
    String name = title.isEmpty() ? id : title;
    Map<String, PidsLayout> pages = new LinkedHashMap<>();
    for (var file : files.entrySet()) {
      String path = file.getKey();
      String local = path.substring("pages/".length(), path.length() - 4);
      String key = id.equals("classic") ? local : id + "--" + local;
      try {
        Element root = xml(file.getValue());
        if (!id.equals("classic")) {
          root.setAttribute(
              "name",
              name + " · " + (root.hasAttribute("name") ? root.getAttribute("name") : local));
        }
        PidsLayout base = page(key, root, sheet, pitch);
        var selected = new java.util.EnumMap<>(base.slides());
        if (pitch == 2) {
          selected.replaceAll((kind, slide) -> slide.matrixFallback());
        }
        selected.putAll(slides.getOrDefault("slides/", Map.of()));
        selected.putAll(
            slides.getOrDefault(
                "slides/" + base.tileRows() + "x" + base.tileCols() + "/", Map.of()));
        selected.forEach((kind, slide) -> slide.validate(kind, base));
        PidsLayout layout =
            new PidsLayout(
                base.id(),
                base.name(),
                base.tileRows(),
                base.tileCols(),
                base.boldFrom(),
                base.widgets(),
                selected,
                pitch);
        add(pages, layout);
        if ("true".equals(root.getAttribute("mirror"))) {
          add(pages, PidsLayoutRegistry.mirror(key + "-right", layout));
        }
      } catch (IllegalArgumentException | IOException ex) {
        throw new IOException(path + " " + ex.getMessage(), ex);
      }
    }
    if (pages.isEmpty()) {
      throw new IOException("没有页面");
    }
    boolean round =
        switch (meta.getAttribute("line-badge")) {
          case "", "rectangle" -> false;
          case "circle" -> true;
          default -> throw new IOException("line-badge 仅支持 rectangle 或 circle");
        };
    var timing =
        switch (meta.getAttribute("timing")) {
          case "", "full" -> PidsTheme.Timing.FULL;
          case "countdown" -> PidsTheme.Timing.COUNTDOWN;
          case "signal" -> PidsTheme.Timing.SIGNAL;
          default -> throw new IOException("timing 仅支持 full、countdown 或 signal");
        };
    boolean boardingLineFill =
        switch (meta.getAttribute("boarding-fill")) {
          case "", "theme" -> false;
          case "line" -> true;
          default -> throw new IOException("boarding-fill 仅支持 theme 或 line");
        };
    return new PidsStylePack(
        id,
        name,
        pages,
        sheet.theme(true, round, timing, boardingLineFill),
        sheet.theme(false, round, timing, boardingLineFill));
  }

  private static void add(Map<String, PidsLayout> pages, PidsLayout layout) {
    if (pages.putIfAbsent(layout.id(), layout) != null) {
      throw new IllegalArgumentException("重复布局 " + layout.id());
    }
  }

  private static Element xml(byte[] data) throws IOException {
    try {
      var factory = DocumentBuilderFactory.newDefaultInstance();
      factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
      factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/maxElementDepth", 16);
      var parser = factory.newDocumentBuilder();
      parser.setErrorHandler(new org.xml.sax.helpers.DefaultHandler());
      var document = parser.parse(new ByteArrayInputStream(data));
      if (document.getElementsByTagName("*").getLength() > 512) {
        throw new IOException("每页最多 512 个元素");
      }
      return document.getDocumentElement();
    } catch (ParserConfigurationException | SAXException ex) {
      throw new IOException("XML 解析失败 " + ex.getMessage(), ex);
    }
  }

  /** 页面声明尺寸，具名组件绑定现有到发、时钟、站场等数据。与 YAML 共用几何和命中区域校验。 */
  private static PidsLayout page(String id, Element root, PidsStyleSheet sheet, int pitch) {
    if (!root.getTagName().equals("screen")) {
      throw new IllegalArgumentException("根元素应为 screen");
    }
    Map<String, Object> data = new LinkedHashMap<>();
    data.put(
        "tiles",
        Map.of(
            "rows",
            Integer.valueOf(root.getAttribute("rows")),
            "cols",
            Integer.valueOf(root.getAttribute("cols"))));
    data.put("name", root.hasAttribute("name") ? root.getAttribute("name") : id);
    if (root.hasAttribute("bold-from")) {
      data.put("bold-from", Integer.valueOf(root.getAttribute("bold-from")));
    }
    List<Map<String, Object>> widgets = new ArrayList<>();
    var compiler = new PidsElementCompiler(sheet, widgets);
    for (Element child : children(root)) {
      if (PidsElementCompiler.supports(child)) {
        compiler.add(child);
        continue;
      }
      var widget = component(child, sheet);
      widget.put("type", child.getTagName());
      widgets.add(widget);
    }
    if (root.hasAttribute("single-platform")) {
      if (!"true".equals(root.getAttribute("single-platform"))
          || widgets.stream().anyMatch(w -> "platform".equals(w.get("type")))
          || widgets.stream()
              .noneMatch(
                  w ->
                      "stop-list".equals(w.get("type"))
                          || (w.get("element") instanceof PidsElement e && e.index() >= 0))) {
        throw new IllegalArgumentException("single-platform 仅适用于无站台号组件的到发循环或停站表，值为 true");
      }
      widgets.add(Map.of("element", new PidsLayout.SinglePlatform()));
    }
    if (root.hasAttribute("commuter")) {
      var mode =
          PidsLayout.Commuter.valueOf(
              root.getAttribute("commuter").toUpperCase(java.util.Locale.ROOT).replace('-', '_'));
      boolean horizontal =
          "1".equals(root.getAttribute("rows"))
              && java.util.Set.of("3", "4").contains(root.getAttribute("cols"));
      boolean valid =
          switch (mode) {
            case ISLAND, ISLAND_ETA -> horizontal && widgets.isEmpty();
            case PORTRAIT -> "2".equals(root.getAttribute("rows"))
                && "1".equals(root.getAttribute("cols"))
                && widgets.stream().anyMatch(w -> "stop-list".equals(w.get("type")));
            case COMPACT, NUMBERED -> horizontal && root.hasAttribute("single-platform");
          };
      if (!valid) {
        throw new IllegalArgumentException("通勤组件与屏幕尺寸或内容不匹配");
      }
      widgets.add(Map.of("element", mode));
    }
    data.put("widgets", widgets);
    var parsed = PidsLayoutParser.parseMap(id, data, pitch);
    var layout =
        parsed
            .layout()
            .orElseThrow(() -> new IllegalArgumentException(String.join("；", parsed.problems())));
    if (pitch == 2
        && layout.widgets().stream()
            .anyMatch(
                w ->
                    !(w instanceof PidsElement
                        || w instanceof PidsLayout.SinglePlatform
                        || w instanceof PidsLayout.Clock
                        || w instanceof PidsLayout.LineBand))) {
      throw new IllegalArgumentException("灯阵主页支持 XML 图元、时钟、线路色带与单站台到发循环");
    }
    return layout;
  }

  static List<Element> children(Element parent) {
    List<Element> result = new ArrayList<>();
    for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
      if (node instanceof Element element) {
        result.add(element);
      } else if (node.getNodeType() != Node.COMMENT_NODE && !node.getTextContent().isBlank()) {
        throw new IllegalArgumentException("不支持的文本 " + parent.getTagName());
      }
    }
    return result;
  }

  private static Map<String, Object> component(Element element, PidsStyleSheet sheet) {
    Map<String, Object> result = new LinkedHashMap<>();
    sheet.properties(element).forEach((key, value) -> result.put(key, scalar(key, value)));
    List<Map<String, Object>> rows = new ArrayList<>();
    for (Element child : children(element)) {
      var data = component(child, sheet);
      if (child.getTagName().equals("row")) {
        rows.add(data);
      } else if (result.putIfAbsent(child.getTagName(), data) != null) {
        throw new IllegalArgumentException("重复字段 " + child.getTagName());
      }
    }
    if (!rows.isEmpty() && result.putIfAbsent("rows", rows) != null) {
      throw new IllegalArgumentException("row 与 rows 不可混用");
    }
    return result;
  }

  private static Object scalar(String key, String value) {
    if (key.equals("sizes")) {
      return Arrays.stream(value.split(",")).map(String::strip).map(PidsStylePack::number).toList();
    }
    if (value.equals("true") || value.equals("false")) {
      return Boolean.valueOf(value);
    }
    if (value.matches("-?[0-9]+(px)?")) {
      return number(value);
    }
    return value;
  }

  static int number(String value) {
    int n = Integer.parseInt(value.replaceFirst("px$", ""));
    if (n < 0 || n > 1024) {
      throw new IllegalArgumentException("像素或数量超出 0–1024 范围 " + value);
    }
    return n;
  }
}

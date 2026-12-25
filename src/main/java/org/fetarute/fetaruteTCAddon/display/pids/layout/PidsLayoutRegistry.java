package org.fetarute.fetaruteTCAddon.display.pids.layout;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsTheme;

/**
 * 布局目录：内置 Classic、Commuter 和 Metro、{@code pids/style/} 中的 ZIP 与 {@code pids/layouts/} 下的用户布局。
 *
 * <ul>
 *   <li>内置布局始终从 jar 读取，插件更新即生效；不写出到目录，避免“文件不存在才生成”让旧服务器拿不到修正。
 *   <li>样式包以包 ID 和页面名共同定位，Classic 沿用旧布局 ID。用户 YAML 最后加载，优先级最高。
 *   <li>布局目录里一个文件一个布局，文件名（去掉 {@code .yml}）即布局 ID；与内置同名时覆盖内置。
 *   <li>{@link #reload()} 重读整个目录；单个文件有问题只跳过该文件并列出全部问题，其余照常加载。
 * </ul>
 */
public final class PidsLayoutRegistry {

  /** Classic 内置布局 ID，兼作无样式包的同尺寸回退顺序。 */
  public static final List<String> BUILT_IN =
      List.of(
          "platform-1x3",
          "platform-1x4",
          "platform-1x3-right",
          "platform-1x4-right",
          "platform-group-1x3",
          "platform-group-1x4",
          "platform-2x1",
          "station-3x5",
          "status-3x5",
          "yard-3x5",
          "yard-4x8",
          "signalbox-3x5",
          "signalbox-4x8");

  /**
   * 由同尺寸站台屏左右对调得出的内置布局（布局 ID → 原布局 ID）：站台号在右，屏幕挂在站台另一侧时站台号靠着站台一边，兼作指示。 不另存文件，原布局改了随之改（见 {@link
   * PidsLayout#mirrored}）。
   */
  public static final Map<String, String> MIRRORED =
      Map.of("platform-1x3-right", "platform-1x3", "platform-1x4-right", "platform-1x4");

  /** 对调出的布局名：原布局名后加这一段。 */
  static final String MIRRORED_SUFFIX = "（站台号在右）";

  /** 用户布局目录（相对插件数据目录）。 */
  public static final String DIRECTORY = "pids/layouts";

  private static final String RESOURCE_DIR = "pids/layouts/";
  private static final String EXTENSION = ".yml";
  private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_-]*");

  private final Path directory;
  private final Function<String, InputStream> resources;
  private final Logger logger;

  /** 同一次加载的页面和调色板一起发布，渲染线程不访问 ZIP。 */
  private record Catalog(
      Map<String, PidsLayout> builtIn,
      Map<String, PidsLayout> layouts,
      Map<String, PidsStylePack> styles) {}

  private volatile Catalog catalog = new Catalog(Map.of(), Map.of(), Map.of());
  private Map<Path, PidsStylePack> previous = Map.of();

  /**
   * @param directory 用户布局目录
   * @param resources 按资源路径打开内置布局
   * @param logger 日志出口
   */
  public PidsLayoutRegistry(
      Path directory, Function<String, InputStream> resources, Logger logger) {
    this.directory = Objects.requireNonNull(directory, "directory");
    this.resources = Objects.requireNonNull(resources, "resources");
    this.logger = Objects.requireNonNull(logger, "logger");
  }

  /** 插件启动时准备样式安装示例。后续重载只读取已安装的布局和样式包。 */
  public static PidsLayoutRegistry forPlugin(JavaPlugin plugin) {
    Objects.requireNonNull(plugin, "plugin");
    var registry =
        new PidsLayoutRegistry(
            plugin.getDataFolder().toPath().resolve(DIRECTORY),
            plugin::getResource,
            plugin.getLogger());
    registry.initializeStyles();
    return registry;
  }

  /**
   * 只在首次准备空样式目录时安装 Retro。它与管理员安装的 ZIP 共用外部加载路径， 可以直接替换或移除。保留目录中的说明文件时，卸载后重启也不会重新安装。
   *
   * <p>已有其他样式的目录只补说明，避免与管理员改过文件名的同 ID 包冲突。初始化失败不妨碍内置布局加载。
   */
  void initializeStyles() {
    Path folder = styleDirectory();
    Path guide = folder.resolve("README.txt");
    if (Files.exists(guide)) {
      return;
    }
    try {
      Files.createDirectories(folder);
      try (Stream<Path> files = Files.list(folder)) {
        if (files.noneMatch(path -> fileName(path).endsWith(".zip"))) {
          copyStyleResource(folder, "retro.zip");
        }
      }
      copyStyleResource(folder, "README.txt");
    } catch (IOException ex) {
      logger.warning("站台屏样式目录初始化失败 " + folder + " " + ex);
    }
  }

  private void copyStyleResource(Path folder, String name) throws IOException {
    try (InputStream input = resources.apply("pids/style/" + name)) {
      if (input == null) {
        throw new IOException("插件缺少样式资源 " + name);
      }
      Files.copy(input, folder.resolve(name));
    }
  }

  /** 标准目录与 layouts 同级，单独指定布局根目录时沿用其子目录。 */
  private Path styleDirectory() {
    return directory.endsWith("layouts")
        ? directory.resolveSibling("style")
        : directory.resolve("style");
  }

  /** 重新加载内置布局与目录中的全部布局。 */
  public synchronized void reload() {
    Map<String, PidsStylePack> styles = new LinkedHashMap<>();
    var classic = classicPack();
    Map<String, PidsLayout> loadedBuiltIn = new LinkedHashMap<>();
    for (String id : BUILT_IN) {
      if (classic.isPresent()) {
        loadedBuiltIn.put(id, classic.get().pages().get(id));
        styles.put(id, classic.get());
        continue;
      }
      String original = MIRRORED.get(id);
      Optional<PidsLayout> layout =
          original == null
              ? loadBuiltIn(id)
              : Optional.ofNullable(loadedBuiltIn.get(original)).map(found -> mirror(id, found));
      layout.ifPresent(found -> loadedBuiltIn.put(id, found));
    }

    // 附加样式参与选择，不能改变丢失布局时 Classic 的尺寸回退顺序。
    for (String name : List.of("commuter", "metro")) {
      try (InputStream stream = resources.apply("pids/style/" + name + ".zip")) {
        if (stream == null) {
          continue;
        }
        var pack = PidsStylePack.read(stream);
        if (!pack.id().equals(name)) {
          throw new IOException("样式 ID 不匹配");
        }
        loadedBuiltIn.putAll(new java.util.TreeMap<>(pack.pages()));
        pack.pages().keySet().forEach(id -> styles.put(id, pack));
      } catch (IOException ex) {
        logger.warning("内置样式 " + name + " 加载失败 " + ex);
      }
    }
    Map<String, PidsLayout> merged = new LinkedHashMap<>(loadedBuiltIn);
    var packs = externalPacks();
    for (PidsStylePack pack : packs) {
      for (var page : new java.util.TreeMap<>(pack.pages()).entrySet()) {
        merged.put(page.getKey(), page.getValue());
        styles.put(page.getKey(), pack);
      }
    }
    int custom = 0;
    for (Path file : layoutFiles()) {
      Optional<PidsLayout> layout = loadFile(file);
      if (layout.isPresent()) {
        merged.put(layout.get().id(), layout.get());
        styles.remove(layout.get().id());
        custom++;
      }
    }
    // 保持 BUILT_IN 的顺序：同尺寸有多个内置布局时退回排在前面的那个
    catalog =
        new Catalog(
            Collections.unmodifiableMap(loadedBuiltIn),
            Collections.unmodifiableMap(merged),
            Map.copyOf(styles));
    logger.info(
        "站台屏布局已加载: 内置 "
            + loadedBuiltIn.size()
            + " 个，外部样式包 "
            + packs.size()
            + " 个，YAML 布局 "
            + custom
            + " 个");
  }

  /** 样式的稳定选择键和显示名分开保存，避免包名含分隔符或同名时选错组。 */
  public record Style(String id, String name) {}

  /** 根据实际加载来源分组，旧 YAML 覆盖同名内置布局后也应归入 YAML 组。 */
  public Style style(PidsLayout layout) {
    Catalog current = catalog;
    PidsStylePack pack = current.styles().get(layout.id());
    if (pack != null) {
      return new Style(pack.id(), pack.name());
    }
    return layout == current.builtIn().get(layout.id())
        ? new Style("classic", "Classic")
        : new Style("_yaml", "YAML");
  }

  /** 自定义页面独立选择配色，旧 YAML 页面沿用原日夜主题。 */
  public PidsTheme theme(PidsLayout layout, boolean dark) {
    PidsStylePack pack = catalog.styles().get(layout.id());
    if (pack == null) {
      return dark ? PidsTheme.DARK : PidsTheme.LIGHT;
    }
    return dark ? pack.dark() : pack.light();
  }

  private Optional<PidsStylePack> classicPack() {
    try (InputStream stream = resources.apply("pids/style/classic.zip")) {
      if (stream == null) {
        return Optional.empty();
      }
      PidsStylePack pack = PidsStylePack.read(stream);
      if (!"classic".equals(pack.id()) || !pack.pages().keySet().equals(Set.copyOf(BUILT_IN))) {
        throw new IOException("Classic 布局清单不匹配");
      }
      return Optional.of(pack);
    } catch (IOException | RuntimeException ex) {
      logger.warning("内置 Classic 加载失败，使用原 YAML 布局 " + ex);
      return Optional.empty();
    }
  }

  /** 同路径热更新失败保留上次有效包。删除文件则卸载，旧屏按已有尺寸回退规则继续工作。 */
  private Collection<PidsStylePack> externalPacks() {
    Path folder = styleDirectory();
    Map<Path, PidsStylePack> loaded = new LinkedHashMap<>();
    var ids = new HashSet<String>();
    try {
      Files.createDirectories(folder);
      try (Stream<Path> paths = Files.list(folder)) {
        for (Path path :
            paths
                .filter(p -> fileName(p).endsWith(".zip"))
                .filter(Files::isRegularFile)
                .sorted()
                .toList()) {
          try (InputStream input = Files.newInputStream(path)) {
            var pack = PidsStylePack.read(input);
            if ("classic".equals(pack.id())
                && !pack.pages().keySet().equals(Set.copyOf(BUILT_IN))) {
              throw new IOException("classic 必须保留全部内置页面，请改用其他 id");
            }
            if (!ids.add(pack.id())) {
              throw new IOException("重复的包 ID " + pack.id());
            }
            loaded.put(path, pack);
          } catch (IOException | RuntimeException ex) {
            logger.warning("站台屏样式包加载失败 " + path + " " + ex);
            var last = previous.get(path);
            if (last != null && ids.add(last.id())) {
              loaded.put(path, last);
            }
          }
        }
      }
      previous = Collections.unmodifiableMap(loaded);
    } catch (IOException ex) {
      logger.warning("站台屏样式目录读取失败 " + ex);
    }
    return previous.values();
  }

  /** 对调出的内置布局（见 {@link #MIRRORED}）。 */
  public static PidsLayout mirror(String id, PidsLayout original) {
    return original.mirrored(id, original.name() + MIRRORED_SUFFIX);
  }

  /** 按 ID 查找布局。 */
  public Optional<PidsLayout> find(String id) {
    return Optional.ofNullable(id).map(catalog.layouts()::get);
  }

  /**
   * 屏幕实际使用的布局：指定的布局存在且尺寸与屏幕一致时用它，否则退回同尺寸的内置布局（按 {@link #BUILT_IN} 顺序取第一个， 如 1×3 退回单站台屏而不是多站台屏）。
   *
   * @param id 屏幕记录的布局 ID
   * @param tileRows 屏幕的地图行数
   * @param tileCols 屏幕的地图列数
   * @return 没有同尺寸的内置布局时为空
   */
  public Optional<PidsLayout> resolve(String id, int tileRows, int tileCols) {
    Optional<PidsLayout> chosen =
        find(id).filter(layout -> layout.tileRows() == tileRows && layout.tileCols() == tileCols);
    if (chosen.isPresent()) {
      return chosen;
    }
    return catalog.builtIn().values().stream()
        .filter(layout -> layout.tileRows() == tileRows && layout.tileCols() == tileCols)
        .findFirst();
  }

  /** 全部可用布局（内置在前）。 */
  public Collection<PidsLayout> all() {
    return catalog.layouts().values();
  }

  private Optional<PidsLayout> loadBuiltIn(String id) {
    String path = RESOURCE_DIR + id + EXTENSION;
    try (InputStream stream = resources.apply(path)) {
      if (stream == null) {
        logger.severe("缺少内置站台屏布局: " + path);
        return Optional.empty();
      }
      return parse(id, new InputStreamReader(stream, StandardCharsets.UTF_8), "内置布局 " + id);
    } catch (IOException ex) {
      logger.severe("读取内置站台屏布局失败: " + path + " " + ex);
      return Optional.empty();
    }
  }

  private List<Path> layoutFiles() {
    try {
      Files.createDirectories(directory);
      try (Stream<Path> files = Files.list(directory)) {
        return files
            .filter(Files::isRegularFile)
            .filter(file -> fileName(file).endsWith(EXTENSION))
            .sorted()
            .toList();
      }
    } catch (IOException ex) {
      logger.warning("无法读取站台屏布局目录 " + directory + ": " + ex);
      return List.of();
    }
  }

  private static String fileName(Path file) {
    return Optional.ofNullable(file.getFileName()).map(Path::toString).orElse("");
  }

  private Optional<PidsLayout> loadFile(Path file) {
    String name = fileName(file);
    String id = name.substring(0, name.length() - EXTENSION.length());
    if (!ID.matcher(id).matches()) {
      logger.warning("站台屏布局 " + name + " 已跳过: 文件名只能用小写字母、数字、连字符与下划线");
      return Optional.empty();
    }
    try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      return parse(id, reader, "站台屏布局 " + name);
    } catch (IOException ex) {
      logger.warning("站台屏布局 " + name + " 已跳过: 读取失败 " + ex);
      return Optional.empty();
    }
  }

  private Optional<PidsLayout> parse(String id, Reader reader, String source) throws IOException {
    YamlConfiguration yaml = new YamlConfiguration();
    try {
      yaml.load(reader);
    } catch (InvalidConfigurationException ex) {
      logger.warning(source + " 已跳过: YAML 语法错误 " + ex.getMessage());
      return Optional.empty();
    }
    PidsLayoutParser.Result result = PidsLayoutParser.parse(id, yaml);
    if (!result.problems().isEmpty()) {
      logger.warning(source + " 已跳过: " + String.join("；", result.problems()));
    }
    return result.layout();
  }
}

package org.fetarute.fetaruteTCAddon.utils;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;

/** 将默认配置合并到用户配置，填补新键并保留用户已改值。 */
public final class ConfigUpdater {

  private final File configFile;
  private final Supplier<InputStream> defaultSupplier;
  private final LoggerManager logger;

  public ConfigUpdater(
      File configFile, Supplier<InputStream> defaultSupplier, LoggerManager logger) {
    this.configFile = configFile;
    this.defaultSupplier = defaultSupplier;
    this.logger = logger;
  }

  public static ConfigUpdater forPlugin(
      java.io.File dataFolder,
      java.util.function.Supplier<InputStream> defaultSupplier,
      LoggerManager logger) {
    return forFile(dataFolder, "config.yml", defaultSupplier, logger);
  }

  /**
   * 为数据目录下的指定 YAML 文件创建合并器。
   *
   * <p>各文件使用各自的 {@code config-version}；写回前的备份为同目录下的 {@code <文件名>.bak}。
   *
   * @param dataFolder 插件数据目录
   * @param fileName 配置文件名，例如 {@code pids.yml}
   * @param defaultSupplier 内置模板的输入流提供者
   * @param logger 日志出口
   */
  public static ConfigUpdater forFile(
      File dataFolder,
      String fileName,
      Supplier<InputStream> defaultSupplier,
      LoggerManager logger) {
    return new ConfigUpdater(new File(dataFolder, fileName), defaultSupplier, logger);
  }

  /**
   * 加载由用户维护的条目目录。仅升级时先迁移旧版默认值，再按 ID 补入缺失的整项。 使用 YAML 的结构合并，避免把模板缩进或未转义的标量拼到用户文件中。先复读并校验待写文本，
   * 再备份原件并用同目录临时文件替换。任何解析或校验失败都不写盘。
   *
   * @param section 目录所在的配置段
   * @param version 当前支持的版本，未来版本交给解析器拒绝
   * @param migrate 升级时接收旧目录与内置目录，保留用户自定义条目
   * @param parser 完整配置校验与解析函数
   */
  public <T> T loadCatalog(
      String section,
      int version,
      BiConsumer<ConfigurationSection, ConfigurationSection> migrate,
      Function<YamlConfiguration, T> parser)
      throws IOException, InvalidConfigurationException {
    boolean exists = configFile.exists();
    var config = new YamlConfiguration();
    if (exists) {
      config.load(configFile);
      if (!config.isInt("config-version") || config.getInt("config-version") < 1) {
        throw new IllegalArgumentException("目录 config-version 必须是正整数");
      }
      if (config.getInt("config-version") >= version) {
        return parser.apply(config);
      }
    }
    String text;
    try (InputStream stream = defaultSupplier.get()) {
      if (stream == null) {
        throw new IOException("未找到内置配置模板 " + configFile.getName());
      }
      text = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    }
    if (exists) {
      var template = new YamlConfiguration();
      template.loadFromString(text);
      var entries = Objects.requireNonNull(config.getConfigurationSection(section), section);
      var defaults = Objects.requireNonNull(template.getConfigurationSection(section), section);
      migrate.accept(entries, defaults);
      for (String id : defaults.getKeys(false)) {
        if (!entries.contains(id)) {
          var entry = Objects.requireNonNull(defaults.getConfigurationSection(id), id);
          var target = entries.createSection(id);
          for (String path : entry.getKeys(true)) {
            if (!entry.isConfigurationSection(path)) {
              target.set(path, entry.get(path));
            }
          }
        }
      }
      config.set("config-version", template.getInt("config-version"));
      text = config.saveToString();
    }
    var verified = new YamlConfiguration();
    verified.loadFromString(text);
    T result = parser.apply(verified);
    ensureParent();
    if (exists) {
      backupConfig();
    }
    replaceFile(configFile.toPath(), text);
    return result;
  }

  /** 先写同目录临时文件，再替换已验证的配置。备份由调用方管理，以便事务补偿时保留原件。 */
  public static void replaceFile(Path target, String text) throws IOException {
    Path file = target.toAbsolutePath();
    Path directory = file.getParent();
    Path name = file.getFileName();
    if (directory == null || name == null) {
      throw new IOException("无法确定配置文件的父目录 " + file);
    }
    Path temp = Files.createTempFile(directory, name.toString(), ".tmp");
    try {
      Files.writeString(temp, text, StandardCharsets.UTF_8);
      try {
        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException ex) {
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  /** 改码写文件前核对预览并保存原文。事务失败时只恢复本次写出的内容，不覆盖后续的人工编辑。 */
  public static void replaceChecked(Path file, String before, String after, boolean restore) {
    try {
      if (!Files.readString(file).equals(restore ? after : before)) {
        throw new StorageException("配置文件已变化，请重新核对");
      }
      if (!restore) {
        Files.copy(
            file,
            file.resolveSibling(file.getFileName() + ".bak"),
            StandardCopyOption.REPLACE_EXISTING);
      }
      ConfigUpdater.replaceFile(file, restore ? before : after);
    } catch (IOException ex) {
      throw new StorageException("更新配置文件失败", ex);
    }
  }

  /** 执行合并。若未检测到差异则不写盘。 */
  public UpdateResult update() {
    return update(Set.of());
  }

  /**
   * 按模板补键，指定集合下的条目只允许整项新增。已有条目由业务解析器校验，避免默认值掩盖漏填的字段。
   *
   * @param wholeEntryPaths 集合所在的 YAML 路径，例如 {@code campaigns.periods} 下每个活动是一项
   */
  public UpdateResult update(Set<String> wholeEntryPaths) {
    if (defaultSupplier == null) {
      return UpdateResult.empty();
    }
    try (InputStream defaultStream = defaultSupplier.get()) {
      if (defaultStream == null) {
        logger.warn("未找到内置配置模板，跳过配置合并");
        return UpdateResult.empty();
      }
      if (!configFile.exists()) {
        ensureParent();
        Files.copy(defaultStream, configFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
        logger.info("已创建默认配置文件 " + configFile.getName());
        return new UpdateResult(true, 0, readVersion(configFile), List.of(), List.of());
      }

      YamlConfiguration defaultConfig =
          YamlConfiguration.loadConfiguration(
              new InputStreamReader(defaultStream, StandardCharsets.UTF_8));
      YamlConfiguration existing = YamlConfiguration.loadConfiguration(configFile);

      UpdateState state = merge(defaultConfig, existing, wholeEntryPaths);
      List<String> existingLines = Files.readAllLines(configFile.toPath(), StandardCharsets.UTF_8);
      List<String> defaultLines = readTemplateLines();
      List<String> mergedLines =
          mergeWithComments(defaultLines, existingLines, defaultConfig, state.addedKeys);
      String mergedText = joinLines(mergedLines);
      String existingText = joinLines(existingLines);
      boolean textChanged = !Objects.equals(existingText, mergedText);
      if (!state.changed && !textChanged) {
        return new UpdateResult(false, state.oldVersion, state.newVersion, List.of(), List.of());
      }

      try {
        backupConfig();
      } catch (IOException ex) {
        logger.warn("备份配置失败: " + ex.getMessage());
      }
      Files.writeString(
          configFile.toPath(),
          mergedText,
          StandardCharsets.UTF_8,
          StandardOpenOption.CREATE,
          StandardOpenOption.TRUNCATE_EXISTING);
      logResult(state);
      return new UpdateResult(
          true, state.oldVersion, state.newVersion, state.addedKeys, state.extraKeys);
    } catch (IOException ex) {
      logger.error("合并配置失败: " + ex.getMessage());
      return UpdateResult.empty();
    }
  }

  private UpdateState merge(
      YamlConfiguration defaults, YamlConfiguration existing, Set<String> wholeEntryPaths) {
    int defaultVersion = defaults.getInt("config-version", 0);
    int oldVersion = existing.getInt("config-version", 0);
    List<String> added = new ArrayList<>();
    List<String> extras = new ArrayList<>();

    // 先填充模板中的键
    for (String key : defaults.getKeys(true)) {
      if (defaults.isConfigurationSection(key)) {
        continue;
      }
      if (existing.contains(key)) {
        continue;
      }
      String entry = parentPath(key);
      if (!wholeEntryPaths.contains(parentPath(entry)) || !existing.contains(entry)) {
        added.add(key);
      }
    }

    // 保留用户的额外键并记录
    Set<String> defaultKeys = new HashSet<>(defaults.getKeys(true));
    for (String key : existing.getKeys(true)) {
      if (existing.isConfigurationSection(key)) {
        continue;
      }
      if (!defaultKeys.contains(key)) {
        extras.add(key);
      }
    }

    boolean changed = oldVersion != defaultVersion || !added.isEmpty() || !extras.isEmpty();
    return new UpdateState(oldVersion, defaultVersion, added, extras, changed);
  }

  private void ensureParent() throws IOException {
    File parent = configFile.getParentFile();
    if (parent != null && !parent.exists()) {
      Files.createDirectories(parent.toPath());
    }
  }

  private void backupConfig() throws IOException {
    Path source = configFile.toPath();
    Path target = source.resolveSibling(configFile.getName() + ".bak");
    Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
    logger.debug("已备份配置到 " + target.getFileName());
  }

  private void logResult(UpdateState state) {
    if (state.oldVersion != state.newVersion) {
      logger.info(
          configFile.getName() + " config-version " + state.oldVersion + " -> " + state.newVersion);
    }
    if (!state.addedKeys.isEmpty()) {
      logger.info(configFile.getName() + " 新增配置键: " + String.join(", ", state.addedKeys));
    }
    if (!state.extraKeys.isEmpty()) {
      logger.warn(configFile.getName() + " 中存在未识别的键: " + String.join(", ", state.extraKeys));
    }
  }

  private int readVersion(File file) {
    try (InputStream in = new FileInputStream(file)) {
      YamlConfiguration yaml =
          YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
      return yaml.getInt("config-version", 0);
    } catch (IOException ex) {
      return 0;
    }
  }

  public record UpdateResult(
      boolean changed,
      int oldVersion,
      int newVersion,
      List<String> addedKeys,
      List<String> extraKeys) {

    public UpdateResult {
      addedKeys = addedKeys == null ? List.of() : List.copyOf(addedKeys);
      extraKeys = extraKeys == null ? List.of() : List.copyOf(extraKeys);
    }

    static UpdateResult empty() {
      return new UpdateResult(false, 0, 0, List.of(), List.of());
    }
  }

  private record UpdateState(
      int oldVersion,
      int newVersion,
      List<String> addedKeys,
      List<String> extraKeys,
      boolean changed) {}

  private List<String> readTemplateLines() throws IOException {
    try (InputStream in = defaultSupplier.get()) {
      if (in == null) {
        return List.of();
      }
      String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      if (content.isEmpty()) {
        return List.of();
      }
      String[] parts = content.split("\\r?\\n", -1);
      List<String> lines = new ArrayList<>(parts.length);
      for (String part : parts) {
        lines.add(part);
      }
      return lines;
    }
  }

  /**
   * 以用户文件为底，只插入新增键和模板注释。已有行保留原文，避免 YAML 日期、带引号的字符串等在反复序列化时改变类型。
   *
   * <p>插入位置：新键接在所属段的最后一个直属键之后；所属段整段缺失时插入最近的已有祖先段里缺的那一整段；顶层键与顶层段追加到文件末尾。 用户文件的段顺序可以与模板不同。
   */
  private List<String> mergeWithComments(
      List<String> templateLines,
      List<String> existingLines,
      YamlConfiguration defaults,
      List<String> addedKeys) {
    if (templateLines.isEmpty()) {
      return existingLines;
    }
    List<String> merged = new ArrayList<>(existingLines);
    int defaultVersion = defaults.getInt("config-version", 0);
    replaceConfigVersion(merged, defaultVersion);

    Map<String, List<String>> templateBlocks = extractTemplateBlocks(templateLines);
    Map<String, List<String>> sectionBlocks = extractSectionBlocks(templateLines);
    Map<String, Integer> sectionEnd = computeSectionEndIndices(merged);

    List<InsertBlock> inserts = new ArrayList<>();
    Set<String> insertedSections = new HashSet<>();
    int order = 0;
    for (String addedKey : addedKeys) {
      if (isUnderInsertedSection(addedKey, insertedSections)) {
        continue;
      }
      String parent = parentPath(addedKey);
      if (!parent.isEmpty() && !sectionEnd.containsKey(parent)) {
        // 找不到可插入的模板段时跳过（已告警）：带缩进的行追加到末尾会并进文件里最后一段
        SectionCandidate candidate = resolveMissingSection(parent, sectionEnd, sectionBlocks);
        if (candidate != null && insertedSections.add(candidate.sectionPath())) {
          int insertIndex =
              resolveSectionInsertIndex(candidate.sectionPath(), sectionEnd, merged.size());
          inserts.add(
              new InsertBlock(
                  insertIndex, depth(candidate.sectionPath()), order++, candidate.blockLines()));
        }
        continue;
      }
      List<String> block = templateBlocks.get(addedKey);
      if (block == null || block.isEmpty()) {
        continue;
      }
      int insertIndex = parent.isEmpty() ? merged.size() : sectionEnd.get(parent) + 1;
      inserts.add(new InsertBlock(insertIndex, depth(addedKey), order++, block));
    }

    // 按插入后的阅读顺序排：同一位置的块，更深的先写（接着上一行所在的段），浅的在后，否则深层的键会落进浅层键之下；
    // 同深度按模板顺序。文件末尾最常撞位置：最后一段的新键与追加的顶层键都插在那里。
    inserts.sort(
        Comparator.comparingInt(InsertBlock::index)
            .thenComparing(Comparator.comparingInt(InsertBlock::depth).reversed())
            .thenComparingInt(InsertBlock::order));
    // 自下而上插入：前面的插入不挪动后面块的位置，同一位置后插的排在前面
    for (int i = inserts.size() - 1; i >= 0; i--) {
      InsertBlock block = inserts.get(i);
      merged.addAll(block.index(), block.lines());
    }

    return merged;
  }

  /**
   * 用模板版本覆盖 config-version，避免被旧值回写。
   *
   * <p>仅处理单行 key-value 写法。
   */
  private void replaceConfigVersion(List<String> lines, int version) {
    for (int i = 0; i < lines.size(); i++) {
      String line = lines.get(i);
      String trimmed = line.trim();
      if (trimmed.startsWith("config-version:")) {
        String indent = line.substring(0, line.indexOf('c'));
        lines.set(i, indent + "config-version: " + version);
        return;
      }
    }
  }

  /**
   * 抽取模板中的“键 + 前置注释”块，用于把新增键连同注释插回用户配置。
   *
   * <p>仅支持单行 key-value，数组/多行写法会被忽略。
   */
  private Map<String, List<String>> extractTemplateBlocks(List<String> lines) {
    Map<String, List<String>> blocks = new LinkedHashMap<>();
    Deque<SectionFrame> stack = new ArrayDeque<>();
    List<String> pending = new ArrayList<>();
    for (String raw : lines) {
      String line = raw;
      String trimmed = line.trim();
      if (trimmed.isEmpty() || trimmed.startsWith("#")) {
        pending.add(line);
        continue;
      }
      LineInfo info = parseLine(line);
      if (!info.isKey()) {
        pending.clear();
        continue;
      }
      int indent = info.indent();
      while (!stack.isEmpty() && indent <= stack.peek().indent()) {
        stack.pop();
      }
      String path = stackPath(stack, info.key());
      if (info.isSection()) {
        stack.push(new SectionFrame(info.key(), indent));
        pending.clear();
        continue;
      }
      List<String> block = new ArrayList<>(pending);
      block.add(line);
      pending.clear();
      blocks.put(path, block);
    }
    return blocks;
  }

  /**
   * 抽取模板中的 section 块（含前置注释 + section 本体 + 子级内容）。
   *
   * <p>用于当用户配置缺失整个父段时整体插入。
   */
  private Map<String, List<String>> extractSectionBlocks(List<String> lines) {
    Map<String, List<String>> blocks = new LinkedHashMap<>();
    for (int i = 0; i < lines.size(); i++) {
      String line = lines.get(i);
      LineInfo info = parseLine(line);
      if (!info.isKey() || !info.isSection()) {
        continue;
      }
      int startIndex = findSectionBlockStart(lines, i);
      int endIndex = findSectionBlockEnd(lines, i, info.indent());
      String path = resolvePathAtLine(lines, i);
      if (path.isEmpty()) {
        continue;
      }
      blocks.put(path, new ArrayList<>(lines.subList(startIndex, endIndex)));
    }
    return blocks;
  }

  /** 查找 section 上方连续的注释/空行范围，作为插入块的起点。 */
  private int findSectionBlockStart(List<String> lines, int sectionIndex) {
    int start = sectionIndex;
    for (int i = sectionIndex - 1; i >= 0; i--) {
      String trimmed = lines.get(i).trim();
      if (trimmed.isEmpty() || trimmed.startsWith("#")) {
        start = i;
        continue;
      }
      break;
    }
    return start;
  }

  /** 查找 section 的结束位置，并剔除尾部的“属于下一段的注释”。 */
  private int findSectionBlockEnd(List<String> lines, int sectionIndex, int indent) {
    for (int i = sectionIndex + 1; i < lines.size(); i++) {
      LineInfo info = parseLine(lines.get(i));
      if (!info.isKey()) {
        continue;
      }
      if (info.indent() <= indent) {
        return trimTrailingComments(lines, i, indent);
      }
    }
    return lines.size();
  }

  /** 返回 section 末尾之前应剔除的注释/空行索引。 */
  private int trimTrailingComments(List<String> lines, int endIndex, int sectionIndent) {
    int index = endIndex;
    while (index > 0) {
      String line = lines.get(index - 1);
      String trimmed = line.trim();
      if (trimmed.isEmpty()) {
        index--;
        continue;
      }
      if (trimmed.startsWith("#") && leadingSpaces(line) <= sectionIndent) {
        index--;
        continue;
      }
      break;
    }
    return index;
  }

  /** 统计行首缩进空格数。 */
  private int leadingSpaces(String line) {
    int indent = 0;
    while (indent < line.length() && line.charAt(indent) == ' ') {
      indent++;
    }
    return indent;
  }

  /**
   * 从模板定位某行所在的完整路径（a.b.c）。
   *
   * <p>仅依赖缩进层级推断，不解析复杂 YAML 结构。
   */
  private String resolvePathAtLine(List<String> lines, int index) {
    Deque<SectionFrame> stack = new ArrayDeque<>();
    for (int i = 0; i <= index; i++) {
      LineInfo info = parseLine(lines.get(i));
      if (!info.isKey()) {
        continue;
      }
      int indent = info.indent();
      while (!stack.isEmpty() && indent <= stack.peek().indent()) {
        stack.pop();
      }
      if (info.isSection()) {
        stack.push(new SectionFrame(info.key(), indent));
      } else if (i == index) {
        stack.push(new SectionFrame(info.key(), indent));
      }
    }
    if (stack.isEmpty()) {
      return "";
    }
    return stackPath(stack, null);
  }

  private Map<String, Integer> computeSectionEndIndices(List<String> lines) {
    Map<String, Integer> ends = new LinkedHashMap<>();
    Deque<SectionFrame> stack = new ArrayDeque<>();
    for (int i = 0; i < lines.size(); i++) {
      String line = lines.get(i);
      LineInfo info = parseLine(line);
      if (!info.isKey()) {
        continue;
      }
      int indent = info.indent();
      while (!stack.isEmpty() && indent <= stack.peek().indent()) {
        stack.pop();
      }
      String path = stackPath(stack, info.key());
      if (info.isSection()) {
        stack.push(new SectionFrame(info.key(), indent));
        ends.put(path, i);
      } else {
        if (!stack.isEmpty()) {
          ends.put(stackPath(stack, null), i);
        }
      }
    }
    return ends;
  }

  private boolean isUnderInsertedSection(String key, Set<String> insertedSections) {
    for (String section : insertedSections) {
      if (key.equals(section) || key.startsWith(section + ".")) {
        return true;
      }
    }
    return false;
  }

  /**
   * 当父级段缺失时，寻找“最靠近已存在父段”的模板 section 块。
   *
   * <p>避免直接插入深层子段导致缩进失效。
   */
  private SectionCandidate resolveMissingSection(
      String parent, Map<String, Integer> sectionEnd, Map<String, List<String>> sectionBlocks) {
    String candidate = parent;
    while (!candidate.isEmpty()) {
      List<String> block = sectionBlocks.get(candidate);
      String candidateParent = parentPath(candidate);
      boolean parentExists = candidateParent.isEmpty() || sectionEnd.containsKey(candidateParent);
      if (block != null && !block.isEmpty() && parentExists) {
        return new SectionCandidate(candidate, block);
      }
      candidate = parentPath(candidate);
    }
    logger.warn("配置合并未找到可插入的父级段: " + parent + "，请手动合并配置");
    return null;
  }

  private int resolveSectionInsertIndex(
      String sectionPath, Map<String, Integer> sectionEnd, int fallback) {
    String parent = parentPath(sectionPath);
    Integer parentIndex = sectionEnd.get(parent);
    if (parentIndex != null) {
      return parentIndex + 1;
    }
    return fallback;
  }

  /**
   * 解析单行 key 信息（缩进/键名/是否 section）。
   *
   * <p>仅支持单行 key-value 或 key: 形式；列表项与复杂语法将被忽略。
   */
  private LineInfo parseLine(String line) {
    int indent = 0;
    while (indent < line.length() && line.charAt(indent) == ' ') {
      indent++;
    }
    String trimmed = line.trim();
    if (trimmed.startsWith("#") || trimmed.startsWith("-") || !trimmed.contains(":")) {
      return LineInfo.notKey();
    }
    int colonIndex = line.indexOf(':', indent);
    if (colonIndex <= indent) {
      return LineInfo.notKey();
    }
    String key = line.substring(indent, colonIndex).trim();
    if (key.isEmpty()) {
      return LineInfo.notKey();
    }
    String rest = line.substring(colonIndex + 1);
    int commentIndex = rest.indexOf(" #");
    if (commentIndex >= 0) {
      rest = rest.substring(0, commentIndex);
    }
    boolean section = rest.trim().isEmpty();
    return new LineInfo(true, key, indent, section);
  }

  /** 路径的嵌套深度：顶层为 0。 */
  private int depth(String path) {
    return (int) path.chars().filter(c -> c == '.').count();
  }

  private String parentPath(String key) {
    int index = key.lastIndexOf('.');
    if (index <= 0) {
      return "";
    }
    return key.substring(0, index);
  }

  private String stackPath(Deque<SectionFrame> stack, String leaf) {
    if (stack.isEmpty()) {
      return leaf == null ? "" : leaf;
    }
    StringBuilder sb = new StringBuilder();
    for (java.util.Iterator<SectionFrame> it = stack.descendingIterator(); it.hasNext(); ) {
      SectionFrame frame = it.next();
      if (sb.length() > 0) {
        sb.append('.');
      }
      sb.append(frame.key());
    }
    if (leaf != null) {
      if (sb.length() > 0) {
        sb.append('.');
      }
      sb.append(leaf);
    }
    return sb.toString();
  }

  private String joinLines(List<String> lines) {
    if (lines.isEmpty()) {
      return "";
    }
    return String.join("\n", lines) + "\n";
  }

  /**
   * 待插入的模板块。
   *
   * @param index 插入到用户文件的哪一行之前
   * @param depth 块所属路径的嵌套深度（顶层为 0），同一位置时决定先后
   * @param order 模板顺序
   * @param lines 前置注释与键行
   */
  private record InsertBlock(int index, int depth, int order, List<String> lines) {}

  private record SectionCandidate(String sectionPath, List<String> blockLines) {}

  private record SectionFrame(String key, int indent) {}

  private record LineInfo(boolean isKey, String key, int indent, boolean isSection) {
    static LineInfo notKey() {
      return new LineInfo(false, "", 0, false);
    }
  }
}

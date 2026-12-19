package org.fetarute.fetaruteTCAddon.inspector;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import org.bukkit.configuration.ConfigurationSection;

/**
 * 列检员的配置（{@code config.yml} 的 {@code inspector} 段）。
 *
 * @param enabled 是否启用
 * @param depots 可作业的车库或股道（节点写法）
 * @param depotRangeBlocks 离所辖车库任一股道的牌子多少格以内算在车库
 * @param graceSeconds 离开车库后多少秒内未返回即下岗
 * @param earlySpawnSeconds 提前出库最多提前多少秒
 * @param protectionRangeBlocks 离车头多少格以内才能设、撤防护
 * @param protectionOverrunSeconds 过计划时刻多少秒防护还没撤，由系统代撤
 * @param pointsPerTrain 每列抽几个点
 * @param minPoints 少于几个点本列免检
 * @param secondsPerPoint 按每点多少秒算一列要多久
 * @param knockSeconds 敲一个点要按住多少秒（每秒响一下）
 * @param localSeconds 就地处理要按住多少秒
 * @param repairSeconds 扣修要按住多少秒
 * @param restSeconds 办完一列后至少歇多少秒才排下一列
 * @param faultRate 一列车有一处毛病的概率
 * @param generalRatio 有毛病时是一般毛病的比例
 * @param sideOffsetBlocks 检查点离轨道中心线多少格
 * @param hitboxWidth 点击范围的宽（格）
 * @param hitboxHeight 点击范围的高（格）
 * @param leakRangeBlocks 风管漏风多少格以内听得到、看得到
 * @param knockParticles 敲击时是否带弱粒子
 * @param reviewSeconds 撤防护后检查点按结果亮多少秒（复盘）；0 表示不复盘
 * @param knockSounds 三种敲击声
 */
record InspectorConfig(
    boolean enabled,
    List<String> depots,
    double depotRangeBlocks,
    int graceSeconds,
    int earlySpawnSeconds,
    double protectionRangeBlocks,
    int protectionOverrunSeconds,
    int pointsPerTrain,
    int minPoints,
    int secondsPerPoint,
    int knockSeconds,
    int localSeconds,
    int repairSeconds,
    int restSeconds,
    double faultRate,
    double generalRatio,
    double sideOffsetBlocks,
    float hitboxWidth,
    float hitboxHeight,
    double leakRangeBlocks,
    boolean knockParticles,
    int reviewSeconds,
    Map<KnockSound, List<SoundLayer>> knockSounds) {

  /**
   * 敲击声的一层。
   *
   * @param sound 声音键（如 {@code block.anvil.land}）
   * @param volume 音量
   * @param pitch 音高
   * @param delayTicks 晚几 tick 响
   */
  record SoundLayer(String sound, float volume, float pitch, int delayTicks) {

    /** 解析 {@code "声音键 音量 音高 [晚几 tick]"}；写错时为 {@code null}。 */
    static SoundLayer parse(String text) {
      if (text == null) {
        return null;
      }
      String[] parts = text.trim().split("\\s+");
      if (parts.length < 3 || parts.length > 4 || parts[0].isEmpty()) {
        return null;
      }
      try {
        float volume = Float.parseFloat(parts[1]);
        float pitch = Float.parseFloat(parts[2]);
        int delay = parts.length == 4 ? Integer.parseInt(parts[3]) : 0;
        if (!(volume >= 0.0f) || !(pitch > 0.0f) || delay < 0) {
          return null;
        }
        return new SoundLayer(parts[0].toLowerCase(Locale.ROOT), volume, pitch, delay);
      } catch (NumberFormatException ex) {
        return null;
      }
    }
  }

  private static final Map<KnockSound, List<String>> DEFAULT_SOUNDS =
      Map.of(
          KnockSound.NORMAL,
          List.of("block.anvil.land 0.25 2.0", "block.note_block.bell 0.4 1.8"),
          KnockSound.LOOSE,
          List.of("block.anvil.land 0.25 2.0", "block.chain.hit 1.0 0.8 2"),
          KnockSound.DAMAGED,
          List.of("block.anvil.land 0.15 1.2", "block.heavy_core.place 1.0 0.6"));

  InspectorConfig {
    depots = depots == null ? List.of() : List.copyOf(depots);
    knockSounds = knockSounds == null ? defaultSounds() : Map.copyOf(knockSounds);
  }

  /** 默认配置。 */
  static InspectorConfig defaults() {
    return from(null, message -> {});
  }

  private static Map<KnockSound, List<SoundLayer>> defaultSounds() {
    Map<KnockSound, List<SoundLayer>> sounds = new EnumMap<>(KnockSound.class);
    DEFAULT_SOUNDS.forEach(
        (sound, layers) -> sounds.put(sound, layers.stream().map(SoundLayer::parse).toList()));
    return sounds;
  }

  /**
   * 读配置；写错的项回退默认值并提示。
   *
   * @param section {@code inspector} 段；没有时用默认值
   * @param warn 提示
   */
  static InspectorConfig from(ConfigurationSection section, Consumer<String> warn) {
    if (section == null) {
      return new InspectorConfig(
          true,
          List.of(),
          64.0,
          30,
          240,
          6.0,
          30,
          8,
          3,
          12,
          3,
          3,
          15,
          30,
          0.35,
          0.25,
          1.7,
          1.0f,
          1.5f,
          8.0,
          true,
          10,
          defaultSounds());
    }
    int minPoints = clamp(section.getInt("work-order.min-points", 3), 1, 64);
    int local = clamp(section.getInt("treat.local-seconds", 3), 1, 60);
    return new InspectorConfig(
        section.getBoolean("enabled", true),
        depots(section),
        clamp(section.getDouble("depot-range-blocks", 64.0), 8.0, 512.0),
        clamp(section.getInt("grace-seconds", 30), 0, 600),
        clamp(section.getInt("early-spawn-seconds", 240), 30, 900),
        clamp(section.getDouble("protection.range-blocks", 6.0), 1.0, 32.0),
        clamp(section.getInt("protection.overrun-seconds", 30), 0, 120),
        clamp(section.getInt("work-order.points-per-train", 8), minPoints, 64),
        minPoints,
        clamp(section.getInt("work-order.seconds-per-point", 12), 1, 120),
        clamp(section.getInt("knock-seconds", 3), 1, 10),
        local,
        clamp(section.getInt("treat.repair-seconds", 15), local + 1, 120),
        clamp(section.getInt("job.rest-seconds", 30), 0, 300),
        clamp(section.getDouble("faults.rate", 0.35), 0.0, 1.0),
        clamp(section.getDouble("faults.general-ratio", 0.25), 0.0, 1.0),
        clamp(section.getDouble("marks.side-offset-blocks", 1.7), 0.0, 6.0),
        (float) clamp(section.getDouble("marks.hitbox-width", 1.0), 0.2, 4.0),
        (float) clamp(section.getDouble("marks.hitbox-height", 1.5), 0.2, 4.0),
        clamp(section.getDouble("faults.leak-range-blocks", 8.0), 0.0, 32.0),
        section.getBoolean("knock-particles", true),
        clamp(section.getInt("review-seconds", 10), 0, 60),
        sounds(section.getConfigurationSection("knock-sounds"), warn));
  }

  private static List<String> depots(ConfigurationSection section) {
    List<String> depots = new ArrayList<>();
    for (String depot : section.getStringList("depots")) {
      if (depot != null && !depot.isBlank()) {
        depots.add(depot.trim());
      }
    }
    return depots;
  }

  private static Map<KnockSound, List<SoundLayer>> sounds(
      ConfigurationSection section, Consumer<String> warn) {
    Map<KnockSound, List<SoundLayer>> sounds = new EnumMap<>(defaultSounds());
    if (section == null) {
      return sounds;
    }
    for (KnockSound sound : KnockSound.values()) {
      if (!section.contains(sound.key())) {
        continue;
      }
      List<SoundLayer> layers = new ArrayList<>();
      boolean valid = true;
      for (String text : section.getStringList(sound.key())) {
        SoundLayer layer = SoundLayer.parse(text);
        if (layer == null) {
          warn.accept("inspector.knock-sounds." + sound.key() + " 写错了：" + text);
          valid = false;
        } else {
          layers.add(layer);
        }
      }
      if (valid && !layers.isEmpty()) {
        sounds.put(sound, layers);
      }
    }
    return sounds;
  }

  /** 这条股道（节点写法）是否可作业：配置写车库代码表示这个车库的所有股道，写到股道号表示只有那一条。 */
  boolean accepts(String node) {
    if (node == null) {
      return false;
    }
    for (String depot : depots) {
      if (node.equalsIgnoreCase(depot)
          || node.toLowerCase(Locale.ROOT).startsWith(depot.toLowerCase(Locale.ROOT) + ":")) {
        return true;
      }
    }
    return false;
  }

  /** 按这么多秒的可检时间，这一列抽几个点；不够最少点数时为 0。 */
  int pointsFor(long leadSeconds) {
    long fit = Math.max(0L, leadSeconds) / secondsPerPoint;
    return fit < minPoints ? 0 : (int) Math.min(pointsPerTrain, fit);
  }

  private static int clamp(int value, int min, int max) {
    return Math.max(min, Math.min(max, value));
  }

  private static double clamp(double value, double min, double max) {
    return Double.isFinite(value) ? Math.max(min, Math.min(max, value)) : min;
  }
}

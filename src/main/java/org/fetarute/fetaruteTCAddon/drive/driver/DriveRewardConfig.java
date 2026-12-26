package org.fetarute.fetaruteTCAddon.drive.driver;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import org.bukkit.configuration.ConfigurationSection;
import org.fetarute.fetaruteTCAddon.drive.driver.score.ScoreRules;

/**
 * 驾驶奖励（{@code drive.yml} 的 {@code rewards} 段）：调度任务按驾驶距离与停站数发经验与服务器钱币。
 *
 * <p>开到终点站全额，中途结束、被收回按已开的部分；卡住被收回、超过任务时限、越站交还不发；路考与练习不发。ATO 运行的那段按 {@code atoMultiplier} 发，再按评级乘系数。
 *
 * @param enabled 是否发奖励
 * @param experiencePerKm 每公里（1000 格）给多少经验
 * @param experiencePerStop 每停一站给多少经验
 * @param moneyPerKm 每公里给多少钱币
 * @param moneyPerStop 每停一站给多少钱币
 * @param atoMultiplier ATO 运行的那段（里程与停站）按这个比例发
 * @param gradeMultipliers 按评级乘的系数；没写的评级按 1
 * @param moneyCommand 没有 Vault 时发钱币的控制台命令（{@code {player}} 玩家名、{@code {amount}} 数额）；为空时不发钱币
 * @param currencyName 钱币的名称，用在提示里（不传给经济插件）
 * @param awayAfterTimeouts ATO 下连续多少站超时未确认发车就判定驾驶员不在，不在的那段不计奖励；0 表示不判定
 * @param crewBonus 同车加成：驾驶员人工驾驶、车上同时有车掌在岗的那段（停站与里程），驾驶员与车掌的奖励都多发这个比例（0.5 即 +50%）；0 表示不加
 * @param signallerTrainRatio 信号员每经手一列车（超时代排的不计）的奖励是驾驶员人工停站单价的几倍
 * @param stationMasterTrainRatio 站长每亲手发一次发车信号的奖励是驾驶员人工停站单价的几倍
 * @param inspector 列检各项作业折合的人工停站次数
 */
public record DriveRewardConfig(
    boolean enabled,
    double experiencePerKm,
    double experiencePerStop,
    double moneyPerKm,
    double moneyPerStop,
    double atoMultiplier,
    Map<ScoreRules.Grade, Double> gradeMultipliers,
    String moneyCommand,
    String currencyName,
    int awayAfterTimeouts,
    double crewBonus,
    double signallerTrainRatio,
    double stationMasterTrainRatio,
    InspectorRates inspector) {

  public DriveRewardConfig {
    experiencePerKm = Math.max(0.0, experiencePerKm);
    experiencePerStop = Math.max(0.0, experiencePerStop);
    moneyPerKm = Math.max(0.0, moneyPerKm);
    moneyPerStop = Math.max(0.0, moneyPerStop);
    atoMultiplier = Math.max(0.0, atoMultiplier);
    gradeMultipliers = gradeMultipliers == null ? Map.of() : Map.copyOf(gradeMultipliers);
    moneyCommand = moneyCommand == null ? "" : moneyCommand.trim();
    currencyName =
        currencyName == null || currencyName.isBlank() ? DEFAULT_CURRENCY : currencyName.trim();
    awayAfterTimeouts = Math.max(0, awayAfterTimeouts);
    crewBonus = Double.isFinite(crewBonus) ? Math.max(0.0, crewBonus) : 0.0;
    signallerTrainRatio =
        Double.isFinite(signallerTrainRatio)
            ? Math.max(0.0, signallerTrainRatio)
            : DEFAULT_SIGNALLER_TRAIN_RATIO;
    stationMasterTrainRatio =
        Double.isFinite(stationMasterTrainRatio)
            ? Math.max(0.0, stationMasterTrainRatio)
            : DEFAULT_STATION_MASTER_TRAIN_RATIO;
    inspector = inspector == null ? InspectorRates.DEFAULT : inspector;
  }

  /**
   * 列检奖励按人工停站单价的倍数独立配置。发现与正确处置叠加，整班合计后再乘评级。
   *
   * @param train 完整检车并及时撤防
   * @param detection 正确识别故障
   * @param local 正确就地处理
   * @param repair 正确扣修
   * @param quiz 普通值守听音答对
   */
  public record InspectorRates(
      double train, double detection, double local, double repair, double quiz) {
    private static final InspectorRates DEFAULT = new InspectorRates(1.0, 0.2, 0.2, 0.6, 0.1);

    private static InspectorRates from(ConfigurationSection section, Consumer<String> warn) {
      return new InspectorRates(
          nonNegative(section, "inspector-per-train-ratio", DEFAULT.train, warn),
          nonNegative(section, "inspector-per-detection-ratio", DEFAULT.detection, warn),
          nonNegative(section, "inspector-per-local-ratio", DEFAULT.local, warn),
          nonNegative(section, "inspector-per-repair-ratio", DEFAULT.repair, warn),
          nonNegative(section, "inspector-per-quiz-ratio", DEFAULT.quiz, warn));
    }
  }

  /** 未指定列检奖励时采用内置单价。 */
  public DriveRewardConfig(
      boolean enabled,
      double experiencePerKm,
      double experiencePerStop,
      double moneyPerKm,
      double moneyPerStop,
      double atoMultiplier,
      Map<ScoreRules.Grade, Double> gradeMultipliers,
      String moneyCommand,
      String currencyName,
      int awayAfterTimeouts,
      double crewBonus,
      double signallerTrainRatio,
      double stationMasterTrainRatio) {
    this(
        enabled,
        experiencePerKm,
        experiencePerStop,
        moneyPerKm,
        moneyPerStop,
        atoMultiplier,
        gradeMultipliers,
        moneyCommand,
        currencyName,
        awayAfterTimeouts,
        crewBonus,
        signallerTrainRatio,
        stationMasterTrainRatio,
        InspectorRates.DEFAULT);
  }

  /** 不写信号员、站长单价比例时按默认值（1 倍、0.5 倍）。 */
  public DriveRewardConfig(
      boolean enabled,
      double experiencePerKm,
      double experiencePerStop,
      double moneyPerKm,
      double moneyPerStop,
      double atoMultiplier,
      Map<ScoreRules.Grade, Double> gradeMultipliers,
      String moneyCommand,
      String currencyName,
      int awayAfterTimeouts,
      double crewBonus) {
    this(
        enabled,
        experiencePerKm,
        experiencePerStop,
        moneyPerKm,
        moneyPerStop,
        atoMultiplier,
        gradeMultipliers,
        moneyCommand,
        currencyName,
        awayAfterTimeouts,
        crewBonus,
        DEFAULT_SIGNALLER_TRAIN_RATIO,
        DEFAULT_STATION_MASTER_TRAIN_RATIO,
        InspectorRates.DEFAULT);
  }

  /** 默认的钱币名称。 */
  static final String DEFAULT_CURRENCY = "FRD";

  /** 信号员每列车单价比例的默认值。 */
  static final double DEFAULT_SIGNALLER_TRAIN_RATIO = 1.0;

  /** 站长每次发车信号单价比例的默认值：站长一次只办一列车在站台上的一段，比信号员排一条进路轻。 */
  static final double DEFAULT_STATION_MASTER_TRAIN_RATIO = 0.5;

  /** 内置默认值。 */
  public static DriveRewardConfig defaults() {
    Map<ScoreRules.Grade, Double> grades = new EnumMap<>(ScoreRules.Grade.class);
    grades.put(ScoreRules.Grade.S, 1.5);
    grades.put(ScoreRules.Grade.A, 1.2);
    grades.put(ScoreRules.Grade.B, 1.0);
    grades.put(ScoreRules.Grade.C, 0.8);
    grades.put(ScoreRules.Grade.D, 0.5);
    return new DriveRewardConfig(
        true,
        10.0,
        2.0,
        20.0,
        5.0,
        0.5,
        grades,
        "eco give {player} {amount}",
        DEFAULT_CURRENCY,
        3,
        0.5,
        DEFAULT_SIGNALLER_TRAIN_RATIO,
        DEFAULT_STATION_MASTER_TRAIN_RATIO,
        InspectorRates.DEFAULT);
  }

  /** 这个评级乘的系数；没写的按 1。 */
  public double gradeMultiplier(ScoreRules.Grade grade) {
    return grade == null ? 1.0 : gradeMultipliers.getOrDefault(grade, 1.0);
  }

  /**
   * 从 {@code rewards} 段解析；段缺失时返回默认值，非法项回退默认值并提示。
   *
   * @param section {@code drive.yml} 的 {@code rewards} 段，可为空
   */
  public static DriveRewardConfig from(ConfigurationSection section, Consumer<String> warn) {
    DriveRewardConfig d = defaults();
    if (section == null) {
      return d;
    }
    Consumer<String> sink = warn != null ? warn : message -> {};
    Map<ScoreRules.Grade, Double> grades = new EnumMap<>(ScoreRules.Grade.class);
    grades.putAll(d.gradeMultipliers);
    ConfigurationSection gradeSection = section.getConfigurationSection("grade-multipliers");
    if (gradeSection != null) {
      for (String key : gradeSection.getKeys(false)) {
        ScoreRules.Grade grade;
        try {
          grade = ScoreRules.Grade.valueOf(key.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
          sink.accept("drive.yml 的 rewards.grade-multipliers 里没有评级 " + key + "，已忽略");
          continue;
        }
        double value = gradeSection.getDouble(key, Double.NaN);
        if (!Double.isFinite(value) || value < 0.0) {
          sink.accept("drive.yml 的 rewards.grade-multipliers." + key + " 不能为负数，使用默认值");
          continue;
        }
        grades.put(grade, value);
      }
    }
    return new DriveRewardConfig(
        section.getBoolean("enabled", d.enabled),
        nonNegative(section, "experience-per-km", d.experiencePerKm, sink),
        nonNegative(section, "experience-per-stop", d.experiencePerStop, sink),
        nonNegative(section, "money-per-km", d.moneyPerKm, sink),
        nonNegative(section, "money-per-stop", d.moneyPerStop, sink),
        nonNegative(section, "ato-multiplier", d.atoMultiplier, sink),
        grades,
        section.getString("money-command", d.moneyCommand),
        section.getString("currency-name", d.currencyName),
        (int) Math.round(nonNegative(section, "away-after-timeouts", d.awayAfterTimeouts, sink)),
        nonNegative(section, "crew-bonus", d.crewBonus, sink),
        nonNegative(section, "signaller-per-train-ratio", d.signallerTrainRatio, sink),
        nonNegative(section, "station-master-per-train-ratio", d.stationMasterTrainRatio, sink),
        InspectorRates.from(section, sink));
  }

  private static double nonNegative(
      ConfigurationSection section, String key, double fallback, Consumer<String> warn) {
    if (!section.contains(key)) {
      return fallback;
    }
    double value = section.getDouble(key, Double.NaN);
    if (!Double.isFinite(value) || value < 0.0) {
      warn.accept("drive.yml 的 rewards." + key + " 不能为负数，使用默认值 " + fallback);
      return fallback;
    }
    return value;
  }
}

package org.fetarute.fetaruteTCAddon.drive.license;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.bukkit.configuration.ConfigurationSection;
import org.fetarute.fetaruteTCAddon.drive.DrivePermissions;
import org.fetarute.fetaruteTCAddon.signaller.SignallerService;
import org.fetarute.fetaruteTCAddon.stationmaster.StationMasterService;

/**
 * 操作许可证与考试（{@code drive.yml} 的 {@code license} 段）。
 *
 * @param enabled 是否启用操作许可证：关闭时不能考试，已发的证也不再给权限
 * @param examWindowMinutes 报名后多久内要考完（教程与信号员考试、信号员练习上岗前；路考与车掌考试以派出的任务为准）
 * @param retryCooldownMinutes 考试不及格后多久才能再考
 * @param reissueCooldownMinutes 两次补发之间至少隔多久
 * @param classes 各项资格，按声明顺序
 * @param training 路考练习与应急演练
 */
public record LicenseConfig(
    boolean enabled,
    int examWindowMinutes,
    int retryCooldownMinutes,
    int reissueCooldownMinutes,
    List<LicenseClass> classes,
    TrainingConfig training) {

  public LicenseConfig {
    examWindowMinutes = Math.max(1, examWindowMinutes);
    retryCooldownMinutes = Math.max(0, retryCooldownMinutes);
    reissueCooldownMinutes = Math.max(0, reissueCooldownMinutes);
    classes = classes == null ? List.of() : List.copyOf(classes);
    training = training == null ? TrainingConfig.defaults() : training;
  }

  /** 默认：驾驶两级（见习考新手教程，正式要先有见习、再路考），车掌与信号员各一项、不要求先有驾驶资格（车掌在调度列车上值乘考，信号员在控制台上值守考）。 */
  public static LicenseConfig defaults() {
    return new LicenseConfig(
        true,
        30,
        10,
        10,
        List.of(
            new LicenseClass(
                "learner",
                "见习驾驶",
                "驾驶非调度列车，使用新手教程与驾驶提示",
                true,
                List.of(),
                LicenseClass.Exam.TUTORIAL,
                1,
                0,
                true,
                true,
                true,
                0,
                List.of(DrivePermissions.BASE)),
            new LicenseClass(
                "driver",
                "正式驾驶",
                "领取驾驶任务或直接接管调度列车（人工与 ATO）、自选仿真等级、查看驾驶记录与排行",
                true,
                List.of("learner"),
                LicenseClass.Exam.ROAD_TEST,
                3,
                70,
                false,
                false,
                false,
                1,
                List.of(DrivePermissions.DRIVER)),
            new LicenseClass(
                "guard",
                "车掌",
                "在调度列车上当车掌：开关车门、站台监视、确认出站信号、按发车铃",
                true,
                List.of(),
                LicenseClass.Exam.GUARD,
                3,
                70,
                false,
                false,
                false,
                1,
                List.of(DrivePermissions.GUARD)),
            new LicenseClass(
                "signaller",
                "信号员",
                "在信号楼控制台上值守：排列进路、扣车、改停股道、回复驾驶员呼叫",
                true,
                List.of(),
                LicenseClass.Exam.SIGNALLER,
                5,
                70,
                false,
                false,
                false,
                1,
                List.of(SignallerService.PERMISSION)),
            new LicenseClass(
                "station-master",
                "站长",
                "在车站站台上值守：接发列车、发车信号、站台扣车、催关、清客与站台紧急停车",
                true,
                List.of(),
                LicenseClass.Exam.STATION_MASTER,
                5,
                70,
                false,
                false,
                false,
                1,
                List.of(StationMasterService.PERMISSION)),
            new LicenseClass(
                "inspector",
                "列检员",
                "在车库设防护、沿车敲检并处置故障",
                true,
                List.of(),
                LicenseClass.Exam.INSPECTOR,
                3,
                70,
                false,
                false,
                false,
                1,
                List.of(org.fetarute.fetaruteTCAddon.inspector.InspectorService.PERMISSION))),
        TrainingConfig.defaults());
  }

  /** 驾驶的第几级：按配置里的先后数驾驶的各级，从 1 起；车掌、信号员不占级数，与没有这一项一样为 0。 */
  public int levelOf(String id) {
    Optional<LicenseClass> found = find(id);
    if (found.isEmpty() || !found.get().graded()) {
      return 0;
    }
    int level = 0;
    for (LicenseClass license : classes) {
      if (license.graded()) {
        level++;
      }
      if (license == found.get()) {
        return level;
      }
    }
    return 0;
  }

  /** 按标识找一级（不分大小写）。 */
  public Optional<LicenseClass> find(String id) {
    if (id == null) {
      return Optional.empty();
    }
    String key = id.trim().toLowerCase(Locale.ROOT);
    return classes.stream().filter(c -> c.id().equals(key)).findFirst();
  }

  /**
   * 从 {@code license} 段解析；段缺失时用默认值，非法项回退默认值并提示。
   *
   * @param section {@code drive.yml} 的 {@code license} 段，可为空
   */
  public static LicenseConfig from(ConfigurationSection section, Consumer<String> warn) {
    LicenseConfig d = defaults();
    if (section == null) {
      return d;
    }
    Consumer<String> sink = warn != null ? warn : message -> {};
    List<LicenseClass> classes = new ArrayList<>();
    ConfigurationSection classSection = section.getConfigurationSection("classes");
    if (classSection == null) {
      classes.addAll(d.classes());
    } else {
      for (String key : classSection.getKeys(false)) {
        ConfigurationSection entry = classSection.getConfigurationSection(key);
        if (entry == null) {
          continue;
        }
        LicenseClass.Exam exam = LicenseClass.Exam.parse(entry.getString("exam", "road-test"));
        if (exam == null) {
          sink.accept(
              "drive.yml 的 license.classes."
                  + key
                  + ".exam 只能是 tutorial、road-test、guard、signaller 、station-master 或 inspector，已跳过这一项");
          continue;
        }
        classes.add(
            new LicenseClass(
                key,
                entry.getString("name", key),
                entry.getString("description", ""),
                entry.getBoolean("enabled", true),
                entry.getStringList("requires"),
                exam,
                exam == LicenseClass.Exam.SIGNALLER
                        || exam == LicenseClass.Exam.STATION_MASTER
                        || exam == LicenseClass.Exam.INSPECTOR
                    ? entry.getInt("exam-trains", exam == LicenseClass.Exam.INSPECTOR ? 3 : 5)
                    : entry.getInt("exam-stops", 3),
                entry.getInt("min-points", 70),
                entry.getBoolean("allow-emergency", false),
                entry.getBoolean("allow-overrun", false),
                entry.getBoolean("allow-wrong-door", false),
                entry.getInt("training-runs", exam == LicenseClass.Exam.TUTORIAL ? 0 : 1),
                entry.getStringList("grants"),
                exam == LicenseClass.Exam.GUARD
                    ? entry.getInt("drill-seconds", LicenseClass.DEFAULT_DRILL_SECONDS)
                    : 0));
      }
    }
    Set<String> ids = new LinkedHashSet<>();
    for (LicenseClass c : classes) {
      ids.add(c.id());
    }
    for (LicenseClass c : classes) {
      for (String required : c.requires()) {
        if (!ids.contains(required.trim().toLowerCase(Locale.ROOT))) {
          sink.accept(
              "drive.yml 的 license.classes." + c.id() + ".requires 里的 " + required + " 不存在");
        }
      }
    }
    return new LicenseConfig(
        section.getBoolean("enabled", d.enabled()),
        section.getInt("exam-window-minutes", d.examWindowMinutes()),
        section.getInt("retry-cooldown-minutes", d.retryCooldownMinutes()),
        section.getInt("reissue-cooldown-minutes", d.reissueCooldownMinutes()),
        classes,
        TrainingConfig.from(section.getConfigurationSection("training"), sink));
  }
}

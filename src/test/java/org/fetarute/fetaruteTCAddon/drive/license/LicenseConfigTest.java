package org.fetarute.fetaruteTCAddon.drive.license;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.fetarute.fetaruteTCAddon.drive.DrivePermissions;
import org.fetarute.fetaruteTCAddon.signaller.SignallerService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("操作许可证配置")
class LicenseConfigTest {

  @Test
  @DisplayName("默认驾驶两级：教程考见习驾驶，路考正式驾驶且要先有见习驾驶")
  void defaults() {
    LicenseConfig config = LicenseConfig.defaults();
    LicenseClass learner = config.find("learner").orElseThrow();
    LicenseClass driver = config.find("DRIVER").orElseThrow();
    assertEquals("见习驾驶", learner.name());
    assertEquals("正式驾驶", driver.name());
    assertEquals(LicenseClass.Exam.TUTORIAL, learner.exam());
    assertEquals(List.of(DrivePermissions.BASE), learner.grants());
    assertEquals(LicenseClass.Exam.ROAD_TEST, driver.exam());
    assertEquals(List.of("learner"), driver.requires());
    assertEquals(List.of(DrivePermissions.DRIVER), driver.grants());
    assertEquals(1, config.levelOf("learner"));
    assertEquals(2, config.levelOf("driver"));
    assertEquals(0, config.levelOf("free"), "旧 ID 不再是等级");
    assertEquals(0, learner.trainingRuns());
    assertEquals(1, driver.trainingRuns());
    assertEquals(TrainingConfig.defaults(), config.training());
  }

  @Test
  @DisplayName("按配置解析：等级按声明顺序编号，认不出的考试方式跳过并提示，requires 指向不存在的等级时提示")
  void parse() throws Exception {
    YamlConfiguration yaml = new YamlConfiguration();
    yaml.loadFromString(
        """
        license:
          enabled: true
          exam-window-minutes: 20
          retry-cooldown-minutes: 5
          training:
            drill: false
            drill-max-delay-seconds: 60
            max-delay-seconds: 30
            handback-delay-seconds: 300
            routes: [" prac-1 ", ""]
          classes:
            basic:
              name: 见习证
              exam: tutorial
              grants: [fetarute.drive]
            broken:
              exam: written
            pro:
              name: 正式证
              requires: [basic, ghost]
              exam: dispatch
              training-runs: 3
              exam-stops: 5
              min-points: 80
              allow-overrun: true
              grants: [fetarute.drive.driver]
        """);
    List<String> warnings = new ArrayList<>();
    LicenseConfig config =
        LicenseConfig.from(yaml.getConfigurationSection("license"), warnings::add);
    assertEquals(20, config.examWindowMinutes());
    assertEquals(5, config.retryCooldownMinutes());
    assertEquals(List.of("basic", "pro"), config.classes().stream().map(LicenseClass::id).toList());
    LicenseClass pro = config.find("pro").orElseThrow();
    assertEquals(5, pro.examStops());
    assertEquals(80, pro.minPoints());
    assertTrue(pro.allowOverrun());
    assertFalse(pro.allowEmergency());
    assertEquals(2, config.levelOf("pro"));
    assertEquals(3, pro.trainingRuns());
    assertEquals(0, config.find("basic").orElseThrow().trainingRuns());
    TrainingConfig training = config.training();
    assertFalse(training.drill());
    assertEquals(60, training.drillMaxDelaySeconds());
    assertEquals(60, training.maxDelaySeconds(), "撤演练的阈值不低于不安排演练的阈值");
    assertEquals(300, training.handbackDelaySeconds());
    assertEquals(List.of("PRAC-1"), training.routes());
    assertTrue(training.allowsRoute("prac-1"));
    assertFalse(training.allowsRoute("MT-3"));
    assertFalse(training.allowsRoute(null));
    assertTrue(TrainingConfig.defaults().allowsRoute("MT-3"), "没配练习线路时用正式车次");
    assertTrue(warnings.stream().anyMatch(w -> w.contains("broken")));
    assertTrue(warnings.stream().anyMatch(w -> w.contains("ghost")));
  }

  @Test
  @DisplayName("车掌与驾驶并列：不占驾驶的级数，不要求驾驶资格，先练习一次再在调度列车上值乘考，考过给车掌权限；随插件附带的 drive.yml 与默认值一致")
  void guardClass() throws Exception {
    LicenseClass guard = LicenseConfig.defaults().find("guard").orElseThrow();
    assertEquals(LicenseClass.Exam.GUARD, guard.exam());
    assertEquals(List.of(), guard.requires());
    assertEquals(List.of(DrivePermissions.GUARD), guard.grants());
    assertEquals(1, guard.trainingRuns(), "报名车掌考试前也要先练习一次");
    assertEquals(3, guard.examStops());
    assertEquals(LicenseClass.Exam.GUARD, LicenseClass.Exam.parse(" Guard "));

    YamlConfiguration bundled = new YamlConfiguration();
    try (var stream = getClass().getClassLoader().getResourceAsStream("drive.yml")) {
      bundled.loadFromString(
          new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
    }
    List<String> warnings = new ArrayList<>();
    LicenseConfig parsed =
        LicenseConfig.from(bundled.getConfigurationSection("license"), warnings::add);
    assertEquals(List.of(), warnings);
    assertEquals(guard, parsed.find("guard").orElseThrow());
    assertEquals(LicenseClass.Post.GUARD, guard.post());
    assertFalse(guard.graded(), "车掌与驾驶并列，不是驾驶的更高一级");
    assertEquals(0, parsed.levelOf("guard"), "车掌不占驾驶的级数");
    assertEquals(2, parsed.levelOf("driver"));

    YamlConfiguration custom = new YamlConfiguration();
    custom.loadFromString(
        """
        classes:
          guard:
            exam: guard
            drill-seconds: 20
          quiet:
            exam: guard
            drill-seconds: 0
          driver:
            exam: road-test
            drill-seconds: 20
        """);
    LicenseConfig drills = LicenseConfig.from(custom, warnings::add);
    assertEquals(20, drills.find("guard").orElseThrow().drillSeconds());
    assertEquals(0, drills.find("quiet").orElseThrow().drillSeconds(), "0 为不演练");
    assertEquals(0, drills.find("driver").orElseThrow().drillSeconds(), "演练只用于车掌考试");
  }

  @Test
  @DisplayName("信号员与驾驶、车掌并列：不要求别的资格，先练习一次再考，亲手排满 5 列、70 分及格，考过给信号员权限；随插件附带的 drive.yml 与默认值一致")
  void signallerClass() throws Exception {
    LicenseClass signaller = LicenseConfig.defaults().find("signaller").orElseThrow();
    assertEquals(LicenseClass.Exam.SIGNALLER, signaller.exam());
    assertEquals(LicenseClass.Post.SIGNALLER, signaller.post());
    assertFalse(signaller.graded());
    assertEquals(List.of(), signaller.requires());
    assertEquals(List.of(SignallerService.PERMISSION), signaller.grants());
    assertEquals(1, signaller.trainingRuns());
    assertEquals(5, signaller.examStops(), "考试要亲手排满的车数");
    assertEquals(70, signaller.minPoints());
    assertEquals(0, signaller.drillSeconds());
    assertEquals(LicenseClass.Exam.SIGNALLER, LicenseClass.Exam.parse(" Signaller "));

    YamlConfiguration bundled = new YamlConfiguration();
    try (var stream = getClass().getClassLoader().getResourceAsStream("drive.yml")) {
      bundled.loadFromString(
          new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
    }
    LicenseConfig parsed = LicenseConfig.from(bundled.getConfigurationSection("license"), m -> {});
    assertEquals(signaller, parsed.find("signaller").orElseThrow());
    assertEquals(
        List.of("learner", "driver", "guard", "signaller", "station-master", "inspector"),
        parsed.classes().stream().map(LicenseClass::id).toList());
    assertEquals(
        LicenseConfig.defaults().classes().stream().map(LicenseClass::name).toList(),
        parsed.classes().stream().map(LicenseClass::name).toList(),
        "模板里的名称与默认值一致");
    assertEquals(0, parsed.levelOf("signaller"));

    YamlConfiguration custom = new YamlConfiguration();
    custom.loadFromString(
        """
        classes:
          signaller:
            exam: signaller
            exam-trains: 8
            exam-stops: 2
        """);
    assertEquals(
        8,
        LicenseConfig.from(custom, m -> {}).find("signaller").orElseThrow().examStops(),
        "信号员读 exam-trains，不读 exam-stops");
  }

  @Test
  @DisplayName("车掌、信号员不论排在哪里都不占级数，驾驶各级照顺序编号")
  void postsDoNotCountAsLevels() throws Exception {
    YamlConfiguration yaml = new YamlConfiguration();
    yaml.loadFromString(
        """
        classes:
          guard:
            exam: guard
          learner:
            exam: tutorial
          signaller:
            exam: signaller
          driver:
            exam: road-test
            requires: [learner]
        """);
    LicenseConfig config = LicenseConfig.from(yaml, message -> {});
    assertEquals(0, config.levelOf("guard"));
    assertEquals(0, config.levelOf("signaller"));
    assertEquals(1, config.levelOf("learner"));
    assertEquals(2, config.levelOf("driver"));
    assertEquals(0, config.levelOf("missing"));
  }

  @Test
  @DisplayName("证号由 UUID 得出，同一名玩家永远相同")
  void cardNumberStable() {
    UUID id = UUID.fromString("3a988dae-ea58-374f-a756-10d056914b46");
    assertEquals("FTA-3A988DAE", LicenseCardItem.number(id));
    assertEquals(LicenseCardItem.number(id), LicenseCardItem.number(id));
  }
}

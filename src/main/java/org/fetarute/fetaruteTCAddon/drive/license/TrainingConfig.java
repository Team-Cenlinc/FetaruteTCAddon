package org.fetarute.fetaruteTCAddon.drive.license;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.LineSpawnMetadata;

/**
 * 新手教程交路、路考练习与应急演练（{@code drive.yml} 的 {@code license.training} 段）。练习跑在正式车次上，所以每一项都要防着练习把全网拖晚：
 * 晚点时不安排演练，晚点过大先撤演练，再大就交还自动运行。
 *
 * @param drill 练习中是否随机安排一次应急演练
 * @param drillMaxDelaySeconds 列车晚点超过这个值时不再安排演练
 * @param maxDelaySeconds 练习或路考中晚点超过这个值：撤掉进行中的演练故障，提示尽快恢复正点
 * @param handbackDelaySeconds 晚点超过这个值：交还自动运行，本次练习或路考不计成绩
 * @param lineLossSeconds 演练的受电中断持续多久
 * @param emergencyReactionSeconds 紧急停车演练：在这么多秒内拉到 EB 算反应及时
 * @param routes 只用这些交路代码的车次练习（以后建了专用练习线时填写）；为空时用正式车次
 * @param tutorialRoutes 未单独设置训练开关时使用的完整交路标识
 * @param tutorialLimit 排队、待接、驾驶中与回收中的训练车合计上限
 * @param tutorialWaitSeconds 排队、出车后接车各自的时限
 * @param tutorialCooldownSeconds 同一玩家两次申请的最小间隔
 */
public record TrainingConfig(
    boolean drill,
    int drillMaxDelaySeconds,
    int maxDelaySeconds,
    int handbackDelaySeconds,
    int lineLossSeconds,
    int emergencyReactionSeconds,
    List<String> routes,
    List<String> tutorialRoutes,
    int tutorialLimit,
    int tutorialWaitSeconds,
    int tutorialCooldownSeconds) {

  /** 交路级见习训练开关。显式关闭也需要持久化，防止旧名单重新授权。 */
  public static final String TRAINING_KEY = "training";

  private static final Pattern ROUTE_CODE = Pattern.compile("[^:\\s*]+:[^:\\s*]+:[^:\\s*]+");

  public TrainingConfig {
    drillMaxDelaySeconds = Math.max(0, drillMaxDelaySeconds);
    maxDelaySeconds = Math.max(drillMaxDelaySeconds, maxDelaySeconds);
    handbackDelaySeconds = Math.max(maxDelaySeconds, handbackDelaySeconds);
    lineLossSeconds = Math.max(5, lineLossSeconds);
    emergencyReactionSeconds = Math.max(1, emergencyReactionSeconds);
    tutorialRoutes = List.copyOf(tutorialRoutes);
    tutorialLimit = Math.max(1, tutorialLimit);
    tutorialWaitSeconds = Math.max(1, Math.min(600, tutorialWaitSeconds));
    tutorialCooldownSeconds = Math.max(1, tutorialCooldownSeconds);
    routes =
        routes == null
            ? List.of()
            : List.copyOf(
                routes.stream()
                    .filter(route -> route != null && !route.isBlank())
                    .map(route -> route.trim().toUpperCase(Locale.ROOT))
                    .toList());
  }

  public static TrainingConfig defaults() {
    return new TrainingConfig(true, 30, 120, 240, 15, 3, List.of(), List.of(), 4, 300, 60);
  }

  /** 这条交路的车次能不能用来练习。 */
  public boolean allowsRoute(String routeCode) {
    return routes.isEmpty()
        || (routeCode != null && routes.contains(routeCode.trim().toUpperCase(Locale.ROOT)));
  }

  /** 教程免任务接管必须逐条明示。只认缓存中由交路 UUID 解析的完整标识，不能按显示线路或裸交路码授权。 */
  public boolean allowsTutorial(RouteId route) {
    return tutorialRoutes.contains(route.value().toUpperCase(Locale.ROOT));
  }

  /** 交路设置优先于旧名单。无完整代码的交路（如同码运营商退回的 UUID）或损坏的开关均不授权。 */
  public boolean allowsTutorial(RouteId route, Map<String, Object> metadata) {
    if (!metadata.containsKey(TRAINING_KEY)) {
      return allowsTutorial(route);
    }
    return LineSpawnMetadata.readBoolean(metadata, TRAINING_KEY).orElse(false)
        && ROUTE_CODE.matcher(route.value()).matches();
  }

  private static List<String> tutorialRoutes(ConfigurationSection section, Consumer<String> warn) {
    List<String> result = new ArrayList<>();
    if (section.contains("tutorial-routes") && !section.isList("tutorial-routes")) {
      warn.accept("drive.yml 的 license.training.tutorial-routes 应为交路列表，已忽略该配置");
    }
    for (String raw : section.getStringList("tutorial-routes")) {
      String code = raw.trim().toUpperCase(Locale.ROOT);
      if (!ROUTE_CODE.matcher(code).matches()) {
        warn.accept("drive.yml 的 license.training.tutorial-routes 需要 运营商:线路:交路，已跳过 " + raw);
      } else if (!result.contains(code)) {
        result.add(code);
      }
    }
    return result;
  }

  /** 从 {@code license.training} 段解析；段缺失时用默认值。 */
  public static TrainingConfig from(ConfigurationSection section, Consumer<String> warn) {
    TrainingConfig d = defaults();
    if (section == null) {
      return d;
    }
    return new TrainingConfig(
        section.getBoolean("drill", d.drill()),
        section.getInt("drill-max-delay-seconds", d.drillMaxDelaySeconds()),
        section.getInt("max-delay-seconds", d.maxDelaySeconds()),
        section.getInt("handback-delay-seconds", d.handbackDelaySeconds()),
        section.getInt("line-loss-seconds", d.lineLossSeconds()),
        section.getInt("emergency-reaction-seconds", d.emergencyReactionSeconds()),
        section.getStringList("routes"),
        tutorialRoutes(section, warn),
        section.getInt("tutorial-limit", d.tutorialLimit()),
        section.getInt("tutorial-wait-seconds", d.tutorialWaitSeconds()),
        section.getInt("tutorial-cooldown-seconds", d.tutorialCooldownSeconds()));
  }
}

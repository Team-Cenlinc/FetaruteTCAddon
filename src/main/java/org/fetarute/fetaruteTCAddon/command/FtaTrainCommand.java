package org.fetarute.fetaruteTCAddon.command;

import com.bergerkiller.bukkit.tc.TrainCarts;
import com.bergerkiller.bukkit.tc.commands.selector.SelectorCondition;
import com.bergerkiller.bukkit.tc.commands.selector.SelectorException;
import com.bergerkiller.bukkit.tc.commands.selector.TCSelectorHandlerRegistry;
import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartGroupStore;
import com.bergerkiller.bukkit.tc.properties.CartProperties;
import com.bergerkiller.bukkit.tc.properties.CartPropertiesStore;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.bukkit.tc.properties.TrainPropertiesStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.api.CompanyQueryService;
import org.fetarute.fetaruteTCAddon.company.model.Company;
import org.fetarute.fetaruteTCAddon.company.model.Line;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.control.RailControlParsers;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.control.RailSpeed;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteLineChanges;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainTagHelper;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfig;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfigResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainType;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignallerTrainDesk;
import org.fetarute.fetaruteTCAddon.drive.dynamics.DriveMode;
import org.fetarute.fetaruteTCAddon.drive.dynamics.MotorRatio;
import org.fetarute.fetaruteTCAddon.drive.seat.SeatBinding;
import org.fetarute.fetaruteTCAddon.drive.seat.SeatLocator;
import org.fetarute.fetaruteTCAddon.drive.session.DriveSessionManager;
import org.fetarute.fetaruteTCAddon.drive.setup.PowerSupply;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.component.CommandComponent;
import org.incendo.cloud.parser.flag.CommandFlag;
import org.incendo.cloud.parser.standard.DoubleParser;
import org.incendo.cloud.parser.standard.StringParser;
import org.incendo.cloud.permission.Permission;
import org.incendo.cloud.suggestion.SuggestionProvider;

/** /fta train 命令注册（列车配置、调度诊断与越站）。 */
public final class FtaTrainCommand {

  static final String SKIP_PERMISSION = "fetarute.train.skip";
  private static final List<String> SKIP_ACTIONS = List.of("skip", "unskip");

  /** 一列车最多几种受电方式：驾驶台菜单第三排只有这么多个按钮。 */
  private static final int MAX_POWER_SUPPLIES = 3;

  private static final int SUGGESTION_LIMIT = 20;
  private static final String TRAIN_SELECTOR_PREFIX = "@train[";
  private static final List<String> TRAIN_SELECTOR_KEYS =
      List.of(
          "x=",
          "y=",
          "z=",
          "dx=",
          "dy=",
          "dz=",
          "distance=",
          "world=",
          "sort=",
          "limit=",
          "name=",
          "tag=",
          "passengers=",
          "playerpassengers=",
          "destination=",
          "ticket=",
          "speed=",
          "velocity=",
          "speedlimit=",
          "friction=",
          "gravity=",
          "keepchunksloaded=",
          "unloaded=",
          "derailed=");
  private static final List<String> TRAIN_SELECTOR_SORT_VALUES =
      List.of("nearest", "furthest", "random");
  private static final List<String> TRAIN_SELECTOR_BOOLEAN_VALUES = List.of("true", "false");
  private static final List<String> TRAIN_SELECTOR_LIMIT_VALUES =
      List.of("1", "2", "5", "10", "20");
  private static final List<String> TRAIN_SELECTOR_NUMBER_VALUES =
      List.of("0", "1", "2", "5", "10", "20", "50", "100");

  private final FetaruteTCAddon plugin;
  private final TrainConfigResolver resolver = new TrainConfigResolver();

  public FtaTrainCommand(FetaruteTCAddon plugin) {
    this.plugin = plugin;
  }

  /** 注册 {@code /fta train} 子命令。 */
  public void register(CommandManager<CommandSender> manager) {
    SuggestionProvider<CommandSender> trainSuggestions = trainSuggestions();
    SuggestionProvider<CommandSender> companySuggestions = companySuggestions();
    SuggestionProvider<CommandSender> operatorSuggestions = operatorSuggestions();
    SuggestionProvider<CommandSender> lineSuggestions = lineSuggestions();
    SuggestionProvider<CommandSender> routeSuggestions = routeSuggestions();
    SuggestionProvider<CommandSender> indexOrNodeSuggestions = indexOrNodeSuggestions();

    var typeFlag =
        CommandFlag.builder("type")
            .withComponent(
                CommandComponent.builder("type", StringParser.stringParser())
                    .suggestionProvider(
                        CommandSuggestionProviders.enumValues(TrainType.class, "<type>"))
                    .build())
            .build();
    var accelFlag =
        CommandFlag.builder("accel")
            .withComponent(
                CommandComponent.builder("accel", DoubleParser.doubleParser())
                    .suggestionProvider(CommandSuggestionProviders.placeholder("<bps2>"))
                    .build())
            .build();
    var decelFlag =
        CommandFlag.builder("decel")
            .withComponent(
                CommandComponent.builder("decel", DoubleParser.doubleParser())
                    .suggestionProvider(CommandSuggestionProviders.placeholder("<bps2>"))
                    .build())
            .build();

    var modeFlag =
        CommandFlag.builder("mode")
            .withComponent(
                CommandComponent.builder("mode", StringParser.stringParser())
                    .suggestionProvider(SuggestionProvider.suggestingStrings("mu", "loco"))
                    .build())
            .build();
    var mtFlag =
        CommandFlag.builder("mt")
            .withComponent(
                CommandComponent.builder("mt", StringParser.stringParser())
                    .suggestionProvider(SuggestionProvider.suggestingStrings("4M2T", "0.67"))
                    .build())
            .build();
    var powerFlag =
        CommandFlag.builder("power")
            .withComponent(
                CommandComponent.builder("power", StringParser.stringParser())
                    .suggestionProvider(
                        SuggestionProvider.suggestingStrings(
                            java.util.stream.Stream.concat(
                                    java.util.Arrays.stream(PowerSupply.values())
                                        .map(PowerSupply::key),
                                    java.util.stream.Stream.of(
                                        "ptg5,ptg6", "ptg6,diesel", "ptg5,supercap"))
                                .toList()))
                    .build())
            .build();
    var maxSpeedFlag =
        CommandFlag.builder("max-speed")
            .withComponent(
                CommandComponent.builder("max-speed", StringParser.stringParser())
                    .suggestionProvider(
                        SuggestionProvider.blockingStrings(
                            (ctx, input) -> maxSpeedSuggestions(input.lastRemainingToken())))
                    .build())
            .build();

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("train")
            .permission(
                Permission.anyOf(
                    List.of(
                        Permission.of("fetarute.train.config"), Permission.of(SKIP_PERMISSION))))
            .handler(ctx -> sendHelp(ctx.sender())));

    for (String action : SKIP_ACTIONS) {
      manager.command(
          manager
              .commandBuilder("fta")
              .literal("train")
              .literal(action)
              .permission(SKIP_PERMISSION)
              .required(
                  "train",
                  StringParser.quotedStringParser(),
                  SuggestionProvider.blockingStrings(
                      (ctx, input) -> {
                        String token = input.lastRemainingToken();
                        boolean quoted = CommandUx.startsQuoted(token);
                        return trainNameSuggestions(CommandUx.suggestionPrefix(token)).stream()
                            .map(name -> CommandUx.suggestion(name, quoted))
                            .toList();
                      }))
              .handler(ctx -> handleSkip(ctx.sender(), ctx.get("train"), action.equals("unskip"))));
    }

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("train")
            .literal("config")
            .permission("fetarute.train.config")
            .handler(ctx -> sendHelp(ctx.sender())));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("train")
            .literal("config")
            .literal("set")
            .permission("fetarute.train.config")
            .optional("train", StringParser.quotedStringParser(), trainSuggestions)
            .flag(typeFlag)
            .flag(accelFlag)
            .flag(decelFlag)
            .flag(modeFlag)
            .flag(mtFlag)
            .flag(maxSpeedFlag)
            .flag(powerFlag)
            .handler(
                ctx -> {
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<String> trainArg = ctx.optional("train").map(String.class::cast);
                  List<TrainProperties> targets =
                      resolveTrainTargets(ctx.sender(), trainArg, locale);
                  if (targets.isEmpty()) {
                    return;
                  }
                  String typeRaw = ctx.flags().getValue(typeFlag, null);
                  Optional<TrainType> typeOverride =
                      Optional.ofNullable(typeRaw).flatMap(TrainType::parse);
                  Double accel = ctx.flags().getValue(accelFlag, null);
                  Double decel = ctx.flags().getValue(decelFlag, null);
                  String modeRaw = ctx.flags().getValue(modeFlag, null);
                  String mtRaw = ctx.flags().getValue(mtFlag, null);
                  // 可写单位（80kmh、22bps、1.1bpt）；不写单位时按格/秒，与以前的写法一致。
                  String maxSpeedRaw = ctx.flags().getValue(maxSpeedFlag, null);
                  Double maxSpeed =
                      maxSpeedRaw == null
                          ? null
                          : RailControlParsers.parseSpeed(maxSpeedRaw, "bps")
                              .map(RailSpeed::blocksPerSecond)
                              .orElse(Double.NaN);
                  String powerRaw = ctx.flags().getValue(powerFlag, null);
                  Optional<java.util.List<PowerSupply>> power =
                      Optional.ofNullable(powerRaw).flatMap(PowerSupply::parseList);
                  Optional<DriveMode> driveMode =
                      Optional.ofNullable(modeRaw).flatMap(DriveMode::parse);
                  String invalidDrive = null;
                  if (modeRaw != null && driveMode.isEmpty()) {
                    invalidDrive = "--mode " + modeRaw;
                  } else if (mtRaw != null && MotorRatio.parse(mtRaw).isEmpty()) {
                    invalidDrive = "--mt " + mtRaw;
                  } else if (maxSpeed != null && !(Double.isFinite(maxSpeed) && maxSpeed > 0.0)) {
                    invalidDrive = "--max-speed " + maxSpeedRaw;
                  } else if (powerRaw != null && power.isEmpty()) {
                    invalidDrive = "--power " + powerRaw;
                  } else if (power.filter(list -> list.size() > MAX_POWER_SUPPLIES).isPresent()) {
                    // 驾驶台菜单第三排只有 3 个受电方式按钮
                    ctx.sender()
                        .sendMessage(
                            locale.component(
                                "command.train.config.power-too-many", Map.of("raw", powerRaw)));
                    return;
                  }
                  if (invalidDrive != null) {
                    ctx.sender()
                        .sendMessage(
                            locale.component(
                                "command.train.config.drive-invalid", Map.of("raw", invalidDrive)));
                    return;
                  }
                  boolean driveGiven =
                      driveMode.isPresent()
                          || mtRaw != null
                          || maxSpeed != null
                          || power.isPresent();
                  boolean configGiven = typeOverride.isPresent() || accel != null || decel != null;
                  // 只传驾驶参数时不动车种与加减速标签：写入会把当前解析出的值固化下来，车就不再跟随车种预设。
                  boolean driveOnly = driveGiven && !configGiven;
                  for (TrainProperties properties : targets) {
                    if (!driveOnly) {
                      TrainConfig current =
                          resolver.resolve(properties, plugin.getConfigManager().current());
                      TrainType type = typeOverride.orElse(current.type());
                      TrainConfig target =
                          new TrainConfig(
                              type,
                              accel != null ? accel : current.accelBps2(),
                              decel != null ? decel : current.decelBps2());
                      resolver.writeConfig(
                          properties,
                          target,
                          Optional.ofNullable(accel),
                          Optional.ofNullable(decel));
                      ctx.sender()
                          .sendMessage(
                              locale.component(
                                  "command.train.config.set",
                                  Map.of(
                                      "train",
                                      properties.getTrainName(),
                                      "type",
                                      target.type().name(),
                                      "accel",
                                      String.valueOf(target.accelBps2()),
                                      "decel",
                                      String.valueOf(target.decelBps2()))));
                    }
                    if (driveGiven) {
                      driveMode.ifPresent(
                          value ->
                              TrainTagHelper.writeTag(
                                  properties, TrainConfigResolver.TAG_TRAIN_MODE, value.name()));
                      if (mtRaw != null) {
                        TrainTagHelper.writeTag(
                            properties, TrainConfigResolver.TAG_TRAIN_MT, mtRaw.trim());
                      }
                      power.ifPresent(
                          value -> {
                            TrainTagHelper.writeTag(
                                properties,
                                TrainConfigResolver.TAG_TRAIN_POWER,
                                PowerSupply.format(value));
                            // 改了受电方式就回到默认模式（第一个），之后由交路备注 POWER 切换
                            TrainTagHelper.removeTagKey(
                                properties, TrainConfigResolver.TAG_TRAIN_POWER_ACTIVE);
                          });
                      if (maxSpeed != null) {
                        TrainTagHelper.writeTag(
                            properties,
                            TrainConfigResolver.TAG_TRAIN_MAX_BPS,
                            String.valueOf(maxSpeed));
                      }
                      ctx.sender()
                          .sendMessage(
                              locale.component(
                                  "command.train.config.drive-set",
                                  driveTagPlaceholders(properties)));
                    }
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("train")
            .literal("config")
            .literal("list")
            .permission("fetarute.train.config")
            .optional("train", StringParser.quotedStringParser(), trainSuggestions)
            .handler(
                ctx -> {
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<String> trainArg = ctx.optional("train").map(String.class::cast);
                  List<TrainProperties> targets =
                      resolveTrainTargets(ctx.sender(), trainArg, locale);
                  if (targets.isEmpty()) {
                    return;
                  }
                  for (TrainProperties properties : targets) {
                    String trainName = properties.getTrainName();
                    TrainConfig config =
                        resolver.resolve(properties, plugin.getConfigManager().current());
                    ctx.sender()
                        .sendMessage(
                            locale.component(
                                "command.train.config.list",
                                Map.of(
                                    "train",
                                    trainName,
                                    "type",
                                    config.type().name(),
                                    "accel",
                                    String.valueOf(config.accelBps2()),
                                    "decel",
                                    String.valueOf(config.decelBps2()))));
                    if (hasDriveTags(properties)) {
                      ctx.sender()
                          .sendMessage(
                              locale.component(
                                  "command.train.config.drive-list",
                                  driveTagPlaceholders(properties)));
                    }
                  }
                }));

    // attachment set|unset driver_seat：把自己所坐的座位标为（或取消）驾驶座，改的是座位附件的名字
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("train")
            .literal("attachment")
            .literal("set")
            .literal("driver_seat")
            .permission("fetarute.train.config")
            .handler(ctx -> handleDriverSeat(ctx.sender(), true, OptionalInt.empty())));
    // unset 可带座位序号：取消所坐这节车厢里另一个座位的标记（标记提示里的按钮），不必坐过去。
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("train")
            .literal("attachment")
            .literal("unset")
            .literal("driver_seat")
            .optional("seat", org.incendo.cloud.parser.standard.IntegerParser.integerParser(1))
            .permission("fetarute.train.config")
            .handler(
                ctx ->
                    handleDriverSeat(
                        ctx.sender(),
                        false,
                        ctx.optional("seat")
                            .map(seat -> OptionalInt.of((Integer) seat - 1))
                            .orElse(OptionalInt.empty()))));

    // debug list 子命令：显示所有缓存的诊断数据
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("train")
            .literal("debug")
            .literal("list")
            .permission("fetarute.train.debug")
            .handler(ctx -> handleDebugList(ctx.sender())));

    // debug set route 子命令：手动写入 route tags（用于调试）
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("train")
            .literal("debug")
            .literal("set")
            .literal("route")
            .permission("fetarute.train.debug")
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("route", StringParser.quotedStringParser(), routeSuggestions)
            .optional("index_or_node", StringParser.quotedStringParser(), indexOrNodeSuggestions)
            .handler(
                ctx ->
                    handleDebugSetRoute(
                        ctx.sender(),
                        Optional.empty(),
                        ((String) ctx.get("company")).trim(),
                        ((String) ctx.get("operator")).trim(),
                        ((String) ctx.get("line")).trim(),
                        ((String) ctx.get("route")).trim(),
                        ctx.optional("index_or_node").map(String.class::cast))));

    // debug set route（指定列车）：使用 "train <train|@train[...]>" 避免与 company 参数歧义
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("train")
            .literal("debug")
            .literal("set")
            .literal("route")
            .permission("fetarute.train.debug")
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("route", StringParser.quotedStringParser(), routeSuggestions)
            .literal("train")
            .required("train", StringParser.quotedStringParser(), trainSuggestions)
            .optional("index_or_node", StringParser.quotedStringParser(), indexOrNodeSuggestions)
            .handler(
                ctx ->
                    handleDebugSetRoute(
                        ctx.sender(),
                        Optional.ofNullable(((String) ctx.get("train"))).map(String::trim),
                        ((String) ctx.get("company")).trim(),
                        ((String) ctx.get("operator")).trim(),
                        ((String) ctx.get("line")).trim(),
                        ((String) ctx.get("route")).trim(),
                        ctx.optional("index_or_node").map(String.class::cast))));

    // debug 子命令：显示控车诊断数据。泛化的 [train] 放在具体子命令之后注册，避免吞掉 list/set。
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("train")
            .literal("debug")
            .permission("fetarute.train.debug")
            .optional("train", StringParser.quotedStringParser(), trainSuggestions)
            .handler(
                ctx -> handleDebug(ctx.sender(), ctx.optional("train").map(String.class::cast))));
  }

  /** 管理员可操作没有时刻表的训练专车，不依赖信号楼值守、辖区或晚点门槛，不记信号员业绩。 只认一列在线车，按调度逻辑名办理。下令和撤销分开，重复输入不会反向操作。 */
  private void handleSkip(CommandSender sender, String raw, boolean revoke) {
    LocaleManager locale = plugin.getLocaleManager();
    var service = plugin.getSignallerService();
    if (service.isEmpty()) {
      sender.sendMessage(locale.component("signaller.command.unavailable"));
      return;
    }
    SignallerTrainDesk desk = service.get().trainDesk();
    String name = raw.trim();
    if (name.isEmpty() || TrainSkipSelectorGuard.hasSelector(name)) {
      sender.sendMessage(locale.component("command.train.skip.single"));
      return;
    }
    Optional<String> active = desk.activeTrainName(name);
    if (active.isEmpty()) {
      sender.sendMessage(locale.component("command.train.skip.not-found", Map.of("train", name)));
      return;
    }
    String train = active.get();
    Optional<SignallerTrainDesk.Skip> next = desk.skip(train);
    if (revoke && (next.isEmpty() || !next.get().ordered())) {
      sender.sendMessage(locale.component("command.train.skip.none", Map.of("train", train)));
      return;
    }
    if (next.isEmpty()) {
      skipRefused(sender, train, "no-stop");
      return;
    }
    var stop = next.get();
    var values = Map.of("train", train, "station", stop.station().value());
    if (!revoke && stop.ordered()) {
      sender.sendMessage(locale.component("command.train.skip.already", values));
      return;
    }
    if (!revoke && desk.scene(train).coupled()) {
      skipRefused(sender, train, "coupled");
      return;
    }
    // 撤销只问现有命令是否还来得及撤，不用下令时的作业限制阻止恢复正常停车。
    var refusal =
        revoke
            ? desk.revokeSkip(train, SignallerTrainDesk.SkipSource.ADMIN)
            : stop.refusal().or(() -> desk.orderSkip(train, SignallerTrainDesk.SkipSource.ADMIN));
    if (refusal.isPresent()) {
      skipRefused(sender, train, refusal.get().name().toLowerCase(Locale.ROOT).replace('_', '-'));
      return;
    }
    sender.sendMessage(
        locale.component(
            revoke ? "command.train.skip.revoked" : "command.train.skip.ordered", values));
  }

  /** 沿用信号楼的拒绝原因，聊天栏另标出被操作的列车。 */
  private void skipRefused(CommandSender sender, String train, String reason) {
    LocaleManager locale = plugin.getLocaleManager();
    sender.sendMessage(
        locale.component(
            "command.train.skip.refused",
            Map.of(
                "train",
                train,
                "reason",
                locale.text("pids.board.signalbox.notice.skip-" + reason))));
  }

  private void handleDebug(CommandSender sender, Optional<String> trainArg) {
    LocaleManager locale = plugin.getLocaleManager();
    var dispatchServiceOpt = plugin.getRuntimeDispatchService();
    if (dispatchServiceOpt.isEmpty()) {
      sender.sendMessage(locale.component("command.train.debug.unavailable"));
      return;
    }
    var dispatchService = dispatchServiceOpt.get();
    List<TrainProperties> targets = resolveTrainTargets(sender, trainArg, locale);
    if (targets.isEmpty()) {
      return;
    }
    for (TrainProperties properties : targets) {
      String trainName = properties.getTrainName();
      var diagnosticsOpt = dispatchService.getDiagnostics(trainName);
      if (diagnosticsOpt.isEmpty()) {
        MinecartGroup group = resolveGroupByTrainName(trainName);
        if (group != null) {
          dispatchService.refreshSignal(group);
          diagnosticsOpt = dispatchService.getDiagnostics(trainName);
        }
      }
      if (diagnosticsOpt.isEmpty()) {
        sender.sendMessage(
            locale.component("command.train.debug.no-data", Map.of("train", trainName)));
        continue;
      }
      var diag = diagnosticsOpt.get();
      sendDiagnosticsOutput(sender, diag, locale);
    }
  }

  /**
   * 手动写入 route tags（company/operator/line/route + index），用于在线调试与复现问题。
   *
   * <p>命令会：
   *
   * <ul>
   *   <li>从存储解析 company/operator/line/route，确保 company 维度参与定位（避免同名 code 冲突）。
   *   <li>写入 {@code FTA_ROUTE_ID/FTA_OPERATOR_CODE/FTA_LINE_CODE/FTA_ROUTE_CODE/FTA_ROUTE_INDEX} 等
   *       tags。
   *   <li>同步下一跳 destination，并尝试对在线列车执行 {@code refreshSignal} 立即生效。
   * </ul>
   *
   * <p>注意：index 语义为“已抵达节点索引”，即列车已到达 {@code waypoints[index]}，下一跳为 {@code waypoints[index+1]}。
   */
  private void handleDebugSetRoute(
      CommandSender sender,
      Optional<String> trainArg,
      String companyCode,
      String operatorCode,
      String lineCode,
      String routeCode,
      Optional<String> indexOrNode) {
    LocaleManager locale = plugin.getLocaleManager();

    Optional<StorageProvider> providerOpt =
        plugin.getStorageManager() != null
            ? plugin.getStorageManager().provider()
            : Optional.empty();
    if (providerOpt.isEmpty()
        || plugin.getStorageManager() == null
        || !plugin.getStorageManager().isReady()) {
      sender.sendMessage(locale.component("command.train.debug.set.route.storage-not-ready"));
      return;
    }

    StorageProvider provider = providerOpt.get();
    CompanyQueryService query = new CompanyQueryService(provider);
    Optional<Company> companyOpt = query.findCompany(companyCode);
    if (companyOpt.isEmpty()) {
      sender.sendMessage(
          locale.component(
              "command.train.debug.set.route.company-not-found", Map.of("company", companyCode)));
      return;
    }
    Company company = companyOpt.get();
    if (!CompanyAccessChecker.canReadCompany(sender, provider, company.id())) {
      sender.sendMessage(locale.component("error.no-permission"));
      return;
    }
    Optional<Operator> operatorOpt = query.findOperator(company.id(), operatorCode);
    if (operatorOpt.isEmpty()) {
      sender.sendMessage(
          locale.component(
              "command.train.debug.set.route.operator-not-found",
              Map.of("company", company.code(), "operator", operatorCode)));
      return;
    }
    Operator operator = operatorOpt.get();
    Optional<Line> lineOpt = query.findLine(operator.id(), lineCode);
    if (lineOpt.isEmpty()) {
      sender.sendMessage(
          locale.component(
              "command.train.debug.set.route.line-not-found",
              Map.of("operator", operator.code(), "line", lineCode)));
      return;
    }
    Line line = lineOpt.get();
    Optional<Route> routeEntityOpt = query.findRoute(line.id(), routeCode);
    if (routeEntityOpt.isEmpty()) {
      sender.sendMessage(
          locale.component(
              "command.train.debug.set.route.route-not-found",
              Map.of("line", line.code(), "route", routeCode)));
      return;
    }
    Route routeEntity = routeEntityOpt.get();
    Optional<RouteDefinition> definitionOpt = plugin.findRouteDefinitionById(routeEntity.id());
    if (definitionOpt.isEmpty()) {
      // 自愈：如果缓存缺失或过期，尝试从 DB 增量刷新该条线路定义。
      definitionOpt = plugin.refreshRouteDefinition(provider, operator, line, routeEntity);
    }
    if (definitionOpt.isEmpty()) {
      sender.sendMessage(
          locale.component(
              "command.train.debug.set.route.definition-missing",
              Map.of(
                  "company",
                  company.code(),
                  "operator",
                  operator.code(),
                  "line",
                  line.code(),
                  "route",
                  routeEntity.code())));
      return;
    }

    RouteDefinition route = definitionOpt.get();
    Optional<Integer> indexOpt = resolveIndex(indexOrNode, route);
    if (indexOpt.isEmpty()) {
      sender.sendMessage(
          locale.component(
              "command.train.debug.set.route.invalid-index",
              Map.of(
                  "raw",
                  indexOrNode.orElse(""),
                  "route",
                  route.id() != null ? route.id().value() : "-")));
      return;
    }
    int index = indexOpt.get();
    if (index < 0 || index >= route.waypoints().size()) {
      sender.sendMessage(
          locale.component(
              "command.train.debug.set.route.index-out-of-range",
              Map.of(
                  "index",
                  String.valueOf(index),
                  "max",
                  String.valueOf(Math.max(0, route.waypoints().size() - 1)),
                  "route",
                  route.id() != null ? route.id().value() : "-")));
      return;
    }

    List<TrainProperties> targets = resolveTrainTargets(sender, trainArg, locale);
    if (targets.isEmpty()) {
      return;
    }

    // 线路标签是对乘客运营的线路：列车放在 index 处，入路站及之前的 CHANGE（含首站的起步线路）不会再由“抵达”来执行，
    // 这里直接按 RouteLineChanges#entryLine 写，与出车、折返复用同一口径。
    RouteLineChanges.LineRef entryLine =
        RouteLineChanges.entryLine(
            provider.routeStops().listByRoute(routeEntity.id()),
            index,
            new RouteLineChanges.LineRef(operator.code(), line.code()));

    boolean refreshedAny = false;
    for (TrainProperties properties : targets) {
      String trainName = properties.getTrainName();

      // 清理运行时缓存/占用，避免“换线后仍按旧 route 驱动”。
      plugin
          .getRuntimeDispatchService()
          .ifPresent(service -> service.handleTrainRemoved(trainName));

      // 写入 route tags：同时写 code 三元组与 route UUID，便于后续定位与兼容回退查找。
      TrainTagHelper.writeTag(
          properties, RouteProgressRegistry.TAG_ROUTE_ID, String.valueOf(routeEntity.id()));
      TrainTagHelper.writeTag(
          properties, RouteProgressRegistry.TAG_OPERATOR_CODE, entryLine.operatorCode());
      TrainTagHelper.writeTag(
          properties, RouteProgressRegistry.TAG_LINE_CODE, entryLine.lineCode());
      TrainTagHelper.writeTag(properties, RouteProgressRegistry.TAG_ROUTE_CODE, routeEntity.code());
      TrainTagHelper.writeTag(
          properties, RouteProgressRegistry.TAG_ROUTE_INDEX, String.valueOf(index));
      TrainTagHelper.writeTag(
          properties,
          RouteProgressRegistry.TAG_ROUTE_UPDATED_AT,
          String.valueOf(Instant.now().toEpochMilli()));

      // 同步下一跳 destination，便于立刻观察调度控车（不依赖推进点再次触发）。
      String destination = resolveNextDestination(route, index);
      properties.clearDestinationRoute();
      properties.setDestination(destination);

      sender.sendMessage(
          locale.component(
              "command.train.debug.set.route.success",
              Map.of(
                  "train",
                  trainName != null ? trainName : "-",
                  "company",
                  company.code(),
                  "operator",
                  operator.code(),
                  "line",
                  line.code(),
                  "route",
                  routeEntity.code(),
                  "index",
                  String.valueOf(index),
                  "dest",
                  destination.isBlank() ? "-" : destination)));

      MinecartGroup group = resolveGroupByTrainName(trainName);
      if (group != null) {
        plugin.getRuntimeDispatchService().ifPresent(service -> service.refreshSignal(group));
        refreshedAny = true;
      }
    }

    if (!refreshedAny) {
      sender.sendMessage(locale.component("command.train.debug.set.route.refresh-skipped"));
    }
  }

  /**
   * 解析用户输入的 index 参数。
   *
   * <p>支持两种形式：
   *
   * <ul>
   *   <li>数字：直接作为“已抵达节点索引”（写入 {@code FTA_ROUTE_INDEX}）。
   *   <li>nodeId：在 {@link RouteDefinition#waypoints()} 中查找并返回其索引。
   * </ul>
   *
   * <p>未提供参数时回退为 0（从线路起点开始）。
   */
  private Optional<Integer> resolveIndex(Optional<String> indexOrNode, RouteDefinition route) {
    if (route == null) {
      return Optional.empty();
    }
    if (indexOrNode == null || indexOrNode.isEmpty()) {
      return Optional.of(0);
    }
    String raw = indexOrNode.get();
    if (raw == null) {
      return Optional.of(0);
    }
    String trimmed = raw.trim();
    if (trimmed.isEmpty()) {
      return Optional.of(0);
    }
    try {
      return Optional.of(Integer.parseInt(trimmed));
    } catch (NumberFormatException ex) {
      // 非数字：视为 nodeId，在 route.waypoints() 中查找其索引
      NodeId nodeId = NodeId.of(trimmed);
      int idx = route.waypoints().indexOf(nodeId);
      return idx >= 0 ? Optional.of(idx) : Optional.empty();
    }
  }

  /**
   * 计算并返回“下一跳 destination”字符串。
   *
   * <p>用于 debug set route：写入 tags 后同步 destination，便于立刻观察 TrainCarts 寻路与调度控车行为。
   */
  private String resolveNextDestination(RouteDefinition route, int currentIndex) {
    if (route == null || route.waypoints().isEmpty()) {
      return "";
    }
    int nextIndex = currentIndex + 1;
    if (nextIndex < 0 || nextIndex >= route.waypoints().size()) {
      return "";
    }
    NodeId nextNode = route.waypoints().get(nextIndex);
    if (nextNode == null) {
      return "";
    }
    return plugin
        .getSignNodeRegistry()
        .findByNodeId(nextNode, null)
        .map(info -> info.definition().trainCartsDestination().orElse(nextNode.value()))
        .orElse(nextNode.value());
  }

  /**
   * 尝试通过列车名找到在线 MinecartGroup。
   *
   * <p>若找不到在线实例，则 debug set route 仍会写入 tags，但不会执行 refreshSignal。
   */
  private static MinecartGroup resolveGroupByTrainName(String trainName) {
    if (trainName == null || trainName.isBlank()) {
      return null;
    }
    Collection<MinecartGroup> groups = MinecartGroupStore.getGroups();
    if (groups == null || groups.isEmpty()) {
      return null;
    }
    for (MinecartGroup group : groups) {
      if (group == null || !group.isValid() || group.getProperties() == null) {
        continue;
      }
      String name = group.getProperties().getTrainName();
      if (name != null && name.equalsIgnoreCase(trainName)) {
        return group;
      }
    }
    return null;
  }

  private void handleDebugList(CommandSender sender) {
    LocaleManager locale = plugin.getLocaleManager();
    var dispatchServiceOpt = plugin.getRuntimeDispatchService();
    if (dispatchServiceOpt.isEmpty()) {
      sender.sendMessage(locale.component("command.train.debug.unavailable"));
      return;
    }
    var dispatchService = dispatchServiceOpt.get();
    var snapshot = dispatchService.getDiagnosticsSnapshot();
    if (snapshot.isEmpty()) {
      sender.sendMessage(locale.component("command.train.debug.list-empty"));
      return;
    }
    sender.sendMessage(
        locale.component(
            "command.train.debug.list-header", Map.of("count", String.valueOf(snapshot.size()))));
    for (var entry : snapshot.entrySet()) {
      sendDiagnosticsOutput(sender, entry.getValue(), locale);
    }
  }

  private void sendDiagnosticsOutput(
      CommandSender sender,
      org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.ControlDiagnostics diag,
      LocaleManager locale) {
    // 基础信息
    sender.sendMessage(
        locale.component(
            "command.train.debug.header",
            Map.of(
                "train",
                diag.trainName(),
                "route",
                diag.routeId() != null ? diag.routeId().value() : "-")));

    // 节点信息
    sender.sendMessage(
        locale.component(
            "command.train.debug.nodes",
            Map.of(
                "current", diag.currentNode() != null ? diag.currentNode().value() : "-",
                "next", diag.nextNode() != null ? diag.nextNode().value() : "-")));
    sender.sendMessage(
        locale.component(
            "command.train.debug.state",
            Map.of(
                "index",
                String.valueOf(diag.currentIndex()),
                "gate",
                diag.departureGate(),
                "reason",
                diag.signalReason())));

    // 速度信息（含边限速）
    String edgeLimitText = diag.edgeLimitBps() > 0 ? formatSpeed(diag.edgeLimitBps()) : "-";
    sender.sendMessage(
        locale.component(
            "command.train.debug.speed",
            Map.of(
                "current",
                formatSpeed(diag.currentSpeedBps()),
                "target",
                formatSpeed(diag.targetSpeedBps()),
                "edge_limit",
                edgeLimitText,
                "recommended",
                diag.recommendedSpeedBps().isPresent()
                    ? formatSpeed(diag.recommendedSpeedBps().getAsDouble())
                    : "-")));

    sender.sendMessage(
        locale.component(
            "command.train.debug.speed-limits",
            Map.of(
                "aspect_base_speed",
                formatSpeed(diag.aspectBaseSpeedBps()),
                "caution_source",
                diag.cautionSource(),
                "approach_limit",
                formatOptionalSpeed(diag.approachLimitBps()),
                "movement_authority_limit",
                formatOptionalSpeed(diag.movementAuthorityLimitBps()),
                "edge_speed_lookahead",
                formatOptionalSpeed(diag.edgeSpeedLookaheadMinBps()),
                "speed_curve_limit",
                formatOptionalSpeed(diag.speedCurveLimitBps()),
                "final_target",
                formatSpeed(diag.finalTargetBps()),
                "final_limiter",
                diag.finalLimiterSource())));

    // 前瞻距离
    sender.sendMessage(
        locale.component(
            "command.train.debug.lookahead",
            Map.of(
                "blocker", formatDistance(diag.distanceToBlocker()),
                "caution", formatDistance(diag.distanceToCaution()),
                "approach", formatDistance(diag.distanceToApproach()),
                "authority_end", formatDistance(diag.distanceToAuthorityEnd()),
                "authority_resource", diag.authorityEndResource(),
                "authorized_edges", String.valueOf(diag.authorizedEdgeCount()))));
    sender.sendMessage(
        locale.component(
            "command.train.debug.approach",
            Map.of(
                "node", diag.approachNode() != null ? diag.approachNode().value() : "-",
                "kind", diag.approachKind(),
                "reason", diag.approachReason(),
                "distance", formatDistance(diag.distanceToApproach()),
                "limit", formatOptionalSpeed(diag.approachLimitBps()))));
    sender.sendMessage(
        locale.component(
            "command.train.debug.occupancy",
            Map.of(
                "blockers", formatDebugList(diag.signalBlockerResources()),
                "request", formatDebugList(diag.requestResources()),
                "claims", formatDebugList(diag.currentClaimsForTrain()))));

    // 信号与状态
    sender.sendMessage(
        locale.component(
            "command.train.debug.signal",
            Map.of(
                "current", diag.currentSignal().name(),
                "effective", diag.lookaheadSignal().name(),
                "launch", diag.allowLaunch() ? "✓" : "✗",
                "destination_blocked", diag.destinationPresentWhileBlocked() ? "yes" : "no",
                "retained_destination", diag.retainedDestination(),
                "blocked_reason", diag.blockedReason())));
    plugin
        .getRuntimeDispatchService()
        .flatMap(service -> service.getActiveStopState(diag.trainName()))
        .ifPresent(
            stopState ->
                sender.sendMessage(
                    locale.component(
                        "command.train.debug.stop",
                        Map.of(
                            "reason", stopState.reasonCode(),
                            "detail", stopState.detail(),
                            "release", stopState.releaseCondition().name(),
                            "retry", stopState.retryTrigger().name(),
                            "invalidates_authority",
                                String.valueOf(stopState.invalidatesAuthority()),
                            "blockers", formatStopBlockers(stopState.blockers())))));
    sender.sendMessage(
        Component.text("  ")
            .append(
                CommandUx.actions(
                    CommandUx.suggestAction(
                        "[config]",
                        "/fta train config list " + CommandUx.commandArgument(diag.trainName()),
                        "填充列车配置查看命令"),
                    CommandUx.suggestAction(
                        "[eta]",
                        "/fta eta train " + CommandUx.commandArgument(diag.trainName()),
                        "填充列车 ETA 命令"),
                    CommandUx.suggestAction(
                        "[set route]", "/fta train debug set route ", "填充临时改写线路/路由的调试命令"))));
  }

  private static String formatSpeed(double bps) {
    return String.format("%.2f", bps);
  }

  private static String formatDebugList(List<String> values) {
    if (values == null || values.isEmpty()) {
      return "-";
    }
    return values.stream().limit(6).collect(java.util.stream.Collectors.joining(", "));
  }

  private static String formatStopBlockers(
      List<org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeStopState.Blocker> blockers) {
    if (blockers == null || blockers.isEmpty()) {
      return "-";
    }
    return blockers.stream()
        .limit(6)
        .map(blocker -> blocker.resource() + "@" + blocker.owner() + ":" + blocker.role())
        .collect(java.util.stream.Collectors.joining(", "));
  }

  private static String formatOptionalSpeed(java.util.OptionalDouble bps) {
    return bps != null && bps.isPresent() ? formatSpeed(bps.getAsDouble()) : "-";
  }

  private static String formatDistance(java.util.OptionalLong distance) {
    return distance.isPresent() ? String.valueOf(distance.getAsLong()) : "-";
  }

  private SuggestionProvider<CommandSender> trainSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          List<String> suggestions = new ArrayList<>();
          String token = input == null ? "" : input.lastRemainingToken();
          token = token.trim();
          if (token.isBlank()) {
            suggestions.add("<train|@train[...]>"); // 对齐 TrainCarts selector 习惯
          }
          if (token.startsWith("@")) {
            suggestions.addAll(selectorSuggestions(ctx.sender(), token));
          } else {
            if (token.isBlank()) {
              suggestions.add(TRAIN_SELECTOR_PREFIX);
            }
            suggestions.addAll(trainNameSuggestions(token));
          }
          return suggestions;
        });
  }

  private List<String> selectorSuggestions(CommandSender sender, String token) {
    if (token == null) {
      return List.of();
    }
    String normalized = token.trim();
    String lowered = normalized.toLowerCase(Locale.ROOT);
    List<String> suggestions = new ArrayList<>();
    if (lowered.equals("@") || TRAIN_SELECTOR_PREFIX.startsWith(lowered)) {
      suggestions.add(TRAIN_SELECTOR_PREFIX);
      return suggestions;
    }
    if (!lowered.startsWith(TRAIN_SELECTOR_PREFIX)) {
      return List.of();
    }

    if (!normalized.endsWith("]")) {
      suggestions.add(normalized + "]");
    }

    int lastComma = normalized.lastIndexOf(',');
    int lastBracket = normalized.lastIndexOf('[');
    if (lastBracket < 0) {
      return suggestions;
    }
    int tailStart = Math.max(lastComma + 1, lastBracket + 1);
    while (tailStart < normalized.length()
        && Character.isWhitespace(normalized.charAt(tailStart))) {
      tailStart++;
    }
    String prefix = normalized.substring(0, tailStart);
    String tail = normalized.substring(tailStart);
    String tailLower = tail.trim().toLowerCase(Locale.ROOT);
    if (tailLower.isEmpty()) {
      for (String key : TRAIN_SELECTOR_KEYS) {
        suggestions.add(prefix + key);
        if (suggestions.size() >= SUGGESTION_LIMIT) {
          break;
        }
      }
      return suggestions;
    }

    int equalsIndex = tailLower.indexOf('=');
    if (equalsIndex >= 0) {
      String key = tailLower.substring(0, equalsIndex + 1);
      String valuePrefix = tailLower.substring(equalsIndex + 1);
      if (key.equals("name=")) {
        for (String name : trainNameSuggestions(valuePrefix)) {
          suggestions.add(prefix + "name=" + name);
          if (suggestions.size() >= SUGGESTION_LIMIT) {
            break;
          }
        }
        return suggestions;
      }
      if (key.equals("tag=")) {
        for (String tag : trainTagSuggestions(valuePrefix)) {
          suggestions.add(prefix + "tag=" + tag);
          if (suggestions.size() >= SUGGESTION_LIMIT) {
            break;
          }
        }
        return suggestions;
      }
      if (key.equals("sort=")) {
        for (String value : TRAIN_SELECTOR_SORT_VALUES) {
          if (value.startsWith(valuePrefix)) {
            suggestions.add(prefix + "sort=" + value);
          }
        }
        return suggestions;
      }
      if (key.equals("limit=")) {
        for (String value : TRAIN_SELECTOR_LIMIT_VALUES) {
          if (value.startsWith(valuePrefix)) {
            suggestions.add(prefix + "limit=" + value);
          }
        }
        return suggestions;
      }
      if (key.equals("world=")) {
        for (org.bukkit.World world : plugin.getServer().getWorlds()) {
          String name = world.getName();
          if (name.toLowerCase(Locale.ROOT).startsWith(valuePrefix)) {
            suggestions.add(prefix + "world=" + name);
            if (suggestions.size() >= SUGGESTION_LIMIT) {
              break;
            }
          }
        }
        return suggestions;
      }
      if (key.equals("destination=")) {
        for (String destination : trainDestinationSuggestions(valuePrefix)) {
          suggestions.add(prefix + "destination=" + destination);
          if (suggestions.size() >= SUGGESTION_LIMIT) {
            break;
          }
        }
        return suggestions;
      }
      if (key.equals("ticket=")) {
        for (String ticket : trainTicketSuggestions(valuePrefix)) {
          suggestions.add(prefix + "ticket=" + ticket);
          if (suggestions.size() >= SUGGESTION_LIMIT) {
            break;
          }
        }
        return suggestions;
      }
      if (key.equals("passengers=") || key.equals("playerpassengers=")) {
        for (String value : TRAIN_SELECTOR_LIMIT_VALUES) {
          if (value.startsWith(valuePrefix)) {
            suggestions.add(prefix + key + value);
          }
        }
        return suggestions;
      }
      if (key.equals("x=")
          || key.equals("y=")
          || key.equals("z=")
          || key.equals("dx=")
          || key.equals("dy=")
          || key.equals("dz=")
          || key.equals("distance=")
          || key.equals("speed=")
          || key.equals("velocity=")
          || key.equals("speedlimit=")
          || key.equals("friction=")
          || key.equals("gravity=")) {
        for (String value : TRAIN_SELECTOR_NUMBER_VALUES) {
          if (value.startsWith(valuePrefix)) {
            suggestions.add(prefix + key + value);
          }
        }
        return suggestions;
      }
      if (key.equals("unloaded=") || key.equals("derailed=") || key.equals("keepchunksloaded=")) {
        for (String value : TRAIN_SELECTOR_BOOLEAN_VALUES) {
          if (value.startsWith(valuePrefix)) {
            suggestions.add(prefix + key + value);
          }
        }
        return suggestions;
      }
    }

    for (String key : TRAIN_SELECTOR_KEYS) {
      if (key.startsWith(tailLower)) {
        suggestions.add(prefix + key);
        if (suggestions.size() >= SUGGESTION_LIMIT) {
          break;
        }
      }
    }
    return suggestions;
  }

  private static List<String> trainNameSuggestions(String token) {
    String prefix = token == null ? "" : token.trim().toLowerCase(Locale.ROOT);
    List<String> suggestions = new ArrayList<>();
    for (TrainProperties props : TrainPropertiesStore.getAll()) {
      if (props == null) {
        continue;
      }
      String name = props.getTrainName();
      if (name == null || name.isBlank()) {
        continue;
      }
      String normalized = name.trim();
      if (!normalized.toLowerCase(Locale.ROOT).startsWith(prefix)) {
        continue;
      }
      suggestions.add(normalized);
    }
    suggestions.sort(String.CASE_INSENSITIVE_ORDER);
    if (suggestions.size() > SUGGESTION_LIMIT) {
      return suggestions.subList(0, SUGGESTION_LIMIT);
    }
    return suggestions;
  }

  private static List<String> trainTagSuggestions(String token) {
    String prefix = token == null ? "" : token.trim().toLowerCase(Locale.ROOT);
    List<String> suggestions = new ArrayList<>();
    for (TrainProperties props : TrainPropertiesStore.getAll()) {
      if (props == null) {
        continue;
      }
      Collection<String> tags = props.getTags();
      if (tags == null || tags.isEmpty()) {
        continue;
      }
      for (String tag : tags) {
        if (tag == null || tag.isBlank()) {
          continue;
        }
        String normalized = tag.trim();
        if (!normalized.toLowerCase(Locale.ROOT).startsWith(prefix)) {
          continue;
        }
        suggestions.add(normalized);
      }
    }
    suggestions.sort(String.CASE_INSENSITIVE_ORDER);
    if (suggestions.size() > SUGGESTION_LIMIT) {
      return suggestions.subList(0, SUGGESTION_LIMIT);
    }
    return suggestions;
  }

  private static List<String> trainDestinationSuggestions(String token) {
    String prefix = token == null ? "" : token.trim().toLowerCase(Locale.ROOT);
    List<String> suggestions = new ArrayList<>();
    for (TrainProperties props : TrainPropertiesStore.getAll()) {
      if (props == null || !props.hasDestination()) {
        continue;
      }
      String destination = props.getDestination();
      if (destination == null || destination.isBlank()) {
        continue;
      }
      String normalized = destination.trim();
      if (!normalized.toLowerCase(Locale.ROOT).startsWith(prefix)) {
        continue;
      }
      suggestions.add(normalized);
    }
    suggestions.sort(String.CASE_INSENSITIVE_ORDER);
    if (suggestions.size() > SUGGESTION_LIMIT) {
      return suggestions.subList(0, SUGGESTION_LIMIT);
    }
    return suggestions;
  }

  private static List<String> trainTicketSuggestions(String token) {
    String prefix = token == null ? "" : token.trim().toLowerCase(Locale.ROOT);
    List<String> suggestions = new ArrayList<>();
    for (TrainProperties props : TrainPropertiesStore.getAll()) {
      if (props == null) {
        continue;
      }
      Collection<String> tickets = props.getTickets();
      if (tickets == null || tickets.isEmpty()) {
        continue;
      }
      for (String ticket : tickets) {
        if (ticket == null || ticket.isBlank()) {
          continue;
        }
        String normalized = ticket.trim();
        if (!normalized.toLowerCase(Locale.ROOT).startsWith(prefix)) {
          continue;
        }
        suggestions.add(normalized);
      }
    }
    suggestions.sort(String.CASE_INSENSITIVE_ORDER);
    if (suggestions.size() > SUGGESTION_LIMIT) {
      return suggestions.subList(0, SUGGESTION_LIMIT);
    }
    return suggestions;
  }

  private List<TrainProperties> resolveTrainTargets(
      CommandSender sender, Optional<String> rawTrain, LocaleManager locale) {
    String raw = rawTrain.map(String::trim).orElse("");
    if (!raw.isEmpty()) {
      if (isSelector(raw)) {
        return resolveSelector(sender, raw, locale);
      }
      TrainProperties properties = TrainPropertiesStore.get(raw);
      if (properties == null) {
        sender.sendMessage(
            locale.component("command.train.config.not-found", Map.of("train", raw)));
        return List.of();
      }
      return List.of(properties);
    }
    if (sender instanceof Player player) {
      CartProperties editing = CartPropertiesStore.getEditing(player);
      if (editing != null && editing.getTrainProperties() != null) {
        return List.of(editing.getTrainProperties());
      }
      MinecartGroup group = MinecartGroupStore.get(player);
      if (group != null && group.getProperties() != null) {
        return List.of(group.getProperties());
      }
    }
    sendNoSelection(sender, locale);
    return List.of();
  }

  /** 列车是否设置过任一手动驾驶标签。 */
  private static boolean hasDriveTags(TrainProperties properties) {
    return TrainTagHelper.readTagValue(properties, TrainConfigResolver.TAG_TRAIN_MODE).isPresent()
        || TrainTagHelper.readTagValue(properties, TrainConfigResolver.TAG_TRAIN_MT).isPresent()
        || TrainTagHelper.readTagValue(properties, TrainConfigResolver.TAG_TRAIN_MAX_BPS)
            .isPresent()
        || TrainTagHelper.readTagValue(properties, TrainConfigResolver.TAG_TRAIN_POWER).isPresent();
  }

  /** 手动驾驶相关标签的展示占位符；未设置的项显示为 {@code -}。 */
  private static Map<String, String> driveTagPlaceholders(TrainProperties properties) {
    return Map.of(
        "train",
        properties.getTrainName(),
        "mode",
        TrainTagHelper.readTagValue(properties, TrainConfigResolver.TAG_TRAIN_MODE).orElse("-"),
        "mt",
        TrainTagHelper.readTagValue(properties, TrainConfigResolver.TAG_TRAIN_MT).orElse("-"),
        "max",
        TrainTagHelper.readTagValue(properties, TrainConfigResolver.TAG_TRAIN_MAX_BPS).orElse("-"),
        "power",
        powerLabel(properties));
  }

  /** 受电方式标签；多模车另写当前用的那一种（{@code ptg6,diesel → diesel}）。 */
  private static String powerLabel(TrainProperties properties) {
    Optional<String> raw =
        TrainTagHelper.readTagValue(properties, TrainConfigResolver.TAG_TRAIN_POWER);
    if (raw.isEmpty()) {
      return "-";
    }
    if (!org.fetarute.fetaruteTCAddon.drive.setup.TrainPower.multiMode(properties)) {
      return raw.get();
    }
    return raw.get()
        + " → "
        + org.fetarute
            .fetaruteTCAddon
            .drive
            .setup
            .TrainPower
            .recordedActive(properties)
            .map(PowerSupply::key)
            .orElse(PowerSupply.parseList(raw.get()).map(list -> list.get(0).key()).orElse("-"));
  }

  /** 把玩家所坐的座位标为驾驶座或取消标记，并说明这个座位现在算不算驾驶室：一列车有标记时只认端车（第一节、最后一节）上的标记座位。 */
  private void handleDriverSeat(CommandSender sender, boolean mark, OptionalInt seatIndex) {
    LocaleManager locale = plugin.getLocaleManager();
    if (!(sender instanceof Player player)) {
      sender.sendMessage(locale.component("command.train.attachment.player-only"));
      return;
    }
    DriveSessionManager drive = plugin.getDriveSessionManager();
    List<String> cabNames = drive == null ? List.of() : drive.config().driver().cabSeatNames();
    if (cabNames.isEmpty()) {
      sender.sendMessage(locale.component("command.train.attachment.no-cab-names"));
      return;
    }
    SeatLocator.MarkResult result = SeatLocator.markCabSeat(player, mark, cabNames, seatIndex);
    if (result.outcome() == SeatLocator.MarkOutcome.NOT_SEATED) {
      sender.sendMessage(locale.component("command.train.attachment.not-seated"));
      return;
    }
    SeatBinding seat = result.seat().orElseThrow();
    Map<String, String> values =
        Map.of(
            "car",
            String.valueOf(seat.memberIndex() + 1),
            "cars",
            String.valueOf(result.memberCount()),
            "seat",
            String.valueOf(seat.seatIndex() + 1),
            "names",
            result.names().isEmpty() ? "-" : String.join("、", result.names()));
    String prefix = "command.train.attachment.";
    List<String> others =
        result.otherCabSeats().stream().map(index -> String.valueOf(index + 1)).toList();
    switch (result.outcome()) {
      case SHARED_MODEL -> {
        sender.sendMessage(locale.component(prefix + "shared-model", values));
        return;
      }
      case NO_SUCH_SEAT -> {
        sender.sendMessage(locale.component(prefix + "no-such-seat", values));
        return;
      }
      case CAR_FULL -> {
        // 一节车厢两端各一个驾驶室：已满时要先取消一个，不替玩家决定取消哪个。
        sender.sendMessage(
            locale.component(
                prefix + "car-full",
                Map.of(
                    "car",
                    values.get("car"),
                    "cars",
                    values.get("cars"),
                    "count",
                    String.valueOf(others.size()),
                    "seats",
                    String.join("、", others))));
        return;
      }
      case UNCHANGED -> sender.sendMessage(
          locale.component(prefix + (mark ? "already-marked" : "not-marked"), values));
      default -> sender.sendMessage(
          locale.component(prefix + (mark ? "marked" : "unmarked"), values));
    }
    if (mark && others.size() == 1) {
      // 第二个驾驶座：可能是车厢另一端的驾驶室（单节车重连），也可能是误标，说一声另一个是哪个座位。
      sender.sendMessage(locale.component(prefix + "also-marked", Map.of("other", others.get(0))));
    }
    // 取消后列车上已没有任何标记：驾驶室改按车厢位置认定，直接说明这一点。
    String end =
        !mark && !result.trainMarked()
            ? "end-unmarked-train"
            : switch (result.end()) {
              case HEAD -> "end-head";
              case TAIL -> "end-tail";
              case NONE -> !mark
                  ? "end-none"
                  : seat.memberIndex() == 0 || seat.memberIndex() == result.memberCount() - 1
                      ? "end-inner"
                      : "end-middle";
            };
    sender.sendMessage(locale.component(prefix + end, values));
    if (result.outcome() == SeatLocator.MarkOutcome.CHANGED) {
      sender.sendMessage(
          locale
              .component(prefix + "save-hint")
              .clickEvent(ClickEvent.suggestCommand("/train save "))
              .hoverEvent(HoverEvent.showText(locale.component(prefix + "save-hover"))));
    }
  }

  private void sendHelp(CommandSender sender) {
    LocaleManager locale = plugin.getLocaleManager();
    sender.sendMessage(locale.component("command.train.help.header"));
    if (sender.hasPermission(SKIP_PERMISSION)) {
      for (String action : SKIP_ACTIONS) {
        sendHelpEntry(
            sender,
            locale.component("command.train.help.entry-" + action),
            ClickEvent.suggestCommand("/fta train " + action + " "),
            locale.component("command.train.help.hover-" + action));
      }
    }
    if (!sender.hasPermission("fetarute.train.config")) {
      return;
    }
    sendHelpEntry(
        sender,
        locale.component("command.train.help.entry-config-list"),
        ClickEvent.suggestCommand("/fta train config list "),
        locale.component("command.train.help.hover-config-list"));
    sendHelpEntry(
        sender,
        locale.component("command.train.help.entry-config-set"),
        ClickEvent.suggestCommand("/fta train config set "),
        locale.component("command.train.help.hover-config-set"));
    sendHelpEntry(
        sender,
        locale.component("command.train.help.entry-attachment"),
        ClickEvent.suggestCommand("/fta train attachment set driver_seat"),
        locale.component("command.train.help.hover-attachment"));
    sendHelpEntry(
        sender,
        locale.component("command.train.help.entry-debug"),
        ClickEvent.suggestCommand("/fta train debug "),
        locale.component("command.train.help.hover-debug"));
    sendHelpEntry(
        sender,
        locale.component("command.train.help.entry-debug-list"),
        ClickEvent.suggestCommand("/fta train debug list"),
        locale.component("command.train.help.hover-debug-list"));
    sendHelpEntry(
        sender,
        locale.component("command.train.help.entry-debug-set-route"),
        ClickEvent.suggestCommand("/fta train debug set route "),
        locale.component("command.train.help.hover-debug-set-route"));
    sendHelpEntry(
        sender,
        locale.component("command.train.help.entry-train-edit"),
        ClickEvent.suggestCommand("/train edit "),
        locale.component("command.train.help.hover-train-edit"));
    sendHelpEntry(
        sender,
        locale.component("command.train.help.entry-selector"),
        ClickEvent.suggestCommand("/fta train config list @train["),
        locale.component("command.train.help.hover-selector"));
  }

  private SuggestionProvider<CommandSender> companySuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = normalizeLowerPrefix(input);
          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank()) {
            suggestions.add("<company>");
          }
          suggestions.addAll(listCompanyCodes(ctx.sender(), prefix));
          return suggestions;
        });
  }

  private SuggestionProvider<CommandSender> operatorSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = normalizeLowerPrefix(input);
          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank()) {
            suggestions.add("<operator>");
          }
          Optional<StorageProvider> providerOpt = CommandStorageProviders.providerIfReady(plugin);
          if (providerOpt.isEmpty()) {
            return suggestions;
          }
          Optional<String> companyArgOpt = ctx.optional("company").map(String.class::cast);
          if (companyArgOpt.isEmpty()) {
            return suggestions;
          }
          String companyArg = companyArgOpt.get().trim();
          if (companyArg.isBlank()) {
            return suggestions;
          }
          StorageProvider provider = providerOpt.get();
          CompanyQueryService query = new CompanyQueryService(provider);
          Optional<Company> companyOpt = query.findCompany(companyArg);
          if (companyOpt.isEmpty()) {
            return suggestions;
          }
          Company company = companyOpt.get();
          if (!CompanyAccessChecker.canReadCompanyNoCreateIdentity(
              ctx.sender(), provider, company.id())) {
            return suggestions;
          }
          provider.operators().listByCompany(company.id()).stream()
              .map(Operator::code)
              .filter(Objects::nonNull)
              .map(String::trim)
              .filter(code -> !code.isBlank())
              .filter(code -> prefix.isBlank() || code.toLowerCase(Locale.ROOT).startsWith(prefix))
              .distinct()
              .limit(SUGGESTION_LIMIT)
              .forEach(suggestions::add);
          return suggestions;
        });
  }

  private SuggestionProvider<CommandSender> lineSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = normalizeLowerPrefix(input);
          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank()) {
            suggestions.add("<line>");
          }
          Optional<StorageProvider> providerOpt = CommandStorageProviders.providerIfReady(plugin);
          if (providerOpt.isEmpty()) {
            return suggestions;
          }
          Optional<String> companyArgOpt = ctx.optional("company").map(String.class::cast);
          Optional<String> operatorArgOpt = ctx.optional("operator").map(String.class::cast);
          if (companyArgOpt.isEmpty() || operatorArgOpt.isEmpty()) {
            return suggestions;
          }
          String companyArg = companyArgOpt.get().trim();
          String operatorArg = operatorArgOpt.get().trim();
          if (companyArg.isBlank() || operatorArg.isBlank()) {
            return suggestions;
          }
          StorageProvider provider = providerOpt.get();
          CompanyQueryService query = new CompanyQueryService(provider);
          Optional<Company> companyOpt = query.findCompany(companyArg);
          if (companyOpt.isEmpty()) {
            return suggestions;
          }
          Company company = companyOpt.get();
          if (!CompanyAccessChecker.canReadCompanyNoCreateIdentity(
              ctx.sender(), provider, company.id())) {
            return suggestions;
          }
          Optional<Operator> operatorOpt = query.findOperator(company.id(), operatorArg);
          if (operatorOpt.isEmpty()) {
            return suggestions;
          }
          Operator operator = operatorOpt.get();
          provider.lines().listByOperator(operator.id()).stream()
              .map(Line::code)
              .filter(Objects::nonNull)
              .map(String::trim)
              .filter(code -> !code.isBlank())
              .filter(code -> prefix.isBlank() || code.toLowerCase(Locale.ROOT).startsWith(prefix))
              .distinct()
              .limit(SUGGESTION_LIMIT)
              .forEach(suggestions::add);
          return suggestions;
        });
  }

  private SuggestionProvider<CommandSender> routeSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = normalizeLowerPrefix(input);
          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank()) {
            suggestions.add("<route>");
          }
          Optional<StorageProvider> providerOpt = CommandStorageProviders.providerIfReady(plugin);
          if (providerOpt.isEmpty()) {
            return suggestions;
          }
          Optional<String> companyArgOpt = ctx.optional("company").map(String.class::cast);
          Optional<String> operatorArgOpt = ctx.optional("operator").map(String.class::cast);
          Optional<String> lineArgOpt = ctx.optional("line").map(String.class::cast);
          if (companyArgOpt.isEmpty() || operatorArgOpt.isEmpty() || lineArgOpt.isEmpty()) {
            return suggestions;
          }
          String companyArg = companyArgOpt.get().trim();
          String operatorArg = operatorArgOpt.get().trim();
          String lineArg = lineArgOpt.get().trim();
          if (companyArg.isBlank() || operatorArg.isBlank() || lineArg.isBlank()) {
            return suggestions;
          }
          StorageProvider provider = providerOpt.get();
          CompanyQueryService query = new CompanyQueryService(provider);
          Optional<Company> companyOpt = query.findCompany(companyArg);
          if (companyOpt.isEmpty()) {
            return suggestions;
          }
          Company company = companyOpt.get();
          if (!CompanyAccessChecker.canReadCompanyNoCreateIdentity(
              ctx.sender(), provider, company.id())) {
            return suggestions;
          }
          Optional<Operator> operatorOpt = query.findOperator(company.id(), operatorArg);
          if (operatorOpt.isEmpty()) {
            return suggestions;
          }
          Optional<Line> lineOpt = query.findLine(operatorOpt.get().id(), lineArg);
          if (lineOpt.isEmpty()) {
            return suggestions;
          }
          Line line = lineOpt.get();
          provider.routes().listByLine(line.id()).stream()
              .map(Route::code)
              .filter(Objects::nonNull)
              .map(String::trim)
              .filter(code -> !code.isBlank())
              .filter(code -> prefix.isBlank() || code.toLowerCase(Locale.ROOT).startsWith(prefix))
              .distinct()
              .limit(SUGGESTION_LIMIT)
              .forEach(suggestions::add);
          return suggestions;
        });
  }

  private SuggestionProvider<CommandSender> indexOrNodeSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String token = input == null ? "" : input.lastRemainingToken();
          String prefix = token.trim();
          String normalizedPrefix = normalizeQuotedPrefix(prefix);
          String lowerPrefix = normalizedPrefix.toLowerCase(Locale.ROOT);
          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank()) {
            suggestions.add("[index|nodeId]");
          }

          Optional<StorageProvider> providerOpt = CommandStorageProviders.providerIfReady(plugin);
          if (providerOpt.isEmpty()) {
            return suggestions;
          }

          Optional<String> companyArgOpt = ctx.optional("company").map(String.class::cast);
          Optional<String> operatorArgOpt = ctx.optional("operator").map(String.class::cast);
          Optional<String> lineArgOpt = ctx.optional("line").map(String.class::cast);
          Optional<String> routeArgOpt = ctx.optional("route").map(String.class::cast);
          if (companyArgOpt.isEmpty()
              || operatorArgOpt.isEmpty()
              || lineArgOpt.isEmpty()
              || routeArgOpt.isEmpty()) {
            return suggestions;
          }

          String companyArg = companyArgOpt.get().trim();
          String operatorArg = operatorArgOpt.get().trim();
          String lineArg = lineArgOpt.get().trim();
          String routeArg = routeArgOpt.get().trim();
          if (companyArg.isBlank()
              || operatorArg.isBlank()
              || lineArg.isBlank()
              || routeArg.isBlank()) {
            return suggestions;
          }

          StorageProvider provider = providerOpt.get();
          CompanyQueryService query = new CompanyQueryService(provider);
          Optional<Company> companyOpt = query.findCompany(companyArg);
          if (companyOpt.isEmpty()) {
            return suggestions;
          }
          Company company = companyOpt.get();
          if (!CompanyAccessChecker.canReadCompanyNoCreateIdentity(
              ctx.sender(), provider, company.id())) {
            return suggestions;
          }
          Optional<Operator> operatorOpt = query.findOperator(company.id(), operatorArg);
          if (operatorOpt.isEmpty()) {
            return suggestions;
          }
          Optional<Line> lineOpt = query.findLine(operatorOpt.get().id(), lineArg);
          if (lineOpt.isEmpty()) {
            return suggestions;
          }
          Optional<Route> routeOpt = query.findRoute(lineOpt.get().id(), routeArg);
          if (routeOpt.isEmpty()) {
            return suggestions;
          }
          Optional<RouteDefinition> definitionOpt =
              plugin.findRouteDefinitionById(routeOpt.get().id());
          if (definitionOpt.isEmpty()) {
            return suggestions;
          }
          RouteDefinition route = definitionOpt.get();

          // 数字索引建议
          for (int i = 0; i < route.waypoints().size(); i++) {
            String candidate = String.valueOf(i);
            if (normalizedPrefix.isBlank() || candidate.startsWith(normalizedPrefix)) {
              suggestions.add(candidate);
            }
            if (suggestions.size() >= SUGGESTION_LIMIT) {
              return suggestions;
            }
          }

          // nodeId 建议（用 value）
          route.waypoints().stream()
              .filter(Objects::nonNull)
              .map(NodeId::value)
              .filter(Objects::nonNull)
              .map(String::trim)
              .filter(v -> !v.isBlank())
              .filter(v -> prefix.isBlank() || v.toLowerCase(Locale.ROOT).startsWith(lowerPrefix))
              .map(FtaTrainCommand::quoteNodeIdSuggestion)
              .distinct()
              .limit(SUGGESTION_LIMIT - suggestions.size())
              .forEach(suggestions::add);
          return suggestions;
        });
  }

  private List<String> listCompanyCodes(CommandSender sender, String prefix) {
    Optional<StorageProvider> providerOpt = CommandStorageProviders.providerIfReady(plugin);
    if (providerOpt.isEmpty()) {
      return List.of();
    }
    StorageProvider provider = providerOpt.get();
    if (sender.hasPermission("fetarute.admin")) {
      return provider.companies().listAll().stream()
          .map(Company::code)
          .filter(Objects::nonNull)
          .map(String::trim)
          .filter(code -> !code.isBlank())
          .filter(code -> prefix.isBlank() || code.toLowerCase(Locale.ROOT).startsWith(prefix))
          .distinct()
          .limit(SUGGESTION_LIMIT)
          .toList();
    }
    if (!(sender instanceof Player player)) {
      return List.of();
    }
    Optional<org.fetarute.fetaruteTCAddon.company.model.PlayerIdentity> identityOpt =
        provider.playerIdentities().findByPlayerUuid(player.getUniqueId());
    if (identityOpt.isEmpty()) {
      return List.of();
    }
    return provider.companyMembers().listMemberships(identityOpt.get().id()).stream()
        .map(org.fetarute.fetaruteTCAddon.company.model.CompanyMember::companyId)
        .distinct()
        .map(provider.companies()::findById)
        .flatMap(Optional::stream)
        .map(Company::code)
        .filter(Objects::nonNull)
        .map(String::trim)
        .filter(code -> !code.isBlank())
        .filter(code -> prefix.isBlank() || code.toLowerCase(Locale.ROOT).startsWith(prefix))
        .distinct()
        .limit(SUGGESTION_LIMIT)
        .toList();
  }

  private static String normalizeLowerPrefix(org.incendo.cloud.context.CommandInput input) {
    if (input == null) {
      return "";
    }
    return input.lastRemainingToken().trim().toLowerCase(Locale.ROOT);
  }

  /**
   * 规范化可能带引号的输入前缀（用于补全过滤）。
   *
   * <p>玩家可能已经输入了起始引号（但尚未输入结束引号），此时直接用原 token 做 startsWith 会匹配不到候选。
   *
   * <p>这里仅去掉两端的双引号（若存在），不做转义解析。
   */
  private static String normalizeQuotedPrefix(String raw) {
    if (raw == null || raw.isBlank()) {
      return "";
    }
    String out = raw.trim();
    if (out.startsWith("\"")) {
      out = out.substring(1);
    }
    if (out.endsWith("\"") && out.length() > 1) {
      out = out.substring(0, out.length() - 1);
    }
    return out.trim();
  }

  /**
   * 车型最高速度的补全：写了数字就给出这个数加各单位（kmh、bps、bpt），否则给示例；不写单位按格/秒理解，所以示例都带单位，并给出 {@code <speed>} 提示。
   *
   * @param token 已输入的文字
   */
  static List<String> maxSpeedSuggestions(String token) {
    String text = token == null ? "" : token.trim();
    if (text.matches("\\d+(\\.\\d+)?")) {
      return List.of(text + "kmh", text + "bps", text + "bpt");
    }
    return List.of("<speed>", "80kmh", "22bps", "1.1bpt");
  }

  /**
   * nodeId 补全返回值：始终加双引号包裹。
   *
   * <p>原因：在游戏内输入 {@code :} 形式的字符串时，部分聊天/命令解析路径可能出现歧义；强制引号能确保 nodeId 作为单个参数被 Cloud 正确接收。
   */
  private static String quoteNodeIdSuggestion(String raw) {
    if (raw == null) {
      return "\"\"";
    }
    String trimmed = raw.trim();
    String escaped = trimmed.replace("\\", "\\\\").replace("\"", "\\\"");
    return "\"" + escaped + "\"";
  }

  private void sendNoSelection(CommandSender sender, LocaleManager locale) {
    sender.sendMessage(locale.component("command.train.config.no-selection"));
    if (!(sender instanceof Player)) {
      return;
    }
    sendHelpEntry(
        sender,
        locale.component("command.train.config.no-selection-entry-train-edit"),
        ClickEvent.suggestCommand("/train edit "),
        locale.component("command.train.config.no-selection-hover-train-edit"));
    sendHelpEntry(
        sender,
        locale.component("command.train.config.no-selection-entry-selector"),
        ClickEvent.suggestCommand("/fta train config list @train["),
        locale.component("command.train.config.no-selection-hover-selector"));
  }

  private void sendHelpEntry(
      CommandSender sender, Component text, ClickEvent clickEvent, Component hoverText) {
    sender.sendMessage(text.clickEvent(clickEvent).hoverEvent(HoverEvent.showText(hoverText)));
  }

  private boolean isSelector(String raw) {
    if (raw == null) {
      return false;
    }
    return raw.trim().toLowerCase(Locale.ROOT).startsWith(TRAIN_SELECTOR_PREFIX);
  }

  private List<TrainProperties> resolveSelector(
      CommandSender sender, String raw, LocaleManager locale) {
    TrainCarts trainCarts = TrainCarts.plugin;
    if (trainCarts == null) {
      return List.of();
    }
    if (!(trainCarts.getSelectorHandlerRegistry() instanceof TCSelectorHandlerRegistry registry)) {
      return List.of();
    }
    Optional<String> selectorOpt = parseTrainSelectorConditions(raw);
    if (selectorOpt.isEmpty()) {
      sender.sendMessage(
          locale.component("command.train.config.invalid-selector", Map.of("raw", raw)));
      return List.of();
    }
    String selectorRaw = selectorOpt.get();
    try {
      List<SelectorCondition> conditions =
          selectorRaw.isBlank() ? List.of() : SelectorCondition.parseAll(selectorRaw);
      Collection<TrainProperties> matched = registry.matchTrains(sender, conditions);
      if (matched.isEmpty()) {
        sender.sendMessage(
            locale.component("command.train.config.not-found", Map.of("train", raw)));
        return List.of();
      }
      return matched.stream()
          .filter(props -> props.getTrainName() != null && !props.getTrainName().isBlank())
          .sorted(Comparator.comparing(props -> props.getTrainName().toLowerCase(Locale.ROOT)))
          .toList();
    } catch (SelectorException ex) {
      sender.sendMessage(locale.component("command.train.config.not-found", Map.of("train", raw)));
      return List.of();
    }
  }

  private static Optional<String> parseTrainSelectorConditions(String raw) {
    if (raw == null) {
      return Optional.empty();
    }
    String selector = raw.trim();
    if (selector.isEmpty()) {
      return Optional.empty();
    }
    String lowered = selector.toLowerCase(Locale.ROOT);
    if (lowered.startsWith(TRAIN_SELECTOR_PREFIX)) {
      if (!selector.endsWith("]")) {
        return Optional.empty();
      }
      String conditions = selector.substring("@train[".length(), selector.length() - 1).trim();
      return Optional.of(conditions);
    }
    return Optional.empty();
  }
}

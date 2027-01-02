package org.fetarute.fetaruteTCAddon.command;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.api.CompanyQueryService;
import org.fetarute.fetaruteTCAddon.company.model.Company;
import org.fetarute.fetaruteTCAddon.company.model.CompanyMember;
import org.fetarute.fetaruteTCAddon.company.model.Line;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.model.PlayerIdentity;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.company.model.RouteViaMetadata;
import org.fetarute.fetaruteTCAddon.company.model.Station;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistPlan;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistPlanService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockIds;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPath;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.route.DynamicStopMatcher;
import org.fetarute.fetaruteTCAddon.dispatcher.route.DynamicStopMatcher.DynamicSpec;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteCouplingDirectives;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteLineChanges;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RoutePowerModes;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteStopDirectives;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteStopResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteTerminals;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TerminalKeyResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.DepotSpawnPattern;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.LineSpawnMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.RouteDispatchMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnDirectiveParser;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnGroup;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableRouteMetadata;
import org.fetarute.fetaruteTCAddon.drive.license.TrainingConfig;
import org.fetarute.fetaruteTCAddon.drive.setup.PowerSupply;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.fetarute.fetaruteTCAddon.utils.BookLayout;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.component.CommandComponent;
import org.incendo.cloud.context.CommandInput;
import org.incendo.cloud.parser.flag.CommandFlag;
import org.incendo.cloud.parser.standard.IntegerParser;
import org.incendo.cloud.parser.standard.StringParser;
import org.incendo.cloud.suggestion.SuggestionProvider;

/**
 * Route 管理命令入口：/fta route ...
 *
 * <p>Route 描述一条线路下的“运行图/停靠表”，由若干 {@link RouteStop} 组成。由于 RouteStop 的编辑更像脚本，
 * 本插件提供“用书与笔承载定义”的方式：每一行代表一个站点/节点或一个动作标记（如 CHANGE/DYNAMIC）。
 *
 * <p>运行图编辑器的核心目标：
 *
 * <ul>
 *   <li>把 RouteStop 的编辑从“长命令参数”变成“可复制/可存档的文本”
 *   <li>通过 NBT（PDC）保存 routeId 等上下文，避免用 lore/标题做脆弱识别
 *   <li>define 后回显解析结果，便于调试（如生成 /tp 或 /train debug destination 的建议）
 * </ul>
 */
public final class FtaRouteCommand {

  private static final int SUGGESTION_LIMIT = 20;
  private static final int VALIDATION_ISSUE_LIMIT = 20;

  /** define 后的解析回显分页大小（避免一次输出过长刷屏）。 */
  private static final int STOP_DEBUG_PAGE_SIZE = 10;

  private static final Pattern DWELL_PATTERN =
      Pattern.compile("\\bdwell=(\\d+)\\b", Pattern.CASE_INSENSITIVE);
  private static final Set<String> ACTION_PREFIXES =
      Set.of("CHANGE", "DYNAMIC", "ACTION", "POWER", "DECP", "COPL");
  private static final Set<String> DIRECTIVE_PREFIXES = Set.of("CRET", "DSTY");
  private static final List<String> ROUTE_PATTERN_ALIASES =
      List.of("LOCAL", "RAPID", "NEO_RAPID", "EXPRESS", "LTD_EXPRESS", "LIMITED_EXPRESS");
  private static final List<String> ROUTE_OPERATION_ALIASES =
      List.of("CREATE", "OPERATION", "RETURN", "CRT", "OP", "RET");
  private static final PlainTextComponentSerializer PLAIN_TEXT =
      PlainTextComponentSerializer.plainText();

  private final FetaruteTCAddon plugin;
  // 运行图编辑器书本上下文存储在 PersistentDataContainer 中：这是“机器可读”的唯一可信来源。
  // 之所以不用 lore/title 做识别：它们受语言/格式化影响，且用户可手动改名导致误判。
  private final NamespacedKey bookRouteIdKey;
  private final NamespacedKey bookCompanyKey;
  private final NamespacedKey bookOperatorKey;
  private final NamespacedKey bookLineKey;
  private final NamespacedKey bookRouteCodeKey;
  private final NamespacedKey bookDefinedAtKey;
  private final NamespacedKey bookEditorMarkerKey;

  public FtaRouteCommand(FetaruteTCAddon plugin) {
    this.plugin = Objects.requireNonNull(plugin, "plugin");
    this.bookRouteIdKey = new NamespacedKey(plugin, "route_editor_route_id");
    this.bookCompanyKey = new NamespacedKey(plugin, "route_editor_company");
    this.bookOperatorKey = new NamespacedKey(plugin, "route_editor_operator");
    this.bookLineKey = new NamespacedKey(plugin, "route_editor_line");
    this.bookRouteCodeKey = new NamespacedKey(plugin, "route_editor_route");
    this.bookDefinedAtKey = new NamespacedKey(plugin, "route_editor_defined_at");
    this.bookEditorMarkerKey = new NamespacedKey(plugin, "route_editor_marker");
  }

  /**
   * 注册 /fta route 子命令。
   *
   * <p>当前包含：
   *
   * <ul>
   *   <li>create/list/info/set/delete：Route 主数据维护
   *   <li>define：从书与笔/成书读取内容并写入 RouteStop
   *   <li>editor give：发放某条 route 的编辑书（可预载现有停靠表）
   *   <li>editor edit：将插件生成的成书转换为书与笔，便于再次编辑
   * </ul>
   */
  public void register(CommandManager<CommandSender> manager) {
    CommandFlag<Void> confirmFlag = CommandFlag.builder("confirm").build();
    SuggestionProvider<CommandSender> companySuggestions = companySuggestions();
    SuggestionProvider<CommandSender> operatorSuggestions = operatorSuggestions();
    SuggestionProvider<CommandSender> lineSuggestions = lineSuggestions();
    SuggestionProvider<CommandSender> routeSuggestions = routeSuggestions();
    SuggestionProvider<CommandSender> routePatternArgSuggestions = routePatternArgSuggestions();

    SuggestionProvider<CommandSender> codeSuggestions = placeholderSuggestion("<code>");
    SuggestionProvider<CommandSender> nameSuggestions = placeholderSuggestion("\"<name>\"");
    SuggestionProvider<CommandSender> secondarySuggestions =
        placeholderSuggestion("\"<secondaryName>\"");
    SuggestionProvider<CommandSender> patternValueSuggestions = routePatternSuggestions();
    SuggestionProvider<CommandSender> operationValueSuggestions = routeOperationSuggestions();
    SuggestionProvider<CommandSender> groupValueSuggestions = spawnGroupSuggestions();

    var nameFlag =
        CommandFlag.<CommandSender>builder("name")
            .withComponent(
                CommandComponent.<CommandSender, String>builder(
                        "name", StringParser.quotedStringParser())
                    .suggestionProvider(nameSuggestions))
            .build();
    var secondaryFlag =
        CommandFlag.<CommandSender>builder("secondary")
            .withAliases("s")
            .withComponent(
                CommandComponent.<CommandSender, String>builder(
                        "secondary", StringParser.quotedStringParser())
                    .suggestionProvider(secondarySuggestions))
            .build();
    var patternFlag =
        CommandFlag.<CommandSender>builder("pattern")
            .withComponent(
                CommandComponent.<CommandSender, String>builder(
                        "pattern", StringParser.stringParser())
                    .suggestionProvider(patternValueSuggestions))
            .build();
    var operationFlag =
        CommandFlag.<CommandSender>builder("operation")
            .withComponent(
                CommandComponent.<CommandSender, String>builder(
                        "operation", StringParser.stringParser())
                    .suggestionProvider(operationValueSuggestions))
            .build();
    var runtimeFlag =
        CommandFlag.builder("runtime").withComponent(IntegerParser.integerParser()).build();
    var distanceFlag =
        CommandFlag.builder("distance").withComponent(IntegerParser.integerParser()).build();
    var spawnFlag =
        CommandFlag.<CommandSender>builder("spawn")
            .withComponent(
                CommandComponent.<CommandSender, String>builder(
                        "spawn", StringParser.greedyStringParser())
                    .suggestionProvider(placeholderSuggestion("\"<pattern>\"")))
            .build();
    var spawnClearFlag = CommandFlag.builder("spawn-clear").build();
    // 编组方案：route 引用运营商下的方案名，出车按方案的比例选车型，复用只接方案里的车型。
    var consistPlanFlag =
        CommandFlag.<CommandSender>builder("consist-plan")
            .withComponent(
                CommandComponent.<CommandSender, String>builder(
                        "consist-plan", StringParser.quotedStringParser())
                    .suggestionProvider(consistPlanSuggestions()))
            .build();
    var consistPlanClearFlag = CommandFlag.builder("consist-plan-clear").build();
    // 直通运转：运营 route 显式指定从外方哪条线路出库/回库（timetable_create_route / timetable_return_route）。
    var timetableCreateRouteFlag =
        CommandFlag.<CommandSender>builder("timetable-create-route")
            .withComponent(
                CommandComponent.<CommandSender, String>builder(
                        "timetable-create-route", StringParser.stringParser())
                    .suggestionProvider(placeholderSuggestion("<company/operator/line/route>")))
            .build();
    var timetableCreateRouteClearFlag = CommandFlag.builder("timetable-create-route-clear").build();
    var timetableReturnRouteFlag =
        CommandFlag.<CommandSender>builder("timetable-return-route")
            .withComponent(
                CommandComponent.<CommandSender, String>builder(
                        "timetable-return-route", StringParser.stringParser())
                    .suggestionProvider(placeholderSuggestion("<company/operator/line/route>")))
            .build();
    var timetableReturnRouteClearFlag = CommandFlag.builder("timetable-return-route-clear").build();
    var trainingFlag =
        CommandFlag.<CommandSender>builder("training")
            .withComponent(
                CommandComponent.<CommandSender, String>builder(
                        "training", StringParser.stringParser())
                    .suggestionProvider(
                        SuggestionProvider.blockingStrings(
                            (ctx, input) ->
                                CommandUx.suggestions(
                                    List.of("true", "false"), input.lastRemainingToken()))))
            .build();
    var spawnEnabledFlag =
        CommandFlag.<CommandSender>builder("spawn-enabled")
            .withComponent(
                CommandComponent.<CommandSender, String>builder(
                        "spawn-enabled", StringParser.stringParser())
                    .suggestionProvider(placeholderSuggestion("<true|false>")))
            .build();
    var dispatchByOperationFlag =
        CommandFlag.<CommandSender>builder("dispatch-by-operation")
            .withComponent(
                CommandComponent.<CommandSender, String>builder(
                        "dispatch-by-operation", StringParser.stringParser())
                    .suggestionProvider(placeholderSuggestion("<true|false>")))
            .build();
    var spawnWeightFlag =
        CommandFlag.<CommandSender>builder("spawn-weight")
            .withComponent(
                CommandComponent.<CommandSender, Integer>builder(
                        "spawn-weight", IntegerParser.integerParser())
                    .suggestionProvider(placeholderSuggestion("<weight>")))
            .build();
    var spawnGroupFlag =
        CommandFlag.<CommandSender>builder("spawn-group")
            .withComponent(
                CommandComponent.<CommandSender, String>builder(
                        "spawn-group", StringParser.quotedStringParser())
                    .suggestionProvider(groupValueSuggestions))
            .build();
    var spawnGroupClearFlag = CommandFlag.builder("spawn-group-clear").build();
    var spawnGroupBaselineFlag =
        CommandFlag.<CommandSender>builder("spawn-group-baseline")
            .withComponent(
                CommandComponent.<CommandSender, Integer>builder(
                        "spawn-group-baseline", IntegerParser.integerParser())
                    .suggestionProvider(placeholderSuggestion("<seconds>")))
            .build();
    var spawnGroupBaselineClearFlag = CommandFlag.builder("spawn-group-baseline-clear").build();
    // 站台屏“经由”：只收本交路停车的站码，逗号分隔；多个站要加双引号（客户端不认不带引号的逗号）。
    var viaFlag =
        CommandFlag.<CommandSender>builder("via")
            .withComponent(
                CommandComponent.<CommandSender, String>builder(
                        "via", StringParser.quotedStringParser())
                    .suggestionProvider(viaSuggestions()))
            .build();
    var viaClearFlag = CommandFlag.builder("via-clear").build();
    var groupBaselineFlag =
        CommandFlag.<CommandSender>builder("baseline")
            .withComponent(
                CommandComponent.<CommandSender, Integer>builder(
                        "baseline", IntegerParser.integerParser(1, 86400))
                    .suggestionProvider(placeholderSuggestion("<seconds>")))
            .build();
    var groupBaselineClearFlag = CommandFlag.builder("baseline-clear").build();
    var groupMaxTripsFlag =
        CommandFlag.<CommandSender>builder("max-trips")
            .withComponent(
                CommandComponent.<CommandSender, Integer>builder(
                        "max-trips", IntegerParser.integerParser(1, 1000))
                    .suggestionProvider(placeholderSuggestion("<count>")))
            .build();
    var groupMaxTripsClearFlag = CommandFlag.builder("max-trips-clear").build();

    // editor give：允许“空模板”与“绑定到指定 route”两种模式；要么四参齐全要么不填。
    var recode = new ServiceRecodeCommand(plugin);
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("recode")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("route", StringParser.quotedStringParser(), routeSuggestions)
            .required("newCode", StringParser.stringParser(), placeholderSuggestion("<newCode>"))
            .flag(confirmFlag)
            .handler(
                ctx -> {
                  Player player = (Player) ctx.sender();
                  readyProvider(player)
                      .ifPresent(
                          db ->
                              recode.run(
                                  player,
                                  db,
                                  ctx.get("company"),
                                  ctx.get("operator"),
                                  ctx.get("line"),
                                  Optional.of(ctx.<String>get("route")),
                                  ctx.get("newCode"),
                                  ctx.flags().isPresent(confirmFlag)));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("editor")
            .literal("give")
            .senderType(Player.class)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  LocaleManager locale = plugin.getLocaleManager();
                  ItemStack book = new ItemStack(Material.WRITABLE_BOOK, 1);
                  if (book.getItemMeta() instanceof BookMeta meta) {
                    // 空模板也需要被识别为“运行图编辑器”：用于后续右键牌子追加 nodeId。
                    meta.getPersistentDataContainer()
                        .set(bookEditorMarkerKey, PersistentDataType.BYTE, (byte) 1);
                    meta.displayName(locale.component("command.route.editor.book.name-empty"));
                    meta.lore(
                        List.of(
                            locale.component("command.route.editor.book.lore-1"),
                            locale.component(
                                "command.route.editor.book.lore-2",
                                Map.of(
                                    "company",
                                    "<company>",
                                    "operator",
                                    "<operator>",
                                    "line",
                                    "<line>",
                                    "route",
                                    "<route>"))));
                    if (!BookLayout.write(
                        meta, toComponents(buildRouteEditorEmptyPages(locale)), sender, locale)) {
                      return;
                    }
                    book.setItemMeta(meta);
                  }
                  var leftovers = sender.getInventory().addItem(book);
                  if (!leftovers.isEmpty()) {
                    sender.getWorld().dropItemNaturally(sender.getLocation(), book);
                    sender.sendMessage(locale.component("command.route.editor.give.dropped"));
                    return;
                  }
                  sender.sendMessage(locale.component("command.route.editor.give.empty-success"));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("editor")
            .literal("give")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("route", StringParser.quotedStringParser(), routeSuggestions)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();
                  CompanyQueryService query = new CompanyQueryService(provider);

                  ResolvedRoute resolved = resolveRoute(ctx, provider, locale, query, true);
                  if (resolved == null) {
                    return;
                  }
                  Route route = resolved.route();

                  // editor give 总是发放“可编辑”的书与笔；即使已有归档成书，也不会覆盖玩家已有物品。
                  ItemStack book = new ItemStack(Material.WRITABLE_BOOK, 1);
                  if (book.getItemMeta() instanceof BookMeta meta) {
                    // 绑定 routeId 等上下文到 NBT（PDC），后续 define/归档都以此作为可靠识别依据。
                    persistBookContext(
                        meta, resolved.company(), resolved.operator(), resolved.line(), route);
                    meta.displayName(
                        locale.component(
                            "command.route.editor.book.name",
                            Map.of("line", resolved.line().code(), "route", route.code())));
                    meta.lore(
                        List.of(
                            locale.component("command.route.editor.book.lore-1"),
                            locale.component(
                                "command.route.editor.book.lore-2",
                                Map.of(
                                    "company",
                                    resolved.company().code(),
                                    "operator",
                                    resolved.operator().code(),
                                    "line",
                                    resolved.line().code(),
                                    "route",
                                    route.code()))));
                    // 若数据库已有 stops，则预载到书中，让“再次编辑”无需手动复制。
                    List<RouteStop> existingStops = provider.routeStops().listByRoute(route.id());
                    if (!BookLayout.write(
                        meta,
                        toComponents(
                            buildRouteEditorPages(
                                provider,
                                resolved.operator(),
                                resolved.line(),
                                route,
                                existingStops)),
                        sender,
                        locale)) {
                      return;
                    }
                    book.setItemMeta(meta);
                  }

                  var leftovers = sender.getInventory().addItem(book);
                  if (!leftovers.isEmpty()) {
                    // 背包满时落地，避免“命令执行成功但物品丢失”的体验问题。
                    sender.getWorld().dropItemNaturally(sender.getLocation(), book);
                    sender.sendMessage(locale.component("command.route.editor.give.dropped"));
                    return;
                  }
                  sender.sendMessage(
                      locale.component(
                          "command.route.editor.give.success",
                          Map.of("route", route.code(), "line", resolved.line().code())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("editor")
            .literal("edit")
            .senderType(Player.class)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  LocaleManager locale = plugin.getLocaleManager();
                  ItemStack item = sender.getInventory().getItemInMainHand();
                  Optional<RouteBookContext> contextOpt = readBookContext(item);
                  if (contextOpt.isEmpty()) {
                    sender.sendMessage(locale.component("command.route.editor.edit.not-editor"));
                    return;
                  }
                  if (item.getType() != Material.WRITTEN_BOOK) {
                    sender.sendMessage(locale.component("command.route.editor.edit.not-written"));
                    return;
                  }
                  if (!(item.getItemMeta() instanceof BookMeta originalMeta)) {
                    sender.sendMessage(locale.component("command.route.editor.edit.not-editor"));
                    return;
                  }
                  // 成书不可直接编辑：此处转换为书与笔并保留 pages + NBT 上下文。
                  ItemStack editable = new ItemStack(Material.WRITABLE_BOOK, 1);
                  if (editable.getItemMeta() instanceof BookMeta meta) {
                    copyBookContext(originalMeta, meta);
                    meta.displayName(
                        locale.component(
                            "command.route.editor.book.name",
                            Map.of(
                                "line",
                                contextOpt.get().lineCode(),
                                "route",
                                contextOpt.get().routeCode())));
                    meta.lore(
                        List.of(
                            locale.component("command.route.editor.book.lore-1"),
                            locale.component(
                                "command.route.editor.book.lore-2",
                                Map.of(
                                    "company",
                                    contextOpt.get().companyCode(),
                                    "operator",
                                    contextOpt.get().operatorCode(),
                                    "line",
                                    contextOpt.get().lineCode(),
                                    "route",
                                    contextOpt.get().routeCode()))));
                    if (!BookLayout.write(meta, originalMeta.pages(), sender, locale)) {
                      return;
                    }
                    editable.setItemMeta(meta);
                  }
                  sender.getInventory().setItemInMainHand(editable);
                  sender.sendMessage(locale.component("command.route.editor.edit.success"));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("create")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("code", StringParser.stringParser(), codeSuggestions)
            .required("name", StringParser.quotedStringParser(), nameSuggestions)
            .optional("secondaryName", StringParser.quotedStringParser(), secondarySuggestions)
            .flag(patternFlag)
            .flag(operationFlag)
            .flag(runtimeFlag)
            .flag(distanceFlag)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();
                  CompanyQueryService query = new CompanyQueryService(provider);

                  ResolvedLine resolved = resolveLine(ctx, provider, locale, query, true);
                  if (resolved == null) {
                    return;
                  }

                  String code = ((String) ctx.get("code")).trim();
                  String name = ((String) ctx.get("name")).trim();
                  String secondaryName =
                      ctx.optional("secondaryName").map(String.class::cast).orElse(null);

                  if (provider.routes().findByLineAndCode(resolved.line().id(), code).isPresent()) {
                    sender.sendMessage(
                        locale.component("command.route.create.exists", Map.of("code", code)));
                    return;
                  }

                  var flags = ctx.flags();
                  String patternRaw = flags.getValue(patternFlag, RoutePatternType.LOCAL.name());
                  Optional<RoutePatternType> patternOpt = RoutePatternType.fromToken(patternRaw);
                  if (patternOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.route.enum-invalid",
                            Map.of("field", "pattern", "value", String.valueOf(patternRaw))));
                    return;
                  }
                  String operationRaw =
                      flags.getValue(operationFlag, RouteOperationType.OPERATION.name());
                  Optional<RouteOperationType> operationOpt =
                      RouteOperationType.fromToken(operationRaw);
                  if (operationOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.route.enum-invalid",
                            Map.of("field", "operation", "value", String.valueOf(operationRaw))));
                    return;
                  }
                  Integer runtime = flags.getValue(runtimeFlag, null);
                  Integer distance = flags.getValue(distanceFlag, null);

                  Instant now = Instant.now();
                  Route route =
                      new Route(
                          UUID.randomUUID(),
                          code,
                          resolved.line().id(),
                          name,
                          Optional.ofNullable(secondaryName),
                          patternOpt.get(),
                          operationOpt.get(),
                          Optional.ofNullable(distance),
                          Optional.ofNullable(runtime),
                          Map.of(),
                          now,
                          now);
                  provider.routes().save(route);
                  sender.sendMessage(
                      locale.component(
                          "command.route.create.success",
                          Map.of("code", route.code(), "line", resolved.line().code())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("list")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();
                  CompanyQueryService query = new CompanyQueryService(provider);

                  ResolvedLine resolved = resolveLine(ctx, provider, locale, query, false);
                  if (resolved == null) {
                    return;
                  }

                  sender.sendMessage(
                      locale.component(
                          "command.route.list.header",
                          Map.of(
                              "company",
                              resolved.company().code(),
                              "operator",
                              resolved.operator().code(),
                              "line",
                              resolved.line().code())));
                  List<Route> routes = provider.routes().listByLine(resolved.line().id());
                  if (routes.isEmpty()) {
                    sender.sendMessage(locale.component("command.route.list.empty"));
                    return;
                  }
                  for (Route route : routes) {
                    String secondary = route.secondaryName().filter(s -> !s.isBlank()).orElse("-");
                    String runtime = route.runtimeSeconds().map(String::valueOf).orElse("-");
                    String distance = route.distanceMeters().map(String::valueOf).orElse("-");
                    String spawnGroup = readSpawnGroup(route.metadata()).orElse("-");
                    String spawnGroupBaseline =
                        resolveSpawnGroupBaselineSeconds(resolved.line(), route)
                            .map(String::valueOf)
                            .orElse("-");
                    String pattern =
                        locale.enumText("enum.route-pattern-type", route.patternType());
                    String operation =
                        locale.enumText("enum.route-operation-type", route.operationType());
                    String infoCommand =
                        CommandUx.quotedCommand(
                            "/fta route info",
                            resolved.company().code(),
                            resolved.operator().code(),
                            resolved.line().code(),
                            route.code());
                    sender.sendMessage(
                        locale
                            .component(
                                "command.route.list.entry",
                                Map.of(
                                    "code",
                                    route.code(),
                                    "name",
                                    route.name(),
                                    "pattern",
                                    pattern,
                                    "operation",
                                    operation))
                            .hoverEvent(
                                HoverEvent.showText(
                                    locale.component(
                                        "command.route.list.hover-entry",
                                        Map.of(
                                            "code",
                                            route.code(),
                                            "name",
                                            route.name(),
                                            "secondary",
                                            secondary,
                                            "pattern",
                                            pattern,
                                            "operation",
                                            operation,
                                            "runtime",
                                            runtime,
                                            "distance",
                                            distance,
                                            "spawn_group",
                                            spawnGroup,
                                            "spawn_group_baseline",
                                            spawnGroupBaseline,
                                            "click_hint",
                                            locale.text("command.route.list.click-hint")))))
                            .clickEvent(ClickEvent.runCommand(infoCommand)));
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("info")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("route", StringParser.quotedStringParser(), routeSuggestions)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();
                  CompanyQueryService query = new CompanyQueryService(provider);

                  ResolvedRoute resolved = resolveRoute(ctx, provider, locale, query, false);
                  if (resolved == null) {
                    return;
                  }
                  Route route = resolved.route();

                  sender.sendMessage(
                      locale.component(
                          "command.route.info.header",
                          Map.of(
                              "line",
                              resolved.line().code(),
                              "code",
                              route.code(),
                              "name",
                              route.name())));
                  sender.sendMessage(
                      locale.component(
                          "command.route.info.pattern",
                          Map.of(
                              "pattern",
                              locale.enumText("enum.route-pattern-type", route.patternType()))));
                  sender.sendMessage(
                      locale.component(
                          "command.route.info.operation",
                          Map.of(
                              "operation",
                              locale.enumText(
                                  "enum.route-operation-type", route.operationType()))));
                  sender.sendMessage(
                      locale.component(
                          "command.route.info.runtime",
                          Map.of(
                              "runtime", route.runtimeSeconds().map(String::valueOf).orElse("-"))));
                  sender.sendMessage(
                      locale.component(
                          "command.route.info.distance",
                          Map.of(
                              "distance",
                              route.distanceMeters().map(String::valueOf).orElse("-"))));
                  String spawnPattern = DepotSpawnPattern.fromRoute(route).orElse("-");
                  sender.sendMessage(
                      locale.component(
                          "command.route.info.spawn-pattern", Map.of("pattern", spawnPattern)));
                  sender.sendMessage(
                      locale.component(
                          "command.route.info.consist-plan",
                          Map.of(
                              "plan",
                              ConsistPlanService.planNameOf(route.metadata()).orElse("-"))));
                  String spawnGroup = readSpawnGroup(route.metadata()).orElse("-");
                  String spawnGroupBaseline =
                      resolveSpawnGroupBaselineSeconds(resolved.line(), route)
                          .map(String::valueOf)
                          .orElse("-");
                  recode.offer(
                      sender,
                      provider,
                      resolved.company(),
                      resolved.operator(),
                      resolved.line(),
                      Optional.of(route));
                  String setPrefix =
                      CommandUx.quotedCommand(
                              "/fta route set",
                              resolved.company().code(),
                              resolved.operator().code(),
                              resolved.line().code(),
                              route.code())
                          + " ";
                  sender.sendMessage(
                      locale
                          .component("command.route.info.spawn-group", Map.of("group", spawnGroup))
                          .clickEvent(ClickEvent.suggestCommand(setPrefix + "--spawn-group ")));
                  sender.sendMessage(
                      locale
                          .component(
                              "command.route.info.spawn-group-baseline",
                              Map.of("seconds", spawnGroupBaseline))
                          .clickEvent(
                              ClickEvent.suggestCommand(setPrefix + "--spawn-group-baseline ")));
                  sender.sendMessage(
                      locale
                          .component(
                              "command.route.info.dispatch-by-operation",
                              Map.of(
                                  "enabled", String.valueOf(RouteDispatchMetadata.enabled(route))))
                          .clickEvent(
                              ClickEvent.suggestCommand(setPrefix + "--dispatch-by-operation ")));
                  boolean training =
                      Optional.ofNullable(plugin.getLicenseService())
                          .map(licenses -> licenses.trainingFleet().enabled(route.id()))
                          .orElse(false);
                  sender.sendMessage(
                      locale
                          .component(
                              "command.route.info.training",
                              Map.of("enabled", Boolean.toString(training)))
                          .clickEvent(
                              ClickEvent.suggestCommand(setPrefix + "--training " + !training)));
                  List<String> via = RouteViaMetadata.read(route.metadata());
                  sender.sendMessage(
                      locale
                          .component(
                              "command.route.info.via",
                              Map.of(
                                  "via",
                                  via.isEmpty()
                                      ? locale.text("command.route.info.via-auto")
                                      : String.join("、", via)))
                          .clickEvent(ClickEvent.suggestCommand(setPrefix + "--via ")));

                  List<RouteStop> stops = provider.routeStops().listByRoute(route.id());
                  sender.sendMessage(
                      locale.component(
                          "command.route.info.stops",
                          Map.of("count", String.valueOf(stops.size()))));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("group")
            .literal("list")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();
                  CompanyQueryService query = new CompanyQueryService(provider);

                  ResolvedLine resolved = resolveLine(ctx, provider, locale, query, false);
                  if (resolved == null) {
                    return;
                  }
                  List<SpawnGroup> groups =
                      new ArrayList<>(LineSpawnMetadata.parseGroups(resolved.line().metadata()));
                  groups.sort(Comparator.comparing(SpawnGroup::normalizedName));
                  sender.sendMessage(
                      locale.component(
                          "command.route.group.list.header",
                          Map.of(
                              "company",
                              resolved.company().code(),
                              "operator",
                              resolved.operator().code(),
                              "line",
                              resolved.line().code(),
                              "count",
                              String.valueOf(groups.size()))));
                  if (groups.isEmpty()) {
                    sender.sendMessage(locale.component("command.route.group.list.empty"));
                    return;
                  }
                  for (SpawnGroup group : groups) {
                    String baseline = group.baselineSeconds().map(String::valueOf).orElse("-");
                    String maxTrips = group.maxOperationTrips().map(String::valueOf).orElse("-");
                    String infoCommand =
                        CommandUx.quotedCommand(
                            "/fta route group info",
                            resolved.company().code(),
                            resolved.operator().code(),
                            resolved.line().code(),
                            group.name());
                    sender.sendMessage(
                        locale
                            .component(
                                "command.route.group.list.entry",
                                Map.of(
                                    "group",
                                    group.name(),
                                    "baseline",
                                    baseline,
                                    "max_trips",
                                    maxTrips))
                            .hoverEvent(
                                HoverEvent.showText(
                                    locale.component(
                                        "command.route.group.list.hover-entry",
                                        Map.of(
                                            "group",
                                            group.name(),
                                            "baseline",
                                            baseline,
                                            "max_trips",
                                            maxTrips,
                                            "click_hint",
                                            locale.text("command.route.group.list.click-hint")))))
                            .clickEvent(ClickEvent.runCommand(infoCommand)));
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("group")
            .literal("info")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("group", StringParser.quotedStringParser(), groupValueSuggestions)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();
                  CompanyQueryService query = new CompanyQueryService(provider);

                  ResolvedLine resolved = resolveLine(ctx, provider, locale, query, false);
                  if (resolved == null) {
                    return;
                  }
                  String groupArg = normalizeSpawnGroup((String) ctx.get("group"));
                  if (groupArg == null) {
                    sender.sendMessage(locale.component("command.route.group.invalid"));
                    return;
                  }
                  List<SpawnGroup> groups =
                      new ArrayList<>(LineSpawnMetadata.parseGroups(resolved.line().metadata()));
                  Optional<SpawnGroup> groupOpt = LineSpawnMetadata.findGroup(groups, groupArg);
                  if (groupOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.route.group.not-found", Map.of("group", groupArg)));
                    return;
                  }
                  SpawnGroup group = groupOpt.get();
                  String baseline = group.baselineSeconds().map(String::valueOf).orElse("-");
                  String maxTrips = group.maxOperationTrips().map(String::valueOf).orElse("-");
                  long routes =
                      provider.routes().listByLine(resolved.line().id()).stream()
                          .filter(route -> route != null)
                          .map(Route::metadata)
                          .map(FtaRouteCommand::readSpawnGroup)
                          .flatMap(Optional::stream)
                          .filter(name -> name.equalsIgnoreCase(group.name()))
                          .count();
                  String setPrefix =
                      CommandUx.quotedCommand(
                          "/fta route group set",
                          resolved.company().code(),
                          resolved.operator().code(),
                          resolved.line().code(),
                          group.name());
                  sender.sendMessage(
                      locale.component(
                          "command.route.group.info.header",
                          Map.of(
                              "line",
                              resolved.line().code(),
                              "group",
                              group.name(),
                              "baseline",
                              baseline,
                              "max_trips",
                              maxTrips,
                              "routes",
                              String.valueOf(routes))));
                  sender.sendMessage(
                      locale
                          .component(
                              "command.route.group.info.baseline", Map.of("baseline", baseline))
                          .clickEvent(ClickEvent.suggestCommand(setPrefix + " --baseline ")));
                  sender.sendMessage(
                      locale
                          .component(
                              "command.route.group.info.max-trips", Map.of("max_trips", maxTrips))
                          .clickEvent(ClickEvent.suggestCommand(setPrefix + " --max-trips ")));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("group")
            .literal("create")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("group", StringParser.quotedStringParser(), groupValueSuggestions)
            .optional("baseline", IntegerParser.integerParser(1, 86400))
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();
                  CompanyQueryService query = new CompanyQueryService(provider);

                  ResolvedLine resolved = resolveLine(ctx, provider, locale, query, true);
                  if (resolved == null) {
                    return;
                  }
                  String groupArg = normalizeSpawnGroup((String) ctx.get("group"));
                  if (groupArg == null) {
                    sender.sendMessage(locale.component("command.route.group.invalid"));
                    return;
                  }
                  Integer baseline = ctx.optional("baseline").map(Integer.class::cast).orElse(null);
                  List<SpawnGroup> groups =
                      new ArrayList<>(LineSpawnMetadata.parseGroups(resolved.line().metadata()));
                  Optional<SpawnGroup> existedGroup = LineSpawnMetadata.findGroup(groups, groupArg);
                  boolean existed = existedGroup.isPresent();
                  Optional<Integer> baselineSeconds =
                      baseline == null
                          ? existedGroup.flatMap(SpawnGroup::baselineSeconds)
                          : Optional.of(baseline);
                  Optional<Integer> maxTrips = existedGroup.flatMap(SpawnGroup::maxOperationTrips);
                  groups =
                      new ArrayList<>(
                          LineSpawnMetadata.upsertGroup(
                              groups, new SpawnGroup(groupArg, baselineSeconds, maxTrips)));
                  Line updatedLine = withSpawnGroups(resolved.line(), groups);
                  provider.lines().save(updatedLine);
                  plugin.refreshStationDirectory();
                  sender.sendMessage(
                      locale.component(
                          existed
                              ? "command.route.group.create.updated"
                              : "command.route.group.create.success",
                          Map.of("group", groupArg, "line", resolved.line().code())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("group")
            .literal("set")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("group", StringParser.quotedStringParser(), groupValueSuggestions)
            .flag(groupBaselineFlag)
            .flag(groupBaselineClearFlag)
            .flag(groupMaxTripsFlag)
            .flag(groupMaxTripsClearFlag)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();
                  CompanyQueryService query = new CompanyQueryService(provider);

                  ResolvedLine resolved = resolveLine(ctx, provider, locale, query, true);
                  if (resolved == null) {
                    return;
                  }
                  String groupArg = normalizeSpawnGroup((String) ctx.get("group"));
                  if (groupArg == null) {
                    sender.sendMessage(locale.component("command.route.group.invalid"));
                    return;
                  }
                  var flags = ctx.flags();
                  boolean any =
                      flags.hasFlag(groupBaselineFlag)
                          || flags.hasFlag(groupBaselineClearFlag)
                          || flags.hasFlag(groupMaxTripsFlag)
                          || flags.hasFlag(groupMaxTripsClearFlag);
                  if (!any) {
                    sender.sendMessage(locale.component("command.route.group.set.noop"));
                    return;
                  }
                  List<SpawnGroup> groups =
                      new ArrayList<>(LineSpawnMetadata.parseGroups(resolved.line().metadata()));
                  Optional<SpawnGroup> target = LineSpawnMetadata.findGroup(groups, groupArg);
                  if (target.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.route.group.not-found", Map.of("group", groupArg)));
                    return;
                  }
                  Optional<Integer> baseline = target.get().baselineSeconds();
                  Optional<Integer> maxTrips = target.get().maxOperationTrips();
                  if (flags.hasFlag(groupBaselineClearFlag)) {
                    baseline = Optional.empty();
                  }
                  if (flags.hasFlag(groupBaselineFlag)) {
                    Integer seconds = flags.getValue(groupBaselineFlag, null);
                    baseline =
                        (seconds == null || seconds <= 0) ? Optional.empty() : Optional.of(seconds);
                  }
                  if (flags.hasFlag(groupMaxTripsClearFlag)) {
                    maxTrips = Optional.empty();
                  }
                  if (flags.hasFlag(groupMaxTripsFlag)) {
                    Integer count = flags.getValue(groupMaxTripsFlag, null);
                    maxTrips =
                        (count == null || count <= 0) ? Optional.empty() : Optional.of(count);
                  }
                  groups =
                      new ArrayList<>(
                          LineSpawnMetadata.upsertGroup(
                              groups, new SpawnGroup(target.get().name(), baseline, maxTrips)));
                  Line updatedLine = withSpawnGroups(resolved.line(), groups);
                  provider.lines().save(updatedLine);
                  plugin.refreshStationDirectory();
                  sender.sendMessage(
                      locale.component(
                          "command.route.group.set.success",
                          Map.of(
                              "group", target.get().name(),
                              "line", resolved.line().code(),
                              "baseline", baseline.map(String::valueOf).orElse("-"),
                              "max_trips", maxTrips.map(String::valueOf).orElse("-"))));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("group")
            .literal("routes")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("group", StringParser.quotedStringParser(), groupValueSuggestions)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();
                  CompanyQueryService query = new CompanyQueryService(provider);

                  ResolvedLine resolved = resolveLine(ctx, provider, locale, query, false);
                  if (resolved == null) {
                    return;
                  }
                  String groupArg = normalizeSpawnGroup((String) ctx.get("group"));
                  if (groupArg == null) {
                    sender.sendMessage(locale.component("command.route.group.invalid"));
                    return;
                  }
                  List<SpawnGroup> groups =
                      new ArrayList<>(LineSpawnMetadata.parseGroups(resolved.line().metadata()));
                  Optional<SpawnGroup> groupOpt = LineSpawnMetadata.findGroup(groups, groupArg);
                  if (groupOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.route.group.not-found", Map.of("group", groupArg)));
                    return;
                  }
                  SpawnGroup group = groupOpt.get();
                  List<Route> boundRoutes =
                      provider.routes().listByLine(resolved.line().id()).stream()
                          .filter(Objects::nonNull)
                          .filter(
                              route ->
                                  readSpawnGroup(route.metadata())
                                      .map(name -> name.equalsIgnoreCase(group.name()))
                                      .orElse(false))
                          .sorted(Comparator.comparing(Route::code, String.CASE_INSENSITIVE_ORDER))
                          .toList();
                  sender.sendMessage(
                      locale.component(
                          "command.route.group.routes.header",
                          Map.of(
                              "line", resolved.line().code(),
                              "group", group.name(),
                              "count", String.valueOf(boundRoutes.size()))));
                  if (boundRoutes.isEmpty()) {
                    sender.sendMessage(locale.component("command.route.group.routes.empty"));
                    return;
                  }
                  for (Route route : boundRoutes) {
                    String secondary = route.secondaryName().filter(s -> !s.isBlank()).orElse("-");
                    String runtime = route.runtimeSeconds().map(String::valueOf).orElse("-");
                    String distance = route.distanceMeters().map(String::valueOf).orElse("-");
                    String spawnGroup = readSpawnGroup(route.metadata()).orElse("-");
                    String spawnGroupBaseline =
                        resolveSpawnGroupBaselineSeconds(resolved.line(), route)
                            .map(String::valueOf)
                            .orElse("-");
                    String pattern =
                        locale.enumText("enum.route-pattern-type", route.patternType());
                    String operation =
                        locale.enumText("enum.route-operation-type", route.operationType());
                    String infoCommand =
                        CommandUx.quotedCommand(
                            "/fta route info",
                            resolved.company().code(),
                            resolved.operator().code(),
                            resolved.line().code(),
                            route.code());
                    sender.sendMessage(
                        locale
                            .component(
                                "command.route.list.entry",
                                Map.of(
                                    "code",
                                    route.code(),
                                    "name",
                                    route.name(),
                                    "pattern",
                                    pattern,
                                    "operation",
                                    operation))
                            .hoverEvent(
                                HoverEvent.showText(
                                    locale.component(
                                        "command.route.list.hover-entry",
                                        Map.of(
                                            "code", route.code(),
                                            "name", route.name(),
                                            "secondary", secondary,
                                            "pattern", pattern,
                                            "operation", operation,
                                            "runtime", runtime,
                                            "distance", distance,
                                            "spawn_group", spawnGroup,
                                            "spawn_group_baseline", spawnGroupBaseline,
                                            "click_hint",
                                                locale.text("command.route.list.click-hint")))))
                            .clickEvent(ClickEvent.runCommand(infoCommand)));
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("group")
            .literal("assign")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("group", StringParser.quotedStringParser(), groupValueSuggestions)
            .required("route", StringParser.quotedStringParser(), routeSuggestions)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();
                  CompanyQueryService query = new CompanyQueryService(provider);

                  ResolvedLine resolved = resolveLine(ctx, provider, locale, query, true);
                  if (resolved == null) {
                    return;
                  }
                  String groupArg = normalizeSpawnGroup((String) ctx.get("group"));
                  if (groupArg == null) {
                    sender.sendMessage(locale.component("command.route.group.invalid"));
                    return;
                  }
                  List<SpawnGroup> groups =
                      new ArrayList<>(LineSpawnMetadata.parseGroups(resolved.line().metadata()));
                  Optional<SpawnGroup> target = LineSpawnMetadata.findGroup(groups, groupArg);
                  if (target.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.route.group.not-found", Map.of("group", groupArg)));
                    return;
                  }
                  String routeArg = ((String) ctx.get("route")).trim();
                  Optional<Route> routeOpt =
                      provider.routes().findByLineAndCode(resolved.line().id(), routeArg);
                  if (routeOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component("command.route.not-found", Map.of("route", routeArg)));
                    return;
                  }
                  Route route = routeOpt.get();
                  Map<String, Object> metadata = new java.util.HashMap<>(route.metadata());
                  metadata.put("spawn_group", target.get().name());
                  metadata.remove("spawn_group_baseline_sec");
                  metadata.remove("spawn_group_baseline");
                  metadata.remove("spawn_group_weight");
                  Route updated =
                      new Route(
                          route.id(),
                          route.code(),
                          route.lineId(),
                          route.name(),
                          route.secondaryName(),
                          route.patternType(),
                          route.operationType(),
                          route.distanceMeters(),
                          route.runtimeSeconds(),
                          metadata,
                          route.createdAt(),
                          Instant.now());
                  provider.routes().save(updated);
                  plugin.refreshRouteDefinition(
                      provider, resolved.operator(), resolved.line(), updated);
                  sender.sendMessage(
                      locale.component(
                          "command.route.group.assign.success",
                          Map.of(
                              "group", target.get().name(),
                              "route", route.code(),
                              "line", resolved.line().code())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("group")
            .literal("unassign")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("group", StringParser.quotedStringParser(), groupValueSuggestions)
            .required("route", StringParser.quotedStringParser(), routeSuggestions)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();
                  CompanyQueryService query = new CompanyQueryService(provider);

                  ResolvedLine resolved = resolveLine(ctx, provider, locale, query, true);
                  if (resolved == null) {
                    return;
                  }
                  String groupArg = normalizeSpawnGroup((String) ctx.get("group"));
                  if (groupArg == null) {
                    sender.sendMessage(locale.component("command.route.group.invalid"));
                    return;
                  }
                  List<SpawnGroup> groups =
                      new ArrayList<>(LineSpawnMetadata.parseGroups(resolved.line().metadata()));
                  Optional<SpawnGroup> target = LineSpawnMetadata.findGroup(groups, groupArg);
                  if (target.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.route.group.not-found", Map.of("group", groupArg)));
                    return;
                  }
                  String routeArg = ((String) ctx.get("route")).trim();
                  Optional<Route> routeOpt =
                      provider.routes().findByLineAndCode(resolved.line().id(), routeArg);
                  if (routeOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component("command.route.not-found", Map.of("route", routeArg)));
                    return;
                  }
                  Route route = routeOpt.get();
                  Optional<String> boundGroup = readSpawnGroup(route.metadata());
                  if (boundGroup.isEmpty()
                      || !boundGroup.get().equalsIgnoreCase(target.get().name())) {
                    sender.sendMessage(
                        locale.component(
                            "command.route.group.unassign.not-bound",
                            Map.of("group", target.get().name(), "route", route.code())));
                    return;
                  }
                  Map<String, Object> metadata = new java.util.HashMap<>(route.metadata());
                  metadata.remove("spawn_group");
                  metadata.remove("spawn_group_baseline_sec");
                  metadata.remove("spawn_group_baseline");
                  metadata.remove("spawn_group_weight");
                  Route updated =
                      new Route(
                          route.id(),
                          route.code(),
                          route.lineId(),
                          route.name(),
                          route.secondaryName(),
                          route.patternType(),
                          route.operationType(),
                          route.distanceMeters(),
                          route.runtimeSeconds(),
                          metadata,
                          route.createdAt(),
                          Instant.now());
                  provider.routes().save(updated);
                  plugin.refreshRouteDefinition(
                      provider, resolved.operator(), resolved.line(), updated);
                  sender.sendMessage(
                      locale.component(
                          "command.route.group.unassign.success",
                          Map.of(
                              "group", target.get().name(),
                              "route", route.code(),
                              "line", resolved.line().code())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("group")
            .literal("delete")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("group", StringParser.quotedStringParser(), groupValueSuggestions)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();
                  CompanyQueryService query = new CompanyQueryService(provider);

                  ResolvedLine resolved = resolveLine(ctx, provider, locale, query, true);
                  if (resolved == null) {
                    return;
                  }
                  String groupArg = normalizeSpawnGroup((String) ctx.get("group"));
                  if (groupArg == null) {
                    sender.sendMessage(locale.component("command.route.group.invalid"));
                    return;
                  }
                  List<SpawnGroup> groups =
                      new ArrayList<>(LineSpawnMetadata.parseGroups(resolved.line().metadata()));
                  Optional<SpawnGroup> target = LineSpawnMetadata.findGroup(groups, groupArg);
                  if (target.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.route.group.not-found", Map.of("group", groupArg)));
                    return;
                  }
                  List<SpawnGroup> remained =
                      new ArrayList<>(LineSpawnMetadata.removeGroup(groups, target.get().name()));
                  Line updatedLine = withSpawnGroups(resolved.line(), remained);

                  List<Route> routes = provider.routes().listByLine(resolved.line().id());
                  List<Route> updatedRoutes = new ArrayList<>();
                  for (Route route : routes) {
                    if (route == null) {
                      continue;
                    }
                    Optional<String> boundGroup = readSpawnGroup(route.metadata());
                    if (boundGroup.isEmpty()
                        || !boundGroup.get().equalsIgnoreCase(target.get().name())) {
                      continue;
                    }
                    Map<String, Object> metadata = new java.util.HashMap<>(route.metadata());
                    metadata.remove("spawn_group");
                    metadata.remove("spawn_group_baseline_sec");
                    metadata.remove("spawn_group_baseline");
                    metadata.remove("spawn_group_weight");
                    updatedRoutes.add(
                        new Route(
                            route.id(),
                            route.code(),
                            route.lineId(),
                            route.name(),
                            route.secondaryName(),
                            route.patternType(),
                            route.operationType(),
                            route.distanceMeters(),
                            route.runtimeSeconds(),
                            metadata,
                            route.createdAt(),
                            Instant.now()));
                  }

                  provider
                      .transactionManager()
                      .execute(
                          () -> {
                            provider.lines().save(updatedLine);
                            for (Route route : updatedRoutes) {
                              provider.routes().save(route);
                            }
                            return null;
                          });
                  for (Route route : updatedRoutes) {
                    plugin.refreshRouteDefinition(
                        provider, resolved.operator(), updatedLine, route);
                  }
                  sender.sendMessage(
                      locale.component(
                          "command.route.group.delete.success",
                          Map.of(
                              "group", target.get().name(),
                              "line", resolved.line().code(),
                              "routes", String.valueOf(updatedRoutes.size()))));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("validate")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .optional("route", StringParser.quotedStringParser(), routeSuggestions)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();
                  CompanyQueryService query = new CompanyQueryService(provider);

                  ResolvedLine resolved = resolveLine(ctx, provider, locale, query, false);
                  if (resolved == null) {
                    return;
                  }

                  List<Route> routes = new ArrayList<>();
                  Optional<String> routeArgOpt = ctx.optional("route").map(String.class::cast);
                  if (routeArgOpt.isPresent()) {
                    String routeCode = routeArgOpt.get().trim();
                    Optional<Route> routeOpt =
                        provider.routes().findByLineAndCode(resolved.line().id(), routeCode);
                    if (routeOpt.isEmpty()) {
                      sender.sendMessage(
                          locale.component("command.route.not-found", Map.of("route", routeCode)));
                      return;
                    }
                    routes.add(routeOpt.get());
                  } else {
                    routes.addAll(provider.routes().listByLine(resolved.line().id()));
                  }
                  if (routes.isEmpty()) {
                    sender.sendMessage(locale.component("command.route.list.empty"));
                    return;
                  }

                  List<RouteValidationEntry> entries = new ArrayList<>();
                  Set<String> issueRoutes = new LinkedHashSet<>();
                  boolean reachabilitySkipped = false;
                  List<Route> allLineRoutes = provider.routes().listByLine(resolved.line().id());
                  Map<UUID, List<RouteStop>> stopsByRoute = new HashMap<>();
                  for (Route lineRoute : allLineRoutes) {
                    if (lineRoute != null) {
                      stopsByRoute.put(
                          lineRoute.id(), provider.routeStops().listByRoute(lineRoute.id()));
                    }
                  }
                  for (Route route : routes) {
                    List<RouteStop> stops =
                        stopsByRoute.computeIfAbsent(
                            route.id(), ignored -> provider.routeStops().listByRoute(route.id()));
                    RouteValidationResult result = validateRouteStops(provider, stops, true);
                    List<RouteValidationIssue> spawnIssues =
                        new ArrayList<>(
                            validateRouteSpawnConfig(
                                resolved.line(), route, allLineRoutes, stopsByRoute));
                    validatePowerDirectives(stops, spawnIssues, true);
                    for (RouteCouplingDirectives.Issue issue :
                        RouteCouplingDirectives.validateTargets(
                            couplingRef(route, stops), couplingRefs(allLineRoutes, stopsByRoute))) {
                      spawnIssues.add(
                          new RouteValidationIssue(
                              "command.route.define." + issue.key(), issue.params()));
                    }
                    if (result.reachabilitySkipped()) {
                      reachabilitySkipped = true;
                    }
                    if (result.issues().isEmpty() && spawnIssues.isEmpty()) {
                      continue;
                    }
                    issueRoutes.add(route.code());
                    for (RouteValidationIssue issue : result.issues()) {
                      entries.add(new RouteValidationEntry(route.code(), issue));
                    }
                    for (RouteValidationIssue issue : spawnIssues) {
                      entries.add(new RouteValidationEntry(route.code(), issue));
                    }
                  }
                  callSourceIssues(resolved.line(), routes, issueRoutes, entries);
                  int routeIssueCount = issueRoutes.size();

                  sender.sendMessage(
                      locale.component(
                          "command.route.validate.header",
                          Map.of("count", String.valueOf(routes.size()))));
                  if (reachabilitySkipped) {
                    sender.sendMessage(locale.component("command.route.define.graph-missing"));
                  }
                  if (entries.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.route.validate.ok",
                            Map.of("count", String.valueOf(routes.size()))));
                    return;
                  }
                  sender.sendMessage(
                      locale.component(
                          "command.route.validate.summary",
                          Map.of(
                              "routes",
                              String.valueOf(routeIssueCount),
                              "issues",
                              String.valueOf(entries.size()))));
                  int limit = Math.min(entries.size(), VALIDATION_ISSUE_LIMIT);
                  for (int i = 0; i < limit; i++) {
                    RouteValidationEntry entry = entries.get(i);
                    Component error = locale.component(entry.issue().key(), entry.issue().params());
                    sender.sendMessage(
                        locale.component(
                            "command.route.validate.entry",
                            TagResolver.builder()
                                .resolver(Placeholder.unparsed("route", entry.routeCode()))
                                .resolver(Placeholder.component("error", error))
                                .build()));
                  }
                  if (entries.size() > limit) {
                    sender.sendMessage(
                        locale.component(
                            "command.route.validate.more",
                            Map.of("count", String.valueOf(entries.size() - limit))));
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("set")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("route", StringParser.quotedStringParser(), routePatternArgSuggestions)
            .flag(nameFlag)
            .flag(secondaryFlag)
            .flag(patternFlag)
            .flag(operationFlag)
            .flag(runtimeFlag)
            .flag(distanceFlag)
            .flag(spawnFlag)
            .flag(spawnClearFlag)
            .flag(consistPlanFlag)
            .flag(consistPlanClearFlag)
            .flag(timetableCreateRouteFlag)
            .flag(timetableCreateRouteClearFlag)
            .flag(timetableReturnRouteFlag)
            .flag(timetableReturnRouteClearFlag)
            .flag(trainingFlag)
            .flag(spawnEnabledFlag)
            .flag(dispatchByOperationFlag)
            .flag(spawnWeightFlag)
            .flag(spawnGroupFlag)
            .flag(spawnGroupClearFlag)
            .flag(spawnGroupBaselineFlag)
            .flag(spawnGroupBaselineClearFlag)
            .flag(viaFlag)
            .flag(viaClearFlag)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();
                  CompanyQueryService query = new CompanyQueryService(provider);

                  String routeArg = ((String) ctx.get("route")).trim();
                  ResolvedLine resolvedLine = resolveLine(ctx, provider, locale, query, true);
                  if (resolvedLine == null) {
                    return;
                  }

                  var flags = ctx.flags();
                  boolean any =
                      flags.hasFlag(nameFlag)
                          || flags.hasFlag(secondaryFlag)
                          || flags.hasFlag(patternFlag)
                          || flags.hasFlag(operationFlag)
                          || flags.hasFlag(runtimeFlag)
                          || flags.hasFlag(distanceFlag)
                          || flags.hasFlag(spawnFlag)
                          || flags.hasFlag(spawnClearFlag)
                          || flags.hasFlag(consistPlanFlag)
                          || flags.hasFlag(consistPlanClearFlag)
                          || flags.hasFlag(timetableCreateRouteFlag)
                          || flags.hasFlag(timetableCreateRouteClearFlag)
                          || flags.hasFlag(timetableReturnRouteFlag)
                          || flags.hasFlag(timetableReturnRouteClearFlag)
                          || flags.hasFlag(trainingFlag)
                          || flags.hasFlag(spawnEnabledFlag)
                          || flags.hasFlag(dispatchByOperationFlag)
                          || flags.hasFlag(spawnWeightFlag)
                          || flags.hasFlag(spawnGroupFlag)
                          || flags.hasFlag(spawnGroupClearFlag)
                          || flags.hasFlag(spawnGroupBaselineFlag)
                          || flags.hasFlag(spawnGroupBaselineClearFlag)
                          || flags.hasFlag(viaFlag)
                          || flags.hasFlag(viaClearFlag);
                  if (!any) {
                    sender.sendMessage(locale.component("command.route.set.noop"));
                    return;
                  }

                  // 批量操作先校验一次，非法开关不能写入任何一条交路。
                  Optional<Boolean> training =
                      parseBooleanToken(flags.getValue(trainingFlag, null));
                  if (flags.hasFlag(trainingFlag) && training.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.common.invalid-boolean",
                            Map.of("value", String.valueOf(flags.getValue(trainingFlag, null)))));
                    return;
                  }

                  // 交路写成通配（* 代表任意个字符，? 代表一个字符）时批量设置本线路匹配的各条交路（出库、运营、回送都算），
                  // 只许改出车相关、各条交路取同一个值才有意义的项。代码本身就带 * 或 ? 的交路按单条处理。
                  boolean wildcard =
                      isRoutePattern(routeArg)
                          && query.findRoute(resolvedLine.line().id(), routeArg).isEmpty();
                  List<Route> targets;
                  if (wildcard) {
                    List<String> perRoute = new ArrayList<>();
                    if (flags.hasFlag(nameFlag)) {
                      perRoute.add("--name");
                    }
                    if (flags.hasFlag(secondaryFlag)) {
                      perRoute.add("--secondary");
                    }
                    if (flags.hasFlag(patternFlag)) {
                      perRoute.add("--pattern");
                    }
                    if (flags.hasFlag(operationFlag)) {
                      perRoute.add("--operation");
                    }
                    if (flags.hasFlag(runtimeFlag)) {
                      perRoute.add("--runtime");
                    }
                    if (flags.hasFlag(distanceFlag)) {
                      perRoute.add("--distance");
                    }
                    if (flags.hasFlag(viaFlag) || flags.hasFlag(viaClearFlag)) {
                      perRoute.add("--via");
                    }
                    if (flags.hasFlag(timetableCreateRouteFlag)
                        || flags.hasFlag(timetableCreateRouteClearFlag)
                        || flags.hasFlag(timetableReturnRouteFlag)
                        || flags.hasFlag(timetableReturnRouteClearFlag)) {
                      perRoute.add("--timetable-*-route");
                    }
                    if (flags.hasFlag(spawnGroupBaselineFlag)
                        || flags.hasFlag(spawnGroupBaselineClearFlag)) {
                      perRoute.add("--spawn-group-baseline");
                    }
                    if (!perRoute.isEmpty()) {
                      sender.sendMessage(
                          locale.component(
                              "command.route.set.wildcard-flags",
                              Map.of("flags", String.join(" ", perRoute))));
                      return;
                    }
                    targets =
                        matchingRoutes(
                            provider.routes().listByLine(resolvedLine.line().id()), routeArg);
                  } else {
                    targets = query.findRoute(resolvedLine.line().id(), routeArg).stream().toList();
                  }
                  if (targets.isEmpty()) {
                    sender.sendMessage(
                        locale.component("command.route.not-found", Map.of("route", routeArg)));
                    return;
                  }
                  // 运营运行图不能按运营交路调度：通配批量打开时先剔除，否则写到第一条运营运行图就中途停下。
                  List<String> skippedOperation = List.of();
                  if (wildcard
                      && flags.hasFlag(dispatchByOperationFlag)
                      && parseBooleanToken(flags.getValue(dispatchByOperationFlag, null))
                          .orElse(false)) {
                    List<Route> legs = dispatchByOperationTargets(targets);
                    if (legs.isEmpty()) {
                      sender.sendMessage(
                          locale.component("command.route.set.dispatch-by-operation-type"));
                      return;
                    }
                    skippedOperation =
                        targets.stream()
                            .filter(route -> !legs.contains(route))
                            .map(Route::code)
                            .toList();
                    targets = legs;
                  }
                  // 编组方案与运行图无关：先查一次，方案不存在时在写任何一条之前就失败。
                  Optional<ConsistPlan> consistPlan = Optional.empty();
                  if (flags.hasFlag(consistPlanFlag)) {
                    String rawPlanName = flags.getValue(consistPlanFlag, "");
                    String planName = rawPlanName == null ? "" : rawPlanName.trim();
                    consistPlan =
                        provider
                            .consistPlans()
                            .findByOperatorAndName(resolvedLine.operator().id(), planName);
                    if (consistPlan.isEmpty()) {
                      sender.sendMessage(
                          locale.component(
                              "command.route.consist-plan.not-found",
                              Map.of(
                                  "operator", resolvedLine.operator().code(), "name", planName)));
                      return;
                    }
                  }
                  Optional<ConsistPlan> plan = consistPlan;

                  java.util.function.Predicate<ResolvedRoute> apply =
                      resolved -> {
                        Route route = resolved.route();

                        String name = flags.getValue(nameFlag, route.name());
                        if (name != null) {
                          name = name.trim();
                        }
                        if (name == null || name.isBlank()) {
                          name = route.name();
                        }
                        String secondary =
                            flags.getValue(secondaryFlag, route.secondaryName().orElse(null));
                        if (secondary != null) {
                          secondary = secondary.trim();
                        }

                        String patternRaw = flags.getValue(patternFlag, route.patternType().name());
                        Optional<RoutePatternType> patternOpt =
                            RoutePatternType.fromToken(patternRaw);
                        if (patternOpt.isEmpty()) {
                          sender.sendMessage(
                              locale.component(
                                  "command.route.enum-invalid",
                                  Map.of("field", "pattern", "value", String.valueOf(patternRaw))));
                          return false;
                        }
                        String operationRaw =
                            flags.getValue(operationFlag, route.operationType().name());
                        Optional<RouteOperationType> operationOpt =
                            RouteOperationType.fromToken(operationRaw);
                        if (operationOpt.isEmpty()) {
                          sender.sendMessage(
                              locale.component(
                                  "command.route.enum-invalid",
                                  Map.of(
                                      "field",
                                      "operation",
                                      "value",
                                      String.valueOf(operationRaw))));
                          return false;
                        }
                        Integer runtime =
                            flags.getValue(runtimeFlag, route.runtimeSeconds().orElse(null));
                        Integer distance =
                            flags.getValue(distanceFlag, route.distanceMeters().orElse(null));
                        Map<String, Object> metadata = new java.util.HashMap<>(route.metadata());
                        training.ifPresent(
                            enabled -> metadata.put(TrainingConfig.TRAINING_KEY, enabled));
                        if (flags.hasFlag(spawnClearFlag)) {
                          metadata.remove(DepotSpawnPattern.ROUTE_METADATA_KEY);
                        }
                        if (flags.hasFlag(spawnFlag)) {
                          String spawnPattern =
                              normalizeSpawnPattern(flags.getValue(spawnFlag, null));
                          if (spawnPattern == null) {
                            metadata.remove(DepotSpawnPattern.ROUTE_METADATA_KEY);
                          } else {
                            metadata.put(DepotSpawnPattern.ROUTE_METADATA_KEY, spawnPattern);
                          }
                        }
                        if (flags.hasFlag(consistPlanClearFlag)) {
                          metadata.remove(ConsistPlanService.ROUTE_METADATA_KEY);
                        }
                        if (plan.isPresent()) {
                          metadata.put(ConsistPlanService.ROUTE_METADATA_KEY, plan.get().name());
                        }
                        if (flags.hasFlag(spawnEnabledFlag)) {
                          Optional<Boolean> enabled =
                              parseBooleanToken(flags.getValue(spawnEnabledFlag, null));
                          if (enabled.isPresent()) {
                            metadata.put("spawn_enabled", enabled.get());
                          } else {
                            sender.sendMessage(
                                locale.component(
                                    "command.common.invalid-boolean",
                                    Map.of(
                                        "value",
                                        String.valueOf(flags.getValue(spawnEnabledFlag, null)))));
                            return false;
                          }
                        }
                        if (flags.hasFlag(dispatchByOperationFlag)) {
                          Optional<Boolean> enabled =
                              parseBooleanToken(flags.getValue(dispatchByOperationFlag, null));
                          if (enabled.isEmpty()) {
                            sender.sendMessage(
                                locale.component(
                                    "command.common.invalid-boolean",
                                    Map.of(
                                        "value",
                                        String.valueOf(
                                            flags.getValue(dispatchByOperationFlag, null)))));
                            return false;
                          }
                          if (enabled.get()) {
                            metadata.put(RouteDispatchMetadata.KEY, true);
                          } else {
                            metadata.remove(RouteDispatchMetadata.KEY);
                          }
                        }
                        if (RouteDispatchMetadata.read(metadata)
                            && !RouteDispatchMetadata.supports(operationOpt.get())) {
                          sender.sendMessage(
                              locale.component("command.route.set.dispatch-by-operation-type"));
                          return false;
                        }
                        if (flags.hasFlag(spawnWeightFlag)) {
                          Integer weight = flags.getValue(spawnWeightFlag, null);
                          if (weight == null || weight <= 0) {
                            metadata.remove("spawn_weight");
                          } else {
                            metadata.put("spawn_weight", weight);
                          }
                        }
                        if (flags.hasFlag(viaClearFlag)) {
                          metadata.remove(RouteViaMetadata.KEY);
                        }
                        if (flags.hasFlag(viaFlag)) {
                          List<String> via =
                              RouteViaMetadata.parse(flags.getValue(viaFlag, null)).stream()
                                  .map(code -> code.toUpperCase(Locale.ROOT))
                                  .toList();
                          List<String> stopping = stoppingStationCodes(provider, route);
                          List<String> unknown =
                              via.stream().filter(code -> !stopping.contains(code)).toList();
                          if (!unknown.isEmpty()) {
                            sender.sendMessage(
                                locale.component(
                                    "command.route.via.not-on-route",
                                    Map.of(
                                        "codes",
                                        String.join("、", unknown),
                                        "stations",
                                        stopping.isEmpty() ? "-" : String.join("、", stopping))));
                            return false;
                          }
                          if (via.isEmpty()) {
                            metadata.remove(RouteViaMetadata.KEY);
                          } else {
                            metadata.put(RouteViaMetadata.KEY, via);
                          }
                        }
                        if (flags.hasFlag(timetableCreateRouteClearFlag)) {
                          metadata.remove(TimetableRouteMetadata.KEY_CREATE_ROUTE);
                        }
                        if (flags.hasFlag(timetableReturnRouteClearFlag)) {
                          metadata.remove(TimetableRouteMetadata.KEY_RETURN_ROUTE);
                        }
                        if (flags.hasFlag(timetableCreateRouteFlag)
                            && !putTimetableRouteRef(
                                sender,
                                locale,
                                metadata,
                                TimetableRouteMetadata.KEY_CREATE_ROUTE,
                                flags.getValue(timetableCreateRouteFlag, null))) {
                          return false;
                        }
                        if (flags.hasFlag(timetableReturnRouteFlag)
                            && !putTimetableRouteRef(
                                sender,
                                locale,
                                metadata,
                                TimetableRouteMetadata.KEY_RETURN_ROUTE,
                                flags.getValue(timetableReturnRouteFlag, null))) {
                          return false;
                        }
                        List<SpawnGroup> lineGroups =
                            new ArrayList<>(
                                LineSpawnMetadata.parseGroups(resolved.line().metadata()));
                        String targetGroup = readSpawnGroup(route.metadata()).orElse(null);
                        if (flags.hasFlag(spawnGroupClearFlag)) {
                          targetGroup = null;
                        }
                        if (flags.hasFlag(spawnGroupFlag)) {
                          String group = normalizeSpawnGroup(flags.getValue(spawnGroupFlag, null));
                          if (group == null) {
                            targetGroup = null;
                          } else {
                            Optional<SpawnGroup> configured =
                                LineSpawnMetadata.findGroup(lineGroups, group);
                            if (configured.isEmpty()) {
                              sender.sendMessage(
                                  locale.component(
                                      "command.route.group.not-found", Map.of("group", group)));
                              return false;
                            }
                            targetGroup = configured.get().name();
                          }
                        }
                        if (targetGroup == null || targetGroup.isBlank()) {
                          metadata.remove("spawn_group");
                        } else {
                          metadata.put("spawn_group", targetGroup);
                        }

                        Optional<Line> updatedLineOpt = Optional.empty();
                        boolean baselineMutated =
                            flags.hasFlag(spawnGroupBaselineFlag)
                                || flags.hasFlag(spawnGroupBaselineClearFlag);
                        if (baselineMutated) {
                          if (targetGroup == null || targetGroup.isBlank()) {
                            sender.sendMessage(
                                locale.component("command.route.group.baseline-requires-group"));
                            return false;
                          }
                          Optional<SpawnGroup> configured =
                              LineSpawnMetadata.findGroup(lineGroups, targetGroup);
                          if (configured.isEmpty()) {
                            sender.sendMessage(
                                locale.component(
                                    "command.route.group.not-found", Map.of("group", targetGroup)));
                            return false;
                          }
                          Optional<Integer> baselineSeconds = configured.get().baselineSeconds();
                          if (flags.hasFlag(spawnGroupBaselineClearFlag)) {
                            baselineSeconds = Optional.empty();
                          }
                          if (flags.hasFlag(spawnGroupBaselineFlag)) {
                            Integer seconds = flags.getValue(spawnGroupBaselineFlag, null);
                            if (seconds == null || seconds <= 0) {
                              baselineSeconds = Optional.empty();
                            } else {
                              baselineSeconds = Optional.of(seconds);
                            }
                          }
                          lineGroups =
                              new ArrayList<>(
                                  LineSpawnMetadata.upsertGroup(
                                      lineGroups,
                                      new SpawnGroup(
                                          configured.get().name(),
                                          baselineSeconds,
                                          configured.get().maxOperationTrips())));
                          updatedLineOpt =
                              Optional.of(withSpawnGroups(resolved.line(), lineGroups));
                          // 迁移到 line-level baseline 后，route metadata 中不再保留该字段。
                          metadata.remove("spawn_group_baseline_sec");
                          metadata.remove("spawn_group_baseline");
                          metadata.remove("spawn_group_weight");
                        }

                        Route updated =
                            new Route(
                                route.id(),
                                route.code(),
                                route.lineId(),
                                name,
                                Optional.ofNullable(secondary),
                                patternOpt.get(),
                                operationOpt.get(),
                                Optional.ofNullable(distance),
                                Optional.ofNullable(runtime),
                                metadata,
                                route.createdAt(),
                                Instant.now());
                        if (updatedLineOpt.isPresent()) {
                          Line updatedLine = updatedLineOpt.get();
                          provider
                              .transactionManager()
                              .execute(
                                  () -> {
                                    provider.lines().save(updatedLine);
                                    provider.routes().save(updated);
                                    return null;
                                  });
                          plugin.refreshRouteDefinition(
                              provider, resolved.operator(), updatedLine, updated);
                        } else {
                          provider.routes().save(updated);
                          plugin.refreshRouteDefinition(
                              provider, resolved.operator(), resolved.line(), updated);
                        }
                        return true;
                      };
                  List<String> done = new ArrayList<>();
                  for (Route target : targets) {
                    boolean ok =
                        apply.test(
                            new ResolvedRoute(
                                resolvedLine.company(),
                                resolvedLine.operator(),
                                resolvedLine.line(),
                                target));
                    if (!ok) {
                      if (!done.isEmpty()) {
                        sender.sendMessage(
                            locale.component(
                                "command.route.set.batch-partial",
                                Map.of("codes", String.join("、", done))));
                      }
                      return;
                    }
                    // 出库、回送运行图也在通配范围内：批量结果里标出来，误改了回库能一眼看到。
                    done.add(
                        target.operationType() == RouteOperationType.OPERATION
                            ? target.code()
                            : locale
                                .text(
                                    "command.route.set.batch-type."
                                        + target.operationType().name().toLowerCase(Locale.ROOT))
                                .replace("<code>", target.code()));
                  }
                  if (wildcard) {
                    sender.sendMessage(
                        locale.component(
                            "command.route.set.batch-success",
                            Map.of(
                                "count", String.valueOf(done.size()),
                                "codes", String.join("、", done))));
                    if (!skippedOperation.isEmpty()) {
                      sender.sendMessage(
                          locale.component(
                              "command.route.set.batch-skipped-operation",
                              Map.of("codes", String.join("、", skippedOperation))));
                    }
                    return;
                  }
                  sender.sendMessage(
                      locale.component("command.route.set.success", Map.of("code", done.get(0))));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("delete")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("route", StringParser.quotedStringParser(), routeSuggestions)
            .flag(confirmFlag)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  if (!ctx.flags().isPresent(confirmFlag)) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.common.confirm-required"));
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();
                  CompanyQueryService query = new CompanyQueryService(provider);

                  ResolvedRoute resolved = resolveRoute(ctx, provider, locale, query, true);
                  if (resolved == null) {
                    return;
                  }
                  Route route = resolved.route();

                  provider
                      .transactionManager()
                      .execute(
                          () -> {
                            provider.routeStops().deleteAll(route.id());
                            provider.routes().delete(route.id());
                            return null;
                          });
                  plugin.removeRouteDefinition(resolved.operator(), resolved.line(), route);
                  sender.sendMessage(
                      locale.component(
                          "command.route.delete.success", Map.of("code", route.code())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("define")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("route", StringParser.quotedStringParser(), routeSuggestions)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();
                  CompanyQueryService query = new CompanyQueryService(provider);

                  ResolvedRoute resolved = resolveRoute(ctx, provider, locale, query, true);
                  if (resolved == null) {
                    return;
                  }
                  Route route = resolved.route();

                  var parsed =
                      readValidatedBook(
                          locale, sender, provider, resolved.operator().id(), route.id());
                  if (parsed.isEmpty()) {
                    return;
                  }
                  List<RouteStop> stops = parsed.get();
                  provider
                      .transactionManager()
                      .execute(
                          () -> {
                            // 采用“整表替换”写入：先清空再按 sequence 顺序写入，保证停靠表一致性。
                            provider.routeStops().deleteAll(route.id());
                            for (RouteStop stop : stops) {
                              provider.routeStops().save(stop);
                            }
                            return null;
                          });
                  plugin.refreshRouteDefinition(
                      provider, resolved.operator(), resolved.line(), route);
                  sender.sendMessage(
                      locale.component(
                          "command.route.define.success",
                          Map.of("code", route.code(), "count", String.valueOf(stops.size()))));

                  // 若玩家手持的是该 route 的编辑书/成书，则在 define 后将其归档为“成书”，便于存档与回溯。
                  archiveBookIfHolding(locale, sender, provider, resolved, stops);
                  // define 后回显解析结果，便于玩家检查 PASS/TERM/dwell/nodeId 等是否符合预期。
                  sendStopDebug(
                      locale,
                      sender,
                      provider,
                      resolved.operator().id(),
                      stops,
                      stopDebugCommand(resolved));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("debug")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("route", StringParser.quotedStringParser(), routeSuggestions)
            .optional("page", IntegerParser.integerParser())
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();

                  ResolvedRoute resolved =
                      resolveRoute(ctx, provider, locale, new CompanyQueryService(provider), false);
                  if (resolved == null) {
                    return;
                  }
                  List<RouteStop> stops = provider.routeStops().listByRoute(resolved.route().id());
                  if (stops.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.route.debug.empty", Map.of("route", resolved.route().code())));
                    return;
                  }
                  int page = ctx.optional("page").map(Integer.class::cast).orElse(1);
                  StopDebugSession session = new StopDebugSession(resolved.operator().id(), stops);
                  List<DebugStopEntry> entries = buildDebugEntries(locale, provider, session);
                  sendStopDebugPage(
                      locale,
                      sender,
                      provider,
                      resolved.operator().id(),
                      entries,
                      page,
                      stopDebugCommand(resolved));
                }));

    // /fta route path <company> <operator> <line> <route> - 显示扩展后的实际路径（包含图最短路填充的中间节点）
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("route")
            .literal("path")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("route", StringParser.quotedStringParser(), routeSuggestions)
            .handler(
                ctx -> {
                  Player sender = (Player) ctx.sender();
                  Optional<StorageProvider> providerOpt = readyProvider(sender);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  LocaleManager locale = plugin.getLocaleManager();

                  ResolvedRoute resolved =
                      resolveRoute(ctx, provider, locale, new CompanyQueryService(provider), false);
                  if (resolved == null) {
                    return;
                  }

                  // 尝试获取 RouteDefinition
                  if (!plugin.isRouteDefinitionCacheReady()) {
                    sender.sendMessage(locale.component("command.route.path.cache-unavailable"));
                    return;
                  }
                  var definitionOpt =
                      plugin.findRouteDefinitionByCodes(
                          resolved.operator().code(),
                          resolved.line().code(),
                          resolved.route().code());
                  if (definitionOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.route.path.no-definition",
                            Map.of("route", resolved.route().code())));
                    return;
                  }
                  var definition = definitionOpt.get();

                  // 获取 RailGraph
                  if (plugin.getRailGraphService() == null
                      || plugin.getRailGraphService().snapshotCount() <= 0) {
                    sender.sendMessage(locale.component("command.route.path.no-graph"));
                    return;
                  }

                  // 计算扩展路径
                  sendExpandedPath(locale, sender, definition);
                }));
  }

  /** 获取已就绪的 StorageProvider；未就绪时向用户输出统一错误文案。 */
  private Optional<StorageProvider> readyProvider(CommandSender sender) {
    return CommandStorageProviders.readyProvider(sender, plugin);
  }

  /** 仅在 StorageManager ready 的情况下返回 provider，避免命令线程触发初始化或抛异常。 */
  private Optional<StorageProvider> providerIfReady() {
    return CommandStorageProviders.providerIfReady(plugin);
  }

  /** 判断 sender 是否具备读取指定公司的权限（公司成员或管理员）。 */
  private boolean canReadCompany(CommandSender sender, StorageProvider provider, UUID companyId) {
    return CompanyAccessChecker.canReadCompany(sender, provider, companyId);
  }

  /** 判断 sender 是否具备管理指定公司的权限（Owner/Manager 或管理员）。 */
  private boolean canManageCompany(CommandSender sender, StorageProvider provider, UUID companyId) {
    return CompanyAccessChecker.canManageCompany(sender, provider, companyId);
  }

  /**
   * 判断 sender 是否可读取公司，但不创建身份。
   *
   * <p>用于 Tab 补全阶段：若身份尚未建立则返回 false，避免补全触发写操作。
   */
  private boolean canReadCompanyNoCreateIdentity(
      CommandSender sender, StorageProvider provider, UUID companyId) {
    return CompanyAccessChecker.canReadCompanyNoCreateIdentity(sender, provider, companyId);
  }

  private SuggestionProvider<CommandSender> placeholderSuggestion(String placeholder) {
    return SuggestionProvider.suggestingStrings(placeholder);
  }

  /**
   * pattern flag value 补全：同时给出占位符与常用别名（支持前缀过滤）。
   *
   * <p>这里不直接输出枚举全量值，而是输出“玩家常用服务等级”列表，降低记忆成本。
   */
  private static SuggestionProvider<CommandSender> routePatternSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = input.lastRemainingToken().trim().toUpperCase(Locale.ROOT);
          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank()) {
            suggestions.add("<pattern>");
          }
          for (String value : ROUTE_PATTERN_ALIASES) {
            if (prefix.isBlank() || value.startsWith(prefix)) {
              suggestions.add(value);
            }
          }
          return suggestions;
        });
  }

  /** operation flag value 补全：提供占位符与常用别名（支持前缀过滤）。 */
  private static SuggestionProvider<CommandSender> routeOperationSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = input.lastRemainingToken().trim().toUpperCase(Locale.ROOT);
          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank()) {
            suggestions.add("<operation>");
          }
          for (String value : ROUTE_OPERATION_ALIASES) {
            if (prefix.isBlank() || value.startsWith(prefix)) {
              suggestions.add(value);
            }
          }
          return suggestions;
        });
  }

  /**
   * company 参数补全：按权限过滤可见范围，避免泄露其他公司的 code。
   *
   * <p>空输入时会附带一个占位符，提示用户参数形态。
   */
  private SuggestionProvider<CommandSender> companySuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = normalizePrefix(input);
          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank()) {
            suggestions.add("<company>");
          }
          listCompanyCodes(ctx.sender(), prefix).stream()
              .map(CommandSuggestionProviders.quoteSuggestions(input))
              .forEach(suggestions::add);
          return suggestions;
        });
  }

  private SuggestionProvider<CommandSender> operatorSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = normalizePrefix(input);
          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank()) {
            suggestions.add("<operator>");
          }
          Optional<StorageProvider> providerOpt = providerIfReady();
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
          if (!canReadCompanyNoCreateIdentity(ctx.sender(), provider, company.id())) {
            return suggestions;
          }
          // 候选数量限制，避免大型数据导致补全阻塞与刷屏。
          provider.operators().listByCompany(company.id()).stream()
              .map(Operator::code)
              .filter(Objects::nonNull)
              .map(String::trim)
              .filter(code -> !code.isBlank())
              .filter(code -> code.toLowerCase(Locale.ROOT).startsWith(prefix))
              .distinct()
              .limit(SUGGESTION_LIMIT)
              .map(CommandSuggestionProviders.quoteSuggestions(input))
              .forEach(suggestions::add);
          return suggestions;
        });
  }

  /**
   * line 参数补全：依赖 company/operator 参数，并按权限过滤。
   *
   * <p>返回的 code 需满足前缀匹配，且数量限制在 {@link #SUGGESTION_LIMIT} 以内。
   */
  private SuggestionProvider<CommandSender> lineSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = normalizePrefix(input);
          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank()) {
            suggestions.add("<line>");
          }
          Optional<StorageProvider> providerOpt = providerIfReady();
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
          if (!canReadCompanyNoCreateIdentity(ctx.sender(), provider, company.id())) {
            return suggestions;
          }
          Optional<Operator> operatorOpt = query.findOperator(company.id(), operatorArg);
          if (operatorOpt.isEmpty()) {
            return suggestions;
          }
          provider.lines().listByOperator(operatorOpt.get().id()).stream()
              .map(Line::code)
              .filter(Objects::nonNull)
              .map(String::trim)
              .filter(code -> !code.isBlank())
              .filter(code -> code.toLowerCase(Locale.ROOT).startsWith(prefix))
              .distinct()
              .limit(SUGGESTION_LIMIT)
              .map(CommandSuggestionProviders.quoteSuggestions(input))
              .forEach(suggestions::add);
          return suggestions;
        });
  }

  /**
   * route 参数补全：依赖 company/operator/line 参数，并按权限过滤。
   *
   * <p>返回 code 列表并限制数量，避免大型数据导致补全阻塞。
   */
  private SuggestionProvider<CommandSender> routeSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = normalizePrefix(input);
          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank()) {
            suggestions.add("<route>");
          }
          lineRouteCodes(ctx).stream()
              .filter(code -> code.toLowerCase(Locale.ROOT).startsWith(prefix))
              .limit(SUGGESTION_LIMIT)
              .map(CommandSuggestionProviders.quoteSuggestions(input))
              .forEach(suggestions::add);
          return suggestions;
        });
  }

  /** 可写通配的交路参数补全：除交路代码外，给出 {@code *} 与匹配两条以上交路的前缀通配。 */
  private SuggestionProvider<CommandSender> routePatternArgSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) ->
            routePatternSuggestions(
                lineRouteCodes(ctx), input == null ? "" : input.lastRemainingToken()));
  }

  /**
   * 交路参数的补全项：空输入时先给 {@code <route>} 与 {@code "*"}；再给按分隔符（{@code -}、{@code _}）截出、匹配两条以上交路的前缀通配，
   * 以及输入本身加 {@code *}（匹配两条以上时）；最后是交路代码。只列以输入开头的项，不分大小写。
   *
   * <p>通配候选一律带双引号：客户端按 Brigadier 规则解析，{@code * ?} 不加引号会让整条命令标红；交路代码只在需要时或玩家已起了引号时加。
   *
   * @param token 当前参数已输入的文字（可能以引号开头）
   */
  static List<String> routePatternSuggestions(List<String> codes, String token) {
    boolean quoted = CommandUx.startsQuoted(token);
    String lower = CommandUx.suggestionPrefix(token);
    java.util.LinkedHashSet<String> suggestions = new java.util.LinkedHashSet<>();
    if (lower.isEmpty() && !quoted) {
      suggestions.add("<route>");
    }
    if (isRoutePattern(lower)) {
      return List.copyOf(suggestions);
    }
    if (lower.isEmpty() && codes.size() > 1) {
      suggestions.add(CommandUx.quoteCommandArgument("*"));
    }
    Map<String, Integer> families = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    for (String code : codes) {
      for (int k = 0; k < code.length(); k++) {
        char c = code.charAt(k);
        if ((c == '-' || c == '_') && k > 0) {
          families.merge(code.substring(0, k + 1) + "*", 1, Integer::sum);
        }
      }
    }
    if (!lower.isEmpty()) {
      List<String> matched =
          codes.stream().filter(code -> code.toLowerCase(Locale.ROOT).startsWith(lower)).toList();
      // 用交路代码原本的大小写拼出前缀，客户端按输入筛补全项时才对得上；转小写会改变长度的字符（如 İ）退回用输入本身。
      String typed = matched.isEmpty() ? "" : originalPrefix(matched.get(0), lower) + "*";
      if (matched.size() > 1 && !families.containsKey(typed)) {
        suggestions.add(CommandUx.quoteCommandArgument(typed));
      }
    }
    families.forEach(
        (family, count) -> {
          if (count > 1 && family.toLowerCase(Locale.ROOT).startsWith(lower)) {
            suggestions.add(CommandUx.quoteCommandArgument(family));
          }
        });
    codes.stream()
        .filter(code -> code.toLowerCase(Locale.ROOT).startsWith(lower))
        .map(code -> CommandUx.suggestion(code, quoted))
        .forEach(suggestions::add);
    return suggestions.stream().limit(SUGGESTION_LIMIT).toList();
  }

  /** 代码开头与小写输入对应的那一段（保留原大小写）；转小写改变了长度时取输入本身。 */
  private static String originalPrefix(String code, String lower) {
    if (lower.length() <= code.length()
        && code.substring(0, lower.length()).toLowerCase(Locale.ROOT).equals(lower)) {
      return code.substring(0, lower.length());
    }
    return lower;
  }

  /** 补全上下文里公司、运营商、线路都已写出且可读时，这条线路的交路代码；否则为空列表。 */
  private List<String> lineRouteCodes(org.incendo.cloud.context.CommandContext<CommandSender> ctx) {
    Optional<StorageProvider> providerOpt = providerIfReady();
    if (providerOpt.isEmpty()) {
      return List.of();
    }
    Optional<String> companyArgOpt = ctx.optional("company").map(String.class::cast);
    Optional<String> operatorArgOpt = ctx.optional("operator").map(String.class::cast);
    Optional<String> lineArgOpt = ctx.optional("line").map(String.class::cast);
    if (companyArgOpt.isEmpty() || operatorArgOpt.isEmpty() || lineArgOpt.isEmpty()) {
      return List.of();
    }
    String companyArg = companyArgOpt.get().trim();
    String operatorArg = operatorArgOpt.get().trim();
    String lineArg = lineArgOpt.get().trim();
    if (companyArg.isBlank() || operatorArg.isBlank() || lineArg.isBlank()) {
      return List.of();
    }
    StorageProvider provider = providerOpt.get();
    CompanyQueryService query = new CompanyQueryService(provider);
    Optional<Company> companyOpt = query.findCompany(companyArg);
    if (companyOpt.isEmpty()) {
      return List.of();
    }
    Company company = companyOpt.get();
    if (!canReadCompanyNoCreateIdentity(ctx.sender(), provider, company.id())) {
      return List.of();
    }
    Optional<Operator> operatorOpt = query.findOperator(company.id(), operatorArg);
    if (operatorOpt.isEmpty()) {
      return List.of();
    }
    Optional<Line> lineOpt = query.findLine(operatorOpt.get().id(), lineArg);
    if (lineOpt.isEmpty()) {
      return List.of();
    }
    return provider.routes().listByLine(lineOpt.get().id()).stream()
        .map(Route::code)
        .filter(Objects::nonNull)
        .map(String::trim)
        .filter(code -> !code.isBlank())
        .distinct()
        .sorted(String.CASE_INSENSITIVE_ORDER)
        .toList();
  }

  /**
   * spawn-group 参数补全：仅返回线路上已显式创建的交路组。
   *
   * <p>该补全遵循显式创建原则，不会根据 route metadata 自动推导/隐式创建组名。
   */
  private SuggestionProvider<CommandSender> spawnGroupSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String matchPrefix = normalizePrefix(input);
          List<String> suggestions = new ArrayList<>();
          if (matchPrefix.isBlank()) {
            suggestions.add("<group>");
          }
          Optional<StorageProvider> providerOpt = providerIfReady();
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
          if (!canReadCompanyNoCreateIdentity(ctx.sender(), provider, company.id())) {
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
          LineSpawnMetadata.parseGroups(lineOpt.get().metadata()).stream()
              .map(SpawnGroup::name)
              .filter(Objects::nonNull)
              .map(String::trim)
              .filter(name -> !name.isBlank())
              .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(matchPrefix))
              .map(CommandSuggestionProviders.quoteSuggestions(input))
              .distinct()
              .limit(SUGGESTION_LIMIT)
              .forEach(suggestions::add);
          return suggestions;
        });
  }

  /** {@code --consist-plan} 的补全：运营商下已保存的编组方案名。 */
  private SuggestionProvider<CommandSender> consistPlanSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String matchPrefix = normalizePrefix(input);
          List<String> suggestions = new ArrayList<>();
          if (matchPrefix.isBlank()) {
            suggestions.add("<plan>");
          }
          Optional<StorageProvider> providerOpt = providerIfReady();
          Optional<String> companyArg = ctx.optional("company").map(String.class::cast);
          Optional<String> operatorArg = ctx.optional("operator").map(String.class::cast);
          if (providerOpt.isEmpty() || companyArg.isEmpty() || operatorArg.isEmpty()) {
            return suggestions;
          }
          StorageProvider provider = providerOpt.get();
          CompanyQueryService query = new CompanyQueryService(provider);
          query
              .findCompany(companyArg.get().trim())
              .filter(
                  company -> canReadCompanyNoCreateIdentity(ctx.sender(), provider, company.id()))
              .flatMap(company -> query.findOperator(company.id(), operatorArg.get().trim()))
              .ifPresent(
                  operator ->
                      provider.consistPlans().listByOperator(operator.id()).stream()
                          .map(ConsistPlan::name)
                          .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(matchPrefix))
                          .map(CommandSuggestionProviders.quoteSuggestions(input))
                          .limit(SUGGESTION_LIMIT)
                          .forEach(suggestions::add));
          return suggestions;
        });
  }

  /**
   * {@code --via} 的补全：本运行图停车的站码，逗号分隔、已写下的站不再提示。
   *
   * <p>客户端不认不带引号的逗号，多个站时候选一律带双引号（{@link CommaListInput}）：给收好引号的 {@code "HHU,SPB"} 与接着写下一站的 {@code
   * "HHU,SPB,}。
   */
  private SuggestionProvider<CommandSender> viaSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          CommaListInput typed = CommaListInput.of(input == null ? "" : input.lastRemainingToken());
          Set<String> chosen = typed.chosen();
          List<String> suggestions = new ArrayList<>();
          if (typed.blank()) {
            suggestions.add("<station>");
            suggestions.add("\"<station>,<station>\"");
          }
          resolveRouteForSuggestion(ctx)
              .map(found -> stoppingStationCodes(found.provider(), found.route()))
              .orElse(List.of())
              .stream()
              .filter(code -> code.toLowerCase(Locale.ROOT).startsWith(typed.prefix()))
              .filter(code -> !chosen.contains(code.toLowerCase(Locale.ROOT)))
              .limit(SUGGESTION_LIMIT)
              .forEach(code -> suggestions.addAll(typed.complete(code)));
          return suggestions;
        });
  }

  /** 补全时按已输入的 company/operator/line/route 找到运行图；找不到或无权查看时为空。 */
  private Optional<RouteLookup> resolveRouteForSuggestion(
      org.incendo.cloud.context.CommandContext<CommandSender> ctx) {
    Optional<StorageProvider> providerOpt = providerIfReady();
    Optional<String> companyArg = ctx.optional("company").map(String.class::cast);
    Optional<String> operatorArg = ctx.optional("operator").map(String.class::cast);
    Optional<String> lineArg = ctx.optional("line").map(String.class::cast);
    Optional<String> routeArg = ctx.optional("route").map(String.class::cast);
    if (providerOpt.isEmpty()
        || companyArg.isEmpty()
        || operatorArg.isEmpty()
        || lineArg.isEmpty()
        || routeArg.isEmpty()) {
      return Optional.empty();
    }
    StorageProvider provider = providerOpt.get();
    CompanyQueryService query = new CompanyQueryService(provider);
    return query
        .findCompany(companyArg.get().trim())
        .filter(company -> canReadCompanyNoCreateIdentity(ctx.sender(), provider, company.id()))
        .flatMap(company -> query.findOperator(company.id(), operatorArg.get().trim()))
        .flatMap(operator -> query.findLine(operator.id(), lineArg.get().trim()))
        .flatMap(line -> provider.routes().findByLineAndCode(line.id(), routeArg.get().trim()))
        .map(route -> new RouteLookup(provider, route));
  }

  /** 补全时找到的运行图与所用的存储。 */
  private record RouteLookup(StorageProvider provider, Route route) {}

  /**
   * 运行图上停车的车站站码（大写，按停靠顺序去重）：经由只能写这些站。
   *
   * <p>停靠点按节点认车站（站台、DYNAMIC 占位股道），没有节点、只绑了车站记录的按记录的站码。
   */
  private static List<String> stoppingStationCodes(StorageProvider provider, Route route) {
    Set<String> codes = new LinkedHashSet<>();
    for (RouteStop stop : provider.routeStops().listByRoute(route.id())) {
      if (!stop.stops()) {
        continue;
      }
      stop.waypointNodeId()
          .or(
              () ->
                  DynamicStopMatcher.parseDynamicSpec(stop)
                      .map(DynamicStopMatcher.DynamicSpec::toPlaceholderNodeId))
          .flatMap(RouteTerminals::stationCodeOf)
          .or(
              () ->
                  stop.stationId()
                      .flatMap(id -> provider.stations().findById(id))
                      .map(Station::code))
          .map(code -> code.toUpperCase(Locale.ROOT))
          .ifPresent(codes::add);
    }
    return List.copyOf(codes);
  }

  /** 将 Cloud 的输入 token 规范化为小写前缀，用于前缀过滤。 */
  private static String normalizePrefix(CommandInput input) {
    if (input == null) {
      return "";
    }
    return CommandUx.suggestionPrefix(input.lastRemainingToken());
  }

  /** 列出 sender 可见的公司 code 列表，供补全使用。 */
  private List<String> listCompanyCodes(CommandSender sender, String prefix) {
    Optional<StorageProvider> providerOpt = providerIfReady();
    if (providerOpt.isEmpty()) {
      return List.of();
    }
    StorageProvider provider = providerOpt.get();
    Stream<Company> companies;
    if (sender.hasPermission("fetarute.admin")) {
      companies = provider.companies().listAll().stream();
    } else if (sender instanceof Player player) {
      Optional<PlayerIdentity> identityOpt =
          provider.playerIdentities().findByPlayerUuid(player.getUniqueId());
      if (identityOpt.isEmpty()) {
        return List.of();
      }
      List<CompanyMember> memberships =
          provider.companyMembers().listMemberships(identityOpt.get().id());
      if (memberships.isEmpty()) {
        return List.of();
      }
      companies =
          memberships.stream()
              .map(CompanyMember::companyId)
              .distinct()
              .map(provider.companies()::findById)
              .flatMap(Optional::stream);
    } else {
      return List.of();
    }
    return companies
        .map(Company::code)
        .filter(Objects::nonNull)
        .map(String::trim)
        .filter(code -> !code.isBlank())
        .filter(code -> code.toLowerCase(Locale.ROOT).startsWith(prefix))
        .distinct()
        .limit(SUGGESTION_LIMIT)
        .toList();
  }

  private ResolvedLine resolveLine(
      org.incendo.cloud.context.CommandContext<? extends CommandSender> ctx,
      StorageProvider provider,
      LocaleManager locale,
      CompanyQueryService query,
      boolean requireManage) {
    CommandSender sender = ctx.sender();
    String companyArg = ((String) ctx.get("company")).trim();
    Optional<Company> companyOpt = query.findCompany(companyArg);
    if (companyOpt.isEmpty()) {
      sender.sendMessage(
          locale.component("command.company.info.not-found", Map.of("company", companyArg)));
      return null;
    }
    Company company = companyOpt.get();
    boolean ok =
        requireManage
            ? canManageCompany(sender, provider, company.id())
            : canReadCompany(sender, provider, company.id());
    if (!ok) {
      sender.sendMessage(locale.component("error.no-permission"));
      return null;
    }
    String operatorArg = ((String) ctx.get("operator")).trim();
    Optional<Operator> operatorOpt = query.findOperator(company.id(), operatorArg);
    if (operatorOpt.isEmpty()) {
      sender.sendMessage(
          locale.component("command.operator.not-found", Map.of("operator", operatorArg)));
      return null;
    }
    Operator operator = operatorOpt.get();
    String lineArg = ((String) ctx.get("line")).trim();
    Optional<Line> lineOpt = query.findLine(operator.id(), lineArg);
    if (lineOpt.isEmpty()) {
      sender.sendMessage(locale.component("command.line.not-found", Map.of("line", lineArg)));
      return null;
    }
    return new ResolvedLine(company, operator, lineOpt.get());
  }

  /** 交路参数写成了通配（含 {@code *} 或 {@code ?}）。 */
  static boolean isRoutePattern(String arg) {
    return arg != null && (arg.indexOf('*') >= 0 || arg.indexOf('?') >= 0);
  }

  /** 按运营交路调度只适用于出库与回送运行图：通配批量打开时只改这些，运营运行图跳过。 */
  static List<Route> dispatchByOperationTargets(List<Route> routes) {
    return routes.stream()
        .filter(route -> RouteDispatchMetadata.supports(route.operationType()))
        .toList();
  }

  /** 交路代码按通配匹配：{@code *} 代表任意个字符，{@code ?} 代表一个字符，其余按字面，不分大小写；按代码排序。 */
  static List<Route> matchingRoutes(List<Route> routes, String pattern) {
    StringBuilder regex = new StringBuilder();
    StringBuilder literal = new StringBuilder();
    for (char c : pattern.trim().toCharArray()) {
      if (c == '*' || c == '?') {
        if (!literal.isEmpty()) {
          regex.append(java.util.regex.Pattern.quote(literal.toString()));
          literal.setLength(0);
        }
        regex.append(c == '*' ? ".*" : ".");
      } else {
        literal.append(c);
      }
    }
    if (!literal.isEmpty()) {
      regex.append(java.util.regex.Pattern.quote(literal.toString()));
    }
    java.util.regex.Pattern compiled =
        java.util.regex.Pattern.compile(
            regex.toString(),
            java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE);
    return routes.stream()
        .filter(route -> route.code() != null && compiled.matcher(route.code()).matches())
        .sorted(java.util.Comparator.comparing(Route::code, String.CASE_INSENSITIVE_ORDER))
        .toList();
  }

  private ResolvedRoute resolveRoute(
      org.incendo.cloud.context.CommandContext<? extends CommandSender> ctx,
      StorageProvider provider,
      LocaleManager locale,
      CompanyQueryService query,
      boolean requireManage) {
    ResolvedLine resolvedLine = resolveLine(ctx, provider, locale, query, requireManage);
    if (resolvedLine == null) {
      return null;
    }
    String routeArg = ((String) ctx.get("route")).trim();
    Optional<Route> routeOpt = query.findRoute(resolvedLine.line().id(), routeArg);
    if (routeOpt.isEmpty()) {
      ctx.sender()
          .sendMessage(locale.component("command.route.not-found", Map.of("route", routeArg)));
      return null;
    }
    return new ResolvedRoute(
        resolvedLine.company(), resolvedLine.operator(), resolvedLine.line(), routeOpt.get());
  }

  /** 加开只读取编辑书内容，忽略书中原交路的写入目标。与 define 共用解析、逐行报错和图校验，不归档或修改物品。 */
  Optional<List<RouteStop>> readExtraBook(
      LocaleManager locale, Player sender, StorageProvider provider, UUID operatorId) {
    ItemStack item = sender.getInventory().getItemInMainHand();
    if (!(item.getItemMeta() instanceof BookMeta meta)
        || (!meta.getPersistentDataContainer().has(bookEditorMarkerKey, PersistentDataType.BYTE)
            && readBookContext(item).isEmpty())) {
      sender.sendMessage(locale.component("command.depot.extra.editor-required"));
      return Optional.empty();
    }
    var parsed = readValidatedBook(locale, sender, provider, operatorId, UUID.randomUUID());
    if (parsed.isPresent()
        && !org.fetarute.fetaruteTCAddon.call.ExtraRouteBook.complete(parsed.get())) {
      sender.sendMessage(locale.component("command.depot.extra.incomplete-book"));
      return Optional.empty();
    }
    return parsed;
  }

  /** 只读解析，调用方决定是否写入正式交路。 */
  private Optional<List<RouteStop>> readValidatedBook(
      LocaleManager locale,
      Player sender,
      StorageProvider provider,
      UUID operatorId,
      UUID routeId) {
    Optional<List<BookLine>> bookLinesOpt = readBookLines(locale, sender);
    if (bookLinesOpt.isEmpty()) {
      return Optional.empty();
    }
    List<BookLine> bookLines = bookLinesOpt.get();
    if (bookLines.isEmpty()) {
      sender.sendMessage(locale.component("command.route.define.empty"));
      return Optional.empty();
    }

    // 将书中的定义解析为 RouteStop 列表；动作行会附着到上一条 stop 的 notes。
    Optional<List<RouteStop>> stopsOpt =
        parseStopsFromBook(locale, provider, operatorId, routeId, sender, bookLines);
    if (stopsOpt.isEmpty()) {
      return Optional.empty();
    }
    List<RouteStop> stops = stopsOpt.get();
    RouteValidationResult validation = validateRouteStops(provider, stops, true);
    if (validation.reachabilitySkipped()) {
      sender.sendMessage(locale.component("command.route.define.graph-missing"));
    }
    if (!validation.issues().isEmpty()) {
      for (RouteValidationIssue issue : validation.issues()) {
        sender.sendMessage(locale.component(issue.key(), issue.params()));
      }
      return Optional.empty();
    }

    return Optional.of(stops);
  }

  /**
   * 读取玩家主手书本内容并拆分为“带行号的文本行”。
   *
   * <p>支持书与笔（可编辑）与成书（已归档）。为保证跨平台一致性，会统一换行符为 {@code \n}。
   */
  private Optional<List<BookLine>> readBookLines(LocaleManager locale, Player sender) {
    ItemStack item = sender.getInventory().getItemInMainHand();
    if (item.getType() == Material.AIR) {
      sender.sendMessage(locale.component("command.route.define.book.missing"));
      return Optional.empty();
    }
    if (!(item.getType() == Material.WRITABLE_BOOK || item.getType() == Material.WRITTEN_BOOK)) {
      sender.sendMessage(locale.component("command.route.define.book.invalid"));
      return Optional.empty();
    }
    if (!(item.getItemMeta() instanceof BookMeta meta)) {
      sender.sendMessage(locale.component("command.route.define.book.invalid"));
      return Optional.empty();
    }
    List<Component> pages = meta.pages();
    if (pages.isEmpty()) {
      return Optional.of(List.of());
    }
    List<BookLine> lines = new ArrayList<>();
    int lineNo = 0;
    for (Component page : pages) {
      String pageText = page == null ? "" : PLAIN_TEXT.serialize(page);
      if (pageText.isEmpty()) {
        continue;
      }
      // Bukkit 的页面文本可能含 \r\n 或 \r；这里统一为 \n 以便稳定 split。
      String normalized = pageText.replace("\r\n", "\n").replace('\r', '\n');
      for (String rawLine : normalized.split("\n", -1)) {
        lineNo++;
        lines.add(new BookLine(lineNo, rawLine));
      }
    }
    return Optional.of(lines);
  }

  /**
   * 将书本的文本行解析为 RouteStop 列表。
   *
   * <p>解析规则（第一版）：
   *
   * <ul>
   *   <li>空行、#、// 开头的行忽略
   *   <li>动作行（CHANGE/DYNAMIC/ACTION 前缀）附着到上一条 stop 的 notes（用换行拼接）
   *   <li>第一站之前只允许一条 {@code CHANGE:<运营商>:<线路>}（起步线路）：解析后并入首站 notes，效果是“起步即按该线路运营”； 与旧写法（首站下一行的
   *       CHANGE）存储结果相同，两者并存或多条起步 CHANGE 视为歧义并报错；第一站之前出现 DYNAMIC/ACTION 仍报错
   *   <li>CRET/DSTY 作为指令行：直接生成对应的节点 stop，并写入 notes 便于后续识别（运行时视为不停车）
   *   <li>stop 行支持 PASS/STOP/TERM 前缀；支持 dwell=&lt;秒&gt; 参数（基准停车时间，运行时可按调度策略增减）
   *   <li>含冒号的行视为 NodeId，写入 waypointNodeId（字符串原样保存）
   *   <li>不含冒号的行视为 StationCode，需在 stations 表中存在，否则报错
   * </ul>
   *
   * <p>这里不对 NodeId 做强校验：因为节点可能来自轨道牌子注册或后续扩展（如 Switcher）。
   */
  Optional<List<RouteStop>> parseStopsFromBook(
      LocaleManager locale,
      StorageProvider provider,
      UUID operatorId,
      UUID routeId,
      Player sender,
      List<BookLine> lines) {
    List<RouteStop> stops = new ArrayList<>();
    boolean dstySeen = false;
    BookLine startLineChange = null;
    for (BookLine line : lines) {
      String raw = line.text();
      if (raw == null) {
        continue;
      }
      String trimmed = raw.trim();
      if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) {
        continue;
      }

      Optional<DirectiveLine> directiveOpt = parseDirectiveLine(trimmed);
      if (directiveOpt.isPresent()) {
        DirectiveLine directive = directiveOpt.get();
        if (directive.argument().isBlank()) {
          sender.sendMessage(
              locale.component(
                  "command.route.define.invalid-line",
                  Map.of("line", String.valueOf(line.lineNo()), "text", trimmed)));
          return Optional.empty();
        }
        // CRET/DSTY 支持两种格式：
        // 1. CRET <nodeId> [DYNAMIC:...]  -> 显式 nodeId + 可选 action
        // 2. CRET DYNAMIC:OP:STATION:[range] -> 由 DYNAMIC 推导 nodeId
        String argument = directive.argument();
        String[] argTokens = argument.split("\\s+", 2);
        String firstToken = argTokens[0].trim();
        List<String> trailingActions = new ArrayList<>();

        // 检查第一个 token 是否是 DYNAMIC action（无显式 nodeId 的简写形式）
        boolean firstTokenIsDynamic =
            isActionLine(firstToken)
                && firstToken.toUpperCase(java.util.Locale.ROOT).startsWith("DYNAMIC:");
        String nodeIdPart;
        if (firstTokenIsDynamic) {
          // CRET DYNAMIC:OP:STATION:[range] -> DYNAMIC 运行时动态选择，不写入固定 nodeId
          Optional<DynamicSpec> specOpt =
              DynamicStopMatcher.parseDynamicSpec(normalizeActionLine(firstToken));
          if (specOpt.isEmpty()) {
            sender.sendMessage(
                locale.component(
                    "command.route.define.invalid-line",
                    Map.of("line", String.valueOf(line.lineNo()), "text", trimmed)));
            return Optional.empty();
          }
          // nodeIdPart 置空，waypointNodeId 留空
          nodeIdPart = null;
          trailingActions.add(normalizeActionLine(firstToken));
          // 继续解析尾部（如果有）
          if (argTokens.length > 1) {
            String trailing = argTokens[1].trim();
            for (String token : trailing.split("\\s+")) {
              String t = token == null ? "" : token.trim();
              if (t.isEmpty()) {
                continue;
              }
              if (isActionLine(t)) {
                trailingActions.add(normalizeActionLine(t));
              } else {
                sender.sendMessage(
                    locale.component(
                        "command.route.define.invalid-line",
                        Map.of("line", String.valueOf(line.lineNo()), "text", trimmed)));
                return Optional.empty();
              }
            }
          }
        } else {
          // CRET <nodeId> [DYNAMIC:...] -> 显式 nodeId
          nodeIdPart = firstToken;
          if (argTokens.length > 1) {
            String trailing = argTokens[1].trim();
            for (String token : trailing.split("\\s+")) {
              String t = token == null ? "" : token.trim();
              if (t.isEmpty()) {
                continue;
              }
              if (isActionLine(t)) {
                trailingActions.add(normalizeActionLine(t));
              } else {
                sender.sendMessage(
                    locale.component(
                        "command.route.define.invalid-line",
                        Map.of("line", String.valueOf(line.lineNo()), "text", trimmed)));
                return Optional.empty();
              }
            }
          }
        }
        // 重新拼接 directive
        // 当使用 DYNAMIC 简写时（nodeIdPart == null），notes 应写成 "CRET DYNAMIC:OP:D:OFL" 形式
        // 而不是分行写 "CRET\nDYNAMIC:..."，这样 renderStopLine 才能正确解析
        String mergedNotes;
        if (nodeIdPart == null && !trailingActions.isEmpty()) {
          // CRET/DSTY DYNAMIC:... -> 合并为单行 "CRET DYNAMIC:..."
          mergedNotes = directive.prefix() + " " + String.join(" ", trailingActions);
        } else if (nodeIdPart != null) {
          // CRET/DSTY <nodeId> [actions...] -> "CRET nodeId\naction1\naction2..."
          String baseDirective = directive.prefix() + " " + nodeIdPart;
          mergedNotes =
              trailingActions.isEmpty()
                  ? baseDirective
                  : baseDirective + "\n" + String.join("\n", trailingActions);
        } else {
          // CRET/DSTY 无参数（不应该发生，但做兜底）
          mergedNotes = directive.prefix();
        }
        Optional<String> waypointNodeIdOpt =
            nodeIdPart == null ? Optional.empty() : Optional.of(nodeIdPart);
        if ("CRET".equals(directive.prefix())) {
          if (!stops.isEmpty()) {
            sender.sendMessage(
                locale.component(
                    "command.route.define.cret-not-first",
                    Map.of("seq", String.valueOf(stops.size()))));
            return Optional.empty();
          }
          RouteStop stop =
              new RouteStop(
                  routeId,
                  0,
                  Optional.empty(),
                  waypointNodeIdOpt,
                  Optional.empty(),
                  RouteStopPassType.PASS,
                  Optional.of(mergedNotes));
          stops.add(stop);
          continue;
        }
        if ("DSTY".equals(directive.prefix())) {
          RouteStop stop =
              new RouteStop(
                  routeId,
                  stops.size(),
                  Optional.empty(),
                  waypointNodeIdOpt,
                  Optional.empty(),
                  RouteStopPassType.PASS,
                  Optional.of(mergedNotes));
          stops.add(stop);
          dstySeen = true;
          continue;
        }
      }

      // 动作行：附着到上一条 stop 的 notes（用换行拼接，便于后续解释器读取）。
      if (isActionLine(trimmed)) {
        if (stops.isEmpty()) {
          // 第一站之前只允许一条起步线路 CHANGE，读完全部行后并入首站 notes；其余动作没有可附着的站。
          if (!startsWithWord(trimmed, "CHANGE")) {
            return rejectLine(locale, sender, "command.route.define.action-first", line);
          }
          if (startLineChange != null) {
            return rejectLine(locale, sender, "command.route.define.change-ambiguous", line);
          }
          startLineChange = line;
          continue;
        }
        int lastIndex = stops.size() - 1;
        stops.set(lastIndex, appendNote(stops.get(lastIndex), normalizeActionLine(trimmed)));
        continue;
      }

      if (dstySeen) {
        sender.sendMessage(
            locale.component(
                "command.route.define.dsty-not-last",
                Map.of("seq", String.valueOf(stops.size() - 1))));
        return Optional.empty();
      }

      // 允许 PASS/STOP/TERM 前缀控制 passType（默认 STOP）。
      RouteStopPassType passType = RouteStopPassType.STOP;
      String content = trimmed;
      if (startsWithWord(content, "PASS")) {
        passType = RouteStopPassType.PASS;
        content = content.substring(4).trim();
      } else if (startsWithWord(content, "STOP")) {
        passType = RouteStopPassType.STOP;
        content = content.substring(4).trim();
      } else if (startsWithWord(content, "TERM") || startsWithWord(content, "TERMINATE")) {
        passType = RouteStopPassType.TERMINATE;
        content =
            content.replaceFirst("(?i)^TERMINATE\\b", "").replaceFirst("(?i)^TERM\\b", "").trim();
      }

      Optional<Integer> dwellSeconds = Optional.empty();
      Matcher dwellMatcher = DWELL_PATTERN.matcher(content);
      if (dwellMatcher.find()) {
        try {
          dwellSeconds = Optional.of(Integer.parseInt(dwellMatcher.group(1)));
        } catch (NumberFormatException ignored) {
          dwellSeconds = Optional.empty();
        }
        content = dwellMatcher.replaceAll("").trim();
      }

      if (content.isBlank()) {
        sender.sendMessage(
            locale.component(
                "command.route.define.invalid-line",
                Map.of("line", String.valueOf(line.lineNo()), "text", trimmed)));
        return Optional.empty();
      }

      // 兼容“stop 行尾部附带动作标记”的写法（例如：PTK DYNAMIC:SURN:PTK:[1:3]）。
      // 动作标记会被写入该 stop 的 notes，与“独立 action 行”保持一致。
      List<String> inlineActions = new ArrayList<>();
      String targetToken = content;
      String[] tokens = content.split("\\s+");
      if (tokens.length >= 2) {
        targetToken = tokens[0].trim();
        for (int i = 1; i < tokens.length; i++) {
          String token = tokens[i] == null ? "" : tokens[i].trim();
          if (token.isEmpty()) {
            continue;
          }
          if (isActionLine(token)) {
            inlineActions.add(normalizeActionLine(token));
            continue;
          }
          sender.sendMessage(
              locale.component(
                  "command.route.define.invalid-line",
                  Map.of("line", String.valueOf(line.lineNo()), "text", trimmed)));
          return Optional.empty();
        }
      }

      // 允许 STOP DYNAMIC:OP:STATION:[1:3] 作为"动态站台 stop"的简写形式：
      // - DYNAMIC 行本身携带站点/车库信息（code + 可选范围）
      // - 停靠表仍需落库为"可解析的图节点"，因此这里会写入一个"占位 nodeId"（默认取范围第一个 track）
      // - DYNAMIC 会写入 notes，运行时可据此选择真实站台并下发 destination
      // - 不带范围时表示"所有站台/轨道"，运行时从全部可用中选择
      boolean dynamicStopShorthand = false;
      Optional<DynamicSpec> dynamicNodeSpecOpt = Optional.empty();
      if (isActionLine(targetToken)) {
        Optional<DirectiveLine> actionOpt = parseActionLine(targetToken);
        if (actionOpt.isPresent() && "DYNAMIC".equalsIgnoreCase(actionOpt.get().prefix())) {
          dynamicNodeSpecOpt =
              DynamicStopMatcher.parseDynamicSpec(normalizeActionLine(targetToken));
          dynamicStopShorthand = dynamicNodeSpecOpt.isPresent();
        }
        if (!dynamicStopShorthand) {
          sender.sendMessage(
              locale.component(
                  "command.route.define.action-first",
                  Map.of("line", String.valueOf(line.lineNo()), "text", trimmed)));
          return Optional.empty();
        }
      }

      Optional<UUID> stationId = Optional.empty();
      Optional<String> waypointNodeId = Optional.empty();
      if (dynamicStopShorthand) {
        // DYNAMIC 运行时动态选择站台，不写入固定 waypointNodeId
        // waypointNodeId 留空，运行时从 notes 解析 DYNAMIC 指令并选择站台
      } else if (targetToken.contains(":")) {
        // 形如 SURN:S:PTK:1 或 SURN:A:B:1:00 等：当作"图节点引用"原样写入。
        waypointNodeId = Optional.of(targetToken);
      } else {
        // 默认按站点 code 解析：用 UUID 外键保证引用一致性（站点重命名不会破坏停靠表）。
        Optional<Station> stationOpt =
            provider.stations().findByOperatorAndCode(operatorId, targetToken);
        if (stationOpt.isEmpty()) {
          sender.sendMessage(
              locale.component(
                  "command.route.define.station-not-found",
                  Map.of("line", String.valueOf(line.lineNo()), "station", targetToken)));
          return Optional.empty();
        }
        stationId = Optional.of(stationOpt.get().id());
      }

      List<String> noteLines = new ArrayList<>();
      if (dynamicStopShorthand) {
        noteLines.add(normalizeActionLine(targetToken));
      }
      noteLines.addAll(inlineActions);
      Optional<String> notes =
          noteLines.isEmpty() ? Optional.empty() : Optional.of(String.join("\n", noteLines));
      int sequence = stops.size();
      RouteStop stop =
          new RouteStop(
              routeId, sequence, stationId, waypointNodeId, dwellSeconds, passType, notes);
      stops.add(stop);
    }
    if (startLineChange != null) {
      if (stops.isEmpty()) {
        return rejectLine(locale, sender, "command.route.define.action-first", startLineChange);
      }
      if (hasChangeNote(stops.get(0))) {
        return rejectLine(locale, sender, "command.route.define.change-ambiguous", startLineChange);
      }
      stops.set(0, appendNote(stops.get(0), normalizeActionLine(startLineChange.text())));
    }
    return Optional.of(stops);
  }

  /** 通知玩家书中某一行无效（{@code line}/{@code text} 占位符），解析随之失败。 */
  private static Optional<List<RouteStop>> rejectLine(
      LocaleManager locale, Player sender, String key, BookLine line) {
    sender.sendMessage(
        locale.component(
            key, Map.of("line", String.valueOf(line.lineNo()), "text", line.text().trim())));
    return Optional.empty();
  }

  /** 在 stop 的备注末尾追加一行（备注为空时即为该行）。 */
  private static RouteStop appendNote(RouteStop stop, String note) {
    String merged =
        stop.notes()
            .filter(existing -> !existing.isBlank())
            .map(existing -> existing + "\n" + note)
            .orElse(note);
    return new RouteStop(
        stop.routeId(),
        stop.sequence(),
        stop.stationId(),
        stop.waypointNodeId(),
        stop.dwellSeconds(),
        stop.passType(),
        Optional.of(merged));
  }

  /** stop 的备注里是否已有 CHANGE 行（与旧写法“首站下一行的 CHANGE”并存即为歧义）。 */
  private boolean hasChangeNote(RouteStop stop) {
    return extractActionLines(stop).stream().anyMatch(line -> startsWithWord(line, "CHANGE"));
  }

  private static boolean startsWithWord(String text, String word) {
    return text.regionMatches(true, 0, word, 0, word.length())
        && (text.length() == word.length()
            || Character.isWhitespace(text.charAt(word.length()))
            || text.charAt(word.length()) == ':');
  }

  private static String firstSegment(String line) {
    if (line == null || line.isEmpty()) {
      return "";
    }
    int idx = 0;
    while (idx < line.length()) {
      char ch = line.charAt(idx);
      if (Character.isWhitespace(ch) || ch == ':') {
        break;
      }
      idx++;
    }
    return line.substring(0, idx);
  }

  private static boolean isActionLine(String line) {
    if (line == null) {
      return false;
    }
    String trimmed = line.trim();
    if (trimmed.isEmpty()) {
      return false;
    }
    for (String prefix : ACTION_PREFIXES) {
      if (startsWithWord(trimmed, prefix)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isDirectiveLine(String line) {
    if (line == null) {
      return false;
    }
    String trimmed = line.trim();
    if (trimmed.isEmpty()) {
      return false;
    }
    for (String prefix : DIRECTIVE_PREFIXES) {
      if (startsWithWord(trimmed, prefix)) {
        return true;
      }
    }
    return false;
  }

  private static String normalizeActionLine(String line) {
    if (line == null) {
      return "";
    }
    String trimmed = line.trim();
    Optional<DirectiveLine> directiveOpt = parseDirectiveLine(trimmed);
    if (directiveOpt.isPresent()) {
      DirectiveLine directive = directiveOpt.get();
      if (directive.argument().isBlank()) {
        return directive.prefix();
      }
      return directive.prefix() + " " + directive.argument();
    }
    for (String prefix : ACTION_PREFIXES) {
      if (!startsWithWord(trimmed, prefix)) {
        continue;
      }
      String rest = trimmed.substring(prefix.length()).trim();
      if (rest.isEmpty()) {
        return prefix;
      }
      if (rest.startsWith(":")) {
        return prefix + rest;
      }
      return prefix + ":" + rest;
    }
    return trimmed;
  }

  private static Optional<DirectiveLine> parseActionLine(String line) {
    if (line == null) {
      return Optional.empty();
    }
    String trimmed = line.trim();
    if (trimmed.isEmpty()) {
      return Optional.empty();
    }
    for (String prefix : ACTION_PREFIXES) {
      if (!startsWithWord(trimmed, prefix)) {
        continue;
      }
      String rest = trimmed.substring(prefix.length()).trim();
      if (rest.startsWith(":")) {
        rest = rest.substring(1).trim();
      }
      return Optional.of(new DirectiveLine(prefix, rest));
    }
    return Optional.empty();
  }

  private static Optional<DirectiveLine> parseDirectiveLine(String line) {
    if (line == null) {
      return Optional.empty();
    }
    String trimmed = line.trim();
    if (trimmed.isEmpty()) {
      return Optional.empty();
    }
    for (String prefix : DIRECTIVE_PREFIXES) {
      if (!startsWithWord(trimmed, prefix)) {
        continue;
      }
      String rest = trimmed.substring(prefix.length()).trim();
      if (rest.startsWith(":")) {
        rest = rest.substring(1).trim();
      }
      return Optional.of(new DirectiveLine(prefix, rest));
    }
    return Optional.empty();
  }

  /** 优先按在途交路 UUID 判断。只有代码的列车用运行缓存反查，避免同名交路互相阻塞。 */
  static boolean hasActiveRoute(FetaruteTCAddon plugin, Set<UUID> routes) {
    return plugin.getRouteProgressRegistry().stream()
        .flatMap(r -> r.snapshot().values().stream())
        .anyMatch(
            e ->
                e.routeUuid() != null
                    ? routes.contains(e.routeUuid())
                    : plugin
                        .getRouteDefinitionCache()
                        .flatMap(cache -> cache.findUuid(e.routeId()))
                        .filter(routes::contains)
                        .isPresent());
  }

  /** 结构编辑在预览和事务重放时都从主线程进入。列车进度绑定旧表下标，不能在有车时替换定义。 纯停时修改不会改变下标，由编辑器直接校验秒数。 */
  public boolean validEditorStops(StorageProvider provider, List<RouteStop> stops) {
    if (stops.isEmpty() || hasActiveRoute(plugin, Set.of(stops.getFirst().routeId()))) {
      return false;
    }
    var result = validateRouteStops(provider, stops, true);
    return result.issues().isEmpty() && !result.reachabilitySkipped();
  }

  private RouteValidationResult validateRouteStops(
      StorageProvider provider, List<RouteStop> stops, boolean checkReachability) {
    // 结构校验 + 可选的图可达性检查（依赖已加载的图快照）。
    if (stops == null || stops.isEmpty()) {
      return new RouteValidationResult(List.of(), false);
    }
    List<RouteValidationIssue> issues = new ArrayList<>();

    int cretCount = 0;
    int dstyCount = 0;
    int cretSeq = -1;
    int dstySeq = -1;
    for (RouteStop stop : stops) {
      if (stop == null) {
        continue;
      }
      for (String line : extractActionLines(stop)) {
        String prefix = firstSegment(line).trim().toUpperCase(Locale.ROOT);
        if ("CRET".equals(prefix)) {
          cretCount++;
          cretSeq = stop.sequence();
        } else if ("DSTY".equals(prefix)) {
          dstyCount++;
          dstySeq = stop.sequence();
        }
      }
    }
    if (cretCount > 1) {
      issues.add(new RouteValidationIssue("command.route.define.cret-multi", Map.of()));
    }
    if (cretCount == 1 && cretSeq != 0) {
      issues.add(
          new RouteValidationIssue(
              "command.route.define.cret-not-first", Map.of("seq", String.valueOf(cretSeq))));
    }
    if (dstyCount > 1) {
      issues.add(new RouteValidationIssue("command.route.define.dsty-multi", Map.of()));
    }
    if (dstyCount == 1 && dstySeq != stops.size() - 1) {
      issues.add(
          new RouteValidationIssue(
              "command.route.define.dsty-not-last", Map.of("seq", String.valueOf(dstySeq))));
    }
    for (RouteStop stop : stops) {
      // 自动闭塞点只用于细分闭塞，重建图后可能换位置，不能写进停靠表。
      if (stop != null
          && stop.waypointNodeId().map(NodeId::of).filter(AutoBlockIds::isAutoBlock).isPresent()) {
        issues.add(
            new RouteValidationIssue(
                "command.route.define.auto-block-stop",
                Map.of(
                    "node",
                    stop.waypointNodeId().orElseThrow(),
                    "seq",
                    String.valueOf(stop.sequence()))));
      }
    }
    validatePowerDirectives(stops, issues, false);
    for (RouteCouplingDirectives.Issue issue : RouteCouplingDirectives.validateLocal(stops)) {
      issues.add(new RouteValidationIssue("command.route.define." + issue.key(), issue.params()));
    }

    boolean missingNode = false;
    // 每个 stop 对应的可用 NodeId 列表（普通 stop 只有 1 个，DYNAMIC 可能有多个）
    List<List<NodeId>> nodeOptions = new ArrayList<>();

    for (RouteStop stop : stops) {
      if (stop == null) {
        nodeOptions.add(List.of());
        continue;
      }

      // 检查是否包含 DYNAMIC 动作
      Optional<DynamicSpec> dynamicSpecOpt = extractDynamicSpec(stop);
      if (DynamicStopMatcher.isDynamicStop(stop) && dynamicSpecOpt.isEmpty()) {
        missingNode = true;
        issues.add(
            new RouteValidationIssue(
                "command.route.define.dynamic-invalid",
                Map.of("seq", String.valueOf(stop.sequence()))));
        nodeOptions.add(List.of());
        continue;
      }
      if (dynamicSpecOpt.isPresent()) {
        DynamicSpec spec = dynamicSpecOpt.get();
        // 验证 DYNAMIC 范围内的可用轨道节点。未显式写范围时，按图中真实站台候选扫描，
        // 避免只检查 :1 导致 graph build 后误报。
        List<NodeId> validNodes = findDynamicGraphNodes(spec);
        List<String> missingTracks = new ArrayList<>();
        long missingCount = 0;
        if (!spec.unbounded()) {
          Set<Integer> validTracks = new java.util.HashSet<>();
          for (NodeId nodeId : validNodes) {
            DynamicStopMatcher.trackNumber(nodeId).ifPresent(validTracks::add);
          }
          missingCount = spec.tracks().cardinality().orElseThrow() - validTracks.size();
          for (int track :
              spec.tracks().missingTracks(validTracks, DynamicStopMatcher.MAX_TRACK_CANDIDATES)) {
            missingTracks.add(spec.nodeIdForTrack(track).value());
          }
        }
        if (validNodes.isEmpty()) {
          // 所有轨道都不存在
          missingNode = true;
          issues.add(
              new RouteValidationIssue(
                  "command.route.define.dynamic-no-valid-tracks",
                  Map.of(
                      "seq", String.valueOf(stop.sequence()),
                      "spec", spec.operatorCode() + ":" + spec.nodeType() + ":" + spec.nodeName(),
                      "range", spec.tracks().formatSelector().orElse("-"))));
        } else if (!missingTracks.isEmpty()) {
          // 部分轨道不存在（警告，不阻止定义）
          issues.add(
              new RouteValidationIssue(
                  missingCount > missingTracks.size()
                      ? "command.route.define.dynamic-partial-tracks-more"
                      : "command.route.define.dynamic-partial-tracks",
                  Map.of(
                      "seq", String.valueOf(stop.sequence()),
                      "missing", String.join(", ", missingTracks),
                      "total", String.valueOf(missingCount),
                      "valid", String.valueOf(validNodes.size()))));
        }
        if (validNodes.size() > DynamicStopMatcher.MAX_TRACK_CANDIDATES) {
          issues.add(
              new RouteValidationIssue(
                  "command.route.define.dynamic-candidate-budget",
                  Map.of(
                      "seq",
                      String.valueOf(stop.sequence()),
                      "valid",
                      String.valueOf(validNodes.size()),
                      "limit",
                      String.valueOf(DynamicStopMatcher.MAX_TRACK_CANDIDATES))));
        }
        nodeOptions.add(validNodes);
      } else {
        // 普通 stop：解析单个 NodeId
        Optional<NodeId> nodeIdOpt = RouteStopResolver.resolveNodeId(provider, stop);
        if (nodeIdOpt.isEmpty()) {
          missingNode = true;
          addMissingNodeIssue(provider, stop, issues);
          nodeOptions.add(List.of());
        } else {
          nodeOptions.add(List.of(nodeIdOpt.get()));
        }
      }
    }

    boolean reachabilitySkipped = false;
    if (checkReachability) {
      if (plugin.getRailGraphService() == null
          || plugin.getRailGraphService().snapshotCount() <= 0) {
        reachabilitySkipped = true;
      } else if (!missingNode) {
        // 每一站只把从前缀实际可达的股道传给下一站。不能从 B:1 到达后凭空从 B:2 出发。
        var graph = plugin.getRailGraphService();
        List<NodeId> reachable = nodeOptions.getFirst();
        for (int i = 1; i < nodeOptions.size(); i++) {
          var fromNodes = reachable;
          var toNodes = nodeOptions.get(i);
          if (fromNodes.isEmpty() || toNodes.isEmpty()) {
            reachabilitySkipped = true;
            reachable = toNodes;
            continue;
          }
          reachable =
              toNodes.stream()
                  .filter(
                      to ->
                          fromNodes.stream()
                              .anyMatch(
                                  from ->
                                      graph.findNetworkWorldForConnectedPair(from, to).isPresent()))
                  .toList();
          if (reachable.isEmpty()) {
            // 断点已记为校验错误。从断点后重新起算，继续报告后续独立的错误。
            reachable = toNodes;
            String fromDesc =
                fromNodes.size() == 1
                    ? fromNodes.get(0).value()
                    : "DYNAMIC[" + fromNodes.size() + " tracks]";
            String toDesc =
                toNodes.size() == 1
                    ? toNodes.get(0).value()
                    : "DYNAMIC[" + toNodes.size() + " tracks]";
            issues.add(
                new RouteValidationIssue(
                    "command.route.define.edge-unreachable",
                    Map.of("from", fromDesc, "to", toDesc)));
          }
        }
      }
    }
    return new RouteValidationResult(List.copyOf(issues), reachabilitySkipped);
  }

  /**
   * 线路开了叫车时，列出没有车源的叫车方向：每条能跑这一趟的交路都是首站不是车库、没有交路在首站终到、本站上游也没有能生成车的区间点。 这样的方向不会出现在叫车对话框里。
   *
   * <p>挂在能跑这一趟、又在本次校验范围里的交路上（几条交路用 “/” 连起来）。
   */
  private void callSourceIssues(
      Line line, List<Route> routes, Set<String> issueRoutes, List<RouteValidationEntry> entries) {
    if (line == null
        || !org.fetarute.fetaruteTCAddon.call.LineCallMetadata.allowsPlayerCall(line.metadata())) {
      return;
    }
    Optional<org.fetarute.fetaruteTCAddon.call.CallService> calls = plugin.getCallService();
    if (calls.isEmpty()) {
      return;
    }
    Set<UUID> validated = new HashSet<>();
    for (Route route : routes) {
      validated.add(route.id());
    }
    org.fetarute.fetaruteTCAddon.call.CallService service = calls.get();
    addCallSourceIssues(
        service.unsourcedDirections(line.id()),
        validated,
        unsourced -> {
          Map<String, String> params =
              new HashMap<>(service.directionPlaceholders(unsourced.direction()));
          params.put("station", service.stationName(unsourced.station()));
          return params;
        },
        issueRoutes,
        entries);
  }

  /**
   * 把没有车源的方向挂到本次校验范围里、能跑这一趟的交路上（几条交路用 “/” 连起来）；一条都不在范围里的方向不报。被挂上的交路记进 {@code issueRoutes}。
   *
   * @param validated 本次校验的交路
   * @param params 方向的文案占位符
   */
  static void addCallSourceIssues(
      List<org.fetarute.fetaruteTCAddon.call.CallService.UnsourcedDirection> unsourced,
      Set<UUID> validated,
      java.util.function.Function<
              org.fetarute.fetaruteTCAddon.call.CallService.UnsourcedDirection, Map<String, String>>
          params,
      Set<String> issueRoutes,
      List<RouteValidationEntry> entries) {
    for (org.fetarute.fetaruteTCAddon.call.CallService.UnsourcedDirection direction : unsourced) {
      List<String> codes =
          direction.direction().routes().stream()
              .filter(route -> validated.contains(route.routeId()))
              .map(org.fetarute.fetaruteTCAddon.call.CallCatalog.CallRoute::routeCode)
              .toList();
      if (codes.isEmpty()) {
        continue;
      }
      issueRoutes.addAll(codes);
      entries.add(
          new RouteValidationEntry(
              String.join("/", codes),
              new RouteValidationIssue(
                  "command.route.validate.call-no-source", params.apply(direction))));
    }
  }

  /**
   * 校验 route 与自动发车配置之间的关系。
   *
   * <p>这里覆盖容易导致 SpawnPlan 静默跳过的配置项：交路组引用、baseline 来源、组内运营 route 权重，以及 CREATE 首站 CRET 要求。
   */
  private List<RouteValidationIssue> validateRouteSpawnConfig(
      Line line, Route route, List<Route> allLineRoutes, Map<UUID, List<RouteStop>> stopsByRoute) {
    if (line == null || route == null) {
      return List.of();
    }
    List<RouteValidationIssue> issues = new ArrayList<>();
    List<SpawnGroup> configuredGroups = LineSpawnMetadata.parseGroups(line.metadata());
    Optional<String> groupOpt = readSpawnGroup(route.metadata());
    if (groupOpt.isPresent()
        && LineSpawnMetadata.findGroup(configuredGroups, groupOpt.get()).isEmpty()) {
      issues.add(
          new RouteValidationIssue(
              "command.route.validate.spawn-group-missing", Map.of("group", groupOpt.get())));
    }

    List<RouteStop> stops = stopsByRoute.getOrDefault(route.id(), List.of());
    RouteStop first = stops.isEmpty() ? null : stops.get(0);
    Optional<String> cret = SpawnDirectiveParser.findDirectiveTarget(first, "CRET");
    if (route.operationType() == RouteOperationType.CREATE && cret.isEmpty()) {
      issues.add(new RouteValidationIssue("command.route.validate.create-missing-cret", Map.of()));
    }

    if (route.operationType() != RouteOperationType.CREATE
        && route.operationType() != RouteOperationType.OPERATION
        && route.operationType() != RouteOperationType.RETURN) {
      return List.copyOf(issues);
    }
    if (!readBoolean(route.metadata(), "spawn_enabled").orElse(true)) {
      return List.copyOf(issues);
    }

    if (RouteDispatchMetadata.read(route.metadata())
        && !RouteDispatchMetadata.supports(route.operationType())) {
      issues.add(
          new RouteValidationIssue("command.route.validate.dispatch-by-operation-type", Map.of()));
    }
    if (RouteDispatchMetadata.enabled(route)) {
      return List.copyOf(issues);
    }
    Optional<Integer> routeGroupBaseline = resolveValidationGroupBaselineSeconds(line, route);
    Optional<Integer> lineBaseline = line.spawnFreqBaselineSec().filter(value -> value > 0);
    if (routeGroupBaseline.isEmpty() && lineBaseline.isEmpty()) {
      String group = groupOpt.orElseGet(() -> resolveValidationGroupKey(route, stops));
      issues.add(
          new RouteValidationIssue(
              "command.route.validate.spawn-baseline-missing", Map.of("group", group)));
    }

    if (route.operationType() == RouteOperationType.OPERATION
        && readPositiveInt(route.metadata(), "spawn_weight").isEmpty()
        && !readBoolean(route.metadata(), "spawn_enabled").orElse(false)
        && countOperationRoutesInValidationGroup(route, allLineRoutes, stopsByRoute) > 1) {
      String group = groupOpt.orElseGet(() -> resolveValidationGroupKey(route, stops));
      issues.add(
          new RouteValidationIssue(
              "command.route.validate.spawn-weight-missing", Map.of("group", group)));
    }

    return List.copyOf(issues);
  }

  private int countOperationRoutesInValidationGroup(
      Route route, List<Route> allLineRoutes, Map<UUID, List<RouteStop>> stopsByRoute) {
    if (route == null || allLineRoutes == null || allLineRoutes.isEmpty()) {
      return 0;
    }
    String targetGroup =
        resolveValidationGroupKey(route, stopsByRoute.getOrDefault(route.id(), List.of()));
    int count = 0;
    for (Route candidate : allLineRoutes) {
      if (candidate == null || candidate.operationType() != RouteOperationType.OPERATION) {
        continue;
      }
      List<RouteStop> stops = stopsByRoute.getOrDefault(candidate.id(), List.of());
      String group = resolveValidationGroupKey(candidate, stops);
      if (targetGroup.equalsIgnoreCase(group)) {
        count++;
      }
    }
    return count;
  }

  private Optional<Integer> resolveValidationGroupBaselineSeconds(Line line, Route route) {
    if (line != null && route != null) {
      Optional<String> group = readSpawnGroup(route.metadata());
      if (group.isPresent()) {
        Optional<Integer> fromLine =
            LineSpawnMetadata.parseGroupBaseline(line.metadata(), group.get());
        if (fromLine.isPresent()) {
          return fromLine;
        }
      }
    }
    if (route == null) {
      return Optional.empty();
    }
    return readSpawnGroupBaselineSeconds(route.metadata());
  }

  private String resolveValidationGroupKey(Route route, List<RouteStop> stops) {
    if (route == null) {
      return "default";
    }
    Optional<String> group = readSpawnGroup(route.metadata());
    if (group.isPresent()) {
      return group.get();
    }
    Optional<String> start = resolveValidationStartNode(stops);
    if (start.isEmpty()) {
      return route.code();
    }
    String normalized = start.get().trim();
    if (SpawnDirectiveParser.isDynamicTarget(normalized)) {
      return DynamicStopMatcher.parseDynamicSpec(normalizeActionLine(normalized))
          .map(
              spec ->
                  spec.operatorCode().toLowerCase(Locale.ROOT)
                      + ":"
                      + spec.nodeType().toLowerCase(Locale.ROOT)
                      + ":"
                      + spec.nodeName().toLowerCase(Locale.ROOT))
          .orElse(normalized.toLowerCase(Locale.ROOT));
    }
    return TerminalKeyResolver.extractStationKey(normalized)
        .orElse(normalized.toLowerCase(Locale.ROOT));
  }

  private Optional<String> resolveValidationStartNode(List<RouteStop> stops) {
    if (stops == null || stops.isEmpty()) {
      return Optional.empty();
    }
    RouteStop first = stops.get(0);
    Optional<String> cret = SpawnDirectiveParser.findDirectiveTarget(first, "CRET");
    if (cret.isPresent()) {
      return cret;
    }
    if (first.waypointNodeId().isPresent()) {
      return first.waypointNodeId();
    }
    return extractDynamicSpec(first).map(spec -> "DYNAMIC:" + spec.payload());
  }

  /**
   * 从已加载图快照中查找 DYNAMIC 规范匹配的候选节点。
   *
   * <p>只匹配 4 段 Station/Depot 行为节点（{@code OP:S/D:NAME:TRACK}），不会把 5 段站咽喉/车库咽喉误认为可停靠站台。
   */
  private List<NodeId> findDynamicGraphNodes(DynamicSpec spec) {
    if (spec == null || plugin.getRailGraphService() == null) {
      return List.of();
    }
    Set<NodeId> found = new LinkedHashSet<>();
    for (World world : plugin.getServer().getWorlds()) {
      Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
          plugin.getRailGraphService().getSnapshot(world);
      if (snapshotOpt.isEmpty()) {
        continue;
      }
      for (RailNode node : snapshotOpt.get().graph().nodes()) {
        if (node != null && DynamicStopMatcher.matches(node.id(), spec)) {
          found.add(node.id());
        }
      }
    }
    return DynamicStopMatcher.matchingNodes(spec, found);
  }

  /**
   * 从 stop 的 notes 中提取 DYNAMIC 规范（如果存在）。
   *
   * <p>支持以下格式：
   *
   * <ul>
   *   <li>DYNAMIC:OP:S:STATION:[1:3]
   *   <li>CRET DYNAMIC:OP:D:DEPOT:[1:3]
   *   <li>DSTY DYNAMIC:OP:D:DEPOT:[1:3]
   * </ul>
   */
  private Optional<DynamicSpec> extractDynamicSpec(RouteStop stop) {
    return DynamicStopMatcher.parseDynamicSpec(stop);
  }

  /**
   * 将“无法解析节点”的 stop 转换为具体的校验问题输出。
   *
   * <p>若 stop 绑定站点则报告站点缺失/站点未绑定图节点，否则报告 nodeId 缺失。
   */
  private void addMissingNodeIssue(
      StorageProvider provider, RouteStop stop, List<RouteValidationIssue> issues) {
    if (stop == null) {
      return;
    }
    if (stop.stationId().isPresent()) {
      Optional<Station> stationOpt = RouteStopResolver.resolveStation(provider, stop);
      if (stationOpt.isEmpty()) {
        issues.add(
            new RouteValidationIssue(
                "command.route.define.station-missing",
                Map.of("seq", String.valueOf(stop.sequence()))));
        return;
      }
      Station station = stationOpt.get();
      issues.add(
          new RouteValidationIssue(
              "command.route.define.station-graph-missing",
              Map.of("seq", String.valueOf(stop.sequence()), "station", station.code())));
      return;
    }
    issues.add(
        new RouteValidationIssue(
            "command.route.define.node-missing", Map.of("seq", String.valueOf(stop.sequence()))));
  }

  /** 加解编指令跨交路校验用的交路概况。 */
  private static RouteCouplingDirectives.RouteRef couplingRef(Route route, List<RouteStop> stops) {
    return new RouteCouplingDirectives.RouteRef(
        route.code(), RouteCouplingDirectives.groupOf(route.metadata()), stops);
  }

  private static List<RouteCouplingDirectives.RouteRef> couplingRefs(
      List<Route> routes, Map<UUID, List<RouteStop>> stopsByRoute) {
    List<RouteCouplingDirectives.RouteRef> refs = new ArrayList<>();
    for (Route route : routes) {
      if (route != null) {
        refs.add(couplingRef(route, stopsByRoute.getOrDefault(route.id(), List.of())));
      }
    }
    return refs;
  }

  /** 多模车换模备注 POWER：受电方式认不出时报错；{@code hints} 时只给提示——涉及内燃却写在不停车的路径点上（首站除外），推迟到其后第一个停车点（不拦保存）。 */
  static void validatePowerDirectives(
      List<RouteStop> stops, List<RouteValidationIssue> issues, boolean hints) {
    if (hints
        && !stops.isEmpty()
        && RoutePowerModes.raw(stops.get(0)).isEmpty()
        && stops.stream().anyMatch(stop -> RoutePowerModes.raw(stop).isPresent())) {
      // 首站没写：出发模式取决于列车当前的模式，编表只能估算换模加时
      issues.add(new RouteValidationIssue("command.route.define.power-no-start", Map.of()));
    }
    for (int i = 0; i < stops.size(); i++) {
      RouteStop stop = stops.get(i);
      Optional<String> raw = RoutePowerModes.raw(stop);
      if (raw.isEmpty()) {
        continue;
      }
      Optional<PowerSupply> target = PowerSupply.parse(raw.get());
      if (target.isEmpty()) {
        if (hints) {
          continue;
        }
        issues.add(
            new RouteValidationIssue(
                "command.route.define.power-invalid",
                Map.of("seq", String.valueOf(stop.sequence()), "value", raw.get())));
        continue;
      }
      PowerSupply before = RoutePowerModes.modeAt(stops, i - 1).orElse(null);
      // 首站是出车点，不停车（车库点）也在出车时换好，不推迟
      if (hints
          && i > 0
          && !RoutePowerModes.dwells(stop)
          && target.get() != before
          && RoutePowerModes.needsStop(before, target.get())) {
        issues.add(
            new RouteValidationIssue(
                "command.route.define.power-deferred",
                Map.of("seq", String.valueOf(stop.sequence()))));
      }
    }
  }

  /** 从 RouteStop 的 notes 中提取 action 行（仅保留支持的前缀）。 */
  private List<String> extractActionLines(RouteStop stop) {
    if (stop == null || stop.notes().isEmpty()) {
      return List.of();
    }
    String raw = stop.notes().orElse("");
    if (raw.isBlank()) {
      return List.of();
    }
    String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
    List<String> lines = new ArrayList<>();
    for (String line : normalized.split("\n", -1)) {
      if (line == null) {
        continue;
      }
      String trimmed = line.trim();
      if (trimmed.isEmpty()) {
        continue;
      }
      if (isActionLine(trimmed) || isDirectiveLine(trimmed)) {
        lines.add(normalizeActionLine(trimmed));
      }
    }
    return lines;
  }

  record RouteValidationIssue(String key, Map<String, String> params) {}

  private record RouteValidationResult(
      List<RouteValidationIssue> issues, boolean reachabilitySkipped) {}

  record RouteValidationEntry(String routeCode, RouteValidationIssue issue) {}

  private record ResolvedLine(Company company, Operator operator, Line line) {}

  private record ResolvedRoute(Company company, Operator operator, Line line, Route route) {}

  /** 书本的“原始行”，用于在报错时定位行号。 */
  record BookLine(int lineNo, String text) {}

  private record DirectiveLine(String prefix, String argument) {}

  /**
   * 构建运行图编辑器的书页内容。
   *
   * <p>当 stops 非空时，会把现有停靠表渲染进书中，便于“二次编辑”；同时会把 notes 逐行展开为 action 行。
   *
   * <p>注意：书本每页可显示的行数有限，这里按固定行数切页，避免超出后玩家端显示异常。
   */
  List<String> buildRouteEditorPages(
      StorageProvider provider, Operator operator, Line line, Route route, List<RouteStop> stops) {
    List<String> rendered = new ArrayList<>();
    rendered.add("# FetaruteTCAddon 运行图编辑器");
    rendered.add("# 线路: " + operator.code() + "/" + line.code());
    rendered.add("# 班次: " + route.code());
    rendered.add("#");
    rendered.add("# 规则：每行=stop/action（停靠/动作）；空行/注释忽略");
    rendered.add("# stop: 站点 code 或 NodeId");
    rendered.add("#   NodeId 例: " + operator.code() + ":S:PTK:1");
    rendered.add("#           或: " + operator.code() + ":A:B:1:00");
    rendered.add("# action: CHANGE/DYNAMIC/ACTION（动作标记）");
    rendered.add("# 起步线路: 第一站之前可写 CHANGE:<运营商>:<线路>");
    rendered.add("# directive: CRET/DSTY <NodeId>（指令）");
    rendered.add("# 修饰: PASS/STOP/TERM, dwell=<秒>");
    rendered.add("# 限制: CRET 仅允许首个 stop；DSTY 必须为最后 stop");
    rendered.add("#");

    if (stops.isEmpty()) {
      rendered.add("# 示例：");
      rendered.add("# STOP " + operator.code() + ":D:DEPOT:1");
      rendered.add("# CRET " + operator.code() + ":D:DEPOT:1");
      rendered.add("# STOP PTK dwell=30");
      rendered.add("# CHANGE:" + operator.code() + ":" + line.code());
      rendered.add("# PASS " + operator.code() + ":A:B:1:00");
      rendered.add("# DSTY " + operator.code() + ":D:DEPOT:1:01");
      rendered.add("");
    } else {
      rendered.add("# 已加载现有停靠表（可直接修改后 define 覆盖）");
      rendered.add("");
      for (int i = 0; i < stops.size(); i++) {
        rendered.addAll(renderStopLines(provider, operator.id(), stops.get(i), i == 0));
      }
      rendered.add("");
    }

    rendered.add("# 在编辑完成后执行：");
    rendered.add("# /fta route define <company> <operator> <line> <route>");

    return BookLayout.pages(rendered);
  }

  /**
   * 将一个 RouteStop 渲染为书中的若干行：stop 行，以及备注里未并入 stop 行的动作行。
   *
   * <p>首站备注里的 CHANGE 是起步线路，一律渲染成第一行（写在首站那一行之前），与解析时“第一站之前的 CHANGE”对应； 这样一读一写之后，旧写法（CHANGE
   * 写在首站下一行）的书都归一到新写法。其余动作行保持原样、写在所属站之后。
   *
   * @param first 是否为停靠表的第一站
   */
  List<String> renderStopLines(
      StorageProvider provider, UUID operatorId, RouteStop stop, boolean first) {
    List<String> lines = new ArrayList<>();
    Optional<String> startLine = first ? firstChangeLine(stop) : Optional.empty();
    startLine.ifPresent(lines::add);
    lines.add(renderStopLine(provider, operatorId, stop));
    Optional<String> directivePrefix = resolveDirectivePrefix(stop);
    boolean startLineMoved = false;
    for (String note : stop.notes().map(FtaRouteCommand::noteLines).orElse(List.of())) {
      if (startLine.isPresent()
          && !startLineMoved
          && normalizeActionLine(note).equals(startLine.get())) {
        startLineMoved = true;
        continue;
      }
      if (!isRenderedInStopLine(note, directivePrefix)) {
        lines.add(note);
      }
    }
    return lines;
  }

  /** 备注按行切开，去掉首尾空白与空行。 */
  private static List<String> noteLines(String notes) {
    List<String> lines = new ArrayList<>();
    for (String line : notes.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
      String trimmed = line.trim();
      if (!trimmed.isBlank()) {
        lines.add(trimmed);
      }
    }
    return lines;
  }

  /** 备注这一行是否已经并入 stop 行（CRET/DSTY 指令行，或作为 stop 目标的 DYNAMIC 行），不必再单独渲染。 */
  private static boolean isRenderedInStopLine(String note, Optional<String> directivePrefix) {
    if (directivePrefix.isEmpty()) {
      return false;
    }
    String prefix = directivePrefix.get();
    if (DIRECTIVE_PREFIXES.contains(prefix)) {
      Optional<DirectiveLine> parsed = parseDirectiveLine(note);
      return parsed.isPresent() && parsed.get().prefix().equalsIgnoreCase(prefix);
    }
    String upper = note.toUpperCase(Locale.ROOT);
    return upper.startsWith(prefix + ":") || upper.startsWith(prefix + " ");
  }

  /**
   * 备注里运行时实际生效的 CHANGE 行（规范化后）：第一条内容非空的 CHANGE（与 {@link RouteStopDirectives#target} 同一口径）。 写着空内容的
   * CHANGE 运行时不认，不能把它当成起步线路挪到第一行。
   */
  private Optional<String> firstChangeLine(RouteStop stop) {
    return extractActionLines(stop).stream()
        .filter(line -> startsWithWord(line, "CHANGE"))
        .filter(line -> line.indexOf(':') >= 0 && !line.substring(line.indexOf(':') + 1).isBlank())
        .findFirst();
  }

  /**
   * 构建运行图编辑器的空模板内容。
   *
   * <p>空模板不绑定 routeId：用于“先写草稿/拿来当剪贴板”，以及右键牌子快速收集 nodeId。
   */
  private List<String> buildRouteEditorEmptyPages(LocaleManager locale) {
    if (locale != null) {
      List<String> template = locale.stringList("command.route.editor.book.empty-template");
      if (!template.isEmpty()) {
        return BookLayout.pages(template);
      }
    }

    // 兜底：语言键缺失时仍给出可用帮助。
    List<String> rendered = new ArrayList<>();
    rendered.add("# FetaruteTCAddon 运行图编辑器");
    rendered.add("# 空模板（未绑定班次）");
    rendered.add("#");
    rendered.add("# 用法：每行一个 stop/action（停靠/动作）");
    rendered.add("# stop: 站点 code 或 NodeId");
    rendered.add("# action: CHANGE/DYNAMIC/ACTION（动作标记）");
    rendered.add("# directive: CRET/DSTY <NodeId>（指令）");
    rendered.add("# 修饰: PASS/STOP/TERM, dwell=<秒>");
    rendered.add("#");
    rendered.add("# 右键 waypoint/autostation/depot");
    rendered.add("# 牌子可把 nodeId 追加到末尾（用于快速取点）");
    rendered.add("#");
    rendered.add("# 示例：");
    rendered.add("# PTK");
    rendered.add("# SURN:D:AAA:1");
    rendered.add("# SURN:D:AAA:1:01");
    rendered.add("# SURN:AAA:BBB:1:00");
    rendered.add("# DYNAMIC:SURN:PTK:[1:3]");
    return BookLayout.pages(rendered);
  }

  /**
   * 将一个 RouteStop 渲染为 stop 行（用于编辑器回显）。
   *
   * <p>渲染规则：
   *
   * <ul>
   *   <li>优先从 notes 提取 directive 行（CRET/DSTY/DYNAMIC）
   *   <li>若有 directive，前缀取 directive 类型，target 取 directive 剩余部分
   *   <li>若无 directive，前缀取 passType（PASS/STOP/TERM），target 取 waypointNodeId 或 stationCode
   * </ul>
   *
   * <p>输出示例：
   *
   * <pre>
   * CRET SURN:D:DEPOT:1
   * CRET DYNAMIC:SURN:D:DEPOT:[1:3]
   * DYNAMIC SURN:S:PPK:[1:3]
   * STOP SURN:S:PPK:1 dwell=30
   * </pre>
   */
  private String renderStopLine(StorageProvider provider, UUID operatorId, RouteStop stop) {
    // 从 notes 里提取 directive 行（CRET/DSTY 等）
    // 注意：DYNAMIC 不是 directive prefix，而是 target 的一部分；CHANGE/ACTION 不标识站点，见 renderStopLines
    Optional<String> directiveLine = extractDirectiveLine(stop);
    Optional<String> directivePrefix = resolveDirectivePrefix(stop);

    // prefix 只能是 CRET/DSTY（覆盖 passType），其他情况使用 passType
    String prefix =
        directivePrefix
            .filter(DIRECTIVE_PREFIXES::contains) // 只有 CRET/DSTY 可作为 prefix
            .map(value -> value + " ")
            .orElseGet(
                () ->
                    switch (stop.passType()) {
                      case PASS -> "PASS ";
                      case TERMINATE -> "TERM ";
                      case STOP -> "STOP ";
                    });
    String dwell = stop.dwellSeconds().map(value -> " dwell=" + value).orElse("");

    // 确定 target
    String target;
    if (directiveLine.isPresent()) {
      String line = directiveLine.get();
      // 如果 prefix 是 CRET/DSTY，需要从 line 中去掉该前缀
      if (directivePrefix.isPresent() && DIRECTIVE_PREFIXES.contains(directivePrefix.get())) {
        String prefixPart = directivePrefix.get();
        if (line.toUpperCase(Locale.ROOT).startsWith(prefixPart.toUpperCase(Locale.ROOT))) {
          String remainder = line.substring(prefixPart.length());
          // 去掉分隔符（空格或冒号）
          if (!remainder.isEmpty() && (remainder.charAt(0) == ' ' || remainder.charAt(0) == ':')) {
            remainder = remainder.substring(1);
          }
          target = remainder.isEmpty() ? "<unknown>" : remainder;
        } else {
          target = line;
        }
      } else {
        // DYNAMIC：整行作为 target
        target = line;
      }
    } else {
      target =
          stop.waypointNodeId()
              .filter(s -> !s.isBlank())
              .or(
                  () ->
                      stop.stationId()
                          .flatMap(provider.stations()::findById)
                          .map(Station::code)
                          .filter(s -> !s.isBlank()))
              .orElse("<unknown>");
    }
    return prefix + target + dwell;
  }

  /**
   * 从 stop 的 notes 里提取第一条决定 stop 行目标的 directive 行。
   *
   * <p>支持的 directive 前缀（见 {@link #identifiesStop}）：
   *
   * <ul>
   *   <li>CRET、DSTY（出入库指令）
   *   <li>DYNAMIC（动态站台，代替固定节点）
   * </ul>
   *
   * <p>CHANGE/ACTION 不标识站点，不在此列。
   *
   * <p>返回完整的 directive 行（如 "CRET SURN:D:DEPOT:1" 或 "DYNAMIC:SURN:S:PPK:[1:3]"）。
   */
  private Optional<String> extractDirectiveLine(RouteStop stop) {
    if (stop == null) {
      return Optional.empty();
    }
    for (String line : extractActionLines(stop)) {
      String prefix = firstSegment(line).trim().toUpperCase(Locale.ROOT);
      if (identifiesStop(prefix)) {
        return Optional.of(line);
      }
    }
    return Optional.empty();
  }

  /**
   * 将 route 上下文写入编辑书的 PDC（NBT）。
   *
   * <p>这些字段用于：
   *
   * <ul>
   *   <li>识别“这本书属于哪条 Route”（routeId）
   *   <li>在 define 后归档成书时保留元信息（company/operator/line/route）
   * </ul>
   */
  private void persistBookContext(
      BookMeta meta, Company company, Operator operator, Line line, Route route) {
    PersistentDataContainer container = meta.getPersistentDataContainer();
    container.set(bookEditorMarkerKey, PersistentDataType.BYTE, (byte) 1);
    container.set(bookRouteIdKey, PersistentDataType.STRING, route.id().toString());
    container.set(bookCompanyKey, PersistentDataType.STRING, company.code());
    container.set(bookOperatorKey, PersistentDataType.STRING, operator.code());
    container.set(bookLineKey, PersistentDataType.STRING, line.code());
    container.set(bookRouteCodeKey, PersistentDataType.STRING, route.code());
  }

  /**
   * 从物品的 PDC（NBT）读取运行图编辑器上下文。
   *
   * <p>仅当 {@code route_editor_route_id} 存在且可解析为 UUID 时，才认为这是“插件生成的编辑书/成书”。
   */
  private Optional<RouteBookContext> readBookContext(ItemStack item) {
    if (item == null || item.getType() == Material.AIR) {
      return Optional.empty();
    }
    if (!(item.getItemMeta() instanceof BookMeta meta)) {
      return Optional.empty();
    }
    PersistentDataContainer container = meta.getPersistentDataContainer();
    String routeIdRaw = container.get(bookRouteIdKey, PersistentDataType.STRING);
    if (routeIdRaw == null || routeIdRaw.isBlank()) {
      return Optional.empty();
    }
    Optional<UUID> routeId = tryParseUuid(routeIdRaw);
    if (routeId.isEmpty()) {
      return Optional.empty();
    }
    String company = container.get(bookCompanyKey, PersistentDataType.STRING);
    String operator = container.get(bookOperatorKey, PersistentDataType.STRING);
    String line = container.get(bookLineKey, PersistentDataType.STRING);
    String route = container.get(bookRouteCodeKey, PersistentDataType.STRING);
    Long definedAt = container.get(bookDefinedAtKey, PersistentDataType.LONG);
    return Optional.of(
        new RouteBookContext(
            company == null ? "" : company,
            operator == null ? "" : operator,
            line == null ? "" : line,
            route == null ? "" : route,
            routeId.get(),
            Optional.ofNullable(definedAt)));
  }

  /**
   * 在不同书本类型（书与笔/成书）之间复制上下文。
   *
   * <p>注意：这里只复制我们插件自用的 key，避免污染或覆盖其他插件的数据。
   */
  private void copyBookContext(BookMeta from, BookMeta to) {
    PersistentDataContainer src = from.getPersistentDataContainer();
    PersistentDataContainer dst = to.getPersistentDataContainer();
    Byte marker = src.get(bookEditorMarkerKey, PersistentDataType.BYTE);
    if (marker != null) {
      dst.set(bookEditorMarkerKey, PersistentDataType.BYTE, marker);
    }
    List<NamespacedKey> keys =
        List.of(bookRouteIdKey, bookCompanyKey, bookOperatorKey, bookLineKey, bookRouteCodeKey);
    for (NamespacedKey key : keys) {
      String value = src.get(key, PersistentDataType.STRING);
      if (value != null) {
        dst.set(key, PersistentDataType.STRING, value);
      }
    }
    Long definedAt = src.get(bookDefinedAtKey, PersistentDataType.LONG);
    if (definedAt != null) {
      dst.set(bookDefinedAtKey, PersistentDataType.LONG, definedAt);
    }
  }

  /**
   * 若玩家主手拿着该 route 的编辑书/成书，则在 define 成功后将其归档为成书。
   *
   * <p>归档内容包含：标题（FTA:&lt;OP&gt;:&lt;LINE&gt;:&lt;ROUTE&gt;）、写入时间 lore、以及预载 stops 的书页内容， 方便玩家存档与分享。
   */
  private void archiveBookIfHolding(
      LocaleManager locale,
      Player sender,
      StorageProvider provider,
      ResolvedRoute resolved,
      List<RouteStop> stops) {
    ItemStack item = sender.getInventory().getItemInMainHand();
    if (item.getType() == Material.AIR) {
      return;
    }
    Optional<RouteBookContext> contextOpt = readBookContext(item);
    if (contextOpt.isEmpty()) {
      return;
    }
    RouteBookContext context = contextOpt.get();
    if (!context.routeId().equals(resolved.route().id())) {
      return;
    }
    if (!(item.getItemMeta() instanceof BookMeta meta)) {
      return;
    }

    Instant now = Instant.now();
    // 归档策略：将当前主手替换为成书，并把写入时间写入 PDC，便于玩家留档与追溯。
    ItemStack archived = new ItemStack(Material.WRITTEN_BOOK, 1);
    if (archived.getItemMeta() instanceof BookMeta archivedMeta) {
      copyBookContext(meta, archivedMeta);
      archivedMeta
          .getPersistentDataContainer()
          .set(bookDefinedAtKey, PersistentDataType.LONG, now.toEpochMilli());
      archivedMeta.displayName(
          locale.component(
              "command.route.editor.book.name",
              Map.of("line", resolved.line().code(), "route", resolved.route().code())));
      archivedMeta.lore(
          List.of(
              locale.component("command.route.editor.archived.lore-1"),
              locale.component(
                  "command.route.editor.archived.lore-2", Map.of("when", now.toString()))));
      archivedMeta.setAuthor(sender.getName());
      archivedMeta.setTitle(
          "FTA:"
              + resolved.operator().code()
              + ":"
              + resolved.line().code()
              + ":"
              + resolved.route().code());
      if (!BookLayout.write(
          archivedMeta,
          toComponents(
              buildRouteEditorPages(
                  provider, resolved.operator(), resolved.line(), resolved.route(), stops)),
          sender,
          locale)) {
        return;
      }
      archived.setItemMeta(archivedMeta);
    }

    sender.getInventory().setItemInMainHand(archived);
    sender.sendMessage(locale.component("command.route.editor.archived.success"));
  }

  /**
   * define 后回显解析结果（分页，每页 10 条）。
   *
   * <p>输出使用 hover 展示细节（passType/dwell/station/node），并提供建议命令：
   *
   * <ul>
   *   <li>若站点有坐标：给出 /tp x y z
   *   <li>否则若有 nodeId：给出 /train debug destination &lt;nodeId&gt;
   * </ul>
   */
  private void sendStopDebug(
      LocaleManager locale,
      Player sender,
      StorageProvider provider,
      UUID operatorId,
      List<RouteStop> stops,
      String navCommand) {
    if (stops.isEmpty()) {
      return;
    }
    StopDebugSession session = new StopDebugSession(operatorId, List.copyOf(stops));
    List<DebugStopEntry> entries = buildDebugEntries(locale, provider, session);
    sendStopDebugPage(locale, sender, provider, operatorId, entries, 1, navCommand);
  }

  private void sendStopDebugPage(
      LocaleManager locale,
      Player sender,
      StorageProvider provider,
      UUID operatorId,
      List<DebugStopEntry> entries,
      int page,
      String navCommand) {
    int total = entries.size();
    if (total <= 0) {
      return;
    }

    int pageCount = (total + STOP_DEBUG_PAGE_SIZE - 1) / STOP_DEBUG_PAGE_SIZE;
    int safePage = Math.max(1, Math.min(page, pageCount));
    int start = (safePage - 1) * STOP_DEBUG_PAGE_SIZE;
    int end = Math.min(start + STOP_DEBUG_PAGE_SIZE, total);

    sender.sendMessage(locale.component("command.route.define.debug.header"));
    sender.sendMessage(buildStopDebugNav(locale, safePage, pageCount, navCommand));

    for (int i = start; i < end; i++) {
      DebugStopEntry entry = entries.get(i);
      String index = entry.seq();
      String pass = entry.passLabel();
      String dwellBaseline = entry.dwellBaseline();
      String node = entry.node();
      String stationCode = entry.stationCode();

      String tpCommand =
          resolveTeleportCommand(provider, operatorId, stationCode)
              .orElseGet(
                  () ->
                      node.equals("-")
                          ? ""
                          : CommandUx.quotedCommand("/train debug destination", node));

      // 只有 STOP/TERM 才显示 dwell
      String dwellSuffix = entry.isPass() ? "" : " <gray>dwell=" + dwellBaseline + "</gray>";

      sender.sendMessage(
          locale
              .component(
                  "command.route.define.debug.entry",
                  Map.of(
                      "seq", index,
                      "pass", pass,
                      "target", stationCode.equals("-") ? node : stationCode,
                      "dwell_suffix", dwellSuffix))
              .hoverEvent(
                  HoverEvent.showText(
                      locale.component(
                          "command.route.define.debug.hover",
                          Map.of(
                              "seq",
                              index,
                              "pass",
                              pass,
                              "dwell",
                              dwellBaseline,
                              "station",
                              stationCode,
                              "node",
                              node,
                              "tp",
                              tpCommand)))));
    }
    sender.sendMessage(buildStopDebugNav(locale, safePage, pageCount, navCommand));
  }

  /**
   * debug 输出中的 passType 展示。
   *
   * <p>格式：{@code <passType> <directive>:<target>}，例如 "TERM DYNAMIC:SURC:S:PPK"。
   *
   * <p>CRET/DSTY/DYNAMIC 等是"动作指令"，会附加到 passType 后面显示。首站的有效 CHANGE 是起步线路而不是到站换线，
   * 不作为动作指令显示，而是在末尾标出“起步线路=<运营商>:<线路>”。
   *
   * @param first 是否为停靠表的第一站
   */
  static String resolveStopPassLabel(LocaleManager locale, RouteStop stop, boolean first) {
    if (stop == null) {
      return "-";
    }
    String passTypeLabel = resolvePassTypeShort(stop.passType());
    // 只有有效的 CHANGE 才是起步线路；格式错误的运行时不执行，原样显示以便作者发现
    Optional<RouteLineChanges.LineRef> startLine =
        first ? RouteLineChanges.target(stop) : Optional.empty();
    String label =
        resolveDirectiveLabel(passTypeLabel, stop.notes().orElse(""), startLine.isPresent());
    if (startLine.isEmpty()) {
      return label;
    }
    return label
        + " "
        + locale.text("command.route.define.debug.start-line")
        + "="
        + startLine.get().operatorCode()
        + ":"
        + startLine.get().lineCode();
  }

  /** passType 之后附加备注里第一条动作指令；{@code skipChange} 时先去掉 CHANGE 行（首站的 CHANGE 是起步线路）。 */
  private static String resolveDirectiveLabel(
      String passTypeLabel, String notes, boolean skipChange) {
    String raw = notes == null ? "" : notes.trim();
    if (skipChange) {
      StringBuilder kept = new StringBuilder();
      for (String note : noteLines(raw)) {
        if (!startsWithWord(note, "CHANGE")) {
          kept.append(note).append('\n');
        }
      }
      raw = kept.toString().trim();
    }
    if (raw.isBlank()) {
      return passTypeLabel;
    }
    String upper = raw.toUpperCase(java.util.Locale.ROOT);
    // 按优先级检测 directive 前缀并附加显示
    for (String directive :
        List.of("CRET", "DSTY", "DYNAMIC", "CHANGE", "POWER", "DECP", "COPL", "ACTION")) {
      if (upper.startsWith(directive + " ")
          || upper.startsWith(directive + ":")
          || directive.equals(upper)) {
        // 提取 directive 后面的目标（如 "DYNAMIC:SURC:S:PPK" -> "SURC:S:PPK"）
        String rest = raw.substring(directive.length()).trim();
        if (rest.startsWith(":")) {
          rest = rest.substring(1).trim();
        }
        // 组合格式：TERM DYNAMIC:SURC:S:PPK
        if (rest.isEmpty()) {
          return passTypeLabel + " " + directive;
        }
        return passTypeLabel + " " + directive + ":" + rest;
      }
    }
    return passTypeLabel;
  }

  /** 返回 passType 的简短标签（STOP/PASS/TERM）。 */
  private static String resolvePassTypeShort(RouteStopPassType passType) {
    if (passType == null) {
      return "-";
    }
    return switch (passType) {
      case STOP -> "STOP";
      case PASS -> "PASS";
      case TERMINATE -> "TERM";
    };
  }

  /**
   * 该前缀的指令行是否决定 stop 行写什么目标：CRET/DSTY 自带节点，DYNAMIC 代替固定节点； CHANGE/ACTION 不标识站点，始终作为独立的动作行渲染在 stop
   * 行之外（起步线路的 CHANGE 在首站之前）。
   */
  private static boolean identifiesStop(String prefix) {
    return DIRECTIVE_PREFIXES.contains(prefix) || "DYNAMIC".equals(prefix);
  }

  /**
   * 从 stop 的 notes 里提取 directive 前缀。
   *
   * <p>返回的前缀可能是：
   *
   * <ul>
   *   <li>CRET/DSTY：出入库指令（会覆盖 passType 显示）
   *   <li>DYNAMIC：动态站台（作为 target 的一部分，不覆盖 passType）
   * </ul>
   *
   * <p>CHANGE/ACTION 不标识站点，不会返回。
   *
   * <p>调用方需根据业务逻辑判断是否用作 prefix 替换 passType。
   */
  private Optional<String> resolveDirectivePrefix(RouteStop stop) {
    if (stop == null) {
      return Optional.empty();
    }
    for (String line : extractActionLines(stop)) {
      String prefix = firstSegment(line).trim().toUpperCase(Locale.ROOT);
      if (identifiesStop(prefix)) {
        return Optional.of(prefix);
      }
    }
    return Optional.empty();
  }

  /** 定义后回显和直接查询都翻到同一条只读调试命令，编码中的空格、冒号和引号按原值传递。 */
  private static String stopDebugCommand(ResolvedRoute resolved) {
    return CommandUx.quotedCommand(
        "/fta route debug",
        resolved.company().code(),
        resolved.operator().code(),
        resolved.line().code(),
        resolved.route().code());
  }

  private Component buildStopDebugNav(
      LocaleManager locale, int page, int pageCount, String navCommand) {
    Component pageText =
        locale.component(
            "command.route.define.debug.page",
            Map.of("page", String.valueOf(page), "pages", String.valueOf(pageCount)));
    return CommandUx.actions(
        pageText,
        CommandUx.pageNavigation(
            locale, "command.route.define.debug.nav", navCommand, page, pageCount));
  }

  private List<DebugStopEntry> buildDebugEntries(
      LocaleManager locale, StorageProvider provider, StopDebugSession session) {
    List<RouteStop> stops = session.stops();
    if (stops.isEmpty()) {
      return List.of();
    }
    List<DebugStopEntry> entries = new ArrayList<>();
    RailGraphPathFinder pathFinder = new RailGraphPathFinder();
    for (int i = 0; i < stops.size(); i++) {
      RouteStop stop = stops.get(i);
      entries.add(
          toDebugEntry(locale, provider, stop, String.valueOf(stop.sequence()), i == 0, false));
      if (i >= stops.size() - 1) {
        continue;
      }
      Optional<NodeId> fromOpt = RouteStopResolver.resolveNodeId(provider, stop);
      Optional<NodeId> toOpt = RouteStopResolver.resolveNodeId(provider, stops.get(i + 1));
      if (fromOpt.isEmpty() || toOpt.isEmpty()) {
        continue;
      }
      Optional<List<NodeId>> pathOpt =
          findShortestPathNodes(pathFinder, fromOpt.get(), toOpt.get());
      if (pathOpt.isEmpty()) {
        continue;
      }
      List<NodeId> nodes = pathOpt.get();
      if (nodes.size() <= 2) {
        continue;
      }
      for (int idx = 1; idx < nodes.size() - 1; idx++) {
        String seq = stop.sequence() + "." + idx;
        entries.add(toPathDebugEntry(nodes.get(idx), seq));
      }
    }
    return entries;
  }

  private DebugStopEntry toDebugEntry(
      LocaleManager locale,
      StorageProvider provider,
      RouteStop stop,
      String seq,
      boolean first,
      boolean expanded) {
    String passLabel = expanded ? "PASS (path)" : resolveStopPassLabel(locale, stop, first);
    String dwellBaseline = stop.dwellSeconds().map(String::valueOf).orElse("-");
    boolean isPass = expanded || stop.passType() == RouteStopPassType.PASS;

    // 对于 DYNAMIC stop，从 notes 中提取显示信息
    Optional<DynamicSpec> dynamicSpec = extractDynamicSpec(stop);
    String node;
    String stationCode;
    if (dynamicSpec.isPresent()) {
      DynamicSpec spec = dynamicSpec.get();
      node = "DYNAMIC:" + spec.payload();
      stationCode = spec.nodeName();
    } else {
      node = stop.waypointNodeId().orElse("-");
      stationCode =
          stop.stationId()
              .flatMap(provider.stations()::findById)
              .map(Station::code)
              .orElseGet(
                  () ->
                      stop.waypointNodeId()
                          .flatMap(id -> tryExtractStationCodeFromNodeId(id, true))
                          .orElse("-"));
    }
    return new DebugStopEntry(seq, passLabel, dwellBaseline, node, stationCode, expanded, isPass);
  }

  private DebugStopEntry toPathDebugEntry(NodeId node, String seq) {
    String nodeValue = node == null ? "-" : node.value();
    String stationCode =
        node == null ? "-" : tryExtractStationCodeFromNodeId(node.value(), true).orElse("-");
    return new DebugStopEntry(seq, "PASS (path)", "-", nodeValue, stationCode, true, true);
  }

  private Optional<List<NodeId>> findShortestPathNodes(
      RailGraphPathFinder pathFinder, NodeId from, NodeId to) {
    if (plugin.getRailGraphService() == null || pathFinder == null) {
      return Optional.empty();
    }
    Optional<UUID> worldOpt =
        plugin.getRailGraphService().findNetworkWorldForConnectedPair(from, to);
    if (worldOpt.isEmpty()) {
      return Optional.empty();
    }
    Optional<org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService.RailGraphSnapshot>
        snapshotOpt = plugin.getRailGraphService().getNetworkSnapshot(worldOpt.get());
    if (snapshotOpt.isEmpty() || snapshotOpt.get().graph() == null) {
      return Optional.empty();
    }
    org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph graph = snapshotOpt.get().graph();
    return pathFinder
        .shortestPath(graph, from, to, RailGraphPathFinder.Options.shortestDistance())
        .map(path -> path.nodes());
  }

  /**
   * define/debug 回显的“上下文态”。
   *
   * <p>仅用于生成调试回显，不写入存储。
   */
  private record StopDebugSession(UUID operatorId, List<RouteStop> stops) {
    StopDebugSession {
      Objects.requireNonNull(operatorId, "operatorId");
      stops = stops == null ? List.of() : List.copyOf(stops);
    }
  }

  private record DebugStopEntry(
      String seq,
      String passLabel,
      String dwellBaseline,
      String node,
      String stationCode,
      boolean expanded,
      boolean isPass) {}

  /**
   * 根据 stationCode 解析可用的传送命令。
   *
   * <p>当前仅输出坐标 tp（不包含 world），避免跨世界误传送；后续可根据 world 字段扩展为 /execute in 或显式 world 传送。
   */
  private Optional<String> resolveTeleportCommand(
      StorageProvider provider, UUID operatorId, String stationCode) {
    if (stationCode == null || stationCode.isBlank() || stationCode.equals("-")) {
      return Optional.empty();
    }
    Optional<Station> stationOpt =
        provider.stations().findByOperatorAndCode(operatorId, stationCode);
    if (stationOpt.isEmpty()) {
      return Optional.empty();
    }
    Station station = stationOpt.get();
    if (station.world().isEmpty() || station.location().isEmpty()) {
      return Optional.empty();
    }
    var loc = station.location().get();
    return Optional.of(
        "/tp "
            + formatTpNumber(loc.x())
            + " "
            + formatTpNumber(loc.y())
            + " "
            + formatTpNumber(loc.z()));
  }

  private String formatTpNumber(double value) {
    return String.format(Locale.ROOT, "%.2f", value);
  }

  /**
   * 从 NodeId 中尝试推导站点 code（用于 debug 回显）。
   *
   * <p>仅支持 4 段格式（Operator:S:Station:Track），因为这类节点天然绑定某个站点；区间点/其他节点无法可靠推导。
   */
  private Optional<String> tryExtractStationCodeFromNodeId(String nodeIdRaw, boolean onlyStation) {
    if (nodeIdRaw == null) {
      return Optional.empty();
    }
    String[] segments = nodeIdRaw.trim().split(":");
    if (segments.length != 4) {
      return Optional.empty();
    }
    String second = segments[1].trim();
    if (second.isEmpty()) {
      return Optional.empty();
    }
    if (onlyStation && !"S".equalsIgnoreCase(second)) {
      return Optional.empty();
    }
    String name = segments[2].trim();
    if (name.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(name);
  }

  /** 将字符串安全解析为 UUID，用于从 PDC 中读取 routeId。 */
  private Optional<UUID> tryParseUuid(String raw) {
    try {
      return Optional.of(UUID.fromString(raw));
    } catch (IllegalArgumentException ex) {
      return Optional.empty();
    }
  }

  /** 解析 {@code true/false/yes/no/1/0}，用于命令行布尔参数。 */
  private static Optional<Boolean> parseBooleanToken(String raw) {
    if (raw == null) {
      return Optional.empty();
    }
    String t = raw.trim().toLowerCase(java.util.Locale.ROOT);
    if (t.isEmpty()) {
      return Optional.empty();
    }
    return switch (t) {
      case "true", "yes", "y", "1" -> Optional.of(true);
      case "false", "no", "n", "0" -> Optional.of(false);
      default -> Optional.empty();
    };
  }

  private static String normalizeSpawnPattern(String raw) {
    if (raw == null) {
      return null;
    }
    String trimmed = raw.trim();
    if (trimmed.length() >= 2) {
      char first = trimmed.charAt(0);
      char last = trimmed.charAt(trimmed.length() - 1);
      if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
        trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
      }
    }
    return trimmed.isBlank() ? null : trimmed;
  }

  /** 归一化交路组名：去除首尾空白，空串返回 {@code null} 表示清除。 */
  private static String normalizeSpawnGroup(String raw) {
    if (raw == null) {
      return null;
    }
    String trimmed = raw.trim();
    if (trimmed.length() >= 2) {
      char first = trimmed.charAt(0);
      char last = trimmed.charAt(trimmed.length() - 1);
      if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
        trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
      }
    }
    return trimmed.isBlank() ? null : trimmed;
  }

  /**
   * 把 {@code <company>/<operator>/<line>/<route>} 写进 metadata；格式不对时提示并返回 false。
   *
   * <p>只校验格式不校验存在：被引用的线路可能属于别的 company，此时写入者未必有读它的权限，存在与否留给编表时报告。
   */
  private static boolean putTimetableRouteRef(
      CommandSender sender,
      LocaleManager locale,
      Map<String, Object> metadata,
      String key,
      String raw) {
    Optional<TimetableRouteMetadata.RouteRef> ref = TimetableRouteMetadata.parse(raw);
    if (ref.isEmpty()) {
      sender.sendMessage(
          locale.component(
              "command.route.timetable-route.invalid", Map.of("value", String.valueOf(raw))));
      return false;
    }
    metadata.put(key, ref.get().format());
    return true;
  }

  /** 从 route metadata 读取交路组。 */
  private static Optional<String> readSpawnGroup(Map<String, Object> metadata) {
    if (metadata == null || metadata.isEmpty()) {
      return Optional.empty();
    }
    Object raw = metadata.get("spawn_group");
    if (raw == null) {
      return Optional.empty();
    }
    String group = String.valueOf(raw).trim();
    return group.isBlank() ? Optional.empty() : Optional.of(group);
  }

  /** 从 metadata 中读取布尔值，支持 boolean 与 true/false 字符串。 */
  private static Optional<Boolean> readBoolean(Map<String, Object> metadata, String key) {
    if (metadata == null || metadata.isEmpty() || key == null || key.isBlank()) {
      return Optional.empty();
    }
    Object raw = metadata.get(key);
    if (raw instanceof Boolean value) {
      return Optional.of(value);
    }
    if (raw instanceof String text) {
      String normalized = text.trim().toLowerCase(Locale.ROOT);
      if ("true".equals(normalized)) {
        return Optional.of(true);
      }
      if ("false".equals(normalized)) {
        return Optional.of(false);
      }
    }
    return Optional.empty();
  }

  /**
   * 从 route metadata 读取交路组基线秒数。
   *
   * <p>优先读取 {@code spawn_group_baseline_sec}，兼容旧别名 {@code spawn_group_baseline}。
   */
  private static Optional<Integer> readSpawnGroupBaselineSeconds(Map<String, Object> metadata) {
    Optional<Integer> canonical = readPositiveInt(metadata, "spawn_group_baseline_sec");
    if (canonical.isPresent()) {
      return canonical;
    }
    return readPositiveInt(metadata, "spawn_group_baseline");
  }

  /**
   * 读取 Route 的交路基线秒数。
   *
   * <p>优先使用 line.metadata 中的显式交路组 baseline；当组未配置时兼容读取旧的 route metadata 字段。
   */
  private static Optional<Integer> resolveSpawnGroupBaselineSeconds(Line line, Route route) {
    if (line != null && route != null) {
      Optional<String> group = readSpawnGroup(route.metadata());
      if (group.isPresent()) {
        Optional<Integer> fromLine =
            LineSpawnMetadata.parseGroupBaseline(line.metadata(), group.get());
        if (fromLine.isPresent()) {
          return fromLine;
        }
      }
    }
    if (route == null) {
      return Optional.empty();
    }
    return readSpawnGroupBaselineSeconds(route.metadata());
  }

  /** 将交路组配置写回到 Line.metadata（空列表时移除字段）。 */
  private static Line withSpawnGroups(Line line, List<SpawnGroup> groups) {
    if (line == null) {
      throw new IllegalArgumentException("line");
    }
    Map<String, Object> metadata = new java.util.HashMap<>(line.metadata());
    List<Map<String, Object>> encoded = LineSpawnMetadata.toGroupMetadata(groups);
    if (encoded.isEmpty()) {
      metadata.remove(LineSpawnMetadata.KEY_GROUPS);
    } else {
      metadata.put(LineSpawnMetadata.KEY_GROUPS, encoded);
    }
    return new Line(
        line.id(),
        line.code(),
        line.operatorId(),
        line.name(),
        line.secondaryName(),
        line.serviceType(),
        line.color(),
        line.status(),
        line.spawnFreqBaselineSec(),
        metadata,
        line.createdAt(),
        Instant.now());
  }

  private static Optional<Integer> readPositiveInt(Map<String, Object> metadata, String key) {
    if (metadata == null || metadata.isEmpty() || key == null || key.isBlank()) {
      return Optional.empty();
    }
    Object raw = metadata.get(key);
    if (raw instanceof Number number) {
      int value = number.intValue();
      return value > 0 ? Optional.of(value) : Optional.empty();
    }
    if (raw instanceof String text) {
      String trimmed = text.trim();
      if (trimmed.isEmpty()) {
        return Optional.empty();
      }
      try {
        int value = Integer.parseInt(trimmed);
        return value > 0 ? Optional.of(value) : Optional.empty();
      } catch (NumberFormatException ignored) {
        return Optional.empty();
      }
    }
    return Optional.empty();
  }

  /**
   * 运行图编辑器的书本上下文。
   *
   * <p>其中 routeId 是唯一可信的绑定键；company/operator/line/routeCode 用于展示与归档。
   */
  private record RouteBookContext(
      String companyCode,
      String operatorCode,
      String lineCode,
      String routeCode,
      UUID routeId,
      Optional<Long> definedAtEpochMilli) {}

  private List<Component> toComponents(List<String> pages) {
    List<Component> components = new ArrayList<>(pages.size());
    for (String page : pages) {
      components.add(Component.text(page == null ? "" : page));
    }
    return components;
  }

  /**
   * 显示 Route 在图中扩展后的实际路径。
   *
   * <p>当 waypoints 中相邻节点没有直连边时，会用最短路填充中间节点。此方法展示填充后的完整路径， 帮助用户诊断"绕远路"问题。
   */
  private void sendExpandedPath(LocaleManager locale, Player sender, RouteDefinition definition) {
    List<NodeId> waypoints = definition.waypoints();
    if (waypoints.isEmpty()) {
      sender.sendMessage(
          locale.component(
              "command.route.path.empty-waypoints", Map.of("route", definition.id().value())));
      return;
    }

    // 查找可用的图快照（按路径第一个节点所在世界）
    var graphService = plugin.getRailGraphService();
    if (graphService == null) {
      sender.sendMessage(locale.component("command.route.path.no-graph"));
      return;
    }
    Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
        graphService.findNetworkWorldForPath(waypoints).flatMap(graphService::getNetworkSnapshot);
    if (snapshotOpt.isEmpty()) {
      sender.sendMessage(
          locale.component(
              "command.route.path.no-graph-for-route", Map.of("route", definition.id().value())));
      return;
    }
    RailGraph graph = snapshotOpt.get().graph();

    sender.sendMessage(
        locale.component("command.route.path.header", Map.of("route", definition.id().value())));

    // 逐段扩展并显示
    RailGraphPathFinder pathFinder = new RailGraphPathFinder();
    List<NodeId> expandedPath = new ArrayList<>();
    expandedPath.add(waypoints.get(0));

    boolean hasDetour = false;
    int totalBlocks = 0;

    for (int i = 0; i < waypoints.size() - 1; i++) {
      NodeId from = waypoints.get(i);
      NodeId to = waypoints.get(i + 1);

      // 检查是否有直连边
      Optional<RailEdge> directEdge = findEdge(graph, from, to);
      if (directEdge.isPresent()) {
        // 直连：显示正常
        int len = directEdge.get().lengthBlocks();
        totalBlocks += len;
        sender.sendMessage(
            locale.component(
                "command.route.path.direct",
                Map.of("from", from.value(), "to", to.value(), "len", String.valueOf(len))));
        expandedPath.add(to);
      } else {
        // 需要最短路填充
        Optional<RailGraphPath> pathOpt =
            pathFinder.shortestPath(
                graph, from, to, RailGraphPathFinder.Options.shortestDistance());
        if (pathOpt.isEmpty()) {
          sender.sendMessage(
              locale.component(
                  "command.route.path.unreachable",
                  Map.of("from", from.value(), "to", to.value())));
          continue;
        }

        RailGraphPath detourPath = pathOpt.get();
        List<NodeId> detourNodes = detourPath.nodes();
        int detourLen = (int) detourPath.totalLengthBlocks();
        totalBlocks += detourLen;

        // 标记为绕行
        hasDetour = true;
        sender.sendMessage(
            locale.component(
                "command.route.path.detour-header",
                Map.of(
                    "from",
                    from.value(),
                    "to",
                    to.value(),
                    "len",
                    String.valueOf(detourLen),
                    "hops",
                    String.valueOf(detourNodes.size() - 1))));

        // 显示绕行路径中的每一步
        for (int j = 1; j < detourNodes.size(); j++) {
          NodeId step = detourNodes.get(j);
          expandedPath.add(step);
          sender.sendMessage(
              locale.component("command.route.path.detour-step", Map.of("node", step.value())));
        }
      }
    }

    // 总结
    sender.sendMessage(
        locale.component(
            "command.route.path.summary",
            Map.of(
                "total_blocks",
                String.valueOf(totalBlocks),
                "original_count",
                String.valueOf(waypoints.size()),
                "expanded_count",
                String.valueOf(expandedPath.size()),
                "has_detour",
                hasDetour ? locale.text("common.yes") : locale.text("common.no"))));
  }

  private Optional<RailEdge> findEdge(RailGraph graph, NodeId from, NodeId to) {
    if (graph == null || from == null || to == null) {
      return Optional.empty();
    }
    return graph.edgesFrom(from).stream()
        .filter(
            e ->
                e.from().equals(from) && e.to().equals(to)
                    || e.from().equals(to) && e.to().equals(from))
        .findFirst();
  }
}

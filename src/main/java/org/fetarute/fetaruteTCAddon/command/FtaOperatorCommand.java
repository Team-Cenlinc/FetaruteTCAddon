package org.fetarute.fetaruteTCAddon.command;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.api.CompanyQueryService;
import org.fetarute.fetaruteTCAddon.company.model.Company;
import org.fetarute.fetaruteTCAddon.company.model.CompanyMember;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.model.PlayerIdentity;
import org.fetarute.fetaruteTCAddon.company.repository.OperatorRepository.DuplicateCodeException;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.context.CommandInput;
import org.incendo.cloud.parser.flag.CommandFlag;
import org.incendo.cloud.parser.standard.IntegerParser;
import org.incendo.cloud.parser.standard.StringParser;
import org.incendo.cloud.suggestion.SuggestionProvider;

/**
 * 运营商管理命令入口：/fta operator ...
 *
 * <p>使用 {@code set --name} 修改展示名，使用 {@code recode} 预览并确认全服唯一代码的变更。
 */
public final class FtaOperatorCommand {

  private final FetaruteTCAddon plugin;
  private static final int SUGGESTION_LIMIT = 20;

  public FtaOperatorCommand(FetaruteTCAddon plugin) {
    this.plugin = Objects.requireNonNull(plugin, "plugin");
  }

  public void register(CommandManager<CommandSender> manager) {
    CommandFlag<Void> confirmFlag = CommandFlag.builder("confirm").build();
    SuggestionProvider<CommandSender> companySuggestions = companySuggestions();
    SuggestionProvider<CommandSender> codeSuggestions = placeholderSuggestion("<code>");
    SuggestionProvider<CommandSender> nameSuggestions = placeholderSuggestion("\"<name>\"");
    SuggestionProvider<CommandSender> secondarySuggestions =
        placeholderSuggestion("\"<secondaryName>\"");
    SuggestionProvider<CommandSender> operatorSuggestions = operatorSuggestions();
    var nameFlag =
        CommandFlag.builder("name").withComponent(StringParser.quotedStringParser()).build();
    var secondaryFlag =
        CommandFlag.builder("secondary")
            .withAliases("s")
            .withComponent(StringParser.quotedStringParser())
            .build();
    var colorFlag = CommandFlag.builder("color").withComponent(StringParser.stringParser()).build();
    var priorityFlag =
        CommandFlag.builder("priority").withComponent(IntegerParser.integerParser()).build();
    var descFlag =
        CommandFlag.builder("desc")
            .withAliases("d")
            .withComponent(StringParser.quotedStringParser())
            .build();

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("operator")
            .literal("create")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("code", StringParser.stringParser(), codeSuggestions)
            .required("name", StringParser.quotedStringParser(), nameSuggestions)
            .optional("secondaryName", StringParser.quotedStringParser(), secondarySuggestions)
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

                  String companyArg = ((String) ctx.get("company")).trim();
                  Optional<Company> companyOpt = query.findCompany(companyArg);
                  if (companyOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.company.info.not-found", Map.of("company", companyArg)));
                    return;
                  }
                  Company company = companyOpt.get();
                  if (!canManageCompany(sender, provider, company.id())) {
                    sender.sendMessage(locale.component("error.no-permission"));
                    return;
                  }

                  String code = ((String) ctx.get("code")).trim();
                  if (!Operator.validCode(code)) {
                    sender.sendMessage(locale.component("command.operator.recode.invalid"));
                    return;
                  }
                  String name = ((String) ctx.get("name")).trim();
                  String secondaryName =
                      ctx.optional("secondaryName").map(String.class::cast).orElse(null);

                  Instant now = Instant.now();
                  Operator operator =
                      new Operator(
                          UUID.randomUUID(),
                          code,
                          company.id(),
                          name,
                          Optional.ofNullable(secondaryName),
                          Optional.empty(),
                          0,
                          Optional.empty(),
                          Map.of(),
                          now,
                          now);
                  try {
                    provider.operators().save(operator);
                  } catch (DuplicateCodeException taken) {
                    sender.sendMessage(
                        locale.component("command.operator.create.exists", Map.of("code", code)));
                    return;
                  }
                  plugin.refreshStationDirectory();
                  plugin.refreshControlZones();
                  sender.sendMessage(
                      locale.component(
                          "command.operator.create.success",
                          Map.of("code", operator.code(), "company", company.code())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("operator")
            .literal("list")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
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

                  String companyArg = ((String) ctx.get("company")).trim();
                  Optional<Company> companyOpt = query.findCompany(companyArg);
                  if (companyOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.company.info.not-found", Map.of("company", companyArg)));
                    return;
                  }
                  Company company = companyOpt.get();
                  if (!canReadCompany(sender, provider, company.id())) {
                    sender.sendMessage(locale.component("error.no-permission"));
                    return;
                  }

                  sender.sendMessage(
                      locale.component(
                          "command.operator.list.header", Map.of("company", company.code())));
                  // 列出运营商基础信息，并用 hover 补充详情。
                  var operators = provider.operators().listByCompany(company.id());
                  if (operators.isEmpty()) {
                    sender.sendMessage(locale.component("command.operator.list.empty"));
                    return;
                  }
                  for (Operator operator : operators) {
                    String secondary =
                        operator.secondaryName().filter(s -> !s.isBlank()).orElse("-");
                    String color = operator.colorTheme().filter(s -> !s.isBlank()).orElse("-");
                    String desc = operator.description().filter(s -> !s.isBlank()).orElse("-");
                    String priority = String.valueOf(operator.priority());
                    sender.sendMessage(
                        locale
                            .component(
                                "command.operator.list.entry",
                                Map.of(
                                    "code",
                                    operator.code(),
                                    "name",
                                    operator.name(),
                                    "priority",
                                    priority))
                            .hoverEvent(
                                HoverEvent.showText(
                                    locale.component(
                                        "command.operator.list.hover-entry",
                                        Map.of(
                                            "code",
                                            operator.code(),
                                            "name",
                                            operator.name(),
                                            "secondary",
                                            secondary,
                                            "color",
                                            color,
                                            "priority",
                                            priority,
                                            "desc",
                                            desc)))));
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("operator")
            .literal("set")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .flag(nameFlag)
            .flag(secondaryFlag)
            .flag(colorFlag)
            .flag(priorityFlag)
            .flag(descFlag)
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

                  String companyArg = ((String) ctx.get("company")).trim();
                  Optional<Company> companyOpt = query.findCompany(companyArg);
                  if (companyOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.company.info.not-found", Map.of("company", companyArg)));
                    return;
                  }
                  Company company = companyOpt.get();
                  if (!canManageCompany(sender, provider, company.id())) {
                    sender.sendMessage(locale.component("error.no-permission"));
                    return;
                  }

                  String operatorArg = ((String) ctx.get("operator")).trim();
                  Optional<Operator> operatorOpt =
                      tryFindOperator(provider, company.id(), operatorArg);
                  if (operatorOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.operator.not-found", Map.of("operator", operatorArg)));
                    return;
                  }
                  Operator operator = operatorOpt.get();

                  var flags = ctx.flags();

                  boolean any =
                      flags.hasFlag(nameFlag)
                          || flags.hasFlag(secondaryFlag)
                          || flags.hasFlag(colorFlag)
                          || flags.hasFlag(priorityFlag)
                          || flags.hasFlag(descFlag);
                  // 未提供任何可更新字段时直接提示，避免无意义写入。
                  if (!any) {
                    sender.sendMessage(locale.component("command.operator.set.noop"));
                    return;
                  }

                  String name = flags.getValue(nameFlag, operator.name());
                  if (name != null) {
                    name = name.trim();
                  }
                  if (name == null || name.isBlank()) {
                    name = operator.name();
                  }
                  String secondary =
                      flags.getValue(secondaryFlag, operator.secondaryName().orElse(null));
                  if (secondary != null) {
                    secondary = secondary.trim();
                  }
                  String color = flags.getValue(colorFlag, operator.colorTheme().orElse(null));
                  if (color != null) {
                    color = color.trim();
                  }
                  Integer priorityRaw = flags.getValue(priorityFlag, operator.priority());
                  int priority = priorityRaw == null ? operator.priority() : priorityRaw;
                  String desc = flags.getValue(descFlag, operator.description().orElse(null));
                  if (desc != null) {
                    desc = desc.trim();
                  }

                  Operator updated =
                      new Operator(
                          operator.id(),
                          operator.code(),
                          operator.companyId(),
                          name,
                          Optional.ofNullable(secondary),
                          Optional.ofNullable(color),
                          priority,
                          Optional.ofNullable(desc),
                          operator.metadata(),
                          operator.createdAt(),
                          Instant.now());
                  // 仅替换变更字段，其他信息保持不变。
                  provider.operators().save(updated);
                  plugin.refreshStationDirectory();
                  plugin.refreshControlZones();
                  sender.sendMessage(
                      locale.component(
                          "command.operator.set.success", Map.of("code", operator.code())));
                }));

    var recode = new OperatorRecodeCommand(plugin);
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("operator")
            .literal(OperatorRecodeCommand.SUBCOMMAND)
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.stringParser(), operatorSuggestions)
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
                                  ctx.get("newCode"),
                                  ctx.flags().isPresent(confirmFlag)));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("operator")
            .literal("delete")
            .senderType(Player.class)
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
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

                  String companyArg = ((String) ctx.get("company")).trim();
                  Optional<Company> companyOpt = query.findCompany(companyArg);
                  if (companyOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.company.info.not-found", Map.of("company", companyArg)));
                    return;
                  }
                  Company company = companyOpt.get();
                  if (!canManageCompany(sender, provider, company.id())) {
                    sender.sendMessage(locale.component("error.no-permission"));
                    return;
                  }

                  String operatorArg = ((String) ctx.get("operator")).trim();
                  Optional<Operator> operatorOpt =
                      tryFindOperator(provider, company.id(), operatorArg);
                  if (operatorOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.operator.not-found", Map.of("operator", operatorArg)));
                    return;
                  }
                  Operator operator = operatorOpt.get();
                  // 删除运营商后不再可用于线路与站点配置。
                  provider.operators().delete(operator.id());
                  plugin.refreshStationDirectory();
                  plugin.refreshControlZones();
                  sender.sendMessage(
                      locale.component(
                          "command.operator.delete.success", Map.of("code", operator.code())));
                }));
  }

  private Optional<StorageProvider> readyProvider(CommandSender sender) {
    return CommandStorageProviders.readyProvider(sender, plugin);
  }

  private Optional<StorageProvider> providerIfReady() {
    return CommandStorageProviders.providerIfReady(plugin);
  }

  private boolean canReadCompany(CommandSender sender, StorageProvider provider, UUID companyId) {
    return CompanyAccessChecker.canReadCompany(sender, provider, companyId);
  }

  private boolean canManageCompany(CommandSender sender, StorageProvider provider, UUID companyId) {
    return CompanyAccessChecker.canManageCompany(sender, provider, companyId);
  }

  private Optional<Operator> tryFindOperator(
      StorageProvider provider, UUID companyId, String codeOrId) {
    return new CompanyQueryService(provider).findOperator(companyId, codeOrId);
  }

  private SuggestionProvider<CommandSender> placeholderSuggestion(String placeholder) {
    return SuggestionProvider.suggestingStrings(placeholder);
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
          if (!ctx.sender().hasPermission("fetarute.admin")) {
            if (!(ctx.sender() instanceof Player player)) {
              return suggestions;
            }
            Optional<PlayerIdentity> identityOpt =
                provider.playerIdentities().findByPlayerUuid(player.getUniqueId());
            if (identityOpt.isEmpty()) {
              return suggestions;
            }
            if (provider
                .companyMembers()
                .findMembership(company.id(), identityOpt.get().id())
                .isEmpty()) {
              return suggestions;
            }
          }
          provider.operators().listByCompany(company.id()).stream()
              .map(Operator::code)
              .filter(Objects::nonNull)
              .map(String::trim)
              .filter(code -> !code.isBlank())
              .filter(code -> code.toLowerCase(Locale.ROOT).startsWith(prefix))
              .distinct()
              .limit(SUGGESTION_LIMIT)
              .forEach(suggestions::add);
          return suggestions;
        });
  }

  private SuggestionProvider<CommandSender> companySuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = normalizePrefix(input);
          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank()) {
            suggestions.add("<company>");
          }
          suggestions.addAll(listCompanyCodes(ctx.sender(), prefix));
          return suggestions;
        });
  }

  private static String normalizePrefix(CommandInput input) {
    if (input == null) {
      return "";
    }
    return input.lastRemainingToken().trim().toLowerCase(Locale.ROOT);
  }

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
}

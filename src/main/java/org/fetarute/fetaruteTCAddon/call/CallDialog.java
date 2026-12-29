package org.fetarute.fetaruteTCAddon.call;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.display.pids.PidsStationKey;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;

/**
 * 叫车对话框：按方向列出能叫的车，可叫的按钮写约几分钟到站，叫不了的灰字、点了在聊天栏说原因。
 *
 * <p>回调只捕获插件与动作本身，执行时回到主线程、现取当前的叫车服务（重载后照样能用）。
 */
public final class CallDialog {

  private static final int BODY_WIDTH = 360;
  private static final int BUTTON_WIDTH = 360;
  private static final int MAX_OPTIONS = 12;
  private static final Duration CALLBACK_LIFETIME = Duration.ofMinutes(5);
  private static final Duration CANCEL_LIFETIME = Duration.ofMinutes(15);

  private CallDialog() {}

  /**
   * 打开叫车对话框。
   *
   * @param plugin 插件
   * @param player 玩家
   * @param station 车站
   * @param platforms 屏幕绑定的站台；空表示全站
   */
  public static void open(
      FetaruteTCAddon plugin, Player player, PidsStationKey station, Set<String> platforms) {
    open(plugin, player, station, platforms, false);
  }

  /**
   * 同上。
   *
   * @param quietWhenNone 本站没有能叫的车时不提示（右键站台屏：大多数车站不开放叫车，不能每点一下都说一句）
   */
  public static void open(
      FetaruteTCAddon plugin,
      Player player,
      PidsStationKey station,
      Set<String> platforms,
      boolean quietWhenNone) {
    Optional<CallService> serviceOpt = plugin.getCallService();
    LocaleManager locale = plugin.getLocaleManager();
    if (serviceOpt.isEmpty()) {
      player.sendMessage(locale.component("call.error"));
      return;
    }
    CallService calls = serviceOpt.get();
    var menu = CallMenu.single(calls.stationName(station), station, platforms);
    show(plugin, player, calls, menu, quietWhenNone, 0);
  }

  /** 右键按屏幕范围查询，按住右键时沿用玩家节流，避免反复排车源。 */
  public static void openScreen(FetaruteTCAddon plugin, Player player, UUID screenId) {
    if (!player.hasPermission(CallService.PERMISSION)) {
      return;
    }
    CallMenu.screen(plugin, screenId)
        .ifPresent(
            menu ->
                plugin
                    .getCallService()
                    .filter(calls -> calls.dialogAllowed(player.getUniqueId(), Instant.now()))
                    .ifPresent(calls -> show(plugin, player, calls, menu, true, 0)));
  }

  private static void show(
      FetaruteTCAddon plugin,
      Player player,
      CallService service,
      CallMenu menu,
      boolean quietWhenNone,
      int requestedPage) {
    LocaleManager locale = plugin.getLocaleManager();
    var choices = menu.choices(service, player.getUniqueId(), Instant.now());
    if (choices.isEmpty()) {
      if (!quietWhenNone) {
        player.sendMessage(locale.component("call.none", Map.of("station", menu.name())));
      }
      return;
    }
    boolean grouped = choices.getFirst().target().area().isPresent();
    boolean platformPrefix =
        grouped
            || choices.stream()
                    .map(choice -> choice.option().direction().platformLabel())
                    .distinct()
                    .limit(2)
                    .count()
                > 1;
    int lastPage = (choices.size() - 1) / MAX_OPTIONS;
    int page = Math.min(requestedPage, lastPage);
    int first = page * MAX_OPTIONS;
    List<ActionButton> buttons = new ArrayList<>();
    for (var choice : choices.subList(first, Math.min(first + MAX_OPTIONS, choices.size()))) {
      buttons.add(button(plugin, locale, service, menu.screenId(), choice, platformPrefix));
    }
    if (page > 0) {
      buttons.add(navigate(plugin, menu, "call.dialog.previous", page - 1));
    }
    if (page < lastPage) {
      buttons.add(navigate(plugin, menu, "call.dialog.next", page + 1));
    }
    var platforms = choices.getFirst().target().scope().platforms();
    Component title =
        grouped || platforms.isEmpty()
            ? locale.component("call.dialog.title", Map.of("station", menu.name()))
            : locale.component(
                "call.dialog.title-platforms",
                Map.of(
                    "station",
                    menu.name(),
                    "platforms",
                    String.join("/", new TreeSet<>(platforms))));
    ActionButton close =
        ActionButton.create(locale.component("call.dialog.close"), null, BUTTON_WIDTH, null);
    Dialog dialog =
        Dialog.create(
            factory ->
                factory
                    .empty()
                    .base(
                        DialogBase.builder(title)
                            .canCloseWithEscape(true)
                            .pause(false)
                            .afterAction(DialogBase.DialogAfterAction.CLOSE)
                            .body(
                                List.of(
                                    DialogBody.plainMessage(
                                        locale.component("call.dialog.body"), BODY_WIDTH)))
                            .build())
                    .type(DialogType.multiAction(buttons).exitAction(close).columns(1).build()));
    player.showDialog(dialog);
  }

  /** 大枢纽按方向分页，翻页时重读屏幕配置和可用车源，不持有旧服务。 */
  private static ActionButton navigate(
      FetaruteTCAddon plugin, CallMenu menu, String label, int page) {
    return ActionButton.create(
        plugin.getLocaleManager().component(label),
        null,
        BUTTON_WIDTH,
        callback(
            plugin,
            player -> {
              if (!player.hasPermission(CallService.PERMISSION)) {
                return;
              }
              var current =
                  menu.screenId().isPresent()
                      ? CallMenu.screen(plugin, menu.screenId().get())
                      : Optional.of(menu);
              current.ifPresent(
                  updated ->
                      plugin
                          .getCallService()
                          .ifPresent(calls -> show(plugin, player, calls, updated, false, page)));
            }));
  }

  private static ActionButton button(
      FetaruteTCAddon plugin,
      LocaleManager locale,
      CallService service,
      Optional<UUID> screenId,
      CallMenu.Choice choice,
      boolean platformPrefix) {
    var target = choice.target();
    var option = choice.option();
    Map<String, String> placeholders =
        new HashMap<>(service.directionPlaceholders(option.direction()));
    Component prefix = Component.text(target.prefix());
    if (platformPrefix && !option.direction().platformLabel().isEmpty()) {
      prefix = prefix.append(locale.component("call.dialog.platform-prefix", placeholders));
    }
    String key = option.direction().key();
    if (option.verdict().callable()) {
      OptionalInt minutes = etaMinutes(option);
      minutes.ifPresent(m -> placeholders.put("minutes", String.valueOf(m)));
      Component label =
          prefix.append(
              locale.component(
                  minutes.isPresent() ? "call.dialog.option" : "call.dialog.option-no-eta",
                  placeholders));
      DialogAction action =
          callback(
              plugin,
              player -> {
                Optional<CallService> current = plugin.getCallService();
                if (current.isEmpty()) {
                  player.sendMessage(plugin.getLocaleManager().component("call.error"));
                  return;
                }
                handleCall(plugin, current.get(), player, screenId, target, key);
              });
      return ActionButton.create(label, null, BUTTON_WIDTH, action);
    }
    Component reason = reason(locale, option.verdict());
    Component label =
        prefix.append(locale.component("call.dialog.option-unavailable", placeholders));
    var unavailable = receipt(target, placeholders);
    DialogAction action =
        callback(
            plugin,
            player ->
                player.sendMessage(
                    plugin
                        .getLocaleManager()
                        .component(
                            "call.unavailable",
                            withReason(
                                unavailable,
                                reason(plugin.getLocaleManager(), option.verdict())))));
    return ActionButton.create(label, reason, BUTTON_WIDTH, action);
  }

  /** 回执离开了对话框，在线路前保留场标，避免同名方向失去上车地点。 */
  private static Map<String, String> receipt(CallMenu.Target target, Map<String, String> fields) {
    var result = new HashMap<>(fields);
    result.computeIfPresent("line", (ignored, line) -> target.prefix() + line);
    return result;
  }

  private static OptionalInt etaMinutes(CallService.CallOption option) {
    return option.plan().map(CallService.CallPlan::etaMinutes).orElse(OptionalInt.empty());
  }

  /** 点了能叫的按钮：再判一次（对话框开着的这段时间情况可能变了），出票、发回执。 */
  static void handleCall(
      FetaruteTCAddon plugin,
      CallService service,
      Player player,
      Optional<UUID> screenId,
      CallMenu.Target target,
      String directionKey) {
    LocaleManager locale = plugin.getLocaleManager();
    if (!player.hasPermission(CallService.PERMISSION)) {
      player.sendMessage(locale.component("error.no-permission"));
      return;
    }
    if (!CallMenu.stillSelected(plugin, screenId, target)) {
      player.sendMessage(locale.component("call.not-found"));
      return;
    }
    CallService.CallResult result = service.call(player, target.scope(), directionKey);
    switch (result.outcome()) {
      case ISSUED -> {
        CallService.CallOption option = result.option().orElseThrow();
        Map<String, String> placeholders =
            receipt(target, service.directionPlaceholders(option.direction()));
        OptionalInt minutes = etaMinutes(option);
        minutes.ifPresent(m -> placeholders.put("minutes", String.valueOf(m)));
        Component receipt =
            locale.component(
                minutes.isPresent() ? "call.issued" : "call.issued-no-eta", placeholders);
        UUID callId = result.callId().orElseThrow();
        Component cancel =
            locale
                .component("call.cancel-button")
                .hoverEvent(HoverEvent.showText(locale.component("call.cancel-hover")))
                .clickEvent(
                    ClickEvent.callback(
                        audience -> {
                          if (audience instanceof Player clicker) {
                            Bukkit.getScheduler()
                                .runTask(plugin, () -> handleCancel(plugin, clicker, callId));
                          }
                        },
                        ClickCallback.Options.builder().uses(1).lifetime(CANCEL_LIFETIME).build()));
        player.sendMessage(receipt.append(Component.space()).append(cancel));
      }
      case UNAVAILABLE -> {
        CallService.CallOption option = result.option().orElseThrow();
        Map<String, String> placeholders =
            receipt(target, service.directionPlaceholders(option.direction()));
        player.sendMessage(
            locale.component(
                "call.unavailable", withReason(placeholders, reason(locale, option.verdict()))));
      }
      case NOT_FOUND -> player.sendMessage(locale.component("call.not-found"));
      case FAILED -> player.sendMessage(locale.component("call.error"));
    }
  }

  private static void handleCancel(FetaruteTCAddon plugin, Player player, UUID callId) {
    LocaleManager locale = plugin.getLocaleManager();
    Optional<CallService> service = plugin.getCallService();
    if (service.isEmpty()) {
      player.sendMessage(locale.component("call.error"));
      return;
    }
    switch (service.get().cancel(player.getUniqueId(), callId)) {
      case CANCELLED -> player.sendMessage(locale.component("call.cancelled"));
      case ALREADY_DEPARTED, NOT_FOUND -> player.sendMessage(
          locale.component("call.cancel-too-late"));
    }
  }

  /** 叫不了的原因。 */
  static Component reason(LocaleManager locale, CallRules.Verdict verdict) {
    String minutes = String.valueOf(verdict.minutes().orElse(0));
    return switch (verdict.outcome()) {
      case NEXT_TRAIN_SOON -> locale.component(
          "call.reason.next-train", Map.of("minutes", minutes));
      case ALREADY_CALLED -> locale.component(
          "call.reason.already-called", Map.of("minutes", minutes));
      case LINE_LIMIT -> locale.component("call.reason.line-limit");
      case COOLDOWN -> locale.component(
          "call.reason.cooldown", Map.of("seconds", String.valueOf(verdict.seconds())));
      case NO_SOURCE -> locale.component("call.reason.no-source");
      case AVAILABLE -> Component.empty();
    };
  }

  private static net.kyori.adventure.text.minimessage.tag.resolver.TagResolver withReason(
      Map<String, String> placeholders, Component reason) {
    List<net.kyori.adventure.text.minimessage.tag.resolver.TagResolver> resolvers =
        new ArrayList<>();
    placeholders.forEach(
        (name, value) ->
            resolvers.add(
                net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed(
                    name, value)));
    resolvers.add(
        net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.component("reason", reason));
    return net.kyori.adventure.text.minimessage.tag.resolver.TagResolver.resolver(resolvers);
  }

  private static DialogAction callback(FetaruteTCAddon plugin, Consumer<Player> action) {
    return DialogAction.customClick(
        (response, audience) -> {
          if (audience instanceof Player player) {
            Bukkit.getScheduler().runTask(plugin, () -> action.accept(player));
          }
        },
        ClickCallback.Options.builder().uses(1).lifetime(CALLBACK_LIFETIME).build());
  }
}

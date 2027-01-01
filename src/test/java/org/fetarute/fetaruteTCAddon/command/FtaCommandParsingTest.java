package org.fetarute.fetaruteTCAddon.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.mojang.brigadier.CommandDispatcher;
import java.nio.file.Path;
import java.util.Optional;
import org.bukkit.command.CommandSender;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.api.StationGroupService;
import org.fetarute.fetaruteTCAddon.storage.StorageManager;
import org.fetarute.fetaruteTCAddon.storage.TransitTestStorage;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.SenderMapper;
import org.incendo.cloud.brigadier.CloudBrigadierManager;
import org.incendo.cloud.context.CommandContext;
import org.incendo.cloud.context.CommandInput;
import org.incendo.cloud.execution.ExecutionCoordinator;
import org.incendo.cloud.internal.CommandRegistrationHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 同时经过客户端可见的 Brigadier 树和服务端 Cloud 参数解析，避免只测字符串拼接。 */
class FtaCommandParsingTest {
  private final FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
  @TempDir Path dir;
  private final CommandSender sender = mock(CommandSender.class);
  private final CommandDispatcher<CommandSender> client = new CommandDispatcher<>();
  private final CommandManager<CommandSender> manager =
      new CommandManager<>(
          ExecutionCoordinator.simpleCoordinator(),
          CommandRegistrationHandler.nullCommandRegistrationHandler()) {
        @Override
        public boolean hasPermission(CommandSender sender, String permission) {
          return true;
        }
      };

  @BeforeEach
  void register() {
    var bridge = new CloudBrigadierManager<>(manager, SenderMapper.<CommandSender>identity());
    FtaRootCommand.configureBrigadier(bridge);
    when(plugin.getDataFolder()).thenReturn(dir.toFile());
    when(plugin.getLocaleManager()).thenReturn(mock(LocaleManager.class));
    new FtaGraphCommand(plugin).register(manager);
    new FtaStationGroupCommand(plugin).register(manager);
    new FtaPidsCommand(plugin).register(manager);
    var root = java.util.Objects.requireNonNull(manager.commandTree().getNamedNode("fta"));
    client
        .getRoot()
        .addChild(
            bridge
                .literalBrigadierNodeFactory()
                .createNode("fta", root, ctx -> 1, (source, permission) -> true));
  }

  private CommandContext<CommandSender> parse(String input) throws Exception {
    assertEquals(1, client.execute(input, sender));
    var context = new CommandContext<>(sender, manager);
    manager.commandTree().parse(context, CommandInput.of(input), Runnable::run).join();
    return context;
  }

  @Test
  void chineseBadgeAndQualifiedCodes() throws Exception {
    var badge = parse("fta station group badge DPB-Hub 31 DPB 北");
    assertEquals("北", badge.get("badge"));
    var qualified = parse("fta station group badge 公司:深湾 交通:31 深湾 \"北\"");
    assertEquals("公司:深湾", qualified.get("group"));
    assertEquals("交通:31", qualified.get("operator"));
    assertEquals("北", qualified.get("badge"));
    assertEquals("31:KL", parse("fta pids set 4c1524ed line 31:KL").get("value"));
    assertEquals("SURC:3", parse("fta pids set 4c1524ed platform SURC:3").get("value"));
    assertEquals("SURC:3", parse("fta pids set 4c1524ed platform \"SURC:3\"").get("value"));
  }

  @Test
  void quotedNamesKeepSpacesAndFollowingFlags() throws Exception {
    var ctx = parse("fta station group create SUR 深湾组 深湾 \"Deep Bay\"");
    assertEquals("深湾", ctx.get("name"));
    assertEquals("Deep Bay", ctx.get("secondaryName"));
    String set = "fta station group set SUR:深湾组 --secondary \"Deep Bay\" --name 深湾";
    assertEquals(1, client.execute(set, sender));
    try (var storage = TransitTestStorage.openLegacy(dir)) {
      var store = mock(StorageManager.class);
      when(plugin.getStorageManager()).thenReturn(store);
      when(store.isReady()).thenReturn(true);
      when(store.provider()).thenReturn(Optional.of(storage.provider()));
      when(sender.hasPermission("fetarute.admin")).thenReturn(true);
      var company = storage.company("SUR");
      var groups = new StationGroupService(storage.provider());
      groups.create(company, "深湾组", "旧名称", Optional.empty(), id -> true);
      manager.commandExecutor().executeCommand(sender, set).join();
      var changed = groups.findGroup("深湾组").unique().orElseThrow();
      assertEquals("深湾", changed.name());
      assertEquals(Optional.of("Deep Bay"), changed.secondaryName());
      verify(plugin).notifyStationGroupChanged(any());
      manager
          .commandExecutor()
          .executeCommand(sender, "fta station group set 深湾组 --secondary-clear")
          .join();
      var cleared = groups.findGroup("深湾组").unique().orElseThrow();
      assertEquals("深湾", cleared.name());
      assertTrue(cleared.secondaryName().isEmpty());
    }
  }

  @Test
  void twoNodeIdsAndPageRemainSeparate() throws Exception {
    var path = parse("fta graph path 31:S:深湾:1 SURC:S:DPB:3 2");
    assertEquals("31:S:深湾:1", path.get("from"));
    assertEquals("SURC:S:DPB:3", path.get("to"));
    assertEquals(2, path.<Integer>get("page"));
  }

  @Test
  void tabAfterFirstStringReplacesOnlyTheCurrentArgument() {
    String input = "fta pids set 4c1524ed ro";
    var suggestions = client.getCompletionSuggestions(client.parse(input, sender)).join();
    assertTrue(
        suggestions.getList().stream()
            .anyMatch(s -> s.apply(input).equals("fta pids set 4c1524ed rotate")),
        suggestions::toString);
  }
}

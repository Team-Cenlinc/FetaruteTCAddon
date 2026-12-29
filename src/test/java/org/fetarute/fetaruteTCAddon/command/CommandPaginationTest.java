package org.fetarute.fetaruteTCAddon.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.List;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPath;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.Test;

/** 用客户端的 Brigadier 逐个读取聊天按钮实际发出的参数，避免只验证服务端可以容忍的裸节点 ID。 */
final class CommandPaginationTest {
  private final LocaleManager locale = mock(LocaleManager.class);

  CommandPaginationTest() {
    when(locale.component(anyString()))
        .thenAnswer(call -> Component.text(call.<String>getArgument(0)));
  }

  private static List<ClickEvent> buttons(Component navigation) {
    return navigation.children().stream()
        .map(Component::clickEvent)
        .filter(Objects::nonNull)
        .toList();
  }

  @Test
  void graphPathQuotesBothIdsAndDisablesMissingPages() throws CommandSyntaxException {
    var path = mock(RailGraphPath.class);
    when(path.from()).thenReturn(NodeId.of("31:S:ETS:1"));
    when(path.to()).thenReturn(NodeId.of("31:S:DHR:2"));
    String prefix = "/fta graph path \"31:S:ETS:1\" \"31:S:DHR:2\" ";
    var first = buttons(FtaGraphCommand.buildPathNav(locale, path, 1, 3));
    assertEquals(List.of(ClickEvent.runCommand(prefix + "2")), first);
    assertPageCommand(first.getFirst(), "/fta graph path", 2, "31:S:ETS:1", "31:S:DHR:2");
    assertEquals(
        List.of(ClickEvent.runCommand(prefix + "1"), ClickEvent.runCommand(prefix + "3")),
        buttons(FtaGraphCommand.buildPathNav(locale, path, 2, 3)));
    assertEquals(
        List.of(ClickEvent.runCommand(prefix + "2")),
        buttons(FtaGraphCommand.buildPathNav(locale, path, 3, 3)));
    assertEquals(List.of(), buttons(FtaGraphCommand.buildPathNav(locale, path, 1, 1)));
  }

  @Test
  void routeDebugArgumentsRoundTripAndPageRemainsAnInteger() throws CommandSyntaxException {
    String[] codes = {"公司 A", "31", "A:B", "a\\b\"c"};
    String prefix = "/fta route debug";
    Component navigation =
        CommandUx.pageNavigation(
            locale, "command.route.define.debug.nav", CommandUx.quotedCommand(prefix, codes), 1, 2);
    assertPageCommand(buttons(navigation).getFirst(), prefix, 2, codes);
  }

  /** 图、ETA、限速和占用命令共用的候选既能接续半个引号，又能被客户端还原。 */
  @Test
  void nodeCompletionFiltersBeforeQuotingAndLimitsTheResult() throws CommandSyntaxException {
    RailGraph graph = mock(RailGraph.class);
    var first = mock(RailNode.class);
    var second = mock(RailNode.class);
    var other = mock(RailNode.class);
    when(first.id()).thenReturn(NodeId.of("31:S:A\\B\"C:1"));
    when(second.id()).thenReturn(NodeId.of("31:S:ETS:1"));
    when(other.id()).thenReturn(NodeId.of("31:D:ETS:1"));
    when(graph.nodes()).thenReturn(List.of(second, other, first, first));
    String prefix = CommandUx.suggestionPrefix("\"31:s:");
    var candidates = CommandSuggestionProviders.nodeIds(graph, prefix, 20);
    assertEquals(2, candidates.size());
    assertEquals(first.id().value(), new StringReader(candidates.getFirst()).readString());
    assertEquals("\"31:S:ETS:1\"", candidates.getLast());
    assertEquals(candidates.subList(0, 1), CommandSuggestionProviders.nodeIds(graph, prefix, 1));
  }

  /** 组名可以含冒号。填入命令时选项和数值要留在引号外面。 */
  @Test
  void suggestedGroupCommandKeepsFlagsAndTrailingSpace() {
    String set =
        CommandUx.quotedCommand("/fta route group set", "甲", "OP", "A:B", "组 \"A\"")
            + " --baseline ";
    assertEquals(
        ClickEvent.suggestCommand(
            "/fta route group set \"甲\" \"OP\" \"A:B\" \"组 \\\"A\\\"\" --baseline "),
        CommandUx.suggestAction("设置", set, "设置间隔").clickEvent());
  }

  private static void assertPageCommand(ClickEvent event, String prefix, int page, String... values)
      throws CommandSyntaxException {
    assertEquals(ClickEvent.Action.RUN_COMMAND, event.action());
    var payload = assertInstanceOf(ClickEvent.Payload.Text.class, event.payload());
    StringReader reader = new StringReader(payload.value());
    assertEquals(prefix, reader.getString().substring(0, prefix.length()));
    reader.setCursor(prefix.length());
    for (String value : values) {
      reader.expect(' ');
      assertEquals(value, reader.readString());
    }
    reader.expect(' ');
    assertEquals(page, reader.readInt());
    assertFalse(reader.canRead());
  }
}

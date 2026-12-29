package org.fetarute.fetaruteTCAddon.call;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.model.StationGroup;
import org.fetarute.fetaruteTCAddon.company.model.StationGroupMember;
import org.fetarute.fetaruteTCAddon.display.pids.PidsService;
import org.fetarute.fetaruteTCAddon.display.pids.PidsStationKey;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsFacing;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreen;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDirectory;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 同一枢纽的两个场可以有同名方向。按钮的身份由成员站和方向共同决定。 */
class CallMenuTest {
  private static final PidsStationKey CENTRAL = new PidsStationKey("SURC", "HHU");
  private static final PidsStationKey NORTH = new PidsStationKey("SURN", "DPB");
  private static final Set<String> LINES = Set.of("SURC:KL");
  private final FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
  private final PidsService pids = mock(PidsService.class);
  private final StationDirectory.Snapshot snapshot = mock(StationDirectory.Snapshot.class);
  private final UUID id = UUID.randomUUID();
  private final StationDirectory.MemberEntry central = member(CENTRAL);
  private final StationDirectory.MemberEntry north = member(NORTH);
  private PidsScreen screen;

  private static StationDirectory.MemberEntry member(PidsStationKey key) {
    var operator = mock(Operator.class);
    when(operator.code()).thenReturn(key.operatorCode());
    var station = mock(StationDirectory.StationEntry.class);
    when(station.id()).thenReturn(UUID.randomUUID());
    when(station.operator()).thenReturn(operator);
    when(station.code()).thenReturn(key.stationCode());
    return new StationDirectory.MemberEntry(mock(StationGroupMember.class), station);
  }

  @BeforeEach
  void setUp() {
    var directory = mock(StationDirectory.class);
    when(plugin.getStationDirectory()).thenReturn(Optional.of(directory));
    when(directory.snapshot()).thenReturn(snapshot);
    when(snapshot.findStation("SURC", "HHU")).thenReturn(Optional.of(central.station()));
    members(List.of(central, north));
    var group =
        new PidsDirectory.StationGroup(
            new PidsView.Names("深湾", "Deep Bay"),
            List.of(CENTRAL, NORTH),
            Map.of(),
            Map.of(
                CENTRAL,
                new PidsView.PlatformBadge("中", 0x007e83),
                NORTH,
                new PidsView.PlatformBadge("北", 0x9d4859)));
    screen =
        new PidsScreen(
                id,
                UUID.randomUUID(),
                new PidsScreen.Position(0, 64, 0),
                PidsFacing.SOUTH,
                3,
                5,
                List.of("station-3x5"),
                Optional.of(CENTRAL),
                Optional.empty(),
                Set.of(),
                Set.of(),
                PidsScreen.Appearance.AUTO,
                PidsScreen.Mode.LIVE,
                Instant.EPOCH,
                Instant.EPOCH)
            .withStationGroup(true, Instant.EPOCH)
            .withBinding(
                Optional.of(CENTRAL), Set.of("SURC:HHU:3", "SURN:DPB:1"), LINES, Instant.EPOCH);
    when(plugin.getPidsService()).thenReturn(Optional.of(pids));
    when(pids.find(id)).thenAnswer(ignored -> Optional.of(screen));
    when(pids.stationGroupOf(any())).thenReturn(Optional.of(group));
  }

  private void members(List<StationDirectory.MemberEntry> members) {
    var group = new StationDirectory.GroupEntry(mock(StationGroup.class), members);
    when(snapshot.groupOfStation(central.station().id())).thenReturn(Optional.of(group));
  }

  @Test
  void sameDirectionInTwoAreasIsRoutedToTheChosenMember() {
    var menu = CallMenu.screen(plugin, id).orElseThrow();
    var scopes =
        List.of(
            new CallService.Scope(CENTRAL, Set.of("3"), LINES),
            new CallService.Scope(NORTH, Set.of("1"), LINES));
    assertEquals(scopes, menu.targets().stream().map(CallMenu.Target::scope).toList());
    var calls = mock(CallService.class);
    var player = mock(Player.class);
    var locale = mock(LocaleManager.class);
    when(plugin.getLocaleManager()).thenReturn(locale);
    when(player.hasPermission(CallService.PERMISSION)).thenReturn(true);
    var option =
        new CallService.CallOption(
            mock(CallCatalog.CallDirection.class),
            new CallRules.Verdict(CallRules.Outcome.AVAILABLE, OptionalInt.empty(), 0),
            Optional.empty());
    var playerId = UUID.randomUUID();
    for (var scope : scopes) {
      when(calls.options(scope, Optional.of(playerId), Instant.EPOCH)).thenReturn(List.of(option));
    }
    var choices = menu.choices(calls, playerId, Instant.EPOCH);
    assertEquals(
        List.of("[中] ", "[北] "), choices.stream().map(choice -> choice.target().prefix()).toList());
    var target = choices.getLast().target();
    when(calls.call(player, scopes.getLast(), "key"))
        .thenReturn(
            new CallService.CallResult(
                CallService.Outcome.NOT_FOUND, Optional.empty(), Optional.empty()));
    CallDialog.handleCall(plugin, calls, player, menu.screenId(), target, "key");
    verify(calls).call(player, scopes.getLast(), "key");
    screen =
        screen.withBinding(screen.station(), screen.platforms(), Set.of("SURN:KL"), Instant.EPOCH);
    CallDialog.handleCall(plugin, calls, player, menu.screenId(), target, "key");
    verify(calls, times(1)).call(eq(player), any(CallService.Scope.class), eq("key"));
  }

  @Test
  void otherAreaOnlyNeverFallsBackToAllAnchorPlatforms() {
    screen = screen.withBinding(screen.station(), Set.of("SURN:DPB:1"), LINES, Instant.EPOCH);
    var menu = CallMenu.screen(plugin, id).orElseThrow();
    var target =
        new CallMenu.Target(new CallService.Scope(NORTH, Set.of("1"), LINES), Optional.of("北"));
    assertEquals(List.of(target), menu.targets());
    members(List.of(central));
    assertFalse(CallMenu.stillSelected(plugin, menu.screenId(), target));
    assertTrue(CallMenu.screen(plugin, id).orElseThrow().targets().isEmpty());
    when(pids.stationGroupOf(screen)).thenReturn(Optional.empty());
    assertTrue(CallMenu.screen(plugin, id).isEmpty());
  }

  @Test
  void bareTrackAppliesToBothAreasAndRemovedScreenInvalidatesClicks() {
    screen = screen.withBinding(screen.station(), Set.of("1"), Set.of("KL"), Instant.EPOCH);
    var menu = CallMenu.screen(plugin, id).orElseThrow();
    assertEquals(
        List.of(
            new CallService.Scope(CENTRAL, Set.of("1"), Set.of("KL")),
            new CallService.Scope(NORTH, Set.of("1"), Set.of("KL"))),
        menu.targets().stream().map(CallMenu.Target::scope).toList());
    when(pids.find(id)).thenReturn(Optional.empty());
    assertFalse(CallMenu.stillSelected(plugin, menu.screenId(), menu.targets().getFirst()));
  }
}

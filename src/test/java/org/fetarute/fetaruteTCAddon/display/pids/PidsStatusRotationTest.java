package org.fetarute.fetaruteTCAddon.display.pids;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreen;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDirectory;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView;
import org.junit.jupiter.api.Test;

/** 线路运行状况屏按运营商轮播：只轮同公司或同组仍有效的运营商；一家放完自己的页再到下一家，没有线路的跳过。 */
class PidsStatusRotationTest {

  /** 多个场属于同一运营商只放一次，旧配置不能继续展示无关运营商。 */
  @Test
  void choicesIncludeCompanyAndCurrentHubOnly() {
    var directory = org.mockito.Mockito.mock(PidsDirectory.class);
    var screen = org.mockito.Mockito.mock(PidsScreen.class);
    var owner = UUID.randomUUID();
    var station = new PidsStationKey("SURC", "DPB");
    when(screen.operatorCode()).thenReturn(Optional.of("SURC"));
    when(screen.station()).thenReturn(Optional.of(station));
    when(directory.companyOfOperator("SURC")).thenReturn(Optional.of(owner));
    when(directory.operatorsOfCompany(owner)).thenReturn(List.of("SURC", "SURN", "OLD"));
    for (String code : List.of("31", "SURC", "SURN", "FOO")) {
      when(directory.operatorName(code)).thenReturn(Optional.of(new PidsView.Names(code, "")));
    }
    var members =
        List.of(station, new PidsStationKey("31", "DPB"), new PidsStationKey("31", "WEST"));
    when(directory.stationGroup(station))
        .thenReturn(
            Optional.of(
                new PidsDirectory.StationGroup(new PidsView.Names("深湾", ""), members, Map.of())));
    assertEquals(List.of("SURC", "31", "SURN"), PidsStatusRotation.choices(screen, directory));
    assertEquals(List.of("SURC"), PidsStatusRotation.operators(screen, directory));
    when(screen.rotation()).thenReturn(List.of("31", "FOO", "SURC", "OLD", "SURN"));
    assertEquals(List.of("31", "SURC", "SURN"), PidsStatusRotation.operators(screen, directory));
    when(screen.station()).thenReturn(Optional.empty());
    assertEquals(List.of("SURC", "SURN"), PidsStatusRotation.operators(screen, directory));
    when(screen.rotation()).thenReturn(List.of("FOO", "OLD"));
    assertEquals(List.of("SURC"), PidsStatusRotation.operators(screen, directory));
    var current =
        PidsStatusRotation.effective(screen, PidsStatusRotation.choices(screen, directory));
    assertEquals(List.of("SURC", "SURN"), PidsScreen.toggleRotation(current, "SURC", "SURN"));
  }

  @Test
  void eachOperatorShowsItsOwnPagesBeforeTheNext() {
    List<Integer> pages = List.of(2, 1, 1);
    List<Integer> all = List.of(0, 1, 2);

    assertEquals(new PidsStatusRotation.Slot(0, 0, all), PidsStatusRotation.slot(pages, 0));
    assertEquals(new PidsStatusRotation.Slot(0, 1, all), PidsStatusRotation.slot(pages, 1));
    assertEquals(new PidsStatusRotation.Slot(1, 0, all), PidsStatusRotation.slot(pages, 2));
    assertEquals(new PidsStatusRotation.Slot(2, 0, all), PidsStatusRotation.slot(pages, 3));
    assertEquals(
        new PidsStatusRotation.Slot(0, 0, all), PidsStatusRotation.slot(pages, 4), "一圈后从头");
    assertEquals(new PidsStatusRotation.Slot(2, 0, all), PidsStatusRotation.slot(pages, -1));
  }

  @Test
  void anOperatorWithoutLinesIsSkipped() {
    List<Integer> pages = List.of(1, 0, 1);

    assertEquals(1, PidsStatusRotation.slot(pages, 1).position(), "第二家有线路的");

    assertEquals(
        new PidsStatusRotation.Slot(0, 0, List.of(0, 2)), PidsStatusRotation.slot(pages, 0));
    assertEquals(
        new PidsStatusRotation.Slot(2, 0, List.of(0, 2)),
        PidsStatusRotation.slot(pages, 1),
        "标签只列有线路的几家");
    assertEquals(
        new PidsStatusRotation.Slot(0, 0, List.of(0)),
        PidsStatusRotation.slot(List.of(0, 0), 7),
        "都没有线路：放第一家（写过滤没有匹配的线路）");
  }
}

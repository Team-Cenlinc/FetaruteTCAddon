package org.fetarute.fetaruteTCAddon.display.pids.render;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import javax.imageio.ImageIO;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.display.Lateness;
import org.fetarute.fetaruteTCAddon.display.pids.PidsGlyphForm;
import org.fetarute.fetaruteTCAddon.display.pids.fixtures.PidsFixtures;
import org.fetarute.fetaruteTCAddon.display.pids.fixtures.SignalboxFixtures;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout;
import org.fetarute.fetaruteTCAddon.display.pids.view.SignalboxView;
import org.fetarute.fetaruteTCAddon.display.pids.yard.YardArea;
import org.fetarute.fetaruteTCAddon.display.pids.yard.YardFixtures;
import org.fetarute.fetaruteTCAddon.display.pids.yard.YardGeometry;
import org.fetarute.fetaruteTCAddon.display.pids.yard.YardPicture;
import org.fetarute.fetaruteTCAddon.signaller.console.ConsoleTarget;
import org.fetarute.fetaruteTCAddon.signaller.console.SignalboxState;
import org.junit.jupiter.api.Test;

/** 两站间同一段轨道有三列车，复核真实字体、点选位置和锁闭后的车序。 */
class PidsCbtcSignalboxTest {
  private final PidsFonts fonts = PidsFonts.builtIn(PidsGlyphForm.ZH_HANS);
  private final PidsRenderer renderer = new PidsRenderer(fonts);

  @Test
  void sameEdgeWindowsHaveIndependentClickableBadges() throws IOException {
    var output = Files.createDirectories(Path.of("build/reports/pids"));
    for (String id : List.of("signalbox-3x5", "signalbox-4x8")) {
      var layout = PidsFixtures.builtInLayout(id);
      for (boolean locked : List.of(false, true)) {
        var view = view(layout, locked);
        var plan =
            PidsSignalboxPlan.of(layout, view, new PidsTextMeasure(fonts, layout.boldFrom()));
        assertEquals(3, plan.describers().size());
        for (var window : plan.describers()) {
          var badge = window.badge().orElseThrow();
          assertEquals(locked, badge.locked());
          String name = window.train().name();
          assertEquals("C" + name.substring(name.length() - 1), badge.text());
          for (int x : List.of(window.x(), window.x() + window.width() - 1)) {
            for (int y : List.of(window.y(), window.y() + window.height() - 1)) {
              assertEquals(new ConsoleTarget.Train(name), plan.target(x, y));
            }
          }
        }
        for (var row : plan.rows()) {
          String status = PidsSignalboxPlan.statusText(view, row.row());
          assertTrue(
              status.contains(
                  locked
                      ? "区间锁闭"
                      : row.row().section().orElseThrow().position() == 1 ? "共享首车" : "跟驰界限"),
              status);
          if (locked) {
            assertFalse(status.contains(" m"));
          }
        }
        var image = renderer.renderSignalbox(layout, view);
        assertTrue(
            ImageIO.write(
                image,
                "png",
                output.resolve(id + (locked ? "-locked" : "-sharing") + ".png").toFile()));
      }
    }
  }

  private static SignalboxView view(PidsLayout layout, boolean locked) {
    var graph = YardFixtures.autoCorridor();
    var area =
        YardArea.of(
                graph,
                "SURC",
                List.of(YardArea.Member.station("ABC"), YardArea.Member.station("DEF")))
            .orElseThrow();
    var yard = layout.yard().orElseThrow();
    var geometry =
        YardGeometry.of(
            graph,
            area,
            graph.interlockingState().footprintCellsByEdge(),
            new YardGeometry.Rect(
                yard.trackLeft(), yard.trackTop(), yard.trackWidth(), yard.trackHeight()),
            code -> code);
    var rows = new ArrayList<SignalboxState.TrainRow>();
    var trains = new ArrayList<YardPicture.TrainMark>();
    for (int i = 1; i <= 3; i++) {
      String name = "train-" + i;
      String label = Integer.toString(1201 + i * 2);
      var color = Optional.of(0x347ABA);
      var section =
          new SignalboxState.Section(
              i,
              3,
              locked,
              locked || i == 1 ? OptionalInt.empty() : OptionalInt.of(i == 2 ? 19 : 22));
      rows.add(
          new SignalboxState.TrainRow(
              name,
              label,
              color,
              Optional.of("DEF"),
              SignalboxState.RowStatus.IN_ZONE,
              0,
              OptionalLong.of(0),
              0,
              false,
              false,
              Optional.empty(),
              Optional.of(section)));
      int x = 196 - (i - 1) * 40;
      trains.add(
          new YardPicture.TrainMark(
              name,
              label,
              color,
              Lateness.ON_TIME,
              List.of(
                  List.of(
                      SignalboxFixtures.at(geometry, x), SignalboxFixtures.at(geometry, x - 7)))));
    }
    var base = SignalboxFixtures.state();
    var state =
        new SignalboxState(
            base.mode(),
            base.signaller(),
            Optional.of("train-2"),
            rows,
            base.buttons(),
            Optional.empty(),
            false,
            Optional.empty(),
            Set.of(),
            Set.of(),
            List.of(),
            List.of());
    var picture =
        new YardPicture(
            Optional.of(geometry),
            List.of(
                new YardPicture.EdgeMark(
                    EdgeId.undirected(YardFixtures.AUTO1, YardFixtures.AUTO2),
                    locked ? YardPicture.Mark.HELD : YardPicture.Mark.ROUTE)),
            trains,
            Optional.empty());
    return SignalboxFixtures.view(
        SignalboxFixtures.yardView(locked ? PidsTheme.LIGHT : PidsTheme.DARK, picture),
        Optional.of(state));
  }
}

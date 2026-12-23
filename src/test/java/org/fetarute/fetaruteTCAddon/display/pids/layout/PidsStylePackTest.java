package org.fetarute.fetaruteTCAddon.display.pids.layout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.fetarute.fetaruteTCAddon.display.pids.fixtures.PidsFixtures;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsTheme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 直接解析构建产物，避免内置 YAML 回退把错误掩盖。 */
class PidsStylePackTest {
  private static final String PAGE =
      """
      <screen name="样例" rows="1" cols="3">
        <clock class="time" x="4" y="5"/>
      </screen>
      """;

  @Test
  void classicMatchesEveryLegacyLayoutAndBothPalettes() throws IOException {
    try (var in = getClass().getResourceAsStream("/pids/style/classic.zip")) {
      var pack = PidsStylePack.read(in);
      assertEquals("classic", pack.id());
      assertEquals(PidsTheme.DARK, pack.dark());
      assertEquals(PidsTheme.LIGHT, pack.light());
      assertEquals(PidsLayoutRegistry.BUILT_IN.size(), pack.pages().size());
      for (String id : PidsLayoutRegistry.BUILT_IN) {
        assertEquals(PidsFixtures.builtInLayout(id), pack.pages().get(id), id);
      }
    }
  }

  @Test
  void changesOnlyTheSelectedPageAndKeepsLastGoodPack(@TempDir Path dir) throws IOException {
    var registry =
        new PidsLayoutRegistry(
            dir.resolve("layouts"),
            getClass().getClassLoader()::getResourceAsStream,
            Logger.getAnonymousLogger());
    var zip = Files.createDirectories(dir.resolve("style")).resolve("demo.zip");
    Files.write(zip, archive("pages/platform.xml", PAGE));
    registry.reload();
    var demo = registry.find("demo--platform").orElseThrow();
    assertEquals(new PidsLayout.Clock(4, 5, 24, PidsLayout.Align.LEFT), demo.widgets().get(0));
    assertEquals(0x123456, registry.theme(demo, true).background());
    assertEquals(PidsTheme.LIGHT, registry.theme(demo, false));
    assertEquals(PidsTheme.DARK, registry.theme(registry.find("platform-1x3").orElseThrow(), true));
    Files.write(zip, archive("pages/platform.xml", PAGE.replace("y=\"5\"", "y=\"500\"")));
    registry.reload();
    assertEquals(demo, registry.find(demo.id()).orElseThrow());
    Files.delete(zip);
    registry.reload();
    assertTrue(registry.find(demo.id()).isEmpty());
  }

  @Test
  void invalidArchivesAreRejected() throws IOException {
    for (byte[] zip :
        new byte[][] {
          archive("../platform.xml", PAGE),
          archive("pages/a.xml", "<!DOCTYPE screen>" + PAGE),
          archive("pages/a.xml", " ".repeat(1024 * 1024))
        }) {
      assertThrows(IOException.class, () -> PidsStylePack.read(new ByteArrayInputStream(zip)));
    }
  }

  /** 非法字段、嵌套循环、越界与零间隔都应在加载阶段被拒绝。 */
  @Test
  void invalidBindingsCannotReachTheRenderer() throws IOException {
    for (String body :
        java.util.List.of(
            "<text width='80'>{train.destination.primary}</text>",
            "<text width='80'>{station.bad}</text>",
            "<text width='80'>{clock</text>",
            "<text width='80' color='{train.line.color}'>A</text>",
            "<text width='80' size='11'>A</text>",
            "<repeat items='{departures}' limit='2' height='20' page-seconds='0'><rect width='1' height='1'/></repeat>",
            "<repeat items='{departures}' limit='2' height='20'><repeat items='{departures}' limit='1' height='20'><text width='10'>X</text></repeat></repeat>",
            "<column y='120'><text width='20'>{clock}</text></column>")) {
      byte[] zip = archive("pages/bad.xml", "<screen rows='1' cols='3'>" + body + "</screen>");
      assertThrows(
          IOException.class, () -> PidsStylePack.read(new ByteArrayInputStream(zip)), body);
    }
  }

  private static byte[] archive(String path, String page) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var out = new ZipOutputStream(bytes)) {
      for (var file :
          Map.of(
                  "pack.xml",
                  "<style id=\"demo\" format=\"1\"/>",
                  "style.css",
                  ".dark {background:#123456;} .time {size:24px; x:10px;} clock {size:12px;}",
                  path,
                  page)
              .entrySet()) {
        out.putNextEntry(new ZipEntry(file.getKey()));
        out.write(file.getValue().getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
      }
    }
    return bytes.toByteArray();
  }
}

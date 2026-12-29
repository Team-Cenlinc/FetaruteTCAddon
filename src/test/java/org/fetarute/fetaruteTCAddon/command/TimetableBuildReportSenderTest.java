package org.fetarute.fetaruteTCAddon.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableBuildResult;
import org.junit.jupiter.api.Test;

/** 编表报告：可点命令的写法与快车被卡合计。 */
class TimetableBuildReportSenderTest {

  /** 编表的所有字符串参数逐个引用，线路列表合为一个参数。 */
  @Test
  void timetableArgumentsQuoteEachCodeExactlyOnce() {
    assertEquals(
        "\"甲 公司\" \"OP:1\" \"MT,WS\" \"工作日 1\"",
        CommandUx.quotedArguments("甲 公司", "OP:1", "MT,WS", "工作日 1"));
    assertEquals(
        "\"FTAS\" \"SURC\" \"MT\" \"A\"", CommandUx.quotedArguments("FTAS", "SURC", "MT", "A"));
  }

  @Test
  void theCatchUpTotalSurvivesAddingNotes() {
    TimetableBuildResult result =
        TimetableBuildResult.failure("x", List.of())
            .withRapidCatchUp(new TimetableBuildResult.CatchUp(60L, 2, 0L))
            .withPhaseNote("一行说明");

    assertEquals(new TimetableBuildResult.CatchUp(60L, 2, 0L), result.rapidCatchUp());
    assertEquals(List.of("一行说明"), result.phaseNotes());
  }
}

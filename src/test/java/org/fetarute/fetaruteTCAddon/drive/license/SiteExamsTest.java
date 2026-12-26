package org.fetarute.fetaruteTCAddon.drive.license;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitScheduler;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.drive.crew.InspectorShift;
import org.fetarute.fetaruteTCAddon.drive.crew.SiteExaminer.Event;
import org.fetarute.fetaruteTCAddon.drive.crew.SiteExaminer.Progress;
import org.fetarute.fetaruteTCAddon.inspector.InspectorService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 覆盖列检练习从报名到下一拍自动下岗的完整考官回调。 */
class SiteExamsTest {
  @Test
  void practiceEndsOnceAfterBothTargetsAndDoesNotCarryOver() {
    var plugin = mock(FetaruteTCAddon.class);
    var licenses = mock(LicenseService.class);
    var inspector = mock(InspectorService.class);
    var player = mock(Player.class);
    var scheduler = mock(BukkitScheduler.class);
    var config = LicenseConfig.defaults();
    var license = config.find("inspector").orElseThrow();
    var id = UUID.randomUUID();
    when(player.getUniqueId()).thenReturn(id);
    when(licenses.config()).thenReturn(config);
    when(plugin.getInspectorService()).thenReturn(Optional.of(inspector));
    when(inspector.available()).thenReturn(true);
    when(inspector.drill(id)).thenReturn(true);
    when(inspector.endDuty(id, InspectorShift.EndReason.EXAM)).thenReturn(true);
    var exams = new SiteExams(plugin, licenses, license.exam(), mock(DriverHandbook.class));
    doAnswer(
            call -> {
              exams.forget(id);
              return null;
            })
        .when(licenses)
        .closeExam(id);
    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
      bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
      exams.start(player, license, true, Instant.EPOCH);
      exams.onDutyStarted(id, "LWN", Instant.EPOCH);
      exams.onEvent(id, Event.COMPLETED);
      exams.onDutyEnded(id);
      exams.onDutyStarted(id, "HHU", Instant.EPOCH);
      assertTrue(exams.progress(id).isEmpty());
      exams.onDutyEnded(id);

      exams.start(player, license, true, Instant.EPOCH);
      exams.onDutyStarted(id, "HHU", Instant.EPOCH);
      exams.onEvent(id, Event.COMPLETED);
      exams.tick();
      exams.onEvent(id, Event.SIM_WRONG);
      exams.onEvent(id, Event.COMPLETED);
      exams.onEvent(id, Event.COMPLETED);
      assertEquals(new Progress(true, 3, 3, false), exams.progress(id).orElseThrow());
      verifyNoInteractions(scheduler);
      exams.tick();
      exams.onEvent(id, Event.SIM_RIGHT);
      exams.onEvent(id, Event.COMPLETED);
      assertEquals(new Progress(true, 3, 3, true), exams.progress(id).orElseThrow());
      var task = ArgumentCaptor.forClass(Runnable.class);
      verify(scheduler).runTask(eq(plugin), task.capture());
      task.getValue().run();
      verify(inspector).endDuty(id, InspectorShift.EndReason.EXAM);
      exams.onDutyEnded(id);
      verify(licenses).countPractice(id, player, "inspector", 1);
      assertTrue(exams.progress(id).isEmpty());
    }
  }
}

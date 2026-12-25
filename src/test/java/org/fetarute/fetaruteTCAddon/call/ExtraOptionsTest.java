package org.fetarute.fetaruteTCAddon.call;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.ExtraOptions;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.OnDemandTrip;
import org.junit.jupiter.api.Test;

/** 预约重启和派车重试不得丢掉编组、用途或把加开当成区间叫车。 */
class ExtraOptionsTest {
  @Test
  void roundTrip() {
    UUID id = UUID.randomUUID();
    String tag = id + "@OP:S";
    for (var type : ExtraOptions.Type.values()) {
      var options = new ExtraOptions(Optional.of(type), Optional.of("MW/工程车#1~X|2"), true);
      var key = new ExtraTrips.Key(id, "OP:D:Y:1", options);
      assertEquals(Optional.of(key), ExtraTrips.Key.parse(key.format()));
      var trip = Optional.of(OnDemandTrip.formatExtra(tag, options));
      assertTrue(OnDemandTrip.isExtra(trip));
      assertEquals(options, OnDemandTrip.extraOptions(trip));
      assertEquals(Optional.of(tag), OnDemandTrip.callTagOf(trip));
      assertEquals(Optional.of(id.toString()), OnDemandTrip.callIdOf(trip));
      assertTrue(OnDemandTrip.entryOf(trip).isEmpty());
    }
  }

  @Test
  void legacyAndCorrupt() {
    String key = "EXTRA:" + UUID.randomUUID() + ":OP:D:Y:1";
    assertEquals(key, ExtraTrips.Key.parse(key).orElseThrow().format());
    assertTrue(ExtraTrips.Key.parse(key + "|INVALID").isEmpty());
    assertEquals("CALL-tag~X", OnDemandTrip.formatExtra("tag", ExtraOptions.DEFAULT));
    assertEquals(ExtraOptions.DEFAULT, OnDemandTrip.extraOptions(Optional.of("CALL-tag~X")));
  }
}

package org.fetarute.fetaruteTCAddon.integration.tcc;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.Test;

/** TCC 改轨提示限频：每名玩家在提示间隔内只提示一次，被压下的那几次不顺延间隔。 */
class TccTrackEditListenerTest {

  private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

  private final AtomicReference<Instant> now = new AtomicReference<>(START);
  private final TccTrackEditListener listener =
      new TccTrackEditListener(
          new RailGraphService(), mock(LocaleManager.class), message -> {}, now::get);

  @Test
  void firstEditNotifiesAndRepeatsWithinTheIntervalAreSuppressed() {
    UUID player = UUID.randomUUID();

    assertTrue(listener.shouldNotify(player));
    advance(Duration.ofSeconds(1));
    assertFalse(listener.shouldNotify(player));
    advance(Duration.ofSeconds(28));
    assertFalse(listener.shouldNotify(player), "29 秒仍在间隔内");
  }

  @Test
  void notifiesAgainOnceTheIntervalHasPassed() {
    UUID player = UUID.randomUUID();
    assertTrue(listener.shouldNotify(player));

    advance(TccTrackEditListener.NOTICE_INTERVAL);

    assertTrue(listener.shouldNotify(player), "恰好满间隔即可再提示");
  }

  @Test
  void suppressedEditsDoNotPushTheNextNoticeBack() {
    UUID player = UUID.randomUUID();
    assertTrue(listener.shouldNotify(player));
    advance(Duration.ofSeconds(20));
    assertFalse(listener.shouldNotify(player));

    advance(Duration.ofSeconds(10));
    assertTrue(listener.shouldNotify(player), "间隔从上一次真正提示起算");

    advance(Duration.ofSeconds(29));
    assertFalse(listener.shouldNotify(player));
    advance(Duration.ofSeconds(1));
    assertTrue(listener.shouldNotify(player));
  }

  @Test
  void playersAreRateLimitedIndependently() {
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();

    assertTrue(listener.shouldNotify(first));
    assertTrue(listener.shouldNotify(second));
    advance(Duration.ofSeconds(5));
    assertFalse(listener.shouldNotify(first));
    assertFalse(listener.shouldNotify(second));
  }

  private void advance(Duration duration) {
    now.updateAndGet(instant -> instant.plus(duration));
  }
}

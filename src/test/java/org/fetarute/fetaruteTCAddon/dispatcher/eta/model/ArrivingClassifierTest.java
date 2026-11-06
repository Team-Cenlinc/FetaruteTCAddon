package org.fetarute.fetaruteTCAddon.dispatcher.eta.model;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ArrivingClassifierTest {

  private final ArrivingClassifier classifier = new ArrivingClassifier();

  /** 两站之间只有一条 282 格的区间：刚出站不能报即将到站。 */
  @Test
  void aLongLastSectionIsNotArrivingYet() {
    assertFalse(classifier.classify(1, 282.0, false).arriving());
    assertTrue(classifier.classify(1, 100.0, false).arriving());
    assertTrue(classifier.classify(2, ArrivingClassifier.ARRIVING_MAX_BLOCKS, false).arriving());
  }

  @Test
  void edgeCountStillLimitsArriving() {
    assertFalse(classifier.classify(3, 60.0, false).arriving());
  }

  @Test
  void alreadyThereOrHeldByASignal() {
    assertTrue(classifier.classify(0, 0.0, false).arriving());
    assertFalse(classifier.classify(1, 10.0, true).arriving());
  }
}

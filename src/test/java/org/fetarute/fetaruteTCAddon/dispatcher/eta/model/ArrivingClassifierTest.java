package org.fetarute.fetaruteTCAddon.dispatcher.eta.model;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ArrivingClassifierTest {

  private final ArrivingClassifier classifier = new ArrivingClassifier();

  /** 两站之间只有一条 282 格的区间：刚出站不能报即将到站。 */
  @Test
  void aLongLastSectionIsNotArrivingYet() {
    assertFalse(classifier.classify(1, 282.0, 0.0, false).arriving());
    assertTrue(classifier.classify(1, 100.0, 0.0, false).arriving());
    assertTrue(
        classifier.classify(2, ArrivingClassifier.ARRIVING_MAX_BLOCKS, 0.0, false).arriving());
  }

  /** 车中心对准站牌停车，车头少走半个车长：同样的剩余距离，长车的车头离站牌更近。 */
  @Test
  void aLongTrainArrivesEarlierByHalfItsLength() {
    assertFalse(classifier.classify(1, 150.0, 0.0, false).arriving());
    assertTrue(classifier.classify(1, 150.0, 60.0, false).arriving());
    assertFalse(classifier.classify(1, 160.0, 60.0, false).arriving());
  }

  /** 两个条件取晚的：一般线路进站前有节点，距离早就够了也要等区间数。 */
  @Test
  void theLaterOfEdgeCountAndDistanceWins() {
    assertFalse(classifier.classify(3, 60.0, 0.0, false).arriving());
    assertFalse(classifier.classify(2, 300.0, 0.0, false).arriving());
    assertTrue(classifier.classify(2, 60.0, 0.0, false).arriving());
  }

  @Test
  void alreadyThereOrHeldByASignal() {
    assertTrue(classifier.classify(0, 0.0, 0.0, false).arriving());
    assertFalse(classifier.classify(1, 10.0, 0.0, true).arriving());
  }
}

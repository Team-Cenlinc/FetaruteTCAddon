package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 按住右键连发时，同一节点只追加一次。 */
class RouteEditorAppendListenerTest {

  @Test
  void lastLineMatchIsTreatedAsAlreadyAppended() {
    assertTrue(RouteEditorAppendListener.endsWithLine(List.of("A\nB"), "B"));
  }

  @Test
  void otherPositionsDoNotCount() {
    assertFalse(RouteEditorAppendListener.endsWithLine(List.of("A\nB"), "A"));
    assertFalse(RouteEditorAppendListener.endsWithLine(List.of(), "A"));
    assertFalse(RouteEditorAppendListener.endsWithLine(List.of(""), "A"));
  }

  /** 隔了一阵再点要提示，紧跟着的连发不提示。 */
  @Test
  void onlyARepeatAfterAPauseIsDeliberate() {
    assertTrue(RouteEditorAppendListener.isDeliberateRepeat(null, 1_000L));
    assertTrue(RouteEditorAppendListener.isDeliberateRepeat(1_000L, 2_000L));
    assertFalse(RouteEditorAppendListener.isDeliberateRepeat(1_000L, 1_200L));
  }

  /** 新起一页后最后一页可能还是空的，要看到前一页的末行。 */
  @Test
  void blankTailAndEmptyLastPageAreSkipped() {
    assertTrue(RouteEditorAppendListener.endsWithLine(List.of("A\nB\n  \n"), "B"));
    assertTrue(RouteEditorAppendListener.endsWithLine(List.of("A\nB", ""), "B"));
  }
}

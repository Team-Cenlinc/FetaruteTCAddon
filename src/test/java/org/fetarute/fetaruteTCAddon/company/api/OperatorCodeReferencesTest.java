package org.fetarute.fetaruteTCAddon.company.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import org.fetarute.fetaruteTCAddon.storage.TransitTestStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 节点首段和停靠表动作参数必须分别定位，避免错改同名站码。 */
class OperatorCodeReferencesTest {
  @Test
  void onlyChangesOperatorFields(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var refs = new OperatorCodeReferences(db.operator(db.company("A"), "OLD", null), "NEW");
      for (String prefix : java.util.List.of("DYNAMIC", "CHANGE", "OLD2")) {
        String node = prefix + ":OLD:X:1:00";
        assertEquals(node, refs.node(node));
      }
      for (String suffix : java.util.List.of(":S:New Town:1", " :S:X:1", ":S:X: 1")) {
        assertEquals("NEW" + suffix, refs.node("OLD" + suffix));
      }
      String notes =
          " DYNAMIC:OLD :S:X:[1:2]\r\nSTOP X DYNAMIC:OLD:S:X:[1:2]\nCRET OLD:D:Y:1 DYNAMIC:OLD:D:Y:[1:2]\rDSTY:DYNAMIC:OLD:D:H:[1:2]\nCHANGE:old:L";
      assertEquals(notes.replace("OLD", "NEW").replace("old", "NEW"), refs.notes(notes));
      String other = "STOP OLD\nDYNAMIC:DYNAMIC1:S:OLD:[1:2]\nCHANGE:OTHER:OLD";
      assertEquals(other, refs.notes(other));
    }
  }
}

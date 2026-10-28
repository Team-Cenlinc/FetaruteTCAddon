package org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.junit.jupiter.api.Test;

class RailTrackGeometryCodecTest {
  @Test
  void storedEvidenceSurvivesRestartWithoutReadingCurrentTracks() {
    RailTrackGeometry expected =
        new RailTrackGeometry(Map.of(new RailFootprintCell(-1, 64, 15), "a".repeat(64)));
    assertEquals(
        Optional.of(expected),
        RailTrackGeometryCodec.decode(RailTrackGeometryCodec.encode(Optional.of(expected))));
  }

  @Test
  void incompleteOrDamagedEvidenceCannotBeTreatedAsVerified() {
    assertTrue(RailTrackGeometryCodec.decode("").isEmpty());
    assertTrue(RailTrackGeometryCodec.decode("{\"version\":99,\"cells\":[]}").isEmpty());
    assertTrue(
        RailTrackGeometryCodec.decode("{\"version\":1,\"cells\":[[0,64,0,\"bad\"]]}").isEmpty());
  }

  @Test
  void shortenedEvidenceCannotCertifyTheRemainingCells() {
    var encoded =
        com.google.gson.JsonParser.parseString(
                RailTrackGeometryCodec.encode(
                    Optional.of(
                        new RailTrackGeometry(
                            Map.of(
                                new RailFootprintCell(1, 64, 0),
                                "a".repeat(64),
                                new RailFootprintCell(2, 64, 0),
                                "b".repeat(64))))))
            .getAsJsonObject();
    encoded.getAsJsonArray("cells").remove(0);
    assertTrue(RailTrackGeometryCodec.decode(encoded.toString()).isEmpty());
  }
}

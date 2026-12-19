package org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;

/** 几何凭据的版本化持久化；损坏、未知版本与重复坐标均按缺证据处理。 */
public final class RailTrackGeometryCodec {
  private RailTrackGeometryCodec() {}

  public static String encode(Optional<RailTrackGeometry> geometry) {
    if (geometry.isEmpty()) {
      return "";
    }
    JsonObject root = new JsonObject();
    root.addProperty("version", 1);
    JsonArray cells = new JsonArray();
    new TreeMap<>(geometry.get().cells())
        .forEach(
            (cell, signature) -> {
              JsonArray sample = new JsonArray();
              sample.add(cell.x());
              sample.add(cell.y());
              sample.add(cell.z());
              sample.add(signature);
              cells.add(sample);
            });
    root.add("cells", cells);
    root.addProperty("cells_sha256", checksum(cells));
    return root.toString();
  }

  public static Optional<RailTrackGeometry> decode(String json) {
    if (json == null || json.isBlank()) {
      return Optional.empty();
    }
    try {
      JsonObject root = JsonParser.parseString(json).getAsJsonObject();
      if (root.get("version").getAsBigDecimal().intValueExact() != 1) {
        return Optional.empty();
      }
      JsonArray encoded = root.getAsJsonArray("cells");
      if (!checksum(encoded).equals(root.get("cells_sha256").getAsString())) {
        return Optional.empty();
      }
      Map<RailFootprintCell, String> cells = new HashMap<>();
      for (var element : encoded) {
        JsonArray sample = element.getAsJsonArray();
        if (sample.size() != 4) {
          return Optional.empty();
        }
        String signature = sample.get(3).getAsString();
        if (!signature.equals(RailTrackGeometrySources.NO_TCC)
            && !signature.matches("[a-f0-9]{64}")) {
          return Optional.empty();
        }
        RailFootprintCell cell =
            new RailFootprintCell(
                sample.get(0).getAsBigDecimal().intValueExact(),
                sample.get(1).getAsBigDecimal().intValueExact(),
                sample.get(2).getAsBigDecimal().intValueExact());
        if (cells.putIfAbsent(cell, signature) != null) {
          return Optional.empty();
        }
      }
      return cells.isEmpty() ? Optional.empty() : Optional.of(new RailTrackGeometry(cells));
    } catch (RuntimeException ex) {
      return Optional.empty();
    }
  }

  /** 独立校验采样集合，避免重启后把被截短或改写的凭据当成完整足迹。 */
  private static String checksum(JsonArray cells) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(cells.toString().getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("JVM 缺少 SHA-256", ex);
    }
  }
}

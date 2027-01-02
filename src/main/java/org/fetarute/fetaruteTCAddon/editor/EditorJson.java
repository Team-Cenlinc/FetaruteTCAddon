package org.fetarute.fetaruteTCAddon.editor;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Set;

/** v2 插件收包的严格子集。先拒绝重复键、过深对象与隐式类型转换，再交给 JOSE 或业务层。 */
final class EditorJson {
  private EditorJson() {}

  static void require(boolean condition) {
    if (!condition) {
      throw new IllegalArgumentException("编辑会话消息无效");
    }
  }

  static String encode(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  static byte[] decode(String segment, int max) {
    require(!segment.isEmpty() && segment.length() <= (max * 4 + 2) / 3);
    byte[] bytes = Base64.getUrlDecoder().decode(segment);
    require(bytes.length <= max && encode(bytes).equals(segment));
    return bytes;
  }

  static String utf8(byte[] bytes) throws CharacterCodingException {
    return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
  }

  static JsonObject parse(String raw) throws IOException {
    try (JsonReader reader = new JsonReader(new StringReader(raw))) {
      reader.setStrictness(Strictness.STRICT);
      JsonObject result = object(reader, 1);
      require(reader.peek() == JsonToken.END_DOCUMENT);
      return result;
    }
  }

  private static JsonObject object(JsonReader reader, int depth) throws IOException {
    require(depth <= 16);
    reader.beginObject();
    JsonObject obj = new JsonObject();
    while (reader.hasNext()) {
      String name = reader.nextName();
      require(!obj.has(name) && obj.size() < 32);
      switch (reader.peek()) {
        case BEGIN_OBJECT -> obj.add(name, object(reader, depth + 1));
        case BEGIN_ARRAY -> {
          // 仅停靠表批次可带数组。逐项限长，子动作不允许再嵌套批次。
          require(depth == 2 && name.equals("changes"));
          var changes = new JsonArray();
          reader.beginArray();
          while (reader.hasNext()) {
            require(changes.size() < StopChange.LIMIT && reader.peek() == JsonToken.BEGIN_OBJECT);
            changes.add(object(reader, depth + 1));
          }
          reader.endArray();
          obj.add(name, changes);
        }
        case NUMBER -> obj.addProperty(name, Long.parseLong(reader.nextString()));
        case BOOLEAN -> obj.addProperty(name, reader.nextBoolean());
        case STRING -> obj.addProperty(name, reader.nextString());
        default -> throw new IllegalArgumentException("不支持的编辑字段");
      }
    }
    reader.endObject();
    return obj;
  }

  static void fields(JsonObject value, String... names) {
    require(value.keySet().equals(Set.of(names)));
  }

  static String text(JsonObject obj, String name) {
    require(
        obj.has(name)
            && obj.get(name).isJsonPrimitive()
            && obj.getAsJsonPrimitive(name).isString());
    return obj.get(name).getAsString();
  }

  static long number(JsonObject obj, String name) {
    require(
        obj.has(name)
            && obj.get(name).isJsonPrimitive()
            && obj.getAsJsonPrimitive(name).isNumber());
    return obj.get(name).getAsLong();
  }
}

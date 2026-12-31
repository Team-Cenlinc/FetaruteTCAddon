package org.fetarute.fetaruteTCAddon.editor;

import com.google.gson.JsonObject;

/** 业务层的响应只交给会话加密，错误内容限于协议错误码。 */
record EditorReply(String type, JsonObject body) {
  static EditorReply error(String code) {
    JsonObject body = new JsonObject();
    body.addProperty("code", code);
    return new EditorReply("error", body);
  }
}

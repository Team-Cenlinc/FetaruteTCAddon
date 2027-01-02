package org.fetarute.fetaruteTCAddon.editor;

import static org.fetarute.fetaruteTCAddon.editor.EditorJson.*;

import com.google.gson.JsonObject;
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.ECDHDecrypter;
import com.nimbusds.jose.crypto.ECDHEncrypter;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;

/** 每次邀请独占两把临时私钥。接收端先验证 JWE 和内层签名，配对还要在游戏内独立核对两项指纹。 此对象只由单个会话的后台线程串行调用，任何解码异常都终止整场会话。 */
final class EditorCrypto {
  static final int MAX_WIRE = 256 * 1024;
  private static final String SIGNED = "ftca-editor-v2+jws";
  private static final String ENCRYPTED = "ftca-editor-v2+jwe";
  private final ECKey signing;
  private final ECKey receiver;
  private final String sid;
  private Optional<Peer> peer = Optional.empty();
  private boolean confirmed;
  private long incoming;
  private long outgoing;
  // 每个请求按序完成。预览和确认回执共用一个请求号，发送序号仍各自递增。
  private long answered;
  private boolean awaitingResult;

  EditorCrypto(String sid) throws JOSEException {
    this.sid = sid;
    signing = new ECKeyGenerator(Curve.P_256).generate();
    receiver = new ECKeyGenerator(Curve.P_256).generate();
  }

  /** 仅向原玩家私发链接片段中的两个公钥，不让中转选择插件身份。 */
  String invitationKeys() {
    return "&signKey=" + publicParam(signing) + "&encKey=" + publicParam(receiver);
  }

  private static String publicParam(ECKey key) {
    return encode(key.toPublicJWK().toJSONString().getBytes(StandardCharsets.UTF_8));
  }

  private static ECKey key(JsonObject jwk) throws ParseException {
    fields(jwk, "kty", "crv", "x", "y");
    require("EC".equals(text(jwk, "kty")) && "P-256".equals(text(jwk, "crv")));
    require(decode(text(jwk, "x"), 32).length == 32 && decode(text(jwk, "y"), 32).length == 32);
    return ECKey.parse(jwk.toString());
  }

  private static String pin(ECKey key) throws JOSEException {
    return key.computeThumbprint().toString();
  }

  private Peer candidate(JsonObject body) throws JOSEException, ParseException {
    fields(body, "signKey", "encKey", "pluginSignJkt", "pluginEncJkt");
    ECKey sign = key(body.getAsJsonObject("signKey"));
    ECKey enc = key(body.getAsJsonObject("encKey"));
    require(
        pin(signing).equals(text(body, "pluginSignJkt"))
            && pin(receiver).equals(text(body, "pluginEncJkt")));
    require(Set.of(pin(signing), pin(receiver), pin(sign), pin(enc)).size() == 4);
    return new Peer(sign, enc);
  }

  /** 先验证首帧的候选身份，只有游戏命令匹配后才固定浏览器密钥。 */
  Request open(String wire, Instant now) throws JOSEException, ParseException, IOException {
    require((incoming == 0 || confirmed && answered == incoming) && wire.length() <= MAX_WIRE);
    String[] parts = wire.split("\\.", -1);
    require(parts.length == 5 && parts[1].isEmpty());
    JsonObject outer = parse(utf8(decode(parts[0], 1024)));
    fields(outer, "alg", "enc", "typ", "cty", "epk");
    require(
        "ECDH-ES".equals(text(outer, "alg"))
            && "A256GCM".equals(text(outer, "enc"))
            && ENCRYPTED.equals(text(outer, "typ"))
            && SIGNED.equals(text(outer, "cty")));
    ECKey ephemeral = key(outer.getAsJsonObject("epk"));
    require(decode(parts[2], 12).length == 12 && decode(parts[4], 16).length == 16);
    decode(parts[3], 180 * 1024);
    JWEObject envelope = JWEObject.parse(wire);
    envelope.decrypt(new ECDHDecrypter(receiver));
    String compact = utf8(envelope.getPayload().toBytes());
    String[] inner = compact.split("\\.", -1);
    require(inner.length == 3 && decode(inner[2], 64).length == 64);
    JsonObject head = parse(utf8(decode(inner[0], 256)));
    fields(head, "alg", "typ");
    require("ES256".equals(text(head, "alg")) && SIGNED.equals(text(head, "typ")));
    byte[] raw = decode(inner[1], 128 * 1024);
    JWSObject signed = JWSObject.parse(compact);
    if (peer.isPresent()) {
      require(signed.verify(new ECDSAVerifier(peer.get().sign())));
    }
    JsonObject msg = parse(utf8(raw));
    fields(msg, "v", "sid", "from", "seq", "iat", "exp", "type", "body");
    long seq = number(msg, "seq");
    long issued = number(msg, "iat");
    long expires = number(msg, "exp");
    require(
        number(msg, "v") == 2
            && sid.equals(text(msg, "sid"))
            && "browser".equals(text(msg, "from"))
            && seq == incoming + 1
            && issued > 0
            && issued <= now.getEpochSecond() + 5
            && expires > issued
            && expires - issued <= 30
            && expires >= now.getEpochSecond() - 5);
    String type = text(msg, "type");
    JsonObject body = msg.getAsJsonObject("body");
    require((seq == 1) == type.equals("pair.hello"));
    if (seq == 1) {
      Peer proposed = candidate(body);
      require(signed.verify(new ECDSAVerifier(proposed.sign())));
      peer = Optional.of(proposed);
    }
    Peer remote = peer.orElseThrow();
    require(
        !Set.of(pin(signing), pin(receiver), pin(remote.sign()), pin(remote.enc()))
            .contains(pin(ephemeral)));
    incoming = seq;
    return new Request(type, body, seq);
  }

  JsonObject confirm(String room, String sign, String enc, Instant expires) throws JOSEException {
    Peer remote = peer.orElseThrow();
    require(
        !confirmed
            && incoming == 1
            && outgoing == 0
            && room.equals(sid)
            && pin(remote.sign()).equals(sign)
            && pin(remote.enc()).equals(enc));
    JsonObject body = new JsonObject();
    confirmed = true;
    body.addProperty("browserSignJkt", sign);
    body.addProperty("browserEncJkt", enc);
    com.google.gson.JsonArray capabilities = new com.google.gson.JsonArray();
    capabilities.add("catalog.list");
    body.add("capabilities", capabilities);
    body.addProperty("expiresAt", expires.getEpochSecond());
    return body;
  }

  /** 每条响应都重新协商内容密钥，JWE 头部只含固定算法信息和一次性公钥。 */
  String seal(String type, JsonObject body, long replyTo, Instant now) throws JOSEException {
    require(
        confirmed
            && replyTo == incoming
            && answered + 1 == incoming
            && (!awaitingResult || "commit.result".equals(type) || "error".equals(type))
            && (awaitingResult || !"commit.result".equals(type))
            && (outgoing == 0) == "session.ready".equals(type));
    JsonObject msg = new JsonObject();
    msg.addProperty("v", 2);
    msg.addProperty("sid", sid);
    msg.addProperty("from", "plugin");
    msg.addProperty("seq", ++outgoing);
    msg.addProperty("iat", now.getEpochSecond());
    msg.addProperty("exp", now.getEpochSecond() + 30);
    msg.addProperty("type", type);
    msg.addProperty("replyTo", replyTo);
    msg.add("body", body);
    byte[] payload = msg.toString().getBytes(StandardCharsets.UTF_8);
    require(payload.length <= 128 * 1024);
    JWSObject signed =
        new JWSObject(
            new JWSHeader.Builder(JWSAlgorithm.ES256).type(new JOSEObjectType(SIGNED)).build(),
            new Payload(payload));
    signed.sign(new ECDSASigner(signing));
    JWEObject encrypted =
        new JWEObject(
            new JWEHeader.Builder(JWEAlgorithm.ECDH_ES, EncryptionMethod.A256GCM)
                .type(new JOSEObjectType(ENCRYPTED))
                .contentType(SIGNED)
                .build(),
            new Payload(signed.serialize()));
    encrypted.encrypt(new ECDHEncrypter(peer.orElseThrow().enc()));
    String wire = encrypted.serialize();
    require(wire.length() <= MAX_WIRE);
    awaitingResult = "preview.ready".equals(type);
    if (!awaitingResult) {
      answered = incoming;
    }
    return wire;
  }

  private record Peer(ECKey sign, ECKey enc) {}

  record Request(String type, JsonObject body, long seq) {}
}

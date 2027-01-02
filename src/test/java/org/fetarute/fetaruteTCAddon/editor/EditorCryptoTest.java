package org.fetarute.fetaruteTCAddon.editor;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.ECDHDecrypter;
import com.nimbusds.jose.crypto.ECDHEncrypter;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 使用独立的浏览器密钥构造协议帧，覆盖验签、游戏内确认和顺序控制。 */
class EditorCryptoTest {
  private static final Instant NOW = Instant.ofEpochSecond(1800000000);
  private static final String SID = "oW6Ks4AUUGC6xH1o6xt4Uw";
  private static final String SIGNED = "ftca-editor-v2+jws";
  private EditorCrypto plugin;
  private ECKey pluginSign;
  private ECKey pluginEnc;
  private ECKey sign;
  private ECKey enc;
  private JsonObject hello;

  @BeforeEach
  void prepare() throws Exception {
    plugin = new EditorCrypto(SID);
    String[] keys = plugin.invitationKeys().split("&(?:signKey|encKey)=");
    pluginSign = ECKey.parse(EditorJson.utf8(EditorJson.decode(keys[1], 512)));
    pluginEnc = ECKey.parse(EditorJson.utf8(EditorJson.decode(keys[2], 512)));
    assertFalse(pluginSign.isPrivate());
    assertFalse(pluginEnc.isPrivate());
    sign = new ECKeyGenerator(Curve.P_256).generate();
    enc = new ECKeyGenerator(Curve.P_256).generate();
    hello = new JsonObject();
    hello.add("signKey", EditorJson.parse(sign.toPublicJWK().toJSONString()));
    hello.add("encKey", EditorJson.parse(enc.toPublicJWK().toJSONString()));
    hello.addProperty("pluginSignJkt", pin(pluginSign));
    hello.addProperty("pluginEncJkt", pin(pluginEnc));
  }

  private static String pin(ECKey key) throws JOSEException {
    return key.computeThumbprint().toString();
  }

  private String request(int seq, ECKey signer) throws Exception {
    JsonObject msg = new JsonObject();
    msg.addProperty("v", 2);
    msg.addProperty("sid", SID);
    msg.addProperty("from", "browser");
    msg.addProperty("seq", seq);
    msg.addProperty("iat", NOW.getEpochSecond());
    msg.addProperty("exp", NOW.plusSeconds(30).getEpochSecond());
    msg.addProperty("type", seq == 1 ? "pair.hello" : "catalog.list");
    msg.add("body", seq == 1 ? hello : new JsonObject());
    JWSObject jws =
        new JWSObject(
            new JWSHeader.Builder(JWSAlgorithm.ES256).type(new JOSEObjectType(SIGNED)).build(),
            new Payload(msg.toString()));
    jws.sign(new ECDSASigner(signer));
    JWEObject jwe =
        new JWEObject(
            new JWEHeader.Builder(JWEAlgorithm.ECDH_ES, EncryptionMethod.A256GCM)
                .type(new JOSEObjectType("ftca-editor-v2+jwe"))
                .contentType(SIGNED)
                .build(),
            new Payload(jws.serialize()));
    jwe.encrypt(new ECDHEncrypter(pluginEnc));
    return jwe.serialize();
  }

  @Test
  void roundTripRequiresGameProofAndRejectsReplays() throws Exception {
    var first = plugin.open(request(1, sign), NOW);
    assertEquals("pair.hello", first.type());
    assertThrows(IllegalArgumentException.class, () -> plugin.seal("session.ready", hello, 1, NOW));
    assertThrows(IllegalArgumentException.class, () -> plugin.open(request(2, sign), NOW));
    Instant expires = NOW.plusSeconds(1800);
    assertThrows(
        IllegalArgumentException.class,
        () -> plugin.confirm("wrong", pin(sign), pin(enc), expires));
    assertThrows(
        IllegalArgumentException.class,
        () -> plugin.confirm(SID, pin(sign), pin(pluginEnc), expires));
    assertThrows(
        IllegalArgumentException.class,
        () -> plugin.confirm(SID, pin(pluginSign), pin(enc), expires));
    JsonObject ready = plugin.confirm(SID, pin(sign), pin(enc), expires);
    assertThrows(
        IllegalArgumentException.class, () -> plugin.confirm(SID, pin(sign), pin(enc), expires));
    String wire = plugin.seal("session.ready", ready, first.seq(), NOW);
    JWEObject envelope = JWEObject.parse(wire);
    envelope.decrypt(new ECDHDecrypter(enc));
    JWSObject response = JWSObject.parse(envelope.getPayload().toString());
    assertTrue(response.verify(new ECDSAVerifier(pluginSign)));
    var msg = JsonParser.parseString(response.getPayload().toString()).getAsJsonObject();
    assertEquals(ready, msg.get("body"));
    assertEquals(1, msg.get("replyTo").getAsInt());
    assertThrows(IllegalArgumentException.class, () -> plugin.open(request(3, sign), NOW));
    assertThrows(IllegalArgumentException.class, () -> plugin.open(request(2, enc), NOW));
    String list = request(2, sign);
    assertEquals("catalog.list", plugin.open(list, NOW).type());
    assertFalse(plugin.seal("catalog.page", new JsonObject(), 2, NOW).contains("catalog.page"));
    assertThrows(IllegalArgumentException.class, () -> plugin.open(list, NOW));
  }

  @Test
  void invalidFramesNeverPair() throws Exception {
    String frame = request(1, sign);
    assertThrows(IllegalArgumentException.class, () -> plugin.open("{}", NOW));
    assertThrows(IllegalArgumentException.class, () -> plugin.open("a.b.c", NOW));
    assertThrows(IllegalArgumentException.class, () -> plugin.open(frame, NOW.plusSeconds(36)));
    assertThrows(IllegalArgumentException.class, () -> plugin.open(frame, NOW.minusSeconds(6)));
    assertThrows(IllegalArgumentException.class, () -> plugin.open(request(1, enc), NOW));
    int tag = frame.lastIndexOf('.') + 1;
    String changed =
        frame.substring(0, tag) + (frame.charAt(tag) == 'A' ? "B" : "A") + frame.substring(tag + 1);
    assertThrows(JOSEException.class, () -> plugin.open(changed, NOW));
    hello.add("encKey", hello.get("signKey"));
    assertThrows(IllegalArgumentException.class, () -> plugin.open(request(1, sign), NOW));
  }

  @Test
  void rejectsMismatchedInvitation() throws Exception {
    hello.addProperty("pluginEncJkt", pin(pluginSign));
    assertThrows(IllegalArgumentException.class, () -> plugin.open(request(1, sign), NOW));
  }
}

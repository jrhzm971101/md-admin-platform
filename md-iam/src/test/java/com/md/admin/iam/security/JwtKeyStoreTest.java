package com.md.admin.iam.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtKeyStoreTest {

    @TempDir
    Path tempDir;

    private JwtKeyStore load(String keyFile, String pem) throws Exception {
        JwtProperties props = new JwtProperties();
        props.setKeyStoreFile(keyFile);
        props.setPrivateKey(pem);
        JwtKeyStore store = new JwtKeyStore(props);
        store.init();
        return store;
    }

    private static String pkcs8Pem(KeyPair pair) {
        String base64 = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(pair.getPrivate().getEncoded());
        return "-----BEGIN PRIVATE KEY-----\n" + base64 + "\n-----END PRIVATE KEY-----\n";
    }

    /**
     * 这条是"重启即全体掉线"那个坑的回归测试：
     * 密钥落盘后，第二次启动必须复用同一把钥匙、给出同一个 kid。
     */
    @Test
    void 落盘后第二次启动复用同一把密钥() throws Exception {
        String file = tempDir.resolve("jwt.pem").toString();

        JwtKeyStore first = load(file, null);
        JwtKeyStore second = load(file, null);

        assertEquals(first.signingKey().getKeyID(), second.signingKey().getKeyID());
        assertEquals(first.publicJwks(), second.publicJwks());
        assertTrue(Files.exists(Path.of(file)));
    }

    /** kid 写死的话，换密钥后下游缓存的 JWKS 会"同一 kid 两把钥匙"，验签莫名失败。 */
    @Test
    void 不同密钥给出不同kid() throws Exception {
        JwtKeyStore one = load(tempDir.resolve("a.pem").toString(), null);
        JwtKeyStore two = load(tempDir.resolve("b.pem").toString(), null);

        assertFalse(one.signingKey().getKeyID().equals(two.signingKey().getKeyID()));
    }

    @Test
    void 显式配置key_id时以配置为准() throws Exception {
        JwtProperties props = new JwtProperties();
        props.setKeyStoreFile(tempDir.resolve("jwt.pem").toString());
        props.setKeyId("md-iam-prod");
        JwtKeyStore store = new JwtKeyStore(props);
        store.init();

        assertEquals("md-iam-prod", store.signingKey().getKeyID());
    }

    @Test
    void 配了PEM私钥就直接用它且不落盘() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        String file = tempDir.resolve("should-not-exist.pem").toString();

        JwtKeyStore store = load(file, pkcs8Pem(pair));

        assertEquals(pair.getPublic(), store.publicKey());
        assertFalse(Files.exists(Path.of(file)), "配了 PEM 就不该再往磁盘写一份私钥");
    }

    /**
     * 密钥文件损坏时必须启动失败。悄悄换一把新钥匙会把所有在线用户踢下线，
     * 而且把"文件被人动过"这件事掩盖掉。
     */
    @Test
    void 密钥文件损坏时启动失败() throws Exception {
        Path file = tempDir.resolve("broken.pem");
        Files.writeString(file, "这不是一个 PEM");

        assertThrows(IllegalStateException.class, () -> load(file.toString(), null));
    }

    @Test
    void jwks只暴露公钥() throws Exception {
        JwtKeyStore store = load(tempDir.resolve("jwt.pem").toString(), null);

        String jwks = store.publicJwks();

        assertTrue(jwks.contains("\"kty\""));
        assertFalse(jwks.contains("\"d\""), "JWKS 里出现 d（私钥指数）等于把私钥发出去了");
    }
}

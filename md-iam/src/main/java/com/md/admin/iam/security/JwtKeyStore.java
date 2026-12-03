package com.md.admin.iam.security;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

/**
 * RSA 密钥持有：签发用私钥 / {@code /auth/jwks} 只暴露公钥。
 *
 * <p>密钥来源按优先级三选一：
 * <ol>
 *   <li>{@code md.iam.jwt.private-key}：PKCS#8 PEM，生产走 env/Nacos 注入；</li>
 *   <li>{@code md.iam.jwt.key-store-file}：本地/内网部署用它落盘，首次启动生成、之后复用；</li>
 *   <li>都没有且写不进文件：随机生成并 <b>WARN</b>（重启即换，等于所有已发令牌立刻失效）。</li>
 * </ol>
 *
 * <p>原来三个来源都没有时静默随机生成，症状很隐蔽：iam 一重启，全平台"莫名其妙全体掉线"，
 * 而且没有任何日志指向这里。现在至少会打一条 WARN 说清楚。
 *
 * <p>kid 默认不写死，由公钥内容派生：换密钥自动换 kid，避免下游缓存里的 JWKS
 * "同一个 kid 对应两把不同的钥匙"而验签失败。只有显式配了 {@code key-id} 才用它。
 */
@Component
public class JwtKeyStore {

    private static final Logger log = LoggerFactory.getLogger(JwtKeyStore.class);

    private static final String PRIVATE_KEY_TYPE = "PRIVATE KEY";

    private final JwtProperties props;

    private RSAKey rsaKey;

    public JwtKeyStore(JwtProperties props) {
        this.props = props;
    }

    @PostConstruct
    void init() throws Exception {
        RSAKey loaded = fromConfiguredPem();
        if (loaded == null) {
            loaded = fromKeyFile();
        }
        if (loaded == null) {
            loaded = generate();
            persist(loaded);
        }
        this.rsaKey = withKeyId(loaded);
        log.info("[md-iam] JWT 签名密钥就绪 kid={}", this.rsaKey.getKeyID());
    }

    private RSAKey fromConfiguredPem() throws Exception {
        String pem = props.getPrivateKey();
        if (pem == null || pem.isBlank()) {
            return null;
        }
        RSAPrivateKey privateKey = (RSAPrivateKey) KeyFactory.getInstance("RSA")
                .generatePrivate(new PKCS8EncodedKeySpec(decodePem(pem)));
        return new RSAKey.Builder((RSAPublicKey) derivePublic(privateKey))
                .privateKey(privateKey)
                .build();
    }

    /**
     * 从 PKCS#8 私钥反推公钥。
     * JDK 没有"由私钥算公钥"的公开 API，但 RSAPrivateCrtKey 自带 modulus 与 publicExponent，
     * 拼一个 RSAPublicKeySpec 即可。非 CRT 私钥（少见）才需要走 OpenSSL 转一遍。
     */
    private RSAPublicKey derivePublic(RSAPrivateKey privateKey) throws Exception {
        if (!(privateKey instanceof java.security.interfaces.RSAPrivateCrtKey crt)) {
            throw new IllegalStateException("md.iam.jwt.private-key 必须是 PKCS#8 的 CRT 格式私钥（openssl genrsa 生成的就是）");
        }
        return (RSAPublicKey) KeyFactory.getInstance("RSA")
                .generatePublic(new java.security.spec.RSAPublicKeySpec(crt.getModulus(), crt.getPublicExponent()));
    }

    private RSAKey fromKeyFile() {
        String file = props.getKeyStoreFile();
        if (file == null || file.isBlank()) {
            return null;
        }
        Path path = Path.of(file);
        if (!Files.isRegularFile(path)) {
            return null;
        }
        try {
            RSAPrivateKey privateKey = (RSAPrivateKey) KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(decodePem(Files.readString(path, StandardCharsets.UTF_8))));
            return new RSAKey.Builder(derivePublic(privateKey)).privateKey(privateKey).build();
        } catch (Exception e) {
            // 文件损坏时**不要**悄悄换一把新钥匙：那会把所有在线用户踢下线，
            // 而且掩盖了"密钥文件被人动过"这件事。直接启动失败，让人去看一眼文件。
            throw new IllegalStateException("读取 JWT 私钥文件失败，请检查内容或删除后重新生成: " + path.toAbsolutePath(), e);
        }
    }

    private RSAKey generate() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        return new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                .privateKey((RSAPrivateKey) pair.getPrivate())
                .build();
    }

    private void persist(RSAKey key) {
        String file = props.getKeyStoreFile();
        if (file == null || file.isBlank()) {
            log.warn("[md-iam] 未配置私钥与私钥文件路径：本次签名密钥是临时的，重启后所有令牌失效。"
                    + "生产请配 md.iam.jwt.private-key 或 md.iam.jwt.key-store-file。");
            return;
        }
        try {
            Path path = Path.of(file).toAbsolutePath();
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            byte[] der = key.toRSAPrivateKey().getEncoded();
            Files.writeString(path, toPem(PRIVATE_KEY_TYPE, der), StandardCharsets.UTF_8);
            log.info("[md-iam] 已生成并保存 JWT 私钥到 {}（后续启动复用，勿提交到仓库）", path);
        } catch (Exception e) {
            log.warn("[md-iam] JWT 私钥写入 {} 失败：本次密钥仅存活到进程结束。原因: {}", file, e.getMessage());
        }
    }

    private RSAKey withKeyId(RSAKey key) throws Exception {
        String configured = props.getKeyId();
        String keyId = configured == null || configured.isBlank() ? "md-iam-" + fingerprint(key) : configured;
        return new RSAKey.Builder(key.toRSAPublicKey())
                .privateKey(key.toRSAPrivateKey())
                .keyID(keyId)
                .build();
    }

    /** 公钥内容的短指纹（16 位十六进制）。换密钥必换 kid，下游缓存的 JWKS 才不会串。 */
    private String fingerprint(RSAKey key) {
        try {
            return Tokens.sha256Hex(Base64.getEncoder().encodeToString(key.toRSAPublicKey().getEncoded())).substring(0, 16);
        } catch (Exception e) {
            throw new IllegalStateException("计算密钥指纹失败", e);
        }
    }

    private static byte[] decodePem(String pem) {
        String base64 = pem.replaceAll("-----BEGIN [^-]+-----", "")
                .replaceAll("-----END [^-]+-----", "")
                .replaceAll("\\s", "");
        return Base64.getDecoder().decode(base64);
    }

    private static String toPem(String type, byte[] der) {
        String base64 = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der);
        return "-----BEGIN " + type + "-----\n" + base64 + "\n-----END " + type + "-----\n";
    }

    public RSAKey signingKey() {
        return rsaKey;
    }

    /** 本地验签用公钥：md-iam 自身校验令牌，避免 HTTP 自调用 /auth/jwks。 */
    public RSAPublicKey publicKey() {
        try {
            return rsaKey.toRSAPublicKey();
        } catch (Exception e) {
            throw new IllegalStateException("获取公钥失败", e);
        }
    }

    /** 公钥 JWK Set 文本，供 /auth/jwks 与各服务拉取验签。 */
    public String publicJwks() {
        try {
            return new JWKSet(rsaKey.toPublicJWK()).toString();
        } catch (Exception e) {
            throw new IllegalStateException("生成 JWKS 失败", e);
        }
    }

    public String issuer() {
        return props.getIssuer();
    }

    public long ttlSeconds() {
        return props.getTtlSeconds();
    }

    public long refreshTtlSeconds() {
        return props.getRefreshTtlSeconds();
    }

    public long refreshReuseGraceSeconds() {
        return props.getRefreshReuseGraceSeconds();
    }
}

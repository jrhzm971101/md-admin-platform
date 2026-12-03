package com.md.admin.iam.controller;

import com.md.admin.iam.security.JwtKeyStore;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 暴露公钥 JWKS，供网关/各业务平台拉取验签（匿名放行）。 */
@RestController
public class JwksController {

    private final JwtKeyStore keyStore;

    public JwksController(JwtKeyStore keyStore) {
        this.keyStore = keyStore;
    }

    @GetMapping(value = "/auth/jwks", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> jwks() {
        return ResponseEntity.ok(keyStore.publicJwks());
    }
}

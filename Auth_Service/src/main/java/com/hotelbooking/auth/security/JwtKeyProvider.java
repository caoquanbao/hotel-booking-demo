package com.hotelbooking.auth.security;

import com.hotelbooking.auth.config.AuthProperties;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * Holds the RSA key pair used to sign tokens (RS256). Production keys come from PEM configuration
 * (environment/secret store); an ephemeral key is generated only when explicitly allowed (dev/test).
 */
@Slf4j
@Component
public class JwtKeyProvider {

    private final RSAKey rsaKey;

    public JwtKeyProvider(AuthProperties properties) {
        AuthProperties.Jwt jwt = properties.getJwt();
        try {
            RSAPublicKey publicKey;
            RSAPrivateKey privateKey;
            if (hasText(jwt.getPrivateKeyPem()) && hasText(jwt.getPublicKeyPem())) {
                KeyFactory factory = KeyFactory.getInstance("RSA");
                privateKey = (RSAPrivateKey) factory.generatePrivate(new PKCS8EncodedKeySpec(pemBody(jwt.getPrivateKeyPem())));
                publicKey = (RSAPublicKey) factory.generatePublic(new X509EncodedKeySpec(pemBody(jwt.getPublicKeyPem())));
            } else if (jwt.isGenerateKeyIfMissing()) {
                log.warn("No JWT signing key configured: generating an EPHEMERAL RSA key. Tokens become invalid on restart. Never use this in production.");
                KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
                generator.initialize(2048);
                KeyPair pair = generator.generateKeyPair();
                publicKey = (RSAPublicKey) pair.getPublic();
                privateKey = (RSAPrivateKey) pair.getPrivate();
            } else {
                throw new IllegalStateException("auth.jwt.private-key-pem and auth.jwt.public-key-pem must be configured");
            }
            RSAKey withoutKid = new RSAKey.Builder(publicKey).privateKey(privateKey).keyUse(KeyUse.SIGNATURE).build();
            this.rsaKey = new RSAKey.Builder(withoutKid).keyID(withoutKid.computeThumbprint().toString()).build();
        } catch (NoSuchAlgorithmException | java.security.spec.InvalidKeySpecException | JOSEException ex) {
            throw new IllegalStateException("Invalid JWT key configuration", ex);
        }
    }

    public RSAKey signingKey() {
        return rsaKey;
    }

    public RSAPublicKey publicKey() {
        try {
            return rsaKey.toRSAPublicKey();
        } catch (JOSEException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Public part only, safe to publish. */
    public JWKSet publicJwkSet() {
        return new JWKSet(rsaKey.toPublicJWK());
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static byte[] pemBody(String pem) {
        String body = pem.replaceAll("-----BEGIN [A-Z ]+-----", "")
                .replaceAll("-----END [A-Z ]+-----", "")
                .replaceAll("\\\\n", "")
                .replaceAll("\\s", "");
        return Base64.getDecoder().decode(body);
    }
}

package com.inloe.poc.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SecretCipherTest {

    @Test
    void roundTripsAndProducesVersionedCipherText() {
        SecretCipher cipher = SecretCipher.of("unit-test-secret");
        String sealed = cipher.encrypt("sk-1234567890");
        assertTrue(sealed.startsWith("v1."));
        assertEquals(3, sealed.split("\\.").length);
        assertEquals("sk-1234567890", cipher.decrypt(sealed));
        assertNotEquals(sealed, cipher.encrypt("sk-1234567890"));
    }

    @Test
    void rejectsTamperedOrForeignCipherText() {
        SecretCipher cipher = SecretCipher.of("unit-test-secret");
        String sealed = cipher.encrypt("sk-abc");
        assertThrows(ModelProviderException.class, () -> cipher.decrypt(sealed + "x"));
        assertThrows(ModelProviderException.class,
                () -> SecretCipher.of("another-secret").decrypt(sealed));
        assertThrows(ModelProviderException.class, () -> cipher.decrypt("plain-text"));
    }

    @Test
    void refusesWhenSecretKeyMissing() {
        SecretCipher cipher = SecretCipher.of("  ");
        assertThrows(ModelProviderException.class, () -> cipher.encrypt("sk-abc"));
        ModelProviderException e = assertThrows(ModelProviderException.class, () -> cipher.decrypt("v1.a.b"));
        assertEquals("MODEL_SECRET_KEY_MISSING", e.code());
    }
}

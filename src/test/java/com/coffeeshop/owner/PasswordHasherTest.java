package com.coffeeshop.owner;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PasswordHasherTest {

    @Test
    void verifiesTheConfiguredDemoCredentialWithoutStoringPlaintext() {
        String configuredHash = "pbkdf2-sha256$210000$mLWgln5DBKs786huCCYXsw==$D6W7Gq0TPGTN8p5rhhsV8M2/052jJE+NVQRw7VMrNLM=";

        assertThat(PasswordHasher.isWellFormed(configuredHash)).isTrue();
        assertThat(PasswordHasher.verify("coffee-owner-demo-2026".toCharArray(), configuredHash)).isTrue();
        assertThat(PasswordHasher.verify("coffee-owner-demo-2025".toCharArray(), configuredHash)).isFalse();
        assertThat(PasswordHasher.verify("".toCharArray(), configuredHash)).isFalse();
    }

    @Test
    void hashesWithRandomSaltsAndVerifiesTheOriginalPassword() {
        String first = PasswordHasher.hash("a strong demo passphrase");
        String second = PasswordHasher.hash("a strong demo passphrase");

        assertThat(first).startsWith("pbkdf2-sha256$210000$").isNotEqualTo(second);
        assertThat(PasswordHasher.isWellFormed(first)).isTrue();
        assertThat(PasswordHasher.verify("a strong demo passphrase".toCharArray(), first)).isTrue();
        assertThat(PasswordHasher.verify("a strong demo passphrase".toCharArray(), second)).isTrue();
        assertThat(PasswordHasher.verify("different".toCharArray(), first)).isFalse();
    }

    @Test
    void rejectsMalformedAndUnreasonablyExpensiveEncodings() {
        for (String malformed : new String[]{
                null, "", "plaintext", "pbkdf2-sha256$210000$onlysalt",
                "pbkdf2-sha256$not-a-number$c2FsdHNhbHRzYWx0c2FsdA==$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "bcrypt$210000$c2FsdHNhbHRzYWx0c2FsdA==$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "pbkdf2-sha256$210000$c2FsdHNhbHRzYWx0c2FsdA==$not-base64",
                "pbkdf2-sha256$99999999$c2FsdHNhbHRzYWx0c2FsdA==$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="}) {
            assertThat(PasswordHasher.isWellFormed(malformed)).isFalse();
            assertThat(PasswordHasher.verify("anything".toCharArray(), malformed)).isFalse();
        }
        assertThat(PasswordHasher.verify(null, PasswordHasher.hash("x"))).isFalse();
    }
}

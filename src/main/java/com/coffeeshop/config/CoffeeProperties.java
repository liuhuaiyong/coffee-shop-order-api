package com.coffeeshop.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Environment-supplied settings. The owner password is only ever accepted as a
 * PBKDF2 hash, never as plaintext.
 */
@ConfigurationProperties(prefix = "coffee")
public class CoffeeProperties {

    private final Owner owner = new Owner();

    public Owner getOwner() {
        return owner;
    }

    public static class Owner {
        private String username = "owner";
        private String passwordHash = "";

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPasswordHash() {
            return passwordHash;
        }

        public void setPasswordHash(String passwordHash) {
            this.passwordHash = passwordHash;
        }
    }
}

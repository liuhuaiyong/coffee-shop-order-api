package com.coffeeshop.owner;

import com.coffeeshop.config.CoffeeProperties;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import org.springframework.stereotype.Service;

@Service
public class OwnerAuthService {

    private final OwnerRepository ownerRepository;
    private final CoffeeProperties properties;

    public OwnerAuthService(OwnerRepository ownerRepository, CoffeeProperties properties) {
        this.ownerRepository = ownerRepository;
        this.properties = properties;
    }

    /** Throws one indistinguishable error for a missing, malformed or wrong credential. */
    public void requireOwner(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.regionMatches(true, 0, "Basic ", 0, 6)) {
            throw new OwnerAuthenticationException();
        }
        String decoded;
        try {
            decoded = new String(Base64.getDecoder().decode(authorizationHeader.substring(6).trim()), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            throw new OwnerAuthenticationException();
        }
        int separator = decoded.indexOf(':');
        if (separator <= 0) {
            throw new OwnerAuthenticationException();
        }
        String username = decoded.substring(0, separator);
        char[] password = decoded.substring(separator + 1).toCharArray();
        try {
            Optional<OwnerAccount> account = ownerRepository.findEnabledByUsername(username);
            // Unknown usernames perform a real PBKDF2 derivation as well, avoiding a cheap
            // user-enumeration timing signal. The configured hash is never a plaintext secret.
            String expectedHash = account.map(OwnerAccount::passwordHash)
                    .orElseGet(() -> properties.getOwner().getPasswordHash());
            boolean passwordMatches = PasswordHasher.verify(password, expectedHash);
            if (account.isEmpty() || !passwordMatches) {
                throw new OwnerAuthenticationException();
            }
        } finally {
            Arrays.fill(password, '\0');
        }
    }
}

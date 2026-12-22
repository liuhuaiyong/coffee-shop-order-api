package com.coffeeshop.owner;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class OwnerRepository {

    private final JdbcTemplate jdbc;

    public OwnerRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<OwnerAccount> findEnabledByUsername(String username) {
        List<OwnerAccount> accounts = jdbc.query(
                "SELECT username, password_hash FROM owners WHERE username = ? AND enabled = TRUE",
                (rs, row) -> new OwnerAccount(rs.getString("username"), rs.getString("password_hash")),
                username);
        return accounts.stream().findFirst();
    }
}

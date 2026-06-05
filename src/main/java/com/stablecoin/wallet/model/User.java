package com.stablecoin.wallet.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "users")
@Getter
@Setter
public class User {

    @Id
    private String id;

    private String email;
    private String password;           // Hashed password (BCrypt)
    private String fullName;
    private boolean enabled = true;
    private boolean kycCompleted = false;
    private Instant createdAt = Instant.now();
}

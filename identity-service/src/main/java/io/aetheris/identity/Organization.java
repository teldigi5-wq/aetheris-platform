package io.aetheris.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "identity_organizations")
public class Organization {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    /** Set only for an account's personal organization (exactly one member). */
    @Column(name = "personal_owner_id", unique = true, updatable = false)
    private Long personalOwnerId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Organization() {
    }

    private Organization(String name, Long personalOwnerId) {
        this.name = name;
        this.personalOwnerId = personalOwnerId;
        this.createdAt = Instant.now();
    }

    static Organization shared(String name) {
        return new Organization(name, null);
    }

    static Organization personalFor(IdentityAccount account) {
        String base = account.getName().length() > 88 ? account.getName().substring(0, 88) : account.getName();
        return new Organization(base + " workspace", account.getId());
    }

    public Long getId() { return id; }
    public String getName() { return name; }
    public boolean isPersonal() { return personalOwnerId != null; }
    public Instant getCreatedAt() { return createdAt; }
}

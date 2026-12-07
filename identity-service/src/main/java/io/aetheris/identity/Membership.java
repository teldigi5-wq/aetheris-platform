package io.aetheris.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "identity_memberships")
@IdClass(Membership.Key.class)
public class Membership {
    @Id
    @Column(name = "organization_id")
    private Long organizationId;

    @Id
    @Column(name = "account_id")
    private Long accountId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private OrgRole role;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Membership() {
    }

    Membership(Long organizationId, Long accountId, OrgRole role) {
        this.organizationId = Objects.requireNonNull(organizationId);
        this.accountId = Objects.requireNonNull(accountId);
        this.role = Objects.requireNonNull(role);
        this.createdAt = Instant.now();
    }

    public Long getOrganizationId() { return organizationId; }
    public Long getAccountId() { return accountId; }
    public OrgRole getRole() { return role; }

    public static class Key implements Serializable {
        private Long organizationId;
        private Long accountId;

        public Key() {
        }

        public Key(Long organizationId, Long accountId) {
            this.organizationId = organizationId;
            this.accountId = accountId;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Key key && Objects.equals(organizationId, key.organizationId)
                && Objects.equals(accountId, key.accountId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(organizationId, accountId);
        }
    }
}

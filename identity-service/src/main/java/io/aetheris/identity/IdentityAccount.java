package io.aetheris.identity;

import jakarta.persistence.*;

@Entity
@Table(name = "identity_accounts", uniqueConstraints = @UniqueConstraint(columnNames = "email"))
public class IdentityAccount {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false, length = 180)
    private String email;

    @Column(nullable = false, length = 100)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private Role role = Role.API_CONSUMER;

    /** Organization new access tokens carry; null means the personal organization. */
    @Column(name = "active_organization_id")
    private Long activeOrganizationId;

    protected IdentityAccount() {}

    public IdentityAccount(String name, String email, String passwordHash, Role role) {
        this.name = name;
        this.email = email;
        this.passwordHash = passwordHash;
        this.role = role;
    }

    public Long getId() { return id; }
    public String getName() { return name; }
    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
    public Role getRole() { return role; }
    public Long getActiveOrganizationId() { return activeOrganizationId; }
    void setActiveOrganizationId(Long organizationId) { this.activeOrganizationId = organizationId; }
}

package io.aetheris.identity;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface MembershipRepository extends JpaRepository<Membership, Membership.Key> {
    List<Membership> findByAccountId(Long accountId);

    List<Membership> findByOrganizationId(Long organizationId);

    Optional<Membership> findByOrganizationIdAndAccountId(Long organizationId, Long accountId);
}

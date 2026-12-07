package io.aetheris.identity;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrganizationServiceRulesTest {
    private OrganizationRepository organizations;
    private MembershipRepository memberships;
    private IdentityAccountRepository accounts;
    private SessionCutoffs cutoffs;
    private OrganizationService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        organizations = mock(OrganizationRepository.class);
        memberships = mock(MembershipRepository.class);
        accounts = mock(IdentityAccountRepository.class);
        cutoffs = mock(SessionCutoffs.class);
        ObjectProvider<SessionCutoffs> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable(any())).thenReturn(cutoffs);
        service = new OrganizationService(organizations, memberships, mock(ProjectRepository.class), accounts, provider);
        when(organizations.findById(10L)).thenReturn(Optional.of(Organization.shared("Acme")));
    }

    private void member(long accountId, OrgRole role) {
        when(memberships.findByOrganizationIdAndAccountId(10L, accountId))
            .thenReturn(Optional.of(new Membership(10L, accountId, role)));
    }

    @Test
    void outsidersGetNotFoundForEveryOperation() {
        when(memberships.findByOrganizationIdAndAccountId(10L, 9L)).thenReturn(Optional.empty());
        assertThrows(OrganizationService.NotFoundException.class, () -> service.members(10L, 9L));
        assertThrows(OrganizationService.NotFoundException.class, () -> service.projects(10L, 9L));
        assertThrows(OrganizationService.NotFoundException.class,
            () -> service.addMember(10L, 9L, "x@example.invalid", OrgRole.MEMBER));
    }

    @Test
    void onlyOwnersGrantAdminAndNobodyGrantsOwner() {
        member(1L, OrgRole.ADMIN);
        assertThrows(OrganizationService.ForbiddenException.class,
            () -> service.addMember(10L, 1L, "x@example.invalid", OrgRole.ADMIN));
        member(2L, OrgRole.OWNER);
        assertThrows(OrganizationService.ForbiddenException.class,
            () -> service.addMember(10L, 2L, "x@example.invalid", OrgRole.OWNER));
        member(3L, OrgRole.MEMBER);
        assertThrows(OrganizationService.ForbiddenException.class,
            () -> service.addMember(10L, 3L, "x@example.invalid", OrgRole.MEMBER));
    }

    @Test
    void ownerCannotBeRemovedAndRemovalRevokesTokens() {
        member(1L, OrgRole.OWNER);
        member(2L, OrgRole.MEMBER);
        member(3L, OrgRole.ADMIN);
        assertThrows(OrganizationService.ForbiddenException.class, () -> service.removeMember(10L, 3L, 1L));
        assertThrows(OrganizationService.ForbiddenException.class, () -> service.removeMember(10L, 1L, 1L));
        verify(cutoffs, never()).revokeIssuedBefore(anyLong());
        when(accounts.findById(2L)).thenReturn(Optional.empty());
        service.removeMember(10L, 3L, 2L);
        verify(cutoffs).revokeIssuedBefore(2L);
    }

    @Test
    void plainMembersCannotRemoveOthersButCanLeave() {
        member(2L, OrgRole.MEMBER);
        member(4L, OrgRole.MEMBER);
        assertThrows(OrganizationService.ForbiddenException.class, () -> service.removeMember(10L, 2L, 4L));
        when(accounts.findById(2L)).thenReturn(Optional.empty());
        service.removeMember(10L, 2L, 2L);
        verify(cutoffs).revokeIssuedBefore(2L);
    }
}

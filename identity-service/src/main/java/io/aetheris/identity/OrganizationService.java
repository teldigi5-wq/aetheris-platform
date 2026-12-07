package io.aetheris.identity;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Organizations, memberships and projects (owner-approved tenancy, issue #251).
 *
 * Rules:
 * - every account owns exactly one personal organization (one member only);
 * - access tokens carry the account's active organization and its role there;
 * - outsiders always get "not found" (no existence leak); members without the
 *   needed role get "forbidden";
 * - OWNER/ADMIN manage members and projects; only an OWNER grants ADMIN; the
 *   OWNER cannot be removed; any non-owner may leave;
 * - removing a member revokes that account's access tokens at once (the
 *   instant-logout cutoff), so a removed member cannot keep using the org.
 */
@Service
public class OrganizationService {
    /** The organization an access token is issued for. */
    public record ActiveOrganization(long id, OrgRole role) {
    }

    public record OrganizationView(long id, String name, boolean personal, OrgRole role) {
    }

    public record MemberView(long accountId, String name, String email, OrgRole role) {
    }

    public record ProjectView(long id, String name) {
    }

    private final OrganizationRepository organizations;
    private final MembershipRepository memberships;
    private final ProjectRepository projects;
    private final IdentityAccountRepository accounts;
    private final SessionCutoffs cutoffs;

    public OrganizationService(OrganizationRepository organizations, MembershipRepository memberships,
                               ProjectRepository projects, IdentityAccountRepository accounts,
                               ObjectProvider<SessionCutoffs> cutoffs) {
        this.organizations = organizations;
        this.memberships = memberships;
        this.projects = projects;
        this.accounts = accounts;
        this.cutoffs = cutoffs.getIfAvailable(() -> SessionCutoffs.NONE);
    }

    /** Creates the account's personal organization if it has none (idempotent). */
    @Transactional
    public Organization ensurePersonal(IdentityAccount account) {
        return organizations.findByPersonalOwnerId(account.getId()).orElseGet(() -> {
            Organization created = organizations.save(Organization.personalFor(account));
            memberships.save(new Membership(created.getId(), account.getId(), OrgRole.OWNER));
            return created;
        });
    }

    /** The active organization if still a member, otherwise the personal one. */
    @Transactional
    public ActiveOrganization activeFor(IdentityAccount account) {
        Long active = account.getActiveOrganizationId();
        if (active != null) {
            var membership = memberships.findByOrganizationIdAndAccountId(active, account.getId());
            if (membership.isPresent()) {
                return new ActiveOrganization(active, membership.get().getRole());
            }
        }
        Organization personal = ensurePersonal(account);
        return new ActiveOrganization(personal.getId(), OrgRole.OWNER);
    }

    @Transactional(readOnly = true)
    public List<OrganizationView> listFor(long accountId) {
        List<Membership> mine = memberships.findByAccountId(accountId);
        Map<Long, Organization> byId = organizations.findAllById(
                mine.stream().map(Membership::getOrganizationId).toList())
            .stream().collect(Collectors.toMap(Organization::getId, Function.identity()));
        return mine.stream()
            .filter(m -> byId.containsKey(m.getOrganizationId()))
            .map(m -> {
                Organization org = byId.get(m.getOrganizationId());
                return new OrganizationView(org.getId(), org.getName(), org.isPersonal(), m.getRole());
            })
            .sorted(Comparator.comparing(OrganizationView::personal).reversed()
                .thenComparing(OrganizationView::name, String.CASE_INSENSITIVE_ORDER))
            .toList();
    }

    @Transactional
    public OrganizationView create(long accountId, String name) {
        Organization org = organizations.save(Organization.shared(cleanName(name)));
        memberships.save(new Membership(org.getId(), accountId, OrgRole.OWNER));
        return new OrganizationView(org.getId(), org.getName(), false, OrgRole.OWNER);
    }

    @Transactional(readOnly = true)
    public List<MemberView> members(long organizationId, long actorId) {
        requireMember(organizationId, actorId);
        List<Membership> all = memberships.findByOrganizationId(organizationId);
        Map<Long, IdentityAccount> byId = accounts.findAllById(all.stream().map(Membership::getAccountId).toList())
            .stream().collect(Collectors.toMap(IdentityAccount::getId, Function.identity()));
        return all.stream()
            .filter(m -> byId.containsKey(m.getAccountId()))
            .map(m -> {
                IdentityAccount a = byId.get(m.getAccountId());
                return new MemberView(a.getId(), a.getName(), a.getEmail(), m.getRole());
            })
            .sorted(Comparator.comparing(MemberView::role).thenComparing(MemberView::email))
            .toList();
    }

    @Transactional
    public MemberView addMember(long organizationId, long actorId, String email, OrgRole role) {
        Membership actor = requireMember(organizationId, actorId);
        Organization org = organizations.findById(organizationId).orElseThrow(NotFoundException::new);
        if (!actor.getRole().canManage() || org.isPersonal() || role == null || role == OrgRole.OWNER
            || (role == OrgRole.ADMIN && actor.getRole() != OrgRole.OWNER)) {
            throw new ForbiddenException();
        }
        IdentityAccount target = accounts.findByEmailIgnoreCase(email == null ? "" : email.trim())
            .orElseThrow(UnknownAccountException::new);
        if (memberships.findByOrganizationIdAndAccountId(organizationId, target.getId()).isPresent()) {
            throw new ConflictException();
        }
        memberships.save(new Membership(organizationId, target.getId(), role));
        return new MemberView(target.getId(), target.getName(), target.getEmail(), role);
    }

    @Transactional
    public void removeMember(long organizationId, long actorId, long targetId) {
        Membership actor = requireMember(organizationId, actorId);
        Membership target = memberships.findByOrganizationIdAndAccountId(organizationId, targetId)
            .orElseThrow(NotFoundException::new);
        boolean leaving = actorId == targetId;
        if (target.getRole() == OrgRole.OWNER
            || (!leaving && !actor.getRole().canManage())
            || (!leaving && target.getRole() == OrgRole.ADMIN && actor.getRole() != OrgRole.OWNER)) {
            throw new ForbiddenException();
        }
        memberships.delete(target);
        accounts.findById(targetId).ifPresent(account -> {
            if (Long.valueOf(organizationId).equals(account.getActiveOrganizationId())) {
                account.setActiveOrganizationId(null);
                accounts.save(account);
            }
        });
        // Tokens issued for this organization must stop working now.
        cutoffs.revokeIssuedBefore(targetId);
    }

    @Transactional
    public ActiveOrganization switchTo(IdentityAccount account, long organizationId) {
        Membership membership = requireMember(organizationId, account.getId());
        account.setActiveOrganizationId(organizationId);
        accounts.save(account);
        return new ActiveOrganization(organizationId, membership.getRole());
    }

    @Transactional(readOnly = true)
    public List<ProjectView> projects(long organizationId, long actorId) {
        requireMember(organizationId, actorId);
        return projects.findByOrganizationIdOrderByNameAsc(organizationId).stream()
            .map(p -> new ProjectView(p.getId(), p.getName())).toList();
    }

    @Transactional
    public ProjectView createProject(long organizationId, long actorId, String name) {
        Membership actor = requireMember(organizationId, actorId);
        if (!actor.getRole().canManage()) {
            throw new ForbiddenException();
        }
        String clean = cleanName(name);
        if (projects.existsByOrganizationIdAndNameIgnoreCase(organizationId, clean)) {
            throw new ConflictException();
        }
        Project project = projects.save(new Project(organizationId, clean));
        return new ProjectView(project.getId(), project.getName());
    }

    private Membership requireMember(long organizationId, long accountId) {
        return memberships.findByOrganizationIdAndAccountId(organizationId, accountId)
            .orElseThrow(NotFoundException::new);
    }

    private static String cleanName(String name) {
        String clean = name == null ? "" : name.strip();
        if (clean.isEmpty() || clean.length() > 100) {
            throw new InvalidRequestException();
        }
        return clean;
    }

    public static class NotFoundException extends RuntimeException {}
    public static class ForbiddenException extends RuntimeException {}
    public static class ConflictException extends RuntimeException {}
    public static class UnknownAccountException extends RuntimeException {}
    public static class InvalidRequestException extends RuntimeException {}
}

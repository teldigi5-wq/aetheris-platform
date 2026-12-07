package io.aetheris.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/orgs")
public class OrganizationController {
    record CreateOrganizationRequest(@NotBlank @Size(max = 100) String name) {}
    record AddMemberRequest(@NotBlank @Email @Size(max = 180) String email, @NotNull OrgRole role) {}
    record CreateProjectRequest(@NotBlank @Size(max = 100) String name) {}

    private final OrganizationService organizations;
    private final IdentityService identity;

    public OrganizationController(OrganizationService organizations, IdentityService identity) {
        this.organizations = organizations;
        this.identity = identity;
    }

    private static long caller(HttpServletRequest request) {
        if (request.getAttribute(OrganizationApiAuthFilter.VERIFIED_UID) instanceof Long uid && uid > 0) {
            return uid;
        }
        throw new OrganizationService.NotFoundException(); // fail closed if the filter did not run
    }

    @GetMapping
    public List<OrganizationService.OrganizationView> mine(HttpServletRequest request) {
        return organizations.listFor(caller(request));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public OrganizationService.OrganizationView create(@Valid @RequestBody CreateOrganizationRequest body,
                                                       HttpServletRequest request) {
        return organizations.create(caller(request), body.name());
    }

    @GetMapping("/{id}/members")
    public List<OrganizationService.MemberView> members(@PathVariable long id, HttpServletRequest request) {
        return organizations.members(id, caller(request));
    }

    @PostMapping("/{id}/members")
    @ResponseStatus(HttpStatus.CREATED)
    public OrganizationService.MemberView addMember(@PathVariable long id, @Valid @RequestBody AddMemberRequest body,
                                                    HttpServletRequest request) {
        return organizations.addMember(id, caller(request), body.email(), body.role());
    }

    @DeleteMapping("/{id}/members/{accountId}")
    public ResponseEntity<Void> removeMember(@PathVariable long id, @PathVariable long accountId,
                                             HttpServletRequest request) {
        organizations.removeMember(id, caller(request), accountId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/projects")
    public List<OrganizationService.ProjectView> projects(@PathVariable long id, HttpServletRequest request) {
        return organizations.projects(id, caller(request));
    }

    @PostMapping("/{id}/projects")
    @ResponseStatus(HttpStatus.CREATED)
    public OrganizationService.ProjectView createProject(@PathVariable long id,
                                                         @Valid @RequestBody CreateProjectRequest body,
                                                         HttpServletRequest request) {
        return organizations.createProject(id, caller(request), body.name());
    }

    @PostMapping("/{id}/switch")
    public AccessTokenResponse switchTo(@PathVariable long id, HttpServletRequest request) {
        return identity.switchOrganization(caller(request), id);
    }

    @ExceptionHandler({OrganizationService.NotFoundException.class, OrganizationService.UnknownAccountException.class})
    ResponseEntity<Map<String, String>> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Not found"));
    }

    @ExceptionHandler(OrganizationService.ForbiddenException.class)
    ResponseEntity<Map<String, String>> forbidden() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Forbidden"));
    }

    @ExceptionHandler(OrganizationService.ConflictException.class)
    ResponseEntity<Map<String, String>> conflict() {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "Already exists"));
    }

    @ExceptionHandler(OrganizationService.InvalidRequestException.class)
    ResponseEntity<Map<String, String>> invalid() {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", "Invalid request"));
    }
}

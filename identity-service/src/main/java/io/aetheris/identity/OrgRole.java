package io.aetheris.identity;

/** Role of an account inside one organization (independent of the platform Role). */
public enum OrgRole {
    OWNER, ADMIN, MEMBER;

    boolean canManage() {
        return this == OWNER || this == ADMIN;
    }
}

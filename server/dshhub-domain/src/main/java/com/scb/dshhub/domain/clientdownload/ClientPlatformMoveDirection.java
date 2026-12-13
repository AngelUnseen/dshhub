package com.scb.dshhub.domain.clientdownload;

/**
 * Relative move requested by the backstage arrow buttons. The server owns absolute ordering, so
 * the client never sends a sort index — it only says which way a row should shift.
 */
public enum ClientPlatformMoveDirection {
    UP,
    DOWN;

    public static ClientPlatformMoveDirection parse(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw.trim().toLowerCase()) {
            case "up" -> UP;
            case "down" -> DOWN;
            default -> null;
        };
    }
}

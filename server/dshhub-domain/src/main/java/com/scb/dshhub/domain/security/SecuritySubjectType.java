package com.scb.dshhub.domain.security;

/**
 * Kind of version a scan subject refers to. A scan task, audit record and outbox row all carry
 * the same subject type so the version identifier can be resolved without skill-specific naming.
 */
public enum SecuritySubjectType {
    SKILL_VERSION("skill_version"),
    PLUGIN_VERSION("plugin_version");

    private final String value;

    SecuritySubjectType(String value) {
        this.value = value;
    }

    public String getValue() {
        return value;
    }

    public static SecuritySubjectType fromValue(String value) {
        for (SecuritySubjectType type : values()) {
            if (type.value.equals(value) || type.name().equals(value)) {
                return type;
            }
        }
        throw new IllegalArgumentException("Unknown security subject type: " + value);
    }
}

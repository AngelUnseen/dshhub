package com.iflytek.dshhub.domain.suite.bundle;

/** A normalized DSHHub namespace/slug coordinate. */
public record SkillSuiteBundleCoordinate(String namespace, String slug) {

    public String canonical() {
        return "@" + namespace + "/" + slug;
    }
}

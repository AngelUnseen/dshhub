package com.scb.dshhub.domain.skill.validation;

import com.scb.dshhub.domain.shared.validation.ValidationResult;

/**
 * Trivial validator used when no extra pre-publish checks are desired.
 */
public class NoOpPrePublishValidator implements PrePublishValidator {

    @Override
    public ValidationResult validate(SkillPackageContext context) {
        return ValidationResult.pass();
    }
}

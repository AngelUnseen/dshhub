package com.scb.dshhub;

import com.scb.dshhub.bootstrap.BuiltinSkillProperties;
import com.scb.dshhub.config.AuthoringProperties;
import com.scb.dshhub.config.ProfileFieldPolicyProperties;
import com.scb.dshhub.config.ProfileModerationProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Main Spring Boot entry point for the DSHHub backend application.
 */
@SpringBootApplication
@EnableConfigurationProperties({
        BuiltinSkillProperties.class,
        ProfileModerationProperties.class,
        ProfileFieldPolicyProperties.class,
        AuthoringProperties.class
})
public class DshhubApplication {
    public static void main(String[] args) {
        SpringApplication.run(DshhubApplication.class, args);
    }
}

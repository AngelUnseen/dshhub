package com.iflytek.dshhub;

import com.iflytek.dshhub.bootstrap.BuiltinSkillProperties;
import com.iflytek.dshhub.config.AuthoringProperties;
import com.iflytek.dshhub.config.ProfileFieldPolicyProperties;
import com.iflytek.dshhub.config.ProfileModerationProperties;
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

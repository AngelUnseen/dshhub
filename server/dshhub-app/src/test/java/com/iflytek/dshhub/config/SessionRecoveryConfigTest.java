package com.iflytek.dshhub.config;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

class SessionRecoveryConfigTest {

    @Test
    void corruptSessionRemover_deletesSessionKeysWithoutReadingTheCorruptValue() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        var remover = new SessionRecoveryConfig()
                .corruptSessionRemover(redisTemplate, "dshhub:session");

        remover.remove("broken-session");

        verify(redisTemplate).delete(List.of(
                "dshhub:session:sessions:broken-session",
                "dshhub:session:sessions:expires:broken-session"
        ));
    }
}

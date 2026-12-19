package com.scb.dshhub.config;

import com.scb.dshhub.domain.security.ScanTaskProducer;
import com.scb.dshhub.domain.security.SecurityScanService;
import com.scb.dshhub.domain.security.SecurityScannerRegistry;
import com.scb.dshhub.domain.skill.SkillVersionRepository;
import com.scb.dshhub.observability.MessageObservationSupport;
import com.scb.dshhub.storage.ObjectStorageService;
import com.scb.dshhub.stream.RedissonScanTaskProducer;
import com.scb.dshhub.stream.ScanTaskConsumer;
import java.time.Clock;
import java.time.Duration;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(prefix = "dshhub.security.scanner", name = "enabled", havingValue = "true")
public class RedisStreamConfig {

    @Value("${dshhub.security.stream.key:dshhub:scan:requests}")
    private String streamKey;

    @Value("${dshhub.security.stream.group:dshhub-scanners}")
    private String groupName;

    @Value("${dshhub.security.stream.reclaim-enabled:true}")
    private boolean reclaimEnabled;

    @Value("${dshhub.security.stream.reclaim-min-idle:PT16M}")
    private Duration reclaimMinIdle;

    @Value("${dshhub.security.stream.reclaim-batch-size:20}")
    private int reclaimBatchSize;

    @Value("${dshhub.security.stream.reclaim-interval:PT30S}")
    private Duration reclaimInterval;

    @Value("${dshhub.security.scanner.retry-max-attempts:3}")
    private int maxRetryAttempts;

    @Value("${dshhub.security.stream.max-unavailable-age:PT1H}")
    private Duration maxUnavailableAge;

    @Bean
    public RedissonScanTaskProducer redisScanTaskProducer(
            RedissonClient redissonClient,
            MessageObservationSupport messageObservationSupport
    ) {
        return new RedissonScanTaskProducer(redissonClient, streamKey, messageObservationSupport);
    }

    @Bean
    public ScanTaskConsumer scanTaskConsumer(RedissonClient redissonClient,
                                             SecurityScannerRegistry securityScannerRegistry,
                                             SecurityScanService securityScanService,
                                             SkillVersionRepository skillVersionRepository,
                                             ScanTaskProducer scanTaskProducer,
                                             ObjectStorageService objectStorageService,
                                             Clock clock,
                                             MessageObservationSupport messageObservationSupport) {
        return new ScanTaskConsumer(
                redissonClient,
                streamKey,
                groupName,
                securityScannerRegistry,
                securityScanService,
                skillVersionRepository,
                scanTaskProducer,
                objectStorageService,
                reclaimEnabled,
                reclaimMinIdle,
                reclaimBatchSize,
                reclaimInterval,
                maxRetryAttempts,
                maxUnavailableAge,
                clock,
                messageObservationSupport
        );
    }
}

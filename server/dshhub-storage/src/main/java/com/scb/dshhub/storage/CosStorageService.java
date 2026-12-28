package com.scb.dshhub.storage;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * 腾讯云 COS 对象存储实现，经 COS S3 兼容端点复用 S3StorageService 的暂存重放写入、
 * 预签名与并发超时配置；通过 dshhub.storage.provider=cos 装配。
 */
@Service
@ConditionalOnProperty(name = "dshhub.storage.provider", havingValue = "cos")
public class CosStorageService extends S3StorageService implements ObjectStorageService {
    public CosStorageService(CosStorageProperties properties) {
        super(properties.toS3StorageProperties());
    }
}

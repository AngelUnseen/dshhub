package com.scb.dshhub.dto;

/** 归属人转移后的稳定坐标与新归属人。 */
public record AdminPluginOwnerTransferResponse(String namespace, String slug, String ownerId) {
}

package com.scb.dshhub.service;

import java.util.List;

public record LabelSearchSyncRequestedEvent(List<Long> skillIds) {}

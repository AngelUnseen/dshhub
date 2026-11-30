package com.iflytek.dshhub.service;

import java.util.List;

public record LabelSearchSyncRequestedEvent(List<Long> skillIds) {}

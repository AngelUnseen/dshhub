package com.iflytek.dshhub.domain.plugin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.util.Objects;

/** 按（插件、日期、事件）聚合的日统计。 */
@Entity
@Table(name = "plugin_stat_daily")
@IdClass(PluginStatDailyKey.class)
public class PluginStatDaily {

    @Id
    @Column(name = "plugin_id")
    private Long pluginId;

    @Id
    @Column(name = "stat_date")
    private LocalDate statDate;

    @Id
    @Column(name = "event", length = 16)
    private String event;

    @Column(name = "event_count", nullable = false)
    private long eventCount;

    protected PluginStatDaily() {
    }

    public PluginStatDaily(Long pluginId, LocalDate statDate, PluginStatEventType event, long eventCount) {
        this.pluginId = Objects.requireNonNull(pluginId, "pluginId must not be null");
        this.statDate = Objects.requireNonNull(statDate, "statDate must not be null");
        this.event = Objects.requireNonNull(event, "event must not be null").dbValue();
        if (eventCount < 0) {
            throw new IllegalArgumentException("eventCount must not be negative");
        }
        this.eventCount = eventCount;
    }

    public Long getPluginId() {
        return pluginId;
    }

    public LocalDate getStatDate() {
        return statDate;
    }

    public PluginStatEventType getEvent() {
        return PluginStatEventType.fromDbValue(event);
    }

    public long getEventCount() {
        return eventCount;
    }

    public void increment(long delta) {
        if (delta <= 0) {
            throw new IllegalArgumentException("delta must be positive");
        }
        this.eventCount += delta;
    }
}

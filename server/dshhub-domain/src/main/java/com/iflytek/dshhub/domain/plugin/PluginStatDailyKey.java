package com.iflytek.dshhub.domain.plugin;

import java.io.Serializable;
import java.time.LocalDate;
import java.util.Objects;

/** {@link PluginStatDaily} 的复合主键。 */
public class PluginStatDailyKey implements Serializable {

    private Long pluginId;
    private LocalDate statDate;
    private String event;

    public PluginStatDailyKey() {
    }

    public PluginStatDailyKey(Long pluginId, LocalDate statDate, String event) {
        this.pluginId = pluginId;
        this.statDate = statDate;
        this.event = event;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof PluginStatDailyKey that)) {
            return false;
        }
        return Objects.equals(pluginId, that.pluginId)
                && Objects.equals(statDate, that.statDate)
                && Objects.equals(event, that.event);
    }

    @Override
    public int hashCode() {
        return Objects.hash(pluginId, statDate, event);
    }
}

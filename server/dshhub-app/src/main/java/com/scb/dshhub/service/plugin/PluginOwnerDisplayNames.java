package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.user.UserAccount;
import com.scb.dshhub.domain.user.UserAccountRepository;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 插件作者展示名的唯一解析点。
 *
 * <p>插件表只存 {@code owner_id}（可转移），作者名不冗余落库：页面上的作者一律回查
 * {@code user_account.display_name}。这样改名不需要回写插件行，也不存在"插件上的作者名与账号不一致"。
 *
 * <p>为什么集中一处：详情、市场列表、搜索结果与索引装配四个读路径都要同一个值，
 * 各写一遍 JOIN/回查必然出现"某处还显示旧名字"。
 */
@Service
@Transactional(readOnly = true)
public class PluginOwnerDisplayNames {

    private final UserAccountRepository users;

    public PluginOwnerDisplayNames(UserAccountRepository users) {
        this.users = Objects.requireNonNull(users, "users must not be null");
    }

    /**
     * 批量解析归属人展示名。
     *
     * @param ownerIds 归属人 id 集合；允许包含 {@code null} 与重复值
     * @return {@code ownerId → displayName}；账号不存在或展示名为空时该 key 不出现（调用方自行回落）
     */
    public Map<String, String> resolve(Collection<String> ownerIds) {
        if (ownerIds == null || ownerIds.isEmpty()) {
            return Map.of();
        }
        Set<String> ids = new LinkedHashSet<>();
        for (String ownerId : ownerIds) {
            if (ownerId != null && !ownerId.isBlank()) {
                ids.add(ownerId);
            }
        }
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (UserAccount user : users.findByIdIn(ids.stream().toList())) {
            String displayName = blankToNull(user.getDisplayName());
            if (displayName != null) {
                result.put(user.getId(), displayName);
            }
        }
        return result;
    }

    /**
     * 单个归属人的展示名。
     *
     * @param ownerId 归属人 id
     * @return 展示名；账号缺失或展示名为空时为 {@code null}
     */
    public String resolveOne(String ownerId) {
        if (ownerId == null || ownerId.isBlank()) {
            return null;
        }
        return resolve(java.util.List.of(ownerId)).get(ownerId);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}

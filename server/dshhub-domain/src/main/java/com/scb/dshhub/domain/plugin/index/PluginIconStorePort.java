package com.scb.dshhub.domain.plugin.index;

import java.util.Optional;

/** 图标存储出站端口，对象键固定为 {@code dsh/icons/{pluginKey}.{ext}}。 */
public interface PluginIconStorePort {

        /** 返回按冻结 pluginKey 契约生成的对象键；调用方不得自行拼路径。 */
    String put(String pluginKey, byte[] bytes, String contentType);

    IconAsset get(String key);

        /**
         * 只读探测：对象存在则返回字节，不存在返回 {@link Optional#empty()}。
         *
         * <p>读路径（{@code /dsh/icons/{key}}）必须用本方法而不是 {@link #get}：
         * 缺图标是<b>正常情况</b>（前端用首字母占位），不能抛异常变成 500。
         */
    Optional<IconAsset> find(String key);
}

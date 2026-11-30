package com.iflytek.dshhub.domain.plugin;

/** 图标存储出站端口，对象键固定为 {@code dsh/icons/{pluginKey}.{ext}}。 */
public interface PluginIconStorePort {

        /** 返回按冻结 pluginKey 契约生成的对象键；调用方不得自行拼路径。 */
    String put(String pluginKey, byte[] bytes, String contentType);

    IconAsset get(String key);
}

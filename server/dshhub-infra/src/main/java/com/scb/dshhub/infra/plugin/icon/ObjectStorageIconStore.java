package com.scb.dshhub.infra.plugin.icon;

import com.scb.dshhub.domain.plugin.index.IconAsset;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * 图标对象存储适配器：对象键恒为 {@code dsh/icons/{pluginKey}.{svg|png|jpg|webp}}。
 *
 * <p>键的构造只走 {@link PluginMarketContract#iconObjectKey}，调用方不得自行拼路径——
 * 索引里的相对路径与对象里的键必须同构，否则"索引里有图标、取回来 404"。
 */
@Component
public class ObjectStorageIconStore implements PluginIconStorePort {

    private final ObjectStorageService objectStorage;

    public ObjectStorageIconStore(ObjectStorageService objectStorage) {
        this.objectStorage = objectStorage;
    }

    @Override
    public String put(String pluginKey, byte[] bytes, String contentType) {
        String extension = extensionFor(contentType);
        String key = PluginMarketContract.iconObjectKey(pluginKey, extension);
        try (InputStream stream = new ByteArrayInputStream(bytes)) {
            objectStorage.putObject(key, stream, bytes.length, contentType);
        } catch (IOException e) {
            throw new UncheckedIOException("failed to store the plugin icon", e);
        }
        return key;
    }

    @Override
    public IconAsset get(String key) {
        try (InputStream stream = objectStorage.getObject(key)) {
            byte[] bytes = stream.readAllBytes();
            String contentType = objectStorage.getMetadata(key).contentType();
            return new IconAsset(key, bytes, contentType);
        } catch (IOException e) {
            throw new UncheckedIOException("failed to read the plugin icon", e);
        }
    }

    /**
     * 只读探测：先用 {@code exists} 判定，再读字节。
     *
     * <p>不用"try get 再 catch"：缺图标是正常情况（前端用首字母占位），
     * 把正常情况做成异常会污染日志并让读路径误判为存储故障。
     */
    @Override
    public java.util.Optional<IconAsset> find(String key) {
        if (key == null || key.isBlank() || !objectStorage.exists(key)) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(get(key));
    }

    private String extensionFor(String contentType) {
        if (contentType == null) {
            throw new IllegalArgumentException("icon contentType must not be null");
        }
        return switch (contentType.toLowerCase(Locale.ROOT)) {
            case "image/svg+xml" -> "svg";
            case "image/png" -> "png";
            case "image/jpeg", "image/jpg" -> "jpg";
            case "image/webp" -> "webp";
            default -> throw new IllegalArgumentException("unsupported icon contentType: " + contentType);
        };
    }
}

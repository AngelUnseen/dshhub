package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.build.PluginBuildDecision;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import java.util.Map;

/**
 * 「这个包服务端构建不出来」的<b>唯一</b>抛出点：预检与受理共用同一个码、同一句细节。
 *
 * <p>为什么抽成一个类：这条失败形态的原因是<b>逐包</b>的（缺哪个入口、是谁声明的），
 * 只有服务端读包时才知道，因此前端约定用服务端 {@code msg} 展示
 * （{@code PLUGIN_SERVER_COPY_CODES}）。两处各拼一次细节的话，同一个包在「选包后」和
 * 「点发布」时会得到两种说法，作者会以为改对了又改坏了。
 *
 * <p>为什么细节既进 {@code details.reason} 又当消息参数：前者是机器可读的上下文
 * （前端分类、日志核对），后者填进 {@code error.plugin.publish.buildRequired} 的 {@code {0}}。
 * 早先只写了 {@code details} 而没传消息参数，渲染出的整句是
 * 「这个包无法在服务端构建：{0}。请在本地构建后上传构建产物。」——占位符原样留在界面上，
 * 作者拿不到任何可执行信息。
 *
 * <p>细节串保持英文、模板负责本地化：与 {@code error.plugin.publish.package.invalid}
 * 同一形态，不在 Java 里拼中文，也不把错误标识符摊到界面上。
 */
final class PluginBuildRequired {

    /** {@code messages*.properties} 里的文案码；四语言各一条，都必须带 {@code {0}}。 */
    static final String MESSAGE_CODE = "error.plugin.publish.buildRequired";

    /** 冻结的错误码（{@code PluginMarketContract#ERROR_CODES}）；前端按它选兜底文案与动作。 */
    static final String ERROR_CODE = "PLUGIN_PACKAGE_BUILD_REQUIRED";

    private PluginBuildRequired() {
    }

    static DomainBadRequestException of(PluginBuildDecision decision) {
        String reason = reason(decision);
        return new DomainBadRequestException(MESSAGE_CODE, ERROR_CODE, Map.of("reason", reason), reason);
    }

    /** 缺哪个入口、谁声明的、少了什么脚本——一句话说清，不含内部路径与包管理器噪声。 */
    static String reason(PluginBuildDecision decision) {
        String entry = decision.entryPath() == null || decision.entryPath().isBlank()
                ? "the declared entry file"
                : "the declared entry " + decision.entryPath()
                        + (decision.declaredBy() == null || decision.declaredBy().isBlank()
                                ? ""
                                : " (declared by " + decision.declaredBy() + ")");
        return entry + " is missing and package.json declares no build script to produce it";
    }
}

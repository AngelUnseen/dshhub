/**
 * 插件制品的归档无关模型与装配端口。
 *
 * <p>本包只表达「包内有哪些文件」和「把这些文件装成制品」两件事，不出现 tar、gzip、
 * commons-compress 任何词汇——归档格式是可替换的实现细节，由 infra 侧的
 * {@code CommonsCompressTarballAssembler} 提供。
 */
package com.scb.dshhub.domain.plugin.archive;

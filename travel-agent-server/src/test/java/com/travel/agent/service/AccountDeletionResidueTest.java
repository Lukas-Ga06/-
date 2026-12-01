package com.travel.agent.service;

import org.springframework.test.context.ActiveProfiles;

import java.util.Set;

/**
 * 账号注销逐表残留回归的 H2 版本（{@code test} profile：内存库 + Hibernate create-drop）。
 *
 * <p>测试库只按实体建表，所以 schema 恰好是 35 张实体表、没有可豁免的表：
 * 任何新增实体都必须进 {@link AbstractAccountDeletionResidueTest} 的 seed，并让
 * {@link AccountDeletionService} 删它，否则这里直接红。
 */
@ActiveProfiles("test")
class AccountDeletionResidueTest extends AbstractAccountDeletionResidueTest {

    @Override
    protected Set<String> excludedTables() {
        return Set.of();
    }
}

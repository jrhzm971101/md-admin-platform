package com.md.agentplatform.server.workspace;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CodeReviewServiceNameStatusTest {

    @Test
    void keepsChinesePathsRawWithoutGitQuoting() {
        String path = "docs/跑批二阶段外部接口说明-大数据.md";
        String stdout = "M\0" + path + "\0";

        assertThat(CodeReviewService.parseNameStatusZ(stdout))
                .containsExactly(new CodeReviewService.NameStatusEntry("M", null, path));
    }

    @Test
    void parsesRenameAndCopyWithNullSeparatedRawPaths() {
        String stdout = "A\0docs/新增说明.md\0"
                + "R100\0docs/旧接口说明.md\0docs/新接口说明.md\0"
                + "C090\0docs/模板.md\0docs/模板-副本.md\0";

        assertThat(CodeReviewService.parseNameStatusZ(stdout)).containsExactly(
                new CodeReviewService.NameStatusEntry("A", null, "docs/新增说明.md"),
                new CodeReviewService.NameStatusEntry(
                        "R", "docs/旧接口说明.md", "docs/新接口说明.md"),
                new CodeReviewService.NameStatusEntry(
                        "C", "docs/模板.md", "docs/模板-副本.md"));
    }
}

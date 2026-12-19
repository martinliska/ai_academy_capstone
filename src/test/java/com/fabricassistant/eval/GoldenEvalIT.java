package com.fabricassistant.eval;

import com.fabricassistant.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The golden evaluation ({@link EvaluationService}) as a regression gate. Offline it runs with the
 * rule parser and hashing embeddings; {@code POST /api/v1/eval/run} runs the same set against the
 * configured Ollama models.
 */
class GoldenEvalIT extends IntegrationTestBase {

    @Autowired
    EvaluationService evaluation;

    @Test
    void goldenSetMeetsQualityBar() {
        assertThat(evaluation.goldenSet()).hasSizeGreaterThanOrEqualTo(30)
                .allSatisfy(g -> assertThat(g.relevant()).as("partialOk SKUs of '%s' must be relevant", g.query())
                        .containsAll(g.allowedPartial().keySet()));

        EvaluationService.Report report = evaluation.run(null);

        assertThat(report.recallAt10()).isGreaterThanOrEqualTo(0.95);
        assertThat(report.hitAt1()).isGreaterThanOrEqualTo(0.85);
        assertThat(report.precisionAt5()).isGreaterThanOrEqualTo(report.maxPrecisionAt5() * 0.9);
        assertThat(report.matchTypeIssues()).as("relevant SKUs with an unexpected match type").isEmpty();
        assertThat(report.parsers()).containsOnlyKeys("RULES");
    }
}

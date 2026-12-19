package com.fabricassistant.agent;

import com.fabricassistant.IntegrationTestBase;
import com.fabricassistant.ai.ScriptedChatModel;
import com.fabricassistant.domain.MatchType;
import com.fabricassistant.search.SearchResultItem;
import com.fabricassistant.search.SearchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.List;

import static com.fabricassistant.ai.ScriptedChatModel.toolCall;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The reflection loop with real tool execution: {@link ScriptedChatModel} plays the LLM and asks for
 * tool calls, which run against the real database. Query parsing is unscripted, so it falls back to
 * the rule parser, and the only model in play is the agent.
 */
@Import(SearchAgentIT.Chat.class)
class SearchAgentIT extends IntegrationTestBase {

    static final ScriptedChatModel CHAT = new ScriptedChatModel();
    static final String QUERY = "light blue with red pattern 100% cotton for a jacket";

    @TestConfiguration
    static class Chat {
        @Bean
        ChatModel scriptedChatModel() {
            return CHAT;
        }
    }

    @DynamicPropertySource
    static void agentOn(DynamicPropertyRegistry r) {
        r.add("fabric.agent.enabled", () -> true);
        r.add("fabric.agent.max-steps", () -> 3);
        // Some tests fail the model on purpose; keep the breaker from opening across test methods.
        r.add("fabric.ai.max-attempts", () -> 1);
        r.add("fabric.ai.circuit-breaker.failure-rate-threshold", () -> 100);
    }

    @Autowired
    SearchService search;

    @BeforeEach
    void reset() {
        CHAT.agent.clear();
        CHAT.agentPrompts.clear();
    }

    private SearchService.Response run() {
        return search.search(new SearchService.Request(QUERY, 20, true, List.of()));
    }

    @Test
    void agentLoosensInferredConstraintsOneAtATime() {
        CHAT.agent.add(toolCall("review_results", "{}"));
        CHAT.agent.add(toolCall("relax_constraint", "{\"constraint\":\"WEIGHT_WIDEN\",\"reason\":\"the weight is only inferred\"}"));
        CHAT.agent.add(toolCall("relax_constraint", "{\"constraint\":\"ACCENT_COLOR\",\"reason\":\"keep the cotton\"}"));
        CHAT.agent.add(new AssistantMessage("I kept 100% cotton and light blue, and accepted other weights and pattern colours."));

        SearchService.Response r = run();

        assertThat(r.meta().relaxation()).isEqualTo("AGENT");
        SearchService.AgentTrace trace = r.meta().agent();
        assertThat(trace.stopReason()).isEqualTo("AGENT_DONE");
        assertThat(trace.relaxations()).containsExactly("WEIGHT_WIDEN", "ACCENT_COLOR");
        assertThat(trace.steps()).extracting(SearchAgent.Step::tool)
                .containsExactly("review_results", "relax_constraint", "relax_constraint");
        assertThat(trace.conclusion()).startsWith("I kept 100% cotton");
        assertThat(trace.tokens()).isEqualTo(4 * 220L);
        assertThat(r.meta().tiersRun()).containsExactly("STRICT", "AGENT+WEIGHT_WIDEN", "AGENT+WEIGHT_WIDEN+ACCENT_COLOR");

        // The opening report tells the model what was explicit and what was inferred.
        String opening = CHAT.agentPrompts.getFirst().getUserMessage().getText();
        assertThat(opening).contains("FIBERS (explicit): COTTON >= 100%").contains("WEIGHT (inferred from the garment");
        // Every tool result went back to the model before its next turn.
        var history = CHAT.agentPrompts.getLast().getInstructions();
        List<String> observations = history.stream().filter(m -> m.getMessageType() == MessageType.TOOL)
                .flatMap(m -> ((ToolResponseMessage) m).getResponses().stream()).map(ToolResponseMessage.ToolResponse::responseData)
                .toList();
        assertThat(observations).hasSize(3);
        assertThat(observations.get(1)).startsWith("Loosened WEIGHT_WIDEN");

        // Verification is against the original request: loosened results are near matches, the exact ones stay first.
        assertThat(r.results().stream().filter(i -> i.matchType() == MatchType.EXACT).map(SearchResultItem::skuCode))
                .containsExactlyInAnyOrder("AUR-1001", "AUR-1002", "AUR-1012");
        assertThat(r.results().subList(0, 3)).allMatch(i -> i.matchType() == MatchType.EXACT);
        assertThat(r.results().stream().filter(i -> i.retrievalTier().startsWith("AGENT")))
                .isNotEmpty().allMatch(i -> i.matchType() == MatchType.PARTIAL && !i.caveats().isEmpty());
        // Fibres were not loosened, so the stretch cotton stays out.
        assertThat(r.results()).noneMatch(i -> i.skuCode().equals("AUR-1003"));
    }

    @Test
    void badToolCallsAreReportedBackAndTheBudgetIsEnforced() {
        CHAT.agent.add(toolCall("relax_constraint", "{\"constraint\":\"COLOUR\",\"reason\":\"x\"}"));
        CHAT.agent.add(toolCall("relax_constraint", "{\"constraint\":\"WEAVE\",\"reason\":\"no weave asked\"}"));
        CHAT.agent.add(toolCall("relax_constraint", "{\"constraint\":\"FIBER_PERCENTAGE\",\"reason\":\"close enough\"}"));
        CHAT.agent.add(toolCall("relax_constraint", "{\"constraint\":\"WEIGHT_REMOVE\",\"reason\":\"over budget\"}"));
        CHAT.agent.add(new AssistantMessage("I accepted cottons of at least 85%."));

        SearchService.Response r = run();

        SearchService.AgentTrace trace = r.meta().agent();
        assertThat(trace.stopReason()).isEqualTo("STEP_BUDGET");
        assertThat(trace.steps()).hasSize(3);
        assertThat(trace.steps().get(0).observation()).startsWith("Unknown constraint 'COLOUR'");
        assertThat(trace.steps().get(1).observation()).startsWith("WEAVE changes nothing");
        assertThat(trace.relaxations()).containsExactly("FIBER_PERCENTAGE");
        // The budget-ending turn asks for an explanation without tools.
        assertThat(trace.conclusion()).isEqualTo("I accepted cottons of at least 85%.");
        assertThat(CHAT.agentPrompts.getLast().getUserMessage().getText()).contains("step budget is spent");
        assertThat(r.results()).anyMatch(i -> i.skuCode().equals("AUR-1003"));
    }

    @Test
    void agentMayDecideToLoosenNothing() {
        CHAT.agent.add(new AssistantMessage("Every remaining option would drop something you asked for, so I kept the strict results."));

        SearchService.Response r = run();

        assertThat(r.meta().relaxation()).isEqualTo("AGENT");
        assertThat(r.meta().agent().steps()).isEmpty();
        assertThat(r.meta().tiersRun()).containsExactly("STRICT");
        assertThat(r.results()).isNotEmpty().allMatch(i -> i.matchType() == MatchType.EXACT);
    }

    @Test
    void previewShowsWhatEachStepWouldAddWithoutChangingAnything() {
        CHAT.agent.add(toolCall("preview_relaxations", "{}"));
        CHAT.agent.add(new AssistantMessage("Only a blend would add anything, so I kept 100% cotton."));

        SearchService.Response r = run();

        String preview = r.meta().agent().steps().getFirst().observation();
        // Lowering the cotton minimum lets the stretch cotton in; the preview says so before anything changes.
        assertThat(preview).containsPattern("FIBER_PERCENTAGE \\(explicit\\): would add [1-9]")
                .contains("WEIGHT_WIDEN (inferred): would add").doesNotContain("WEAVE");
        assertThat(r.meta().tiersRun()).containsExactly("STRICT");
        assertThat(r.meta().agent().relaxations()).isEmpty();
        assertThat(r.results()).noneMatch(i -> i.skuCode().equals("AUR-1003"));
    }

    @Test
    void agentEndingWithNoResultsStillGetsTheFixedTiers() {
        CHAT.agent.add(new AssistantMessage("Nothing matches a blue ground, so I stopped."));

        // "blue" is a different colour family from the light blue stripes in the catalogue: strict finds nothing.
        SearchService.Response r = search.search(new SearchService.Request("blue and white stripe linen cotton", 20, true, List.of()));

        assertThat(r.meta().relaxation()).isEqualTo("AGENT+RULES");
        assertThat(r.meta().tiersRun()).startsWith("STRICT", "RELAXED");
        assertThat(r.results().stream().limit(5).map(SearchResultItem::skuCode)).contains("AUR-1008");
    }

    @Test
    void failingModelFallsBackToFixedTiers() {
        CHAT.agent.add(new AssistantMessage("!model unavailable"));

        SearchService.Response r = run();

        assertThat(r.meta().relaxation()).isEqualTo("RULES");
        assertThat(r.meta().agent().stopReason()).isEqualTo("FAILED");
        assertThat(r.meta().agent().fallbackReason()).contains("model unavailable");
        assertThat(r.meta().tiersRun()).startsWith("STRICT", "RELAXED");
        assertThat(r.results()).anyMatch(i -> i.skuCode().equals("AUR-1003"));
    }
}
